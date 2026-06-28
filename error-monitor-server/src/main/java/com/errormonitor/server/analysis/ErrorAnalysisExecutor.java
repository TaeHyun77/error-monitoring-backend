package com.errormonitor.server.analysis;

import com.errormonitor.server.analysis.groq.GroqApiClient;
import com.errormonitor.server.analysis.repository.ErrorAnalysisRepository;
import com.errormonitor.server.error.event.ErrorEvent;
import com.errormonitor.server.error.event.repository.ErrorEventRepository;
import com.errormonitor.server.error.group.ErrorGroup;
import com.errormonitor.server.error.group.repository.ErrorGroupRepository;
import com.errormonitor.server.project.Project;
import com.errormonitor.server.project.repository.ProjectRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@RequiredArgsConstructor
@Component
public class ErrorAnalysisExecutor {
    private static final int SHORT_THRESHOLD = 30;
    private static final int MAX_FRAMES_PER_BLOCK = 5;
    private static final List<String> FRAMEWORK_PREFIXES = List.of(
            "at org.springframework.",
            "at java.",
            "at javax.",
            "at jakarta.",
            "at sun.",
            "at jdk.",
            "at com.fasterxml.",
            "at org.hibernate.",
            "at org.apache.",
            "at org.thymeleaf.",
            "at com.zaxxer.",
            "at org.postgresql.",
            "at io.netty.",
            "at reactor."
    );

    private final ErrorAnalysisRepository analysisRepository;
    private final ErrorGroupRepository errorGroupRepository;
    private final ErrorEventRepository errorEventRepository;
    private final ProjectRepository projectRepository;
    private final GroqApiClient groqApiClient;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    @Async
    public void execute(Long analysisId, Long groupId) {
        try {
            transactionTemplate.executeWithoutResult(status -> {
                ErrorAnalysis analysis = analysisRepository.findById(analysisId).orElseThrow();
                analysis.startAnalysis();
            });

            ErrorGroup group = transactionTemplate.execute(status ->
                    errorGroupRepository.findById(groupId).orElseThrow());

            String githubRepo = transactionTemplate.execute(status ->
                    projectRepository.findByProjectId(group.getProjectId())
                            .map(Project::getGithubRepo)
                            .orElse(null));

            if (githubRepo == null || githubRepo.isBlank()) {
                transactionTemplate.executeWithoutResult(status -> {
                    ErrorAnalysis analysis = analysisRepository.findById(analysisId).orElseThrow();
                    analysis.failAnalysis("GitHub 저장소 정보가 설정되지 않았습니다.");
                });
                return;
            }

            // Fetch stack trace from latest event
            String stackTrace = transactionTemplate.execute(status -> {
                return errorEventRepository.findFirstByErrorGroupIdOrderByCreatedAtDesc(groupId)
                        .map(ErrorEvent::getStackTrace)
                        .orElse(null);
            });

            // 예외 블록 구조를 유지하면서 앱 프레임 우선으로 스택 트레이스 다듬기
            String trimmedStackTrace = trimStackTrace(stackTrace);

            // Call Groq API (outside transaction, may take 30-120s)
            String result = groqApiClient.analyze(
                    githubRepo,
                    group.getExceptionType(),
                    group.getMessage(),
                    trimmedStackTrace,
                    group.getSourceClass()
            );

            // TX2: Save results
            String jsonText = extractJson(result);
            transactionTemplate.executeWithoutResult(status -> {
                ErrorAnalysis analysis = analysisRepository.findById(analysisId).orElseThrow();
                if (jsonText == null) {
                    log.warn("AI 분석 응답에서 JSON 추출 실패 - analysisId: {}", analysisId);
                    analysis.failAnalysis("AI 응답을 파싱할 수 없습니다.");
                    return;
                }
                try {
                    JsonNode json = objectMapper.readTree(jsonText);
                    String rootCause = json.path("rootCause").asText();
                    String solutions = objectMapper.writeValueAsString(json.path("solutions"));
                    analysis.completeAnalysis(rootCause, solutions);
                } catch (Exception e) {
                    log.warn("JSON 파싱 실패 - analysisId: {}", analysisId, e);
                    analysis.failAnalysis("AI 응답 JSON 파싱에 실패했습니다.");
                }
            });

            log.info("AI 분석 완료 - analysisId: {}, groupId: {}", analysisId, groupId);

        } catch (Exception e) {
            log.error("AI 분석 실패 - analysisId: {}, groupId: {}", analysisId, groupId, e);
            transactionTemplate.executeWithoutResult(status -> {
                analysisRepository.findById(analysisId).ifPresent(analysis ->
                        analysis.failAnalysis("분석 중 오류 발생: " + e.getMessage()));
            });
        }
    }

    /**
     * 예외 블록 구조를 유지하면서 블록별로 앱 프레임 우선 + 프레임워크 프레임 보조로 선별한다.
     * 짧은 스택 트레이스는 원문 그대로 반환하고, 파싱 실패 시 앞 30줄만 반환한다.
     */
    String trimStackTrace(String rawStackTrace) {
        if (rawStackTrace == null || rawStackTrace.isBlank()) {
            return rawStackTrace;
        }

        String[] lines = rawStackTrace.split("\n");

        // 1단계: 짧은 스택 트레이스 바이패스
        if (lines.length <= SHORT_THRESHOLD) {
            return rawStackTrace;
        }

        try {
            // 2단계: 예외 블록 분리
            List<List<String>> blocks = new ArrayList<>();
            List<String> currentBlock = new ArrayList<>();

            for (String line : lines) {
                String trimmed = line.trim();
                if (!currentBlock.isEmpty() && trimmed.startsWith("Caused by:")) {
                    blocks.add(currentBlock);
                    currentBlock = new ArrayList<>();
                }
                currentBlock.add(line);
            }
            if (!currentBlock.isEmpty()) {
                blocks.add(currentBlock);
            }

            // 3~5단계: 블록별 프레임 선별 후 재조립
            StringBuilder result = new StringBuilder();
            for (int b = 0; b < blocks.size(); b++) {
                List<String> block = blocks.get(b);
                if (b > 0) {
                    result.append("\n");
                }

                // 헤더 줄(예외 메시지 또는 Caused by 줄) 추출
                String header = block.get(0);
                result.append(header);

                // at 프레임 분류
                List<String> appFrames = new ArrayList<>();
                List<String> otherFrames = new ArrayList<>();
                int totalFrames = 0;

                for (int i = 1; i < block.size(); i++) {
                    String trimmed = block.get(i).trim();
                    if (!trimmed.startsWith("at ")) {
                        continue;
                    }
                    totalFrames++;
                    if (isFrameworkFrame(trimmed)) {
                        otherFrames.add(block.get(i));
                    } else {
                        appFrames.add(block.get(i));
                    }
                }

                // 4단계: 앱 프레임 우선, 남은 슬롯에 프레임워크 프레임 채우기
                List<String> selected = new ArrayList<>();
                int appCount = Math.min(appFrames.size(), MAX_FRAMES_PER_BLOCK);
                for (int i = 0; i < appCount; i++) {
                    selected.add(appFrames.get(i));
                }
                int remaining = MAX_FRAMES_PER_BLOCK - selected.size();
                int otherCount = Math.min(otherFrames.size(), remaining);
                for (int i = 0; i < otherCount; i++) {
                    selected.add(otherFrames.get(i));
                }

                for (String frame : selected) {
                    result.append("\n").append(frame);
                }

                int omitted = totalFrames - selected.size();
                if (omitted > 0) {
                    result.append("\n\t... ").append(omitted).append(" more frames (truncated)");
                }
            }

            return result.toString();

        } catch (Exception e) {
            // 6단계: 파싱 실패 fallback — 앞 30줄만 반환
            log.warn("스택 트레이스 파싱 실패, 앞 {}줄로 대체", SHORT_THRESHOLD, e);
            List<String> fallback = new ArrayList<>();
            for (int i = 0; i < Math.min(lines.length, SHORT_THRESHOLD); i++) {
                fallback.add(lines[i]);
            }
            return String.join("\n", fallback);
        }
    }

    private boolean isFrameworkFrame(String line) {
        for (String prefix : FRAMEWORK_PREFIXES) {
            if (line.contains(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static final Pattern MARKDOWN_JSON_PATTERN = Pattern.compile("```(?:json)?\\s*\\n?(.*?)\\n?```", Pattern.DOTALL);

    /**
     * Groq 응답에서 JSON을 추출한다.
     * 1) 순수 JSON 파싱 시도
     * 2) markdown 코드 블록(```json ... ```) 내부 추출
     * 3) 첫 번째 '{' ~ 마지막 '}' 범위 추출
     * 모두 실패하면 null 반환
     */
    String extractJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }

        String trimmed = raw.trim();

        // 1단계: 순수 JSON 파싱 시도
        if (trimmed.startsWith("{")) {
            try {
                objectMapper.readTree(trimmed);
                return trimmed;
            } catch (Exception ignored) {
            }
        }

        // 2단계: markdown 코드 블록 제거
        Matcher matcher = MARKDOWN_JSON_PATTERN.matcher(trimmed);
        if (matcher.find()) {
            String extracted = matcher.group(1).trim();
            try {
                objectMapper.readTree(extracted);
                return extracted;
            } catch (Exception ignored) {
            }
        }

        // 3단계: 첫 번째 '{' ~ 마지막 '}' 범위 추출
        int first = trimmed.indexOf('{');
        int last = trimmed.lastIndexOf('}');
        if (first != -1 && last > first) {
            String extracted = trimmed.substring(first, last + 1);
            try {
                objectMapper.readTree(extracted);
                return extracted;
            } catch (Exception ignored) {
            }
        }

        return null;
    }
}

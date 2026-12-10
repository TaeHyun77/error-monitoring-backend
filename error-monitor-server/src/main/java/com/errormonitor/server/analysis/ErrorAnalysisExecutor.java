package com.errormonitor.server.analysis;

import com.errormonitor.server.analysis.claude.AnalysisRequest;
import com.errormonitor.server.analysis.claude.ClaudeCliClient;
import com.errormonitor.server.analysis.github.GitRepositoryManager;
import com.errormonitor.server.analysis.repository.ErrorAnalysisRepository;
import com.errormonitor.server.error.event.ErrorEvent;
import com.errormonitor.server.error.event.repository.ErrorEventRepository;
import com.errormonitor.server.loki.LokiClient;
import com.errormonitor.server.loki.LokiLogEntry;
import com.errormonitor.server.loki.ServiceLog;
import com.errormonitor.server.project.Project;
import com.errormonitor.server.project.repository.ProjectRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

// PENDING 분석을 하나씩 실행해 동시 실행을 1건으로 제한한다 (claude -p는 요금제 한도를 공유)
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

    // 관련 로그 조회 범위 - 에러 이전의 호출 흐름이 더 중요해 앞쪽을 넓게 잡는다
    private static final Duration RELATED_LOG_BEFORE = Duration.ofMinutes(5);
    private static final Duration RELATED_LOG_AFTER = Duration.ofMinutes(1);
    private static final int MAX_RELATED_LOGS = 20;
    private static final int MAX_RELATED_MESSAGE_LENGTH = 500;
    // LogQL에 그대로 들어가는 값이라 형식을 제한한다 (requestId는 클라이언트 헤더에서 올 수 있음)
    private static final Pattern SAFE_LABEL_VALUE = Pattern.compile("^[A-Za-z0-9._:-]{1,100}$");
    private static final DateTimeFormatter LOG_TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    private final ErrorAnalysisRepository analysisRepository;
    private final ErrorEventRepository errorEventRepository;
    private final ProjectRepository projectRepository;
    private final ClaudeCliClient claudeCliClient;
    private final GitRepositoryManager repositoryManager;
    private final LokiClient lokiClient;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    // 분석 중 서버가 내려가 IN_PROGRESS로 남은 건은 재요청이 막히므로 실패로 정리한다
    // 스케줄러가 시작되기 전에 실행되도록 @PostConstruct를 쓴다
    @PostConstruct
    public void failInterruptedAnalyses() {
        transactionTemplate.executeWithoutResult(status ->
                analysisRepository.findByStatus(AnalysisStatus.IN_PROGRESS)
                        .forEach(analysis -> analysis.failAnalysis("서버 재시작으로 분석이 중단되었습니다.")));
    }

    @Scheduled(fixedDelay = 5, timeUnit = TimeUnit.SECONDS)
    public void runNextPending() {
        Optional<AnalysisTarget> next = transactionTemplate.execute(status ->
                analysisRepository.findFirstByStatusOrderByIdAsc(AnalysisStatus.PENDING)
                        .map(analysis -> {
                            analysis.startAnalysis();
                            return new AnalysisTarget(analysis.getId(), analysis.getErrorEvent().getId());
                        }));

        if (next != null && next.isPresent()) {
            execute(next.get().analysisId(), next.get().eventId());
        }
    }

    private void execute(Long analysisId, Long eventId) {
        try {
            ErrorEvent event = transactionTemplate.execute(status ->
                    errorEventRepository.findById(eventId).orElseThrow());

            String githubRepo = transactionTemplate.execute(status ->
                    projectRepository.findByProjectId(event.getProjectId())
                            .map(Project::getGithubRepo)
                            .orElse(null));

            if (githubRepo == null || githubRepo.isBlank()) {
                transactionTemplate.executeWithoutResult(status -> {
                    ErrorAnalysis analysis = analysisRepository.findById(analysisId).orElseThrow();
                    analysis.failAnalysis("GitHub 저장소 정보가 설정되지 않았습니다.");
                });
                return;
            }

            AnalysisRequest request = buildRequest(event);

            // 수 분 걸릴 수 있어 트랜잭션 밖에서 실행한다
            JsonNode result = repositoryManager.withCheckout(githubRepo, repoDir ->
                    claudeCliClient.analyze(repoDir, request));

            // 형식은 CLI의 --json-schema가 검증하므로 그대로 저장한다
            transactionTemplate.executeWithoutResult(status -> {
                ErrorAnalysis analysis = analysisRepository.findById(analysisId).orElseThrow();
                analysis.completeAnalysis(result.path("rootCause").asText(), result.path("solutions").toString());
            });

            log.info("AI 분석 완료 - analysisId: {}, eventId: {}", analysisId, eventId);

        } catch (Exception e) {
            log.error("AI 분석 실패 - analysisId: {}, eventId: {}", analysisId, eventId, e);
            transactionTemplate.executeWithoutResult(status -> {
                analysisRepository.findById(analysisId).ifPresent(analysis ->
                        analysis.failAnalysis("분석 중 오류 발생: " + e.getMessage()));
            });
        }
    }

    private AnalysisRequest buildRequest(ErrorEvent event) {
        return new AnalysisRequest(
                event.getExceptionType(),
                event.getMessage(),
                trimStackTrace(event.getStackTrace()),
                event.getSourceClass(),
                event.getService(),
                event.getErrorCode(),
                event.getRequestMethod(),
                event.getRequestUrl(),
                event.getRequestId(),
                findRelatedLogs(event)
        );
    }

    // 같은 요청의 다른 서비스 로그는 보조 근거라, 조회에 실패하면 빈 목록으로 분석을 계속한다
    private List<String> findRelatedLogs(ErrorEvent event) {
        String requestId = event.getRequestId();
        String service = event.getService();
        if (requestId == null || service == null || event.getOccurredAt() == null
                || !SAFE_LABEL_VALUE.matcher(requestId).matches() || !SAFE_LABEL_VALUE.matcher(service).matches()) {
            return List.of();
        }

        String query = "{level=~\"WARN|ERROR\", service!=\"" + service + "\"} |= \"" + requestId
                + "\" | json | requestId=\"" + requestId + "\"";
        Instant occurredAt = event.getOccurredAt().atZone(ZoneId.systemDefault()).toInstant();

        try {
            List<LokiLogEntry> entries = lokiClient.query(query,
                    toNanos(occurredAt.minus(RELATED_LOG_BEFORE)), toNanos(occurredAt.plus(RELATED_LOG_AFTER)),
                    MAX_RELATED_LOGS);

            List<String> lines = new ArrayList<>();
            for (LokiLogEntry entry : entries) {
                ServiceLog related = ServiceLog.parse(entry, objectMapper);
                lines.add(related.occurredAt().format(LOG_TIME_FORMAT) + " [" + related.service() + "] "
                        + related.level() + " " + related.loggerName() + " - " + abbreviate(related.message()));
            }
            return lines;
        } catch (RestClientException | IllegalArgumentException e) {
            log.warn("같은 요청의 다른 서비스 로그 조회 실패 - 관련 로그 없이 분석합니다. requestId={}", requestId, e);
            return List.of();
        }
    }

    private long toNanos(Instant instant) {
        return instant.getEpochSecond() * 1_000_000_000L + instant.getNano();
    }

    private String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() > MAX_RELATED_MESSAGE_LENGTH ? text.substring(0, MAX_RELATED_MESSAGE_LENGTH) + "..." : text;
    }

    private record AnalysisTarget(Long analysisId, Long eventId) {
    }

    // 프롬프트 길이를 줄이려 예외 블록마다 앱 프레임 우선으로 5개만 남긴다 (30줄 이하는 원문, 파싱 실패 시 앞 30줄)
    String trimStackTrace(String rawStackTrace) {
        if (rawStackTrace == null || rawStackTrace.isBlank()) {
            return rawStackTrace;
        }

        String[] lines = rawStackTrace.split("\n");

        if (lines.length <= SHORT_THRESHOLD) {
            return rawStackTrace;
        }

        try {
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

            StringBuilder result = new StringBuilder();
            for (int b = 0; b < blocks.size(); b++) {
                List<String> block = blocks.get(b);
                if (b > 0) {
                    result.append("\n");
                }

                String header = block.get(0);
                result.append(header);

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

                // 앱 프레임을 먼저 채우고 남은 자리에 프레임워크 프레임을 넣는다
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
}

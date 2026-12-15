package com.errormonitor.server.analysis;

import com.errormonitor.server.analysis.dto.AnalysisHypothesisDto;
import com.errormonitor.server.analysis.github.GitRepositoryManager;
import com.errormonitor.server.analysis.investigation.ErrorContext;
import com.errormonitor.server.analysis.investigation.RootCauseInvestigator.InvestigationResult;
import com.errormonitor.server.analysis.investigation.RootCauseInvestigator;
import com.errormonitor.server.analysis.repository.ErrorAnalysisRepository;
import com.errormonitor.server.error.collect.StackTraceParser;
import com.errormonitor.server.error.event.ErrorEvent;
import com.errormonitor.server.error.event.repository.ErrorEventRepository;
import com.errormonitor.server.loki.LokiClient;
import com.errormonitor.server.loki.LokiLogEntry;
import com.errormonitor.server.loki.ServiceLog;
import com.errormonitor.server.project.MonitoredProject;
import com.errormonitor.server.project.ProjectProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.Getter;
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

@Slf4j
@RequiredArgsConstructor
@Component
public class ErrorAnalysisExecutor {
    private static final int SHORT_THRESHOLD = 30;
    private static final int MAX_FRAMES_PER_BLOCK = 5;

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
    private final RootCauseInvestigator rootCauseInvestigator;
    private final GitRepositoryManager repositoryManager;
    private final LokiClient lokiClient;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final ProjectProperties projectProperties;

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
            execute(next.get().getAnalysisId(), next.get().getEventId());
        }
    }

    private void execute(Long analysisId, Long eventId) {
        try {
            ErrorEvent event = transactionTemplate.execute(status ->
                    errorEventRepository.findById(eventId).orElseThrow());

            MonitoredProject project = projectProperties.find(event.getProjectId()).orElse(null);
            if (project == null || project.getGithubRepo() == null || project.getGithubRepo().isBlank()) {
                transactionTemplate.executeWithoutResult(status -> {
                    ErrorAnalysis analysis = analysisRepository.findById(analysisId).orElseThrow();
                    analysis.failAnalysis("GitHub 저장소 정보가 설정되지 않았습니다.");
                });
                return;
            }

            ErrorContext context = buildContext(event, project.getAppPackage());

            // 가설 생성·검증·최종 분석을 여러 번 실행해 수 분 이상 걸릴 수 있어 트랜잭션 밖에서 실행한다
            InvestigationResult result = repositoryManager.withCheckout(project.getGithubRepo(), repoDir ->
                    rootCauseInvestigator.investigate(repoDir, context));
            String hypotheses = objectMapper.writeValueAsString(
                    AnalysisHypothesisDto.fromAll(result.getVerifications(), result.getReviews()));

            // 형식은 CLI의 --json-schema가 검증하므로 그대로 저장한다
            transactionTemplate.executeWithoutResult(status -> {
                ErrorAnalysis analysis = analysisRepository.findById(analysisId).orElseThrow();
                analysis.completeAnalysis(result.getRootCause(), result.getSolutions(),
                        result.isCauseConfirmed(), hypotheses);
            });

            log.info("AI 분석 완료 - analysisId: {}, eventId: {}, causeConfirmed: {}, hypotheses: {}",
                    analysisId, eventId, result.isCauseConfirmed(), result.getVerifications().size());

        } catch (Exception e) {
            log.error("AI 분석 실패 - analysisId: {}, eventId: {}", analysisId, eventId, e);
            transactionTemplate.executeWithoutResult(status -> {
                analysisRepository.findById(analysisId).ifPresent(analysis ->
                        analysis.failAnalysis("분석 중 오류 발생: " + e.getMessage()));
            });
        }
    }

    // 저장된 exceptionType은 예외가 없으면 로거 이름 등으로 채워져 있어, 예외로 오해하지 않도록 스택 트레이스에서 다시 꺼낸다
    ErrorContext buildContext(ErrorEvent event, String appPackage) {
        return new ErrorContext(
                StackTraceParser.exceptionClass(event.getStackTrace()),
                event.getMessage(),
                trimStackTrace(event.getStackTrace(), appPackage),
                event.getSourceClass(),
                event.getService(),
                event.getLevel(),
                event.getLoggerName(),
                event.getErrorCode(),
                event.getRequestMethod(),
                event.getRequestUrl(),
                event.getRequestId(),
                findRelatedLogs(event)
        );
    }

    // 같은 요청의 로그는 보조 근거라, 조회에 실패하면 빈 목록으로 분석을 계속한다
    // 원인이 같은 서비스의 직전 로그에 있을 수 있어(예: 서킷 OPEN 직전의 호출 실패 WARN) 서비스를 가리지 않고, 에러 자신의 줄만 뺀다
    // Loki를 여러 프로젝트가 함께 쓰므로 다른 프로젝트 로그가 프롬프트에 섞이지 않도록 project 라벨로 제한한다
    private List<String> findRelatedLogs(ErrorEvent event) {
        String projectId = event.getProjectId();
        String requestId = event.getRequestId();
        if (projectId == null || requestId == null || event.getOccurredAt() == null
                || !SAFE_LABEL_VALUE.matcher(projectId).matches() || !SAFE_LABEL_VALUE.matcher(requestId).matches()) {
            return List.of();
        }

        String query = "{project=\"" + projectId + "\", level=~\"WARN|ERROR\"} |= \"" + requestId
                + "\" | json | requestId=\"" + requestId + "\"";
        Instant occurredAt = event.getOccurredAt().atZone(ZoneId.systemDefault()).toInstant();

        try {
            List<LokiLogEntry> entries = lokiClient.query(query,
                    toNanos(occurredAt.minus(RELATED_LOG_BEFORE)), toNanos(occurredAt.plus(RELATED_LOG_AFTER)),
                    MAX_RELATED_LOGS);

            List<String> lines = new ArrayList<>();
            for (LokiLogEntry entry : entries) {
                if (entry.key().equals(event.getLogKey())) {
                    continue;
                }
                ServiceLog related = ServiceLog.parse(entry, objectMapper);
                lines.add(related.occurredAt().format(LOG_TIME_FORMAT) + " [" + related.getService() + "] "
                        + related.getLevel() + " " + related.getLoggerName()
                        + " - " + abbreviate(related.getMessage()));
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
        return text.length() > MAX_RELATED_MESSAGE_LENGTH
                ? text.substring(0, MAX_RELATED_MESSAGE_LENGTH) + "..."
                : text;
    }

    @Getter
    @RequiredArgsConstructor
    private static class AnalysisTarget {
        private final Long analysisId;
        private final Long eventId;
    }

    // 프롬프트 길이를 줄이려 예외 블록마다 앱 프레임 우선으로 5개만 남긴다 (30줄 이하는 원문, 파싱 실패 시 앞 30줄)
    // 앱 프레임은 앱 패키지로 판별한다. 라이브러리 목록으로 거르면 목록에 없는 라이브러리(jackson 3, micrometer 등)가 앱 프레임 자리를 차지한다
    String trimStackTrace(String rawStackTrace, String appPackage) {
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
                    String frameClass = StackTraceParser.frameClass(block.get(i));
                    if (frameClass == null) {
                        continue;
                    }
                    totalFrames++;
                    if (appPackage != null && frameClass.startsWith(appPackage + ".")) {
                        appFrames.add(block.get(i));
                    } else {
                        otherFrames.add(block.get(i));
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
}

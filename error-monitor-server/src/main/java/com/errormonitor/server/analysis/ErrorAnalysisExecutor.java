package com.errormonitor.server.analysis;

import com.errormonitor.server.analysis.ErrorAnalysisService.AnalysisTarget;
import com.errormonitor.server.analysis.dto.AnalysisHypothesisDto;
import com.errormonitor.server.analysis.github.GitRepositoryManager;
import com.errormonitor.server.analysis.investigation.ClaudeCallUsage;
import com.errormonitor.server.analysis.investigation.ClaudeUsageRecorder;
import com.errormonitor.server.analysis.investigation.ClaudeUsageSummary;
import com.errormonitor.server.analysis.investigation.ErrorContext;
import com.errormonitor.server.analysis.investigation.RootCauseInvestigator.InvestigationResult;
import com.errormonitor.server.analysis.investigation.RootCauseInvestigator;
import com.errormonitor.server.analysis.properties.AnalysisProperties;
import com.errormonitor.server.error.collect.StackTraceParser;
import com.errormonitor.server.error.event.ErrorEvent;
import com.errormonitor.server.error.event.repository.ErrorEventRepository;
import com.errormonitor.server.loki.LokiClient;
import com.errormonitor.server.loki.LokiLogEntry;
import com.errormonitor.server.loki.ServiceLog;
import com.errormonitor.server.notification.AnalysisNotificationEvent;
import com.errormonitor.server.project.MonitoredProject;
import com.errormonitor.server.project.ProjectProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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

    private final ErrorAnalysisService analysisService;
    private final ErrorEventRepository errorEventRepository;
    private final RootCauseInvestigator rootCauseInvestigator;
    private final GitRepositoryManager repositoryManager;
    private final LokiClient lokiClient;
    private final ObjectMapper objectMapper;
    private final ProjectProperties projectProperties;
    private final AnalysisProperties analysisProperties;
    private final ApplicationEventPublisher eventPublisher;

    private ScheduledExecutorService workers;

    // 워커가 기동 마지막에 시작하므로 그보다 먼저 이전 실행의 IN_PROGRESS를 정리
    @PostConstruct
    public void failInterruptedAnalyses() {
        analysisService.failInterrupted();
    }

    // 서버 종료 시 실행 중인 분석을 인터럽트하여 CLI 프로세스를 끝냄
    // 대부분 바로 실패로 기록되지만, 기록 전에 종료되어 IN_PROGRESS로 남으면 다음 기동 때 실패로 정리됨
    @PreDestroy
    public void stopWorkers() {
        if (workers != null) {
            workers.shutdownNow();
        }
    }

    // 워커 N개가 각자 PENDING을 하나씩 꺼내 분석하고, 꺼낼 것이 없으면 poll-interval 초 뒤에 확인
    @EventListener(ApplicationReadyEvent.class)
    public void startWorkers() {
        int workerCount = analysisProperties.getWorkerCount(); // 동시에 실행할 수 있는 최대 분석 수
        long pollIntervalMillis = analysisProperties.getPollInterval().toMillis(); // PENDING이 없을 때 다시 확인하기까지 쉬는 시간
        AtomicInteger threadNumber = new AtomicInteger();

        workers = Executors.newScheduledThreadPool(
                workerCount, task -> new Thread(task, "analysis-worker-" + threadNumber.incrementAndGet())
        );

        for (int i = 0; i < workerCount; i++) {
            workers.scheduleWithFixedDelay(this::drainPending, 0, pollIntervalMillis, TimeUnit.MILLISECONDS);
        }
        log.info("[분석 워커] {}개 시작", workerCount);
    }

    // 각 워커는 drainPending()에서 PENDING을 하나씩 꺼내 분석하기를 반복하고, 꺼낼 PENDING이 없으면 poll-interval(기본 5초)만큼 쉬었다가 다시 확인
    // 즉, 워커 수만큼 분석이 동시에 진행
    void drainPending() {
        try {
            Optional<AnalysisTarget> next;
            while (!Thread.currentThread().isInterrupted() && (next = claimNext()).isPresent()) {
                execute(next.get().getAnalysisId(), next.get().getEventId());
            }
        } catch (Exception e) {
            log.error("[분석 워커] 대기 중인 분석 조회 실패 - 다음 주기에 다시 시도합니다", e);
        }
    }

    // 가장 오래된 PENDING을 꺼냄
    Optional<AnalysisTarget> claimNext() {
        while (true) {
            Optional<AnalysisTarget> candidate = analysisService.findOldestPending();
            if (candidate.isEmpty() || analysisService.claim(candidate.get().getAnalysisId())) {
                return candidate;
            }
        }
    }

    // 분석 실행. 완료와 실패 모두 그때까지의 호출 사용량을 저장하고, 저장한 뒤 결과 알림을 발행
    private void execute(Long analysisId, Long eventId) {
        long startedAt = System.nanoTime();
        ClaudeUsageRecorder usage = new ClaudeUsageRecorder(analysisId);
        ErrorEvent event = null;
        InvestigationResult result;
        try {
            event = errorEventRepository.findById(eventId).orElseThrow();

            MonitoredProject project = projectProperties.find(event.getProjectId()).orElse(null);
            if (project == null || project.getGithubRepo() == null || project.getGithubRepo().isBlank()) {
                fail(analysisId, eventId, event, "GitHub 저장소 정보가 설정되지 않았습니다.", usage, startedAt);
                return;
            }

            ErrorContext context = buildContext(event, project.getAppPackage());

            result = repositoryManager.withCheckout(project.getGithubRepo(), repoDir ->
                    rootCauseInvestigator.investigate(repoDir, context, usage));

            String hypotheses = objectMapper.writeValueAsString(
                    AnalysisHypothesisDto.fromAll(result.getVerifications(), result.getReviews()));

            analysisService.complete(analysisId, result.getRootCause(), result.getSolutions(),
                    result.isCauseConfirmed(), hypotheses, toJson(usage.getCalls()));

        } catch (Exception e) {
            log.error("AI 분석 실패 - analysisId: {}, eventId: {}", analysisId, eventId, e);
            fail(analysisId, eventId, event, "분석 중 오류 발생: " + e.getMessage(), usage, startedAt);
            return;
        }

        ClaudeUsageSummary summary = ClaudeUsageSummary.of(usage.getCalls());
        log.info("AI 분석 완료 - analysisId: {}, eventId: {}, causeConfirmed: {}, hypotheses: {}, "
                        + "calls: {}, inputTokens: {}, outputTokens: {}, costUsd: {}",
                analysisId, eventId, result.isCauseConfirmed(), result.getVerifications().size(),
                summary.getCallCount(), summary.getInputTokens(), summary.getOutputTokens(), summary.getCostUsd()
        );

        eventPublisher.publishEvent(AnalysisNotificationEvent.completed(
                analysisId, eventId, event, result, summary, elapsedSince(startedAt)));
    }

    // 실패를 기록하고 그때까지 쓴 사용량과 함께 알림
    private void fail(Long analysisId, Long eventId, ErrorEvent event, String reason,
                      ClaudeUsageRecorder usage, long startedAt) {
        List<ClaudeCallUsage> calls = usage.getCalls();
        analysisService.fail(analysisId, reason, toJson(calls));
        eventPublisher.publishEvent(AnalysisNotificationEvent.failed(
                analysisId, eventId, event, reason, ClaudeUsageSummary.of(calls), elapsedSince(startedAt)));
    }

    // 사용량은 보조 정보라 직렬화에 실패해도 분석 결과는 사용량 없이 저장함
    private String toJson(List<ClaudeCallUsage> calls) {
        try {
            return objectMapper.writeValueAsString(calls);
        } catch (JsonProcessingException e) {
            log.warn("Claude 호출 사용량 직렬화 실패 - 사용량 없이 저장합니다", e);
            return null;
        }
    }

    private Duration elapsedSince(long startedAtNanos) {
        return Duration.ofNanos(System.nanoTime() - startedAtNanos);
    }

    // 저장된 exceptionType은 예외가 없으면 로거 이름 등으로 채워져 있어, 예외로 오해하지 않도록 스택 트레이스에서 다시 꺼냄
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

    // AI에게 넘겨줄 정보 1번 : 같은 requestId인 WARN/ERROR 로그 목록을 최대 20건 반환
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

    // AI에게 넘겨줄 정보 2번 : StackTrace
    // 30줄 이하는 그대로 유지하고, 초과하면 첫 예외와 각 Caused by를 기준으로 블록을 분리
    // 각 블록은 예외 메시지와 우리 코드 (com.park.xxx) 프레임을 우선으로 최대 5개만 남기고, 나머지는 생략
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

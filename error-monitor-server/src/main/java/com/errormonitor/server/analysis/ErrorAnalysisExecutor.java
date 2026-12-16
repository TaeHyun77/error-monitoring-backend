package com.errormonitor.server.analysis;

import com.errormonitor.server.analysis.ErrorAnalysisService.AnalysisTarget;
import com.errormonitor.server.analysis.context.ErrorContext;
import com.errormonitor.server.analysis.context.ErrorContextBuilder;
import com.errormonitor.server.analysis.dto.AnalysisHypothesisDto;
import com.errormonitor.server.analysis.github.GitRepositoryManager;
import com.errormonitor.server.analysis.investigation.RootCauseInvestigator.InvestigationResult;
import com.errormonitor.server.analysis.investigation.RootCauseInvestigator;
import com.errormonitor.server.analysis.properties.AnalysisProperties;
import com.errormonitor.server.analysis.usage.ClaudeCallUsage;
import com.errormonitor.server.analysis.usage.ClaudeUsageRecorder;
import com.errormonitor.server.analysis.usage.ClaudeUsageSummary;
import com.errormonitor.server.error.event.ErrorEvent;
import com.errormonitor.server.error.event.repository.ErrorEventRepository;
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

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

// 워커 N개로 PENDING 분석을 꺼내 실행하고, 결과와 호출 사용량을 저장한 뒤 결과 알림을 발행
@Slf4j
@RequiredArgsConstructor
@Component
public class ErrorAnalysisExecutor {
    private final ErrorAnalysisService analysisService;
    private final ErrorEventRepository errorEventRepository;
    private final RootCauseInvestigator rootCauseInvestigator;
    private final GitRepositoryManager repositoryManager;
    private final ErrorContextBuilder contextBuilder;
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

            ErrorContext context = contextBuilder.build(event, project.getAppPackage());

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
}

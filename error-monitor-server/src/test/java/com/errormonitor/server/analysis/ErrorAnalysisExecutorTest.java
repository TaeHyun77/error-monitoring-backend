package com.errormonitor.server.analysis;

import com.errormonitor.server.analysis.ErrorAnalysisService.AnalysisTarget;
import com.errormonitor.server.analysis.github.GitRepositoryManager;
import com.errormonitor.server.analysis.investigation.ClaudeCallUsage;
import com.errormonitor.server.analysis.investigation.ClaudeUsageRecorder;
import com.errormonitor.server.analysis.investigation.ErrorContext;
import com.errormonitor.server.analysis.investigation.Hypothesis;
import com.errormonitor.server.analysis.investigation.HypothesisVerification;
import com.errormonitor.server.analysis.investigation.RootCauseInvestigator;
import com.errormonitor.server.analysis.investigation.RootCauseInvestigator.InvestigationResult;
import com.errormonitor.server.analysis.investigation.Verdict;
import com.errormonitor.server.analysis.investigation.VerificationResult;
import com.errormonitor.server.analysis.properties.AnalysisProperties;
import com.errormonitor.server.error.event.ErrorEvent;
import com.errormonitor.server.error.event.repository.ErrorEventRepository;
import com.errormonitor.server.loki.LokiClient;
import com.errormonitor.server.loki.LokiLogEntry;
import com.errormonitor.server.notification.AnalysisNotificationEvent;
import com.errormonitor.server.project.MonitoredProject;
import com.errormonitor.server.project.ProjectProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ErrorAnalysisExecutorTest {
    private static final Instant OCCURRED_AT = Instant.parse("2026-12-11T16:16:58Z");
    private static final long OCCURRED_NANOS = OCCURRED_AT.getEpochSecond() * 1_000_000_000L;
    private static final String APP_PACKAGE = "com.park.ecommerce";
    private static final String REQUEST_ID = "982eb329-5906-4f39-9f51-81c9976c6d8b";

    private final LokiClient lokiClient = mock(LokiClient.class);
    private final ErrorAnalysisService analysisService = mock(ErrorAnalysisService.class);
    private final ErrorEventRepository errorEventRepository = mock(ErrorEventRepository.class);
    private final RootCauseInvestigator rootCauseInvestigator = mock(RootCauseInvestigator.class);
    private final GitRepositoryManager repositoryManager = mock(GitRepositoryManager.class);
    private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
    private ErrorAnalysisExecutor executor;

    @BeforeEach
    void setUp() {
        ProjectProperties projectProperties = new ProjectProperties();
        projectProperties.setProjects(List.of(new MonitoredProject("ecommerce", "owner/repo", APP_PACKAGE)));
        executor = new ErrorAnalysisExecutor(analysisService, errorEventRepository,
                rootCauseInvestigator, repositoryManager,
                lokiClient, new ObjectMapper(), projectProperties, new AnalysisProperties(), eventPublisher);
    }

    @Test
    void 분석이_끝나면_호출별_사용량을_저장하고_결과와_사용량을_담은_알림을_발행한다() {
        givenClaimedAnalysis();
        when(rootCauseInvestigator.investigate(any(), any(), any())).thenAnswer(invocation -> {
            ClaudeUsageRecorder usage = invocation.getArgument(2);
            usage.record(call("가설 생성", 30000, 3000, 0.12));
            usage.record(call("가설 검증", 40000, 2000, 0.08));
            return new InvestigationResult(true, "원인", "[]", "추천 해결책", List.of(
                    verification(Verdict.CONFIRMED), verification(Verdict.REFUTED)), List.of());
        });

        executor.drainPending();

        ArgumentCaptor<String> callUsages = ArgumentCaptor.forClass(String.class);
        verify(analysisService).complete(eq(1L), eq("원인"), eq("[]"), eq(true), anyString(), callUsages.capture());
        assertThat(callUsages.getValue()).contains("\"step\":\"가설 생성\"").contains("\"step\":\"가설 검증\"");

        ArgumentCaptor<AnalysisNotificationEvent> notification =
                ArgumentCaptor.forClass(AnalysisNotificationEvent.class);
        verify(eventPublisher).publishEvent(notification.capture());
        assertThat(notification.getValue().getStatus()).isEqualTo(AnalysisStatus.COMPLETED);
        assertThat(notification.getValue().getEventId()).isEqualTo(11L);
        assertThat(notification.getValue().getProjectId()).isEqualTo("ecommerce");
        assertThat(notification.getValue().getRecommendedSolution()).isEqualTo("추천 해결책");
        assertThat(notification.getValue().getVerdictCounts())
                .containsEntry(Verdict.CONFIRMED, 1L)
                .containsEntry(Verdict.REFUTED, 1L);
        assertThat(notification.getValue().getUsage().getCallCount()).isEqualTo(2);
        assertThat(notification.getValue().getUsage().getInputTokens()).isEqualTo(70000);
        assertThat(notification.getValue().getUsage().getOutputTokens()).isEqualTo(5000);
    }

    // 한도 초과처럼 중간에 실패해도 그 전까지 쓴 토큰은 남겨야 한도 소모를 파악할 수 있다
    @Test
    void 분석이_실패해도_그때까지의_사용량을_저장하고_실패_알림을_발행한다() {
        givenClaimedAnalysis();
        when(rootCauseInvestigator.investigate(any(), any(), any())).thenAnswer(invocation -> {
            ClaudeUsageRecorder usage = invocation.getArgument(2);
            usage.record(call("가설 생성", 30000, 3000, 0.12));
            throw new IllegalStateException("요금제 한도 초과");
        });

        executor.drainPending();

        ArgumentCaptor<String> callUsages = ArgumentCaptor.forClass(String.class);
        verify(analysisService).fail(eq(1L), contains("요금제 한도 초과"), callUsages.capture());
        assertThat(callUsages.getValue()).contains("\"step\":\"가설 생성\"");
        verify(analysisService, never()).complete(any(), any(), any(), anyBoolean(), any(), any());

        ArgumentCaptor<AnalysisNotificationEvent> notification =
                ArgumentCaptor.forClass(AnalysisNotificationEvent.class);
        verify(eventPublisher).publishEvent(notification.capture());
        assertThat(notification.getValue().getStatus()).isEqualTo(AnalysisStatus.FAILED);
        assertThat(notification.getValue().getFailureReason()).contains("요금제 한도 초과");
        assertThat(notification.getValue().getUsage().getCallCount()).isEqualTo(1);
        assertThat(notification.getValue().getUsage().getInputTokens()).isEqualTo(30000);
    }

    // 두 워커가 같은 PENDING을 보고 동시에 꺼내려 하면 claim에서 한쪽만 true를 받는다. 진 쪽은 다음 PENDING을 꺼낸다
    @Test
    void 다른_워커가_먼저_가져간_건은_건너뛰고_다음_PENDING을_꺼낸다() {
        AnalysisTarget taken = new AnalysisTarget(1L, 11L);
        AnalysisTarget next = new AnalysisTarget(2L, 12L);
        when(analysisService.findOldestPending()).thenReturn(Optional.of(taken), Optional.of(next));
        when(analysisService.claim(1L)).thenReturn(false);
        when(analysisService.claim(2L)).thenReturn(true);

        Optional<AnalysisTarget> claimed = executor.claimNext();

        assertThat(claimed).containsSame(next);
    }

    @Test
    void PENDING이_없으면_아무것도_꺼내지_않는다() {
        when(analysisService.findOldestPending()).thenReturn(Optional.empty());

        assertThat(executor.claimNext()).isEmpty();
        verify(analysisService, never()).claim(any());
    }

    @Test
    void 라이브러리_프레임이_많아도_앱_프레임은_축약에서_남긴다() throws IOException {
        // Caused by 블록에 jackson 3(tools.jackson) 프레임 11개와 " at [Source: ...]" 줄이 앱 프레임보다 먼저 나온다
        String trimmed = executor.trimStackTrace(load("search-kafka-json-parse-failed-full.txt"), APP_PACKAGE);

        assertThat(trimmed)
                .contains("at com.park.ecommerce.product.ProductIndexConsumer.index(ProductIndexConsumer.java:20)");
        assertThat(trimmed).contains("Caused by: tools.jackson.core.exc.StreamReadException");
    }

    @Test
    void 관련_로그는_같은_서비스의_직전_로그를_포함하고_에러_자신의_줄은_뺀다() {
        LokiLogEntry self = new LokiLogEntry(OCCURRED_NANOS, "member-service", logLine("ERROR",
                "com.park.ecommerce.common.logging.CircuitBreakerStateLogger",
                "[서킷] orderService 상태 변경 CLOSED -> OPEN"));
        LokiLogEntry previousWarn = new LokiLogEntry(OCCURRED_NANOS - 1_000_000, "member-service", logLine("WARN",
                "com.park.ecommerce.exception.GlobalExceptionHandler",
                "[ORDER_SERVICE_UNAVAILABLE] order-service 호출 실패"));
        when(lokiClient.query(anyString(), anyLong(), anyLong(), anyInt())).thenReturn(List.of(previousWarn, self));

        ErrorContext context = executor.buildContext(circuitOpenEvent(self.key()), APP_PACKAGE);

        assertThat(context.getRelatedLogs()).hasSize(1);
        assertThat(context.getRelatedLogs().get(0))
                .contains("[member-service] WARN")
                .contains("ORDER_SERVICE_UNAVAILABLE");
    }

    // Loki를 여러 프로젝트가 함께 쓰므로 같은 requestId라도 다른 프로젝트 로그는 프롬프트에 넣지 않는다
    @Test
    void 관련_로그는_이벤트의_프로젝트_라벨로만_조회한다() {
        when(lokiClient.query(anyString(), anyLong(), anyLong(), anyInt())).thenReturn(List.of());

        executor.buildContext(circuitOpenEvent("key"), APP_PACKAGE);

        verify(lokiClient).query(startsWith("{project=\"ecommerce\", level=~\"WARN|ERROR\"}"),
                anyLong(), anyLong(), anyInt());
    }

    @Test
    void 예외_없이_남긴_로그는_예외_타입_대신_레벨과_로거를_넘긴다() {
        when(lokiClient.query(anyString(), anyLong(), anyLong(), anyInt())).thenReturn(List.of());

        ErrorContext context = executor.buildContext(circuitOpenEvent("key"), APP_PACKAGE);

        assertThat(context.getExceptionType()).isNull();
        assertThat(context.getLevel()).isEqualTo("ERROR");
        assertThat(context.getLoggerName()).isEqualTo("com.park.ecommerce.common.logging.CircuitBreakerStateLogger");
    }

    // 스택 트레이스가 없어 수집 시 exceptionType이 로거 이름으로 채워진 이벤트
    private ErrorEvent circuitOpenEvent(String logKey) {
        return ErrorEvent.builder()
                .projectId("ecommerce")
                .service("member-service")
                .exceptionType("com.park.ecommerce.common.logging.CircuitBreakerStateLogger")
                .message("[서킷] orderService 상태 변경 CLOSED -> OPEN")
                .loggerName("com.park.ecommerce.common.logging.CircuitBreakerStateLogger")
                .level("ERROR")
                .requestId(REQUEST_ID)
                .occurredAt(LocalDateTime.ofInstant(OCCURRED_AT, ZoneId.systemDefault()))
                .logKey(logKey)
                .build();
    }

    // 워커가 꺼낸 분석 1건(analysisId=1, eventId=11)과 그 저장소 checkout을 준비한다
    @SuppressWarnings("unchecked")
    private void givenClaimedAnalysis() {
        when(analysisService.findOldestPending())
                .thenReturn(Optional.of(new AnalysisTarget(1L, 11L)), Optional.empty());
        when(analysisService.claim(1L)).thenReturn(true);
        when(errorEventRepository.findById(11L)).thenReturn(Optional.of(ErrorEvent.builder()
                .projectId("ecommerce")
                .service("order-service")
                .exceptionType("java.lang.IllegalStateException")
                .message("주문 처리 실패")
                .build()));
        when(repositoryManager.withCheckout(eq("owner/repo"), any())).thenAnswer(invocation ->
                ((Function<Path, Object>) invocation.getArgument(1)).apply(Path.of("/repo")));
    }

    private ClaudeCallUsage call(String step, long cacheReadInputTokens, long outputTokens, double costUsd) {
        return ClaudeCallUsage.builder()
                .step(step)
                .round(1)
                .succeeded(true)
                .usageKnown(true)
                .cacheReadInputTokens(cacheReadInputTokens)
                .outputTokens(outputTokens)
                .costUsd(costUsd)
                .build();
    }

    private HypothesisVerification verification(Verdict verdict) {
        return new HypothesisVerification(1, new Hypothesis("가설", "맞다면", "틀렸다면"),
                new VerificationResult(verdict, "근거", "이유"));
    }

    private String logLine(String level, String logger, String message) {
        return "{\"level\":\"" + level + "\",\"logger_name\":\"" + logger + "\",\"message\":\"" + message
                + "\",\"requestId\":\"" + REQUEST_ID + "\"}";
    }

    private String load(String name) throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/stacktraces/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}

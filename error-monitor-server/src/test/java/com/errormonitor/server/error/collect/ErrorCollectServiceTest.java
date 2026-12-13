package com.errormonitor.server.error.collect;

import com.errormonitor.server.analysis.ErrorAnalysisService;
import com.errormonitor.server.error.event.ErrorEvent;
import com.errormonitor.server.error.event.repository.ErrorEventRepository;
import com.errormonitor.server.error.group.ErrorGroup;
import com.errormonitor.server.error.group.GroupStatus;
import com.errormonitor.server.error.group.repository.ErrorGroupRepository;
import com.errormonitor.server.loki.LokiLogEntry;
import com.errormonitor.server.notification.AlertType;
import com.errormonitor.server.notification.NotificationEvent;
import com.errormonitor.server.project.MonitoredProject;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ErrorCollectServiceTest {
    private static final long BASE_NANOS = Instant.parse("2026-12-09T11:00:00Z").getEpochSecond() * 1_000_000_000L;
    private static final MonitoredProject PROJECT =
            new MonitoredProject("ecommerce", "TaeHyun77/ecommerce-msa-backend", "com.park.ecommerce");

    private final ErrorEventRepository eventRepository = mock(ErrorEventRepository.class);
    private final ErrorGroupRepository groupRepository = mock(ErrorGroupRepository.class);
    private final ErrorAnalysisService analysisService = mock(ErrorAnalysisService.class);
    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    // 저장한 그룹을 fingerprint로 다시 찾을 수 있도록 메모리에 둔다
    private final Map<String, ErrorGroup> savedGroups = new HashMap<>();
    private ErrorCollectService service;

    @BeforeEach
    void setUp() {
        CollectorProperties properties = new CollectorProperties();
        properties.setAlertCooldown(Duration.ofHours(1));
        service = new ErrorCollectService(eventRepository, groupRepository, analysisService, properties,
                new ObjectMapper(), publisher);
        when(eventRepository.save(any(ErrorEvent.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(groupRepository.findByFingerprint(anyString()))
                .thenAnswer(invocation -> Optional.ofNullable(savedGroups.get(invocation.<String>getArgument(0))));
        when(groupRepository.save(any(ErrorGroup.class))).thenAnswer(invocation -> {
            ErrorGroup group = invocation.getArgument(0);
            savedGroups.put(group.getFingerprint(), group);
            return group;
        });
    }

    @Test
    void 새_그룹의_첫_에러는_그룹에_연결하고_알림과_자동_분석을_예약한다() {
        boolean saved = service.collect(PROJECT, entry(0, "approve", 42));

        ArgumentCaptor<ErrorEvent> event = ArgumentCaptor.forClass(ErrorEvent.class);
        verify(eventRepository).save(event.capture());
        assertThat(saved).isTrue();
        assertThat(event.getValue().getService()).isEqualTo("payment-service");
        assertThat(event.getValue().getRequestId()).isEqualTo("req-1");
        assertThat(event.getValue().getErrorCode()).isEqualTo("INTERNAL_ERROR");
        assertThat(event.getValue().getRequestUrl()).isEqualTo("/internal/payments/approve");
        assertThat(event.getValue().getExceptionType()).isEqualTo("java.lang.IllegalStateException");
        assertThat(event.getValue().getSourceLineNumber()).isEqualTo(42);
        assertThat(event.getValue().getLoggerName()).isEqualTo("com.park.ecommerce.exception.GlobalExceptionHandler");
        assertThat(event.getValue().getErrorGroup()).isNotNull();
        assertThat(event.getValue().getErrorGroup().getSourceMethod()).isEqualTo("approve");
        verify(analysisService).reserveAutoAnalysis(event.getValue());
        assertThat(publishedAlerts()).extracting(NotificationEvent::getType).containsExactly(AlertType.NEW);
    }

    @Test
    void 쿨다운_안의_같은_그룹_에러는_줄_번호가_달라도_저장만_하고_알리지_않는다() {
        service.collect(PROJECT, entry(0, "approve", 42));
        service.collect(PROJECT, entry(10, "approve", 57));

        verify(eventRepository, times(2)).save(any(ErrorEvent.class));
        verify(groupRepository, times(1)).save(any(ErrorGroup.class));
        verify(analysisService, times(1)).reserveAutoAnalysis(any(ErrorEvent.class));
        verify(publisher, times(1)).publishEvent(any(NotificationEvent.class));
    }

    @Test
    void 쿨다운이_지나면_지난_알림_이후_건수와_함께_다시_알리고_분석은_하지_않는다() {
        when(eventRepository.countByErrorGroupAndOccurredAtGreaterThan(any(), any())).thenReturn(3L);

        service.collect(PROJECT, entry(0, "approve", 42));
        service.collect(PROJECT, entry(61, "approve", 42));

        List<NotificationEvent> alerts = publishedAlerts();
        assertThat(alerts).extracting(NotificationEvent::getType).containsExactly(AlertType.NEW, AlertType.ONGOING);
        assertThat(alerts.get(1).getCountSinceLastAlert()).isEqualTo(3L);
        assertThat(alerts.get(1).getLastAlertedAt()).isEqualTo(alerts.get(0).getErrorEvent().getOccurredAt());
        verify(analysisService, times(1)).reserveAutoAnalysis(any(ErrorEvent.class));
    }

    @Test
    void 해결됨_그룹에_에러가_다시_나면_쿨다운과_관계없이_알리고_다시_분석하고_그룹을_연다() {
        service.collect(PROJECT, entry(0, "approve", 42));
        ErrorGroup group = onlyGroup();
        group.changeStatus(GroupStatus.RESOLVED);

        service.collect(PROJECT, entry(1, "approve", 42));

        assertThat(publishedAlerts()).extracting(NotificationEvent::getType)
                .containsExactly(AlertType.NEW, AlertType.REGRESSED);
        verify(analysisService, times(2)).reserveAutoAnalysis(any(ErrorEvent.class));
        assertThat(group.getStatus()).isEqualTo(GroupStatus.OPEN);
    }

    @Test
    void 무시된_그룹은_쿨다운이_지나도_저장만_하고_알리지_않는다() {
        service.collect(PROJECT, entry(0, "approve", 42));
        onlyGroup().changeStatus(GroupStatus.IGNORED);

        service.collect(PROJECT, entry(120, "approve", 42));

        verify(eventRepository, times(2)).save(any(ErrorEvent.class));
        verify(publisher, times(1)).publishEvent(any(NotificationEvent.class));
        verify(analysisService, times(1)).reserveAutoAnalysis(any(ErrorEvent.class));
    }

    @Test
    void 발생_메서드가_다르면_다른_그룹으로_각각_알린다() {
        service.collect(PROJECT, entry(0, "approve", 42));
        service.collect(PROJECT, entry(1, "cancel", 42));

        verify(groupRepository, times(2)).save(any(ErrorGroup.class));
        verify(analysisService, times(2)).reserveAutoAnalysis(any(ErrorEvent.class));
        verify(publisher, times(2)).publishEvent(any(NotificationEvent.class));
    }

    @Test
    void 겹쳐_읽은_구간의_같은_로그는_저장하지_않는다() {
        when(eventRepository.existsByLogKey(anyString())).thenReturn(true);

        boolean saved = service.collect(PROJECT, entry(0, "approve", 42));

        assertThat(saved).isFalse();
        verify(eventRepository, never()).save(any());
        verify(groupRepository, never()).save(any());
        verify(analysisService, never()).reserveAutoAnalysis(any());
    }

    @Test
    void gateway_연결_실패는_대상_하위_서비스별로_따로_알린다() {
        service.collect(PROJECT, gatewayEntry(0, "member-service", "/api/members/test"));
        service.collect(PROJECT, gatewayEntry(1, "promotion-service", "/api/promotions/any"));
        service.collect(PROJECT, gatewayEntry(2, "member-service", "/api/auth/reissue"));

        ArgumentCaptor<ErrorEvent> events = ArgumentCaptor.forClass(ErrorEvent.class);
        verify(eventRepository, times(3)).save(events.capture());
        assertThat(savedGroups).hasSize(2);
        assertThat(publishedAlerts()).extracting(NotificationEvent::getType)
                .containsExactly(AlertType.NEW, AlertType.NEW);
        assertThat(events.getAllValues().get(0).getRequestUrl()).isEqualTo("/api/members/test");
    }

    private List<NotificationEvent> publishedAlerts() {
        ArgumentCaptor<NotificationEvent> captor = ArgumentCaptor.forClass(NotificationEvent.class);
        verify(publisher, atLeastOnce()).publishEvent(captor.capture());
        return captor.getAllValues();
    }

    private ErrorGroup onlyGroup() {
        assertThat(savedGroups).hasSize(1);
        return savedGroups.values().iterator().next();
    }

    // 실제 gateway 하위 서비스 연결 실패 로그 형식 (앱 프레임 없음)
    private LokiLogEntry gatewayEntry(long minutes, String route, String uri) {
        String line = """
                {"@timestamp":"2026-12-11T23:22:09.352+09:00","message":"[하위 서비스 응답 실패] GET %s -> route=%s",\
                "logger_name":"com.park.ecommerce.gateway.RoutingLogFilter","level":"ERROR","requestId":"req-%s",\
                "route":"%s","method":"GET","uri":"%s",\
                "stack_trace":"io.netty.channel.AbstractChannel$AnnotatedConnectException: Connection refused\\n\\tat io.netty.channel.unix.Errors.newConnectException0(Errors.java:166)\\nCaused by: java.net.ConnectException: Connection refused\\n",\
                "service":"gateway-service"}""".formatted(uri, route, minutes, route, uri);
        return new LokiLogEntry(BASE_NANOS + Duration.ofMinutes(minutes).toNanos(), "gateway-service", line);
    }

    // 쿨다운은 로그 발생 시각 기준이라, 기준 시각에서 minutes분 뒤에 남은 로그를 만든다
    private LokiLogEntry entry(long minutes, String method, int lineNumber) {
        String line = """
                {"@timestamp":"2026-12-09T20:21:05.31357+09:00","message":"[INTERNAL_ERROR] POST /internal/payments/approve",\
                "logger_name":"com.park.ecommerce.exception.GlobalExceptionHandler","level":"ERROR","requestId":"req-1",\
                "errorCode":"INTERNAL_ERROR","status":500,"method":"POST","uri":"/internal/payments/approve",\
                "stack_trace":"java.lang.IllegalStateException: boom\\n\\tat com.park.ecommerce.payment.PaymentService.%s(PaymentService.java:%d)\\n",\
                "service":"payment-service"}""".formatted(method, lineNumber);
        return new LokiLogEntry(BASE_NANOS + Duration.ofMinutes(minutes).toNanos(), "payment-service", line);
    }
}

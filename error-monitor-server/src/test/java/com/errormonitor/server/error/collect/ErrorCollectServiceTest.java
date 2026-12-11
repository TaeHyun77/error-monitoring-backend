package com.errormonitor.server.error.collect;

import com.errormonitor.server.analysis.ErrorAnalysisService;
import com.errormonitor.server.error.event.ErrorEvent;
import com.errormonitor.server.error.event.repository.ErrorEventRepository;
import com.errormonitor.server.error.group.ErrorGroup;
import com.errormonitor.server.error.group.repository.ErrorGroupRepository;
import com.errormonitor.server.loki.LokiLogEntry;
import com.errormonitor.server.notification.NotificationEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ErrorCollectServiceTest {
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
        properties.setProjectId("ecommerce");
        properties.setAppPackage("com.park.ecommerce");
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
        boolean saved = service.collect(entry(1L, "approve", 42));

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
        verify(publisher).publishEvent(any(NotificationEvent.class));
    }

    @Test
    void 줄_번호만_다른_같은_에러는_한_그룹으로_묶고_알림과_분석은_처음_한_번만_한다() {
        service.collect(entry(1L, "approve", 42));
        service.collect(entry(2L, "approve", 57));

        verify(eventRepository, times(2)).save(any(ErrorEvent.class));
        verify(groupRepository, times(1)).save(any(ErrorGroup.class));
        verify(analysisService, times(1)).reserveAutoAnalysis(any(ErrorEvent.class));
        verify(publisher, times(1)).publishEvent(any(NotificationEvent.class));
    }

    @Test
    void 발생_메서드가_다르면_다른_그룹으로_각각_알린다() {
        service.collect(entry(1L, "approve", 42));
        service.collect(entry(2L, "cancel", 42));

        verify(groupRepository, times(2)).save(any(ErrorGroup.class));
        verify(analysisService, times(2)).reserveAutoAnalysis(any(ErrorEvent.class));
        verify(publisher, times(2)).publishEvent(any(NotificationEvent.class));
    }

    @Test
    void 겹쳐_읽은_구간의_같은_로그는_저장하지_않는다() {
        when(eventRepository.existsByLogKey(anyString())).thenReturn(true);

        boolean saved = service.collect(entry(1L, "approve", 42));

        assertThat(saved).isFalse();
        verify(eventRepository, never()).save(any());
        verify(groupRepository, never()).save(any());
        verify(analysisService, never()).reserveAutoAnalysis(any());
    }

    private LokiLogEntry entry(long timestampNanos, String method, int lineNumber) {
        String line = """
                {"@timestamp":"2026-12-09T20:21:05.31357+09:00","message":"[INTERNAL_ERROR] POST /internal/payments/approve",\
                "logger_name":"com.park.ecommerce.exception.GlobalExceptionHandler","level":"ERROR","requestId":"req-1",\
                "errorCode":"INTERNAL_ERROR","status":500,"method":"POST","uri":"/internal/payments/approve",\
                "stack_trace":"java.lang.IllegalStateException: boom\\n\\tat com.park.ecommerce.payment.PaymentService.%s(PaymentService.java:%d)\\n",\
                "service":"payment-service"}""".formatted(method, lineNumber);
        return new LokiLogEntry(timestampNanos, "payment-service", line);
    }
}

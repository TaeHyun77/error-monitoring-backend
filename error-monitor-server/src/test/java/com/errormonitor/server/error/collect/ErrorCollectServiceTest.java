package com.errormonitor.server.error.collect;

import com.errormonitor.server.analysis.ErrorAnalysisService;
import com.errormonitor.server.error.event.ErrorEvent;
import com.errormonitor.server.error.event.repository.ErrorEventRepository;
import com.errormonitor.server.loki.LokiLogEntry;
import com.errormonitor.server.notification.NotificationEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ErrorCollectServiceTest {
    private static final String LINE = """
            {"@timestamp":"2026-12-09T20:21:05.31357+09:00","message":"[INTERNAL_ERROR] POST /internal/payments/approve",\
            "logger_name":"com.park.ecommerce.exception.GlobalExceptionHandler","level":"ERROR","requestId":"req-1",\
            "errorCode":"INTERNAL_ERROR","status":500,"method":"POST","uri":"/internal/payments/approve",\
            "stack_trace":"java.lang.IllegalStateException: boom\\n\\tat com.park.ecommerce.payment.PaymentService.approve(PaymentService.java:42)\\n",\
            "service":"payment-service"}""";

    private final ErrorEventRepository eventRepository = mock(ErrorEventRepository.class);
    private final ErrorAnalysisService analysisService = mock(ErrorAnalysisService.class);
    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    private ErrorCollectService service;

    @BeforeEach
    void setUp() {
        CollectorProperties properties = new CollectorProperties();
        properties.setProjectId("ecommerce");
        properties.setAppPackage("com.park.ecommerce");
        service = new ErrorCollectService(eventRepository, analysisService, properties, new ObjectMapper(), publisher);
        when(eventRepository.save(any(ErrorEvent.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void 로그_한_줄마다_이벤트를_저장하고_알림과_자동_분석을_예약한다() {
        boolean saved = service.collect(new LokiLogEntry(1L, "payment-service", LINE));

        ArgumentCaptor<ErrorEvent> event = ArgumentCaptor.forClass(ErrorEvent.class);
        verify(eventRepository).save(event.capture());
        assertThat(saved).isTrue();
        assertThat(event.getValue().getService()).isEqualTo("payment-service");
        assertThat(event.getValue().getRequestId()).isEqualTo("req-1");
        assertThat(event.getValue().getErrorCode()).isEqualTo("INTERNAL_ERROR");
        assertThat(event.getValue().getRequestUrl()).isEqualTo("/internal/payments/approve");
        assertThat(event.getValue().getExceptionType()).isEqualTo("java.lang.IllegalStateException");
        assertThat(event.getValue().getSourceLineNumber()).isEqualTo(42);
        verify(analysisService).reserveAutoAnalysis(event.getValue());
        verify(publisher).publishEvent(any(NotificationEvent.class));
    }

    @Test
    void 같은_에러가_반복돼도_묶지_않고_건마다_처리한다() {
        service.collect(new LokiLogEntry(1L, "payment-service", LINE));
        service.collect(new LokiLogEntry(2L, "payment-service", LINE));

        verify(eventRepository, times(2)).save(any(ErrorEvent.class));
        verify(analysisService, times(2)).reserveAutoAnalysis(any(ErrorEvent.class));
        verify(publisher, times(2)).publishEvent(any(NotificationEvent.class));
    }

    @Test
    void 겹쳐_읽은_구간의_같은_로그는_저장하지_않는다() {
        when(eventRepository.existsByLogKey(anyString())).thenReturn(true);

        boolean saved = service.collect(new LokiLogEntry(1L, "payment-service", LINE));

        assertThat(saved).isFalse();
        verify(eventRepository, never()).save(any());
        verify(analysisService, never()).reserveAutoAnalysis(any());
    }
}

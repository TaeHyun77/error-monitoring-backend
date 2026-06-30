package com.errormonitor.sdk.capture;

import com.errormonitor.sdk.event.ErrorEvent;
import com.errormonitor.sdk.filter.SensitiveDataFilter;
import com.errormonitor.sdk.fingerprint.FingerprintGenerator;
import com.errormonitor.sdk.transport.FileBackupTransport;
import com.errormonitor.sdk.transport.HttpErrorTransport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/**
 * 단일 인자 captureException(Exception)의 요청 컨텍스트 폴백 검증.
 *
 * 로그 경로처럼 request를 명시적으로 넘기지 못하는 캡처라도, 요청 스레드 안에서 호출되면
 * RequestContextHolder에서 현재 요청을 끌어와 컨텍스트가 채워지는지( 그리고 비요청 스레드에서는
 * 오염 없이 null인지 )를 확인한다.
 */
class ErrorCaptorTest {

    private HttpErrorTransport transport;
    private ErrorCaptor errorCaptor;

    @BeforeEach
    void setUp() {
        transport = mock(HttpErrorTransport.class);
        errorCaptor = new ErrorCaptor(
                transport,
                mock(FileBackupTransport.class),
                new FingerprintGenerator(),
                new SensitiveDataFilter(),
                "test-project",
                "test",
                100,   // queueCapacity
                50,    // maxStackFrames
                10240, // maxStackTraceBytes
                new ArrayList<>(),
                "",
                2,     // corePoolSize
                4,     // maxPoolSize
                10     // shutdownTimeout
        );
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    // 요청 스레드: 단일 인자 캡처라도 RequestContextHolder 폴백으로 컨텍스트가 채워진다
    @Test
    void 요청_스레드에서_단일인자_캡처는_요청컨텍스트가_채워진다() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/orders");
        request.setServerName("example.com");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        errorCaptor.captureException(new RuntimeException("요청 스레드 예외"));

        ArgumentCaptor<ErrorEvent> captor = ArgumentCaptor.forClass(ErrorEvent.class);
        verify(transport, timeout(2000)).send(captor.capture());

        ErrorEvent event = captor.getValue();
        assertThat(event.getRequestContext()).isNotNull();
        assertThat(event.getRequestContext().getMethod()).isEqualTo("POST");
        assertThat(event.getRequestContext().getUrl()).contains("/api/orders");
    }

    // 비요청 스레드: 바인딩된 요청이 없으면 컨텍스트는 null( @Async/@Scheduled/new Thread 오염 방지 )
    @Test
    void 비요청_스레드에서_단일인자_캡처는_요청컨텍스트가_null이다() {
        errorCaptor.captureException(new RuntimeException("비요청 스레드 예외"));

        ArgumentCaptor<ErrorEvent> captor = ArgumentCaptor.forClass(ErrorEvent.class);
        verify(transport, timeout(2000)).send(captor.capture());

        assertThat(captor.getValue().getRequestContext()).isNull();
    }
}

package com.errormonitor.sdk.capture;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import com.errormonitor.sdk.capture.channel.LogbackErrorAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.concurrent.CompletableFuture;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 비동기 예외에 대한 커버리지 테스트
 *
 * 목적: 각 비동기 메커니즘에서 터진 예외를 LogbackErrorAppender가 잡는지( 프레임워크가 ERROR 로깅해주므로 ), 못 잡는지를 확인
 *
 * 핵심 가정: Spring이 관리하는 비동기( @Async void, @Scheduled )는 프레임워크 기본
 *           핸들러가 예외를 ERROR 레벨로 로깅 → LogbackErrorAppender가 포착
 *           반대로 직접 만든 비동기( new Thread, CompletableFuture )와 Future 반환 계열은 아무도 로깅하지 않아 포착되지 않음
 */
class AsyncCaptureCoverageTest {
    private ErrorCaptor errorCaptor;
    private LogbackErrorAppender appender;
    private Logger rootLogger;

    @BeforeEach
    void setUp() {
        errorCaptor = mock(ErrorCaptor.class);
        appender = new LogbackErrorAppender(errorCaptor);
        appender.register();
        rootLogger = ((LoggerContext) LoggerFactory.getILoggerFactory())
                .getLogger(Logger.ROOT_LOGGER_NAME);
    }

    @AfterEach
    void tearDown() {
        rootLogger.detachAppender(appender);
        appender.stop();
    }

    // 자동으로 잡히는 케이스 (Spring 관리 비동기 → 프레임워크가 ERROR 로깅)
    @Test
    void async_void_예외는_자동으로_캡처된다() {
        try (AnnotationConfigApplicationContext ctx =
                     new AnnotationConfigApplicationContext(AsyncConfig.class)) {
            AsyncBean bean = ctx.getBean(AsyncBean.class);

            bean.throwVoid();

            // SimpleAsyncUncaughtExceptionHandler가 logger.error(..., ex)로 찍어줌 → 포착
            verify(errorCaptor, timeout(3000)).captureException(any(Exception.class));
        }
    }

    @Test
    void scheduled_예외는_자동으로_캡처된다() {
        try (AnnotationConfigApplicationContext ctx =
                     new AnnotationConfigApplicationContext(ScheduledConfig.class)) {
            // @Scheduled(fixedDelay)가 알아서 실행되어 예외를 던짐
            // TaskUtils$LoggingErrorHandler가 logger.error(..., t)로 찍어줌 → 포착
            verify(errorCaptor, timeout(3000).atLeastOnce()).captureException(any(Exception.class));
        }
    }

    // 구멍: 직접 만든 비동기 / Future 반환 계열 (아무도 로깅 안 함 → 미포착)
    @Test
    void new_thread_예외는_캡처되지_않는다() throws InterruptedException {
        Thread t = new Thread(() -> {
            throw new RuntimeException("new Thread 예외");
        });
        t.start();
        t.join();

        // 프레임워크 개입 없음 → JVM 기본 핸들러가 stderr로만 출력, 로깅 안 됨
        verify(errorCaptor, after(800).never()).captureException(any(Exception.class));
    }

    @Test
    void completableFuture_예외는_캡처되지_않는다() {
        CompletableFuture.runAsync(() -> {
            throw new RuntimeException("CompletableFuture 예외");
        });

        // 예외가 future 안에 갇힘 → 아무도 로깅 안 함
        verify(errorCaptor, after(800).never()).captureException(any(Exception.class));
    }

    @Test
    void async_future_반환_예외는_캡처되지_않는다() {
        try (AnnotationConfigApplicationContext ctx =
                     new AnnotationConfigApplicationContext(AsyncConfig.class)) {
            AsyncBean bean = ctx.getBean(AsyncBean.class);

            bean.throwFuture();

            // @Async가 Future를 반환하면 예외는 future에 담기고 핸들러로 안 감 → 미포착
            verify(errorCaptor, after(800).never()).captureException(any(Exception.class));
        }
    }

    // 테스트용 빈 / 설정
    @Configuration
    @EnableAsync
    static class AsyncConfig {
        @Bean
        AsyncBean asyncBean() {
            return new AsyncBean();
        }
    }

    @Configuration
    @EnableScheduling
    static class ScheduledConfig {
        @Bean
        ScheduledBean scheduledBean() {
            return new ScheduledBean();
        }
    }

    static class AsyncBean {
        @Async
        public void throwVoid() {
            throw new RuntimeException("@Async void 예외");
        }

        @Async
        public CompletableFuture<Void> throwFuture() {
            throw new RuntimeException("@Async Future 예외");
        }
    }

    static class ScheduledBean {
        @Scheduled(fixedDelay = 100)
        public void throwScheduled() {
            throw new RuntimeException("@Scheduled 예외");
        }
    }
}

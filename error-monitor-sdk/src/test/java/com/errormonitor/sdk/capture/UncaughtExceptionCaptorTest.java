package com.errormonitor.sdk.capture;

import com.errormonitor.sdk.capture.channel.UncaughtExceptionCaptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 전역 fallback( UncaughtExceptionCaptor )이 비관리 스레드 예외를 잡는지 테스트합니다.
 * AsyncCaptureCoverageTest가 fallback 없을 때 new Thread는 미포착 했고,여기서는 fallback 등록 시 포착됨 + 기존 핸들러 보존을 증명합니다.
 */
class UncaughtExceptionCaptorTest {
    private Thread.UncaughtExceptionHandler original;
    private ErrorCaptor errorCaptor;
    private UncaughtExceptionCaptor captor;

    @BeforeEach
    void setUp() {
        // 전역 단일 슬롯이므로 테스트 시작 시점 값을 보관했다가 끝나면 복구 (테스트 격리)
        original = Thread.getDefaultUncaughtExceptionHandler();
        errorCaptor = mock(ErrorCaptor.class);
        captor = new UncaughtExceptionCaptor(errorCaptor);
    }

    @AfterEach
    void tearDown() {
        Thread.setDefaultUncaughtExceptionHandler(original);
    }

    // 다른 조건은 동일하게 두고 fallback 등록 여부만 토글 → 없을 때 미포착 / 있을 때 포착 증명
    @Test
    void fallback_유무에_따라_포착여부가_갈린다() throws InterruptedException {
        // 1) 없을 때: 전역 핸들러 미등록 → new Thread 예외는 아무도 안 잡음
        Thread before = new Thread(() -> { throw new RuntimeException("fallback 없을 때"); });
        before.start();
        before.join();
        verify(errorCaptor, after(500).never()).captureException(any(Exception.class));

        // 2) 있을 때: 같은 방식으로 던졌는데 이번엔 포착됨
        captor.register();
        RuntimeException ex = new RuntimeException("fallback 있을 때");
        Thread after = new Thread(() -> { throw ex; });
        after.start();
        after.join();
        verify(errorCaptor, timeout(1000)).captureException(ex);
    }

    @Test
    void new_thread_예외가_포착된다() throws InterruptedException {
        captor.register();
        RuntimeException ex = new RuntimeException("new Thread 예외");

        Thread t = new Thread(() -> { throw ex; });
        t.start();
        t.join();

        verify(errorCaptor, timeout(1000)).captureException(ex);
    }

    @Test
    void executor_execute_예외가_포착된다() {
        captor.register();
        RuntimeException ex = new RuntimeException("execute 예외");
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            pool.execute(() -> { throw ex; });
            verify(errorCaptor, timeout(1000)).captureException(ex);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 기존_핸들러가_체이닝되어_함께_호출된다() throws InterruptedException {
        Thread.UncaughtExceptionHandler prev = mock(Thread.UncaughtExceptionHandler.class);
        Thread.setDefaultUncaughtExceptionHandler(prev);
        captor.register(); // prev를 previous로 보관

        RuntimeException ex = new RuntimeException("체이닝 예외");
        Thread t = new Thread(() -> { throw ex; });
        t.start();
        t.join();

        verify(errorCaptor, timeout(1000)).captureException(ex);   // SDK도 포착
        verify(prev, timeout(1000)).uncaughtException(eq(t), eq(ex)); // 기존 핸들러도 호출
    }

    @Test
    void Error는_캡처하지_않고_기존_핸들러로만_전달된다() throws InterruptedException {
        Thread.UncaughtExceptionHandler prev = mock(Thread.UncaughtExceptionHandler.class);
        Thread.setDefaultUncaughtExceptionHandler(prev);
        captor.register();

        OutOfMemoryError err = new OutOfMemoryError("테스트용");
        Thread t = new Thread(() -> { throw err; });
        t.start();
        t.join();

        verify(prev, timeout(1000)).uncaughtException(eq(t), eq(err)); // 체이닝은 됨
        verify(errorCaptor, after(500).never()).captureException(any(Exception.class)); // 캡처는 안 됨
    }

    @Test
    void unregister하면_기존_핸들러로_원복된다() {
        Thread.UncaughtExceptionHandler prev = mock(Thread.UncaughtExceptionHandler.class);
        Thread.setDefaultUncaughtExceptionHandler(prev);

        captor.register();
        assertSame(captor, Thread.getDefaultUncaughtExceptionHandler());

        captor.unregister();
        assertSame(prev, Thread.getDefaultUncaughtExceptionHandler());
    }
}

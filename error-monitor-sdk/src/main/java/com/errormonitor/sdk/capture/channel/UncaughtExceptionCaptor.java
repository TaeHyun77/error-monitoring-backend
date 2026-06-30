package com.errormonitor.sdk.capture.channel;

import com.errormonitor.sdk.capture.ErrorCaptor;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

// JVM 전역 채널
@Slf4j
public class UncaughtExceptionCaptor implements Thread.UncaughtExceptionHandler {
    private final ErrorCaptor errorCaptor;
    private Thread.UncaughtExceptionHandler previous;

    public UncaughtExceptionCaptor(ErrorCaptor errorCaptor) {
        this.errorCaptor = errorCaptor;
    }

    @PostConstruct
    public void register() {
        this.previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(this);
    }

    @PreDestroy
    public void unregister() {
        // 우리가 등록한 핸들러가 그대로 있을 때만 원복 ( 그 사이 다른 곳이 또 바꿨으면 건드리지 않음 )
        if (Thread.getDefaultUncaughtExceptionHandler() == this) {
            Thread.setDefaultUncaughtExceptionHandler(previous);
        }
    }

    @Override
    public void uncaughtException(Thread thread, Throwable ex) {
        try {
            // SDK는 Exception 기반이므로 Error(OOM 등)는 캡처 대상에서 제외하고 체이닝
            if (ex instanceof Exception exception) {
                errorCaptor.captureException(exception);
            }
        } catch (Exception e) {
            log.debug("uncaught 예외 캡처 실패", e);
        } finally {
            // 기존 핸들러 체이닝 ( 호스트가 등록한 기능 보존 )
            if (previous != null) {
                previous.uncaughtException(thread, ex);
            }
        }
    }
}

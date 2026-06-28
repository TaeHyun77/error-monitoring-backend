package com.errormonitor.sdk.capture;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

// 프레임워크가 관리하지 않는 스레드( new Thread, executor.execute )에서 잡히지 않고 터져 스레드를 종료시키는 예외를 포착
// 주의 : Thread.defaultUncaughtExceptionHandler는 JVM 전역 단일 슬롯이므로, 기존 핸들러를 덮어쓰지 않고 보관 후 함께 호출해야 합니다.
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

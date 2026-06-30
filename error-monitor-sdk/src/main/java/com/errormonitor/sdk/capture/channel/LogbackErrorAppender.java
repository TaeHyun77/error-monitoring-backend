package com.errormonitor.sdk.capture.channel;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.AppenderBase;
import com.errormonitor.sdk.capture.ErrorCaptor;
import org.slf4j.LoggerFactory;

// 3.로그 채널
public class LogbackErrorAppender extends AppenderBase<ILoggingEvent> {
    private static final String SDK_LOGGER_PREFIX = "com.errormonitor.sdk";
    private static final String APPENDER_NAME = "ERROR_MONITOR_LOGBACK_APPENDER";
    private final ErrorCaptor errorCaptor;

    public LogbackErrorAppender(ErrorCaptor errorCaptor) {
        this.errorCaptor = errorCaptor;
        setName(APPENDER_NAME);
    }

    // 모든 로그 이벤트가 들어옴
    @Override
    protected void append(ILoggingEvent event) {
        // 전체를 try-catch로 감싸 SDK 오류가 호스트 로깅을 깨지 않게 함
        try {
            // ERROR 레벨이 아니거나,SDK 자기 로그면 무시
            if (!Level.ERROR.equals(event.getLevel())) return;
            if (event.getLoggerName().startsWith(SDK_LOGGER_PREFIX)) return;

            // 실제 Throwable 추출
            IThrowableProxy throwableProxy = event.getThrowableProxy();
            if (throwableProxy instanceof ThrowableProxy proxy) {
                Throwable throwable = proxy.getThrowable();
                if (throwable instanceof Exception exception) {
                    errorCaptor.captureException(exception);
                }
            }
        } catch (Exception e) {
            // SDK 오류가 메인 앱에 영향을 주면 안 됨
        }
    }

    // 자신을 등록
    public void register() {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        setContext(context);
        start();
        context.getLogger(Logger.ROOT_LOGGER_NAME).addAppender(this);
    }
}

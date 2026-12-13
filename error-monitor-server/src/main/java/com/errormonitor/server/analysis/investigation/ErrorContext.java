package com.errormonitor.server.analysis.investigation;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.List;

// exceptionType은 스택 트레이스에서 꺼낸 예외 클래스이며, 예외 없이 남긴 로그면 null
@Getter
@RequiredArgsConstructor
public class ErrorContext {
    private final String exceptionType;
    private final String message;
    private final String stackTrace;
    private final String sourceClass;
    private final String service;
    private final String level;
    private final String loggerName;
    private final String errorCode;
    private final String requestMethod;
    private final String requestUri;
    private final String requestId;
    private final List<String> relatedLogs;
}

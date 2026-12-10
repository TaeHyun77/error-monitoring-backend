package com.errormonitor.server.analysis.claude;

import java.util.List;

public record AnalysisRequest(
        String exceptionType,
        String message,
        String stackTrace,
        String sourceClass,
        String service,
        String errorCode,
        String requestMethod,
        String requestUri,
        String requestId,
        List<String> relatedLogs
) {
}

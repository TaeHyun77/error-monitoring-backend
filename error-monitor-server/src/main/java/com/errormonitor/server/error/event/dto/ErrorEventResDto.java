package com.errormonitor.server.error.event.dto;

import com.errormonitor.server.error.event.ErrorEvent;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;

import java.time.LocalDateTime;

@Getter
@Builder
@AllArgsConstructor
public class ErrorEventResDto {
    private Long id;
    // 그룹 상태를 바꿀 때 쓰는 식별자. 그룹화 도입 전 이벤트는 null
    private Long errorGroupId;
    private String projectId;
    private String service;
    private String errorCode;
    private String requestId;
    private String exceptionType;
    private String message;
    private String stackTrace;
    private String sourceClass;
    private String sourceMethod;
    private Integer sourceLineNumber;
    private String requestMethod;
    private String requestUrl;
    private String requestHeaders;
    private String requestParameters;
    private String clientIp;
    private String environment;
    private LocalDateTime occurredAt;
    private LocalDateTime createdAt;

    public static ErrorEventResDto from(ErrorEvent event) {
        return ErrorEventResDto.builder()
                .id(event.getId())
                .errorGroupId(event.getErrorGroup() != null ? event.getErrorGroup().getId() : null)
                .projectId(event.getProjectId())
                .service(event.getService())
                .errorCode(event.getErrorCode())
                .requestId(event.getRequestId())
                .exceptionType(event.getExceptionType())
                .message(event.getMessage())
                .stackTrace(event.getStackTrace())
                .sourceClass(event.getSourceClass())
                .sourceMethod(event.getSourceMethod())
                .sourceLineNumber(event.getSourceLineNumber())
                .requestMethod(event.getRequestMethod())
                .requestUrl(event.getRequestUrl())
                .requestHeaders(event.getRequestHeaders())
                .requestParameters(event.getRequestParameters())
                .clientIp(event.getClientIp())
                .environment(event.getEnvironment())
                .occurredAt(event.getOccurredAt())
                .createdAt(event.getCreatedAt())
                .build();
    }
}

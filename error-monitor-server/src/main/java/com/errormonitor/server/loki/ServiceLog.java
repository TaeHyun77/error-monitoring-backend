package com.errormonitor.server.loki;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

// stack_trace는 예외를 함께 남긴 로그에만, errorCode·method·uri는 예외 처리 로그에만 있다
// route는 gateway가 하위 서비스 호출 실패 로그에 남기는 대상 서비스 이름이다
@Getter
@RequiredArgsConstructor
public class ServiceLog {
    private final long timestampNanos;
    private final String service;
    private final String level;
    private final String loggerName;
    private final String message;
    private final String stackTrace;
    private final String requestId;
    private final String errorCode;
    private final String method;
    private final String uri;
    private final String route;

    public static ServiceLog parse(LokiLogEntry entry, ObjectMapper objectMapper) {
        JsonNode json;
        try {
            json = objectMapper.readTree(entry.getLine());
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("JSON 형식이 아닌 로그입니다 - service=" + entry.getService(), e);
        }

        // 라벨이 없을 때는 본문 값으로 채운다 (라벨도 Alloy가 본문에서 꺼낸 값)
        String service = entry.getService() != null ? entry.getService() : text(json, "service");
        return new ServiceLog(
                entry.getTimestampNanos(),
                service,
                text(json, "level"),
                text(json, "logger_name"),
                text(json, "message"),
                text(json, "stack_trace"),
                text(json, "requestId"),
                text(json, "errorCode"),
                text(json, "method"),
                text(json, "uri"),
                text(json, "route")
        );
    }

    public LocalDateTime occurredAt() {
        return LocalDateTime.ofInstant(Instant.ofEpochSecond(0, timestampNanos), ZoneId.systemDefault());
    }

    private static String text(JsonNode json, String field) {
        JsonNode node = json.get(field);
        return node == null || node.isNull() ? null : node.asText();
    }
}

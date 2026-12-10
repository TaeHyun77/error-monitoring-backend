package com.errormonitor.server.loki;

// timestampNanos는 수집 시각이 아니라 로그가 남은 시각이다 (Alloy가 @timestamp로 맞춤)
public record LokiLogEntry(long timestampNanos, String service, String line) {
}

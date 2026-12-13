package com.errormonitor.server.loki;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

// timestampNanos는 수집 시각이 아니라 로그가 남은 시각이다 (Alloy가 @timestamp로 맞춤)
@Getter
@RequiredArgsConstructor
public class LokiLogEntry {
    private final long timestampNanos;
    private final String service;
    private final String line;

    // Loki가 같은 줄로 취급하는 기준(스트림, 타임스탬프, 본문)으로 만든 식별 키
    public String key() {
        String value = service + "\n" + timestampNanos + "\n" + line;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            // 모든 JVM이 SHA-256을 지원해야 하므로 발생하지 않는다
            throw new IllegalStateException(e);
        }
    }
}

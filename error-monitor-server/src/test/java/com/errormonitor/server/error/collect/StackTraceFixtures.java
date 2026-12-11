package com.errormonitor.server.error.collect;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

// ecommerce 실제 로그의 stack_trace를 블록마다 앞쪽 프레임 2개와 앱 프레임만 남겨 고정한 픽스처
// 로그 출력 형식(원인 먼저 출력 등)이 바뀌면 이 픽스처로 만든 테스트가 깨져 그룹 기준을 다시 점검하게 한다
final class StackTraceFixtures {
    static final String SEARCH_ES_CONNECTION_REFUSED = load("search-es-connection-refused.txt");
    static final String SEARCH_JSON_PARSE_FAILED = load("search-json-parse-failed.txt");
    static final String GATEWAY_CONNECTION_REFUSED = load("gateway-connection-refused.txt");

    private StackTraceFixtures() {
    }

    private static String load(String name) {
        try (InputStream in = StackTraceFixtures.class.getResourceAsStream("/stacktraces/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}

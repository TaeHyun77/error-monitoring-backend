package com.errormonitor.server.error.collect;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 스택 트레이스에서 예외 클래스와 발생 위치(첫 앱 프레임)를 꺼낸다
public final class StackTraceParser {
    // "\tat com.park.ecommerce.order.OrderService.create(OrderService.java:42)" 형식. "java.base/" 같은 모듈 접두사도 허용한다
    private static final Pattern FRAME_PATTERN =
            Pattern.compile("^\\s*at\\s+(?:\\S+/)?([\\w.$]+)\\.([\\w$<>]+)\\(([^)]*)\\)");
    private static final String CAUSED_BY = "Caused by: ";

    private StackTraceParser() {
    }

    // 첫 줄("예외클래스: 메시지")에서 예외 클래스만 꺼낸다
    public static String exceptionClass(String stackTrace) {
        if (stackTrace == null || stackTrace.isBlank()) {
            return null;
        }
        String firstLine = stackTrace.strip().lines().findFirst().orElse("");
        int colon = firstLine.indexOf(':');
        String head = colon >= 0 ? firstLine.substring(0, colon) : firstLine;
        return head.isBlank() ? null : head.strip().split("\\s+")[0];
    }

    // 들여쓰기 없는 마지막 "Caused by:"의 예외 클래스. 감싼 예외에 가려진 실제 원인을 꺼낸다
    // Suppressed 블록 안의 Caused by는 들여쓰기돼 있어 제외된다. 바깥 예외가 먼저 나오는 기본 출력 순서를 전제로 한다
    public static String rootCauseClass(String stackTrace) {
        if (stackTrace == null) {
            return null;
        }
        String rootCause = null;
        for (String line : stackTrace.split("\n")) {
            if (line.startsWith(CAUSED_BY)) {
                rootCause = exceptionClass(line.substring(CAUSED_BY.length()));
            }
        }
        return rootCause;
    }

    // Caused by 블록까지 포함해 찾는다
    public static AppFrame firstAppFrame(String stackTrace, String appPackage) {
        if (stackTrace == null || appPackage == null) {
            return null;
        }
        String prefix = appPackage + ".";
        for (String line : stackTrace.split("\n")) {
            Matcher matcher = FRAME_PATTERN.matcher(line);
            if (matcher.find() && matcher.group(1).startsWith(prefix)) {
                return new AppFrame(matcher.group(1), matcher.group(2), lineNumber(matcher.group(3)));
            }
        }
        return null;
    }

    // 프레임 줄이면 클래스 이름, 아니면 null. " at [Source: ...]" 같은 예외 메시지의 연속 줄은 프레임이 아니다
    public static String frameClass(String line) {
        Matcher matcher = FRAME_PATTERN.matcher(line);
        return matcher.find() ? matcher.group(1) : null;
    }

    // "OrderService.java:42" → 42, "Native Method"나 "Unknown Source" → null
    private static Integer lineNumber(String source) {
        int colon = source.lastIndexOf(':');
        if (colon < 0) {
            return null;
        }
        try {
            return Integer.parseInt(source.substring(colon + 1));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Getter
    @RequiredArgsConstructor
    public static class AppFrame {
        private final String className;
        private final String methodName;
        private final Integer lineNumber;
    }
}

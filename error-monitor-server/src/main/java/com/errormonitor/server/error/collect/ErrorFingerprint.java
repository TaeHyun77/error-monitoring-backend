package com.errormonitor.server.error.collect;

import com.errormonitor.server.error.collect.StackTraceParser.AppFrame;
import com.errormonitor.server.loki.ServiceLog;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 같은 원인의 에러를 한 그룹으로 묶는 기준값을 만든다.
 * - 프로젝트, 서비스, 예외 타입, 원인 예외 타입(마지막 Caused by), 발생 위치(첫 앱 프레임 class.method)
 * - 스택과 errorCode가 모두 없을 때만 정규화한 메시지
 * - gateway 로그의 route(대상 하위 서비스)는 위치 뒤에 붙인다
 * 줄 번호와 람다 번호는 배포 때마다 바뀌어 같은 에러가 새 그룹으로 잡히므로 넣지 않는다.
 */
public final class ErrorFingerprint {
    // "lambda$filter$0"의 끝 번호
    private static final Pattern LAMBDA_INDEX = Pattern.compile("\\$\\d+$");

    // 정규화로 걸러지지 않는 자유 문장 때문에 그룹이 끝없이 늘지 않도록 앞부분만 쓴다
    // 저장되는 message(1000자)보다 짧아 저장된 값으로 다시 계산할 수 있다
    private static final int MESSAGE_KEY_LENGTH = 200;
    // 한글 키(실패율=)도 잡도록 \w를 유니코드 기준으로 쓰고, 값은 공백 전까지 통째로 바꿔 ids=1과 ids=1,2를 같게 본다
    private static final Pattern KEY_VALUE = Pattern.compile("(\\w+)=\\S+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern UUID = Pattern.compile("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
    private static final Pattern LONG_HEX = Pattern.compile("\\b(?:0x)?[0-9a-fA-F]{16,}\\b");
    private static final Pattern NUMBER = Pattern.compile("\\d+");

    private ErrorFingerprint() {
    }

    // 앱 프레임이 없으면(스택이 없거나 프레임워크 안에서만 발생) 로그를 남긴 로거로 위치를 대신한다
    public static String of(String projectId, ServiceLog serviceLog, String exceptionType, AppFrame frame) {
        String rootCause = Objects.toString(StackTraceParser.rootCauseClass(serviceLog.getStackTrace()), "");
        String location = frame != null
                ? frame.getClassName() + "." + LAMBDA_INDEX.matcher(frame.getMethodName()).replaceFirst("")
                : Objects.toString(serviceLog.getLoggerName(), "");
        // gateway의 하위 서비스 연결 실패는 앱 프레임이 없어 위치가 로거 하나로 같으므로, 대상 서비스별로 나눠야 서로 다른 장애를 각각 알린다
        // route가 없는 로그는 해시 입력이 이전과 같아야 기존 그룹이 유지되므로 있을 때만 붙인다
        if (serviceLog.getRoute() != null) {
            location += "@" + serviceLog.getRoute();
        }
        return sha256(String.join("\n",
                Objects.toString(projectId, ""), Objects.toString(serviceLog.getService(), ""),
                exceptionType, rootCause, location, messageKey(serviceLog)));
    }

    // 스택과 errorCode가 모두 없으면 예외 타입과 위치가 둘 다 로거 이름이라, 같은 클래스가 남긴 다른 문제(서킷별 OPEN 등)를 메시지로 나눈다
    // errorCode가 있으면 그것이 이미 분류 기준이고 메시지에는 URI와 자유 문장이 섞여 있어 넣지 않는다
    private static String messageKey(ServiceLog serviceLog) {
        boolean hasStackTrace = serviceLog.getStackTrace() != null && !serviceLog.getStackTrace().isBlank();
        if (hasStackTrace || serviceLog.getErrorCode() != null || serviceLog.getMessage() == null) {
            return "";
        }
        String message = serviceLog.getMessage();
        return normalize(message.length() > MESSAGE_KEY_LENGTH ? message.substring(0, MESSAGE_KEY_LENGTH) : message);
    }

    // 요청마다 바뀌는 값(key=값의 값, UUID, 긴 16진수, 숫자)을 ?로 바꾼다
    static String normalize(String message) {
        String normalized = KEY_VALUE.matcher(message).replaceAll("$1=?");
        normalized = UUID.matcher(normalized).replaceAll("?");
        normalized = LONG_HEX.matcher(normalized).replaceAll("?");
        return NUMBER.matcher(normalized).replaceAll("?");
    }

    private static String sha256(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            // 모든 JVM이 SHA-256을 지원해야 하므로 발생하지 않는다
            throw new IllegalStateException(e);
        }
    }
}

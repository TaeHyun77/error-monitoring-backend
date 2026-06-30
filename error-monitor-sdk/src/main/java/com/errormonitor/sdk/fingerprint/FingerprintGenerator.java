package com.errormonitor.sdk.fingerprint;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

// 같은 원인으로 발생한 에러를 하나의 그룹으로 묶기 위한 고유값을 생성하는 클래스
// 같은 종류의 예외가, 내 코드의 같은 지점에서 터졌는가를 판별
public class FingerprintGenerator {
    // 스택 트레이스에서 Spring, Java, Tomcat, Apache 같은 프레임워크 내부 호출을 제외하기 위한 PREFIX
    private static final Set<String> FRAMEWORK_PREFIXES = Set.of(
            "org.springframework.", "java.", "javax.", "jakarta.",
            "sun.", "com.sun.", "jdk.", "org.apache."
    );

    // cause 체인을 끝까지 따라가, 근본 원인에 가장 가까운 예외의 타입 : 클래스명 : 메서드명을 해싱
    // 래퍼( 바깥 예외 )가 달라도 근본 원인이 같으면 같은 그룹으로 묶기 위함
    public String generate(Exception exception) {
        // 바깥 → 안쪽 순서의 예외 체인
        List<Throwable> chain = collectCauseChain(exception);

        // 가장 깊은( 근본 원인에 가까운 ) 예외부터 검사해, 애플리케이션 프레임이 있는 첫 예외를 선택한다.
        // 근본 원인이 프레임워크 코드(JDBC, IO 등)뿐이면 한 단계 바깥으로 올라가며 내 코드 지점을 찾는다.
        for (int i = chain.size() - 1; i >= 0; i--) {
            Throwable throwable = chain.get(i);
            StackTraceElement appFrame = findFirstAppFrame(throwable);
            if (appFrame != null) {
                String raw = throwable.getClass().getName() + ":" + appFrame.getClassName() + ":" + appFrame.getMethodName();
                return sha256(raw);
            }
        }

        // 체인 어디에도 내 코드 프레임이 없으면 근본 원인의 타입 + 메시지로 폴백
        Throwable rootCause = chain.get(chain.size() - 1);
        return sha256(rootCause.getClass().getName() + ":" + rootCause.getMessage());
    }

    // cause 체인을 바깥 → 안쪽 순서로 수집한다. 순환 참조는 identity 기준으로 끊는다.
    private List<Throwable> collectCauseChain(Throwable throwable) {
        List<Throwable> chain = new ArrayList<>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());

        Throwable current = throwable;
        while (current != null && seen.add(current)) {
            chain.add(current);
            current = current.getCause();
        }
        return chain;
    }

    // 단일 예외의 스택트레이스에서 가장 먼저 등장하는 내 코드 프레임 찾기
    private StackTraceElement findFirstAppFrame(Throwable throwable) {
        for (StackTraceElement frame : throwable.getStackTrace()) {
            if (!isFrameworkFrame(frame.getClassName())) {
                return frame;
            }
        }
        return null;
    }

    private boolean isFrameworkFrame(String className) {
        for (String prefix : FRAMEWORK_PREFIXES) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    // 해시 값 변환
    private String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 알고리즘을 사용할 수 없습니다", e);
        }
    }
}

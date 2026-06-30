package com.errormonitor.sdk.fingerprint;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 핑거프린트는 cause 체인을 끝까지 따라가 "근본 원인의 타입 + 첫 애플리케이션 프레임"으로 생성된다.
 * 따라서 래퍼(바깥 예외)가 달라도 근본 원인이 같으면 같은 그룹, 근본 원인이 다르면 다른 그룹으로 묶인다.
 */
class FingerprintGeneratorTest {

    private final FingerprintGenerator generator = new FingerprintGenerator();

    // 애플리케이션 코드 프레임
    private StackTraceElement appFrame(String className, String methodName) {
        return new StackTraceElement(className, methodName, "Sample.java", 1);
    }

    // 프레임워크 내부 프레임 ( 핑거프린트 산정에서 제외 대상 )
    private StackTraceElement frameworkFrame() {
        return new StackTraceElement("org.springframework.web.Foo", "handle", "Foo.java", 1);
    }

    private Exception withStack(Exception e, StackTraceElement... frames) {
        e.setStackTrace(frames);
        return e;
    }

    @Test
    void cause가_없는_단일_예외는_자신의_첫_앱_프레임으로_생성된다() {
        Exception ex = withStack(new IllegalStateException("boom"),
                appFrame("com.app.OrderService", "pay"), frameworkFrame());

        Exception same = withStack(new IllegalStateException("다른 메시지여도 무관"),
                appFrame("com.app.OrderService", "pay"), frameworkFrame());

        assertThat(generator.generate(ex)).isEqualTo(generator.generate(same));
    }

    @Test
    void 근본_원인이_같으면_래퍼가_달라도_같은_핑거프린트() {
        Exception rootA = withStack(new NullPointerException(),
                appFrame("com.app.Repository", "find"), frameworkFrame());
        Exception wrapperA = withStack(new RuntimeException("서비스 A 실패", rootA),
                appFrame("com.app.ServiceA", "a"));

        Exception rootB = withStack(new NullPointerException(),
                appFrame("com.app.Repository", "find"), frameworkFrame());
        Exception wrapperB = withStack(new IllegalArgumentException("서비스 B 실패", rootB),
                appFrame("com.app.ServiceB", "b"));

        assertThat(generator.generate(wrapperA)).isEqualTo(generator.generate(wrapperB));
    }

    @Test
    void 래퍼가_같아도_근본_원인_발생_지점이_다르면_다른_핑거프린트() {
        Exception rootA = withStack(new NullPointerException(),
                appFrame("com.app.Repository", "find"));
        Exception wrapperA = withStack(new RuntimeException(rootA),
                appFrame("com.app.Service", "run"));

        Exception rootB = withStack(new NullPointerException(),
                appFrame("com.app.Repository", "update"));
        Exception wrapperB = withStack(new RuntimeException(rootB),
                appFrame("com.app.Service", "run"));

        assertThat(generator.generate(wrapperA)).isNotEqualTo(generator.generate(wrapperB));
    }

    @Test
    void 근본_원인에_앱_프레임이_없으면_더_바깥의_앱_프레임을_사용한다() {
        // root는 프레임워크 프레임뿐, 바깥 래퍼에 앱 프레임이 있는 경우
        Exception root = withStack(new IllegalStateException("내부"), frameworkFrame());
        Exception wrapper = withStack(new RuntimeException(root),
                appFrame("com.app.Service", "call"), frameworkFrame());

        Exception other = withStack(new RuntimeException(
                        withStack(new IllegalStateException("내부"), frameworkFrame())),
                appFrame("com.app.Service", "call"), frameworkFrame());

        assertThat(generator.generate(wrapper)).isEqualTo(generator.generate(other));
    }

    @Test
    void 순환_cause_체인에서도_무한루프_없이_생성된다() {
        Exception a = withStack(new RuntimeException(), appFrame("com.app.A", "x"));
        Exception b = withStack(new RuntimeException(), appFrame("com.app.B", "y"));
        a.initCause(b);
        b.initCause(a); // 순환

        assertThat(generator.generate(a)).isNotBlank();
    }
}

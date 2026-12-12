package com.errormonitor.server.error.collect;

import com.errormonitor.server.error.collect.StackTraceParser.AppFrame;
import com.errormonitor.server.loki.ServiceLog;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ErrorFingerprintTest {
    private static final String APP = "com.park.ecommerce";
    private static final String EXCEPTION = "java.lang.IllegalStateException";
    private static final String STACK = "java.lang.IllegalStateException: boom\n\tat ...\n";
    private static final String HANDLER = "com.park.ecommerce.exception.GlobalExceptionHandler";
    private static final String ORDER_SERVICE = "com.park.ecommerce.order.service.OrderService";
    private static final String CIRCUIT_LOGGER = "com.park.ecommerce.common.logging.CircuitBreakerStateLogger";
    private static final String ROUTING_LOGGER = "com.park.ecommerce.gateway.RoutingLogFilter";

    @Test
    void 줄_번호와_람다_번호가_달라도_같은_값이다() {
        String before = ErrorFingerprint.of("ecommerce", log("payment-service", HANDLER, "boom", STACK, null),
                EXCEPTION, new AppFrame("com.park.ecommerce.payment.PaymentService", "lambda$approve$0", 42));
        String after = ErrorFingerprint.of("ecommerce", log("payment-service", HANDLER, "boom", STACK, null),
                EXCEPTION, new AppFrame("com.park.ecommerce.payment.PaymentService", "lambda$approve$3", 57));

        assertThat(before).isEqualTo(after);
    }

    @Test
    void 서비스나_발생_메서드가_다르면_다른_값이다() {
        AppFrame approve = new AppFrame("com.park.ecommerce.payment.PaymentService", "approve", 42);
        String base = ErrorFingerprint.of("ecommerce", log("payment-service", HANDLER, "boom", STACK, null),
                EXCEPTION, approve);

        assertThat(ErrorFingerprint.of("ecommerce", log("order-service", HANDLER, "boom", STACK, null),
                EXCEPTION, approve)).isNotEqualTo(base);
        assertThat(ErrorFingerprint.of("ecommerce", log("payment-service", HANDLER, "boom", STACK, null), EXCEPTION,
                new AppFrame("com.park.ecommerce.payment.PaymentService", "cancel", 42))).isNotEqualTo(base);
    }

    @Test
    void 바깥_예외와_위치가_같아도_원인_예외가_다르면_다른_값이다() {
        // 실제 로그: ES 연결 거부와 JSON 형식 오류가 둘 다 ListenerExecutionFailedException, ProductIndexConsumer.index다
        String esDown = fingerprintOf(StackTraceFixtures.SEARCH_ES_CONNECTION_REFUSED);
        String badMessage = fingerprintOf(StackTraceFixtures.SEARCH_JSON_PARSE_FAILED);

        assertThat(esDown).isNotEqualTo(badMessage);
        assertThat(fingerprintOf(StackTraceFixtures.SEARCH_ES_CONNECTION_REFUSED)).isEqualTo(esDown);
    }

    @Test
    void 스택과_errorCode가_없으면_서킷_이름별로_나누고_수치는_무시한다() {
        String payment = stacklessFingerprint(CIRCUIT_LOGGER,
                "[서킷] paymentService 상태 변경 CLOSED -> OPEN 실패율=100.0% 느린호출율=0.0% 실패=20건 느린호출=0건");
        String paymentAgain = stacklessFingerprint(CIRCUIT_LOGGER,
                "[서킷] paymentService 상태 변경 CLOSED -> OPEN 실패율=55.5% 느린호출율=10.0% 실패=11건 느린호출=2건");
        String product = stacklessFingerprint(CIRCUIT_LOGGER,
                "[서킷] productService 상태 변경 CLOSED -> OPEN 실패율=100.0% 느린호출율=0.0% 실패=20건 느린호출=0건");

        assertThat(payment).isEqualTo(paymentAgain).isNotEqualTo(product);
    }

    @Test
    void 스택과_errorCode가_없으면_같은_클래스의_다른_문제를_나누고_주문번호는_무시한다() {
        String recovery1 = stacklessFingerprint(ORDER_SERVICE,
                "[결제 복구] 재시도 상한 초과, 수동 확인 필요 orderNo=527673d7-d39d-4149-b219-b46abde2fa26");
        String recovery2 = stacklessFingerprint(ORDER_SERVICE,
                "[결제 복구] 재시도 상한 초과, 수동 확인 필요 orderNo=51ada2ad-92b7-4afd-ba6f-7c03e65f99e2");
        String cancel = stacklessFingerprint(ORDER_SERVICE,
                "[주문 취소] 재시도 상한 초과, 수동 확인 필요 orderNo=527673d7-d39d-4149-b219-b46abde2fa26");

        assertThat(recovery1).isEqualTo(recovery2).isNotEqualTo(cancel);
    }

    @Test
    void errorCode나_스택이_있으면_메시지는_기준에_넣지_않는다() {
        String withErrorCode1 = ErrorFingerprint.of("ecommerce",
                log("order-service", HANDLER, "[INTERNAL_ERROR] POST /api/orders memberId=1 - 결제 실패", null,
                        "INTERNAL_ERROR"),
                "INTERNAL_ERROR", null);
        String withErrorCode2 = ErrorFingerprint.of("ecommerce",
                log("order-service", HANDLER, "[INTERNAL_ERROR] GET /api/orders/9 memberId=2 - 다른 문장", null,
                        "INTERNAL_ERROR"),
                "INTERNAL_ERROR", null);
        AppFrame frame = new AppFrame("com.park.ecommerce.order.OrderService", "create", 42);
        String withStack1 = ErrorFingerprint.of("ecommerce", log("order-service", HANDLER, "첫 메시지", STACK, null),
                EXCEPTION, frame);
        String withStack2 = ErrorFingerprint.of("ecommerce", log("order-service", HANDLER, "다른 메시지", STACK, null),
                EXCEPTION, frame);

        assertThat(withErrorCode1).isEqualTo(withErrorCode2);
        assertThat(withStack1).isEqualTo(withStack2);
    }

    @Test
    void 정규화는_한글_키와_여러_값과_UUID와_숫자를_바꾼다() {
        assertThat(ErrorFingerprint.normalize("실패율=100.0% 실패=20건")).isEqualTo("실패율=? 실패=?");
        assertThat(ErrorFingerprint.normalize("해제 실패 ids=1,2,3")).isEqualTo(ErrorFingerprint.normalize("해제 실패 ids=7"));
        assertThat(ErrorFingerprint.normalize("[c8f264b3-3] 요청 527673d7-d39d-4149-b219-b46abde2fa26 실패"))
                .isEqualTo("[c?f?b?-?] 요청 ? 실패");
    }

    @Test
    void route가_없는_로그는_이전과_같은_값이라_기존_그룹이_유지된다() {
        // aba906c가 실제 E2E에서 gateway 하위 서비스 연결 실패 로그로 만든 그룹의 fingerprint
        String stack = "io.netty.channel.AbstractChannel$AnnotatedConnectException: Connection refused: "
                + "localhost/127.0.0.1:8082\n"
                + "Caused by: java.net.ConnectException: Connection refused\n";
        String fingerprint = ErrorFingerprint.of("ecommerce", log("gateway-service", ROUTING_LOGGER,
                "[하위 서비스 응답 실패] GET /api/members/test", stack, null),
                "io.netty.channel.AbstractChannel$AnnotatedConnectException", null);

        assertThat(fingerprint).isEqualTo("0e8a8b0228c55e64e8f8b051ff02ef053f5c6075fe633a5465ed8449aa427f81");
    }

    @Test
    void gateway_연결_실패는_대상_하위_서비스가_다르면_다른_값이다() {
        String stack = "io.netty.channel.AbstractChannel$AnnotatedConnectException: Connection refused\n"
                + "Caused by: java.net.ConnectException: Connection refused\n";
        String exception = "io.netty.channel.AbstractChannel$AnnotatedConnectException";
        String member = ErrorFingerprint.of("ecommerce",
                gatewayLog("[하위 서비스 응답 실패] GET /api/members/test", stack, "member-service"),
                exception, null);
        String memberOtherPath = ErrorFingerprint.of("ecommerce",
                gatewayLog("[하위 서비스 응답 실패] POST /api/auth/reissue", stack, "member-service"),
                exception, null);
        String promotion = ErrorFingerprint.of("ecommerce",
                gatewayLog("[하위 서비스 응답 실패] GET /api/promotions/any", stack, "promotion-service"),
                exception, null);

        assertThat(member).isEqualTo(memberOtherPath);
        assertThat(member).isNotEqualTo(promotion);
    }

    private String fingerprintOf(String stackTrace) {
        AppFrame frame = StackTraceParser.firstAppFrame(stackTrace, APP);
        return ErrorFingerprint.of("ecommerce",
                log("search-service", "org.springframework.kafka.listener.DefaultErrorHandler", "Kafka 처리 실패",
                        stackTrace, null),
                StackTraceParser.exceptionClass(stackTrace), frame);
    }

    // 스택과 errorCode가 없으면 예외 타입도 로거 이름이 된다 (ErrorCollectService.exceptionType)
    private String stacklessFingerprint(String loggerName, String message) {
        return ErrorFingerprint.of("ecommerce", log("order-service", loggerName, message, null, null),
                loggerName, null);
    }

    private ServiceLog log(String service, String loggerName, String message, String stackTrace, String errorCode) {
        return new ServiceLog(1L, service, "ERROR", loggerName, message, stackTrace, "req-1", errorCode,
                null, null, null);
    }

    private ServiceLog gatewayLog(String message, String stackTrace, String route) {
        return new ServiceLog(1L, "gateway-service", "ERROR", ROUTING_LOGGER, message, stackTrace, "req-1", null,
                null, null, route);
    }
}

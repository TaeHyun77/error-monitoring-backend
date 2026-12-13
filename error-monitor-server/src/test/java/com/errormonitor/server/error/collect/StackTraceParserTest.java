package com.errormonitor.server.error.collect;

import com.errormonitor.server.error.collect.StackTraceParser.AppFrame;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class StackTraceParserTest {
    private static final String APP = "com.park.ecommerce";

    @Test
    void 앱_프레임은_Caused_by_블록과_모듈_접두사가_있어도_찾는다() {
        String stackTrace = "io.netty.channel.ConnectException: refused: localhost/127.0.0.1:8081\n"
                + "Caused by: java.net.ConnectException: refused\n"
                + "\tat java.base/sun.nio.ch.Net.pollConnect(Native Method)\n"
                + "\tat app//com.park.ecommerce.gateway.RoutingFilter.lambda$filter$0(RoutingFilter.java:31)\n";

        AppFrame frame = StackTraceParser.firstAppFrame(stackTrace, APP);

        assertThat(frame.getClassName()).isEqualTo("com.park.ecommerce.gateway.RoutingFilter");
        assertThat(frame.getMethodName()).isEqualTo("lambda$filter$0");
        assertThat(frame.getLineNumber()).isEqualTo(31);
        assertThat(StackTraceParser.exceptionClass(stackTrace)).isEqualTo("io.netty.channel.ConnectException");
    }

    @Test
    void 원인_예외는_들여쓰기_없는_마지막_Caused_by에서_꺼낸다() {
        assertThat(StackTraceParser.rootCauseClass(StackTraceFixtures.SEARCH_ES_CONNECTION_REFUSED))
                .isEqualTo("org.apache.hc.client5.http.HttpHostConnectException");
        assertThat(StackTraceParser.rootCauseClass(StackTraceFixtures.SEARCH_JSON_PARSE_FAILED))
                .isEqualTo("tools.jackson.core.exc.StreamReadException");
        // Reactor가 붙인 Suppressed 블록의 안내 문구("Original Stack Trace:")가 섞여 있어도 원인을 찾는다
        assertThat(StackTraceParser.rootCauseClass(StackTraceFixtures.GATEWAY_CONNECTION_REFUSED))
                .isEqualTo("java.net.ConnectException");
    }

    @Test
    void Suppressed_블록_안의_Caused_by나_원인이_없는_스택은_원인_예외가_없다() {
        String stackTrace = "java.lang.IllegalStateException: boom\n"
                + "\tat com.park.ecommerce.order.OrderService.create(OrderService.java:42)\n"
                + "\tSuppressed: java.io.IOException: close failed\n"
                + "\t\tat com.park.ecommerce.order.OrderService.close(OrderService.java:50)\n"
                + "\tCaused by: java.net.SocketException: reset\n";

        assertThat(StackTraceParser.rootCauseClass(stackTrace)).isNull();
        assertThat(StackTraceParser.rootCauseClass(null)).isNull();
    }

    @Test
    void 앱_프레임이_없으면_null이다() {
        String stackTrace = "java.lang.IllegalStateException: boom\n"
                + "\tat java.base/java.lang.Thread.run(Thread.java:1583)\n";

        assertThat(StackTraceParser.firstAppFrame(stackTrace, APP)).isNull();
    }
}

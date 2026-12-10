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

        assertThat(frame).isEqualTo(new AppFrame("com.park.ecommerce.gateway.RoutingFilter", "lambda$filter$0", 31));
        assertThat(StackTraceParser.exceptionClass(stackTrace)).isEqualTo("io.netty.channel.ConnectException");
    }

    @Test
    void 앱_프레임이_없으면_null이다() {
        String stackTrace = "java.lang.IllegalStateException: boom\n\tat java.base/java.lang.Thread.run(Thread.java:1583)\n";

        assertThat(StackTraceParser.firstAppFrame(stackTrace, APP)).isNull();
    }
}

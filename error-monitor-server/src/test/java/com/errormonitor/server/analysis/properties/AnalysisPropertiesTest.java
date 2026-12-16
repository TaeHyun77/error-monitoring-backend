package com.errormonitor.server.analysis.properties;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AnalysisPropertiesTest {

    @Test
    void 기본값은_통과한다() {
        assertThatCode(() -> new AnalysisProperties().validate()).doesNotThrowAnyException();
    }

    @Test
    void 워커_수가_1보다_작으면_시작하지_않는다() {
        AnalysisProperties properties = new AnalysisProperties();
        properties.setWorkerCount(0);

        assertThatThrownBy(properties::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("worker-count");
    }

    // 1ms 미만은 밀리초로 바꾸면 0이 되어 워커 예약이 거부된다
    @Test
    void 확인_간격이_1ms보다_짧으면_시작하지_않는다() {
        for (Duration interval : new Duration[] {Duration.ZERO, Duration.ofSeconds(-1), Duration.ofNanos(500)}) {
            AnalysisProperties properties = new AnalysisProperties();
            properties.setPollInterval(interval);

            assertThatThrownBy(properties::validate)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("poll-interval");
        }
    }
}

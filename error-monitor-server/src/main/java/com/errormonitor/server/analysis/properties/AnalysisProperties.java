package com.errormonitor.server.analysis.properties;

import jakarta.annotation.PostConstruct;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "analysis")
public class AnalysisProperties {
    // 동시에 실행할 분석 수
    private int workerCount = 5;

    // 할 일이 없을 때 워커가 PENDING을 다시 확인하는 간격
    private Duration pollInterval = Duration.ofSeconds(5);

    @PostConstruct
    public void validate() {
        // 0 이하이면 분석이 영영 실행되지 않는다
        if (workerCount < 1) {
            throw new IllegalStateException("analysis.worker-count는 1 이상이어야 합니다: " + workerCount);
        }
        // 워커는 밀리초 단위로 예약하며, 0 이하 간격은 예약 자체가 거부된다
        if (pollInterval == null || pollInterval.toMillis() < 1) {
            throw new IllegalStateException("analysis.poll-interval은 1ms 이상이어야 합니다: " + pollInterval);
        }
    }
}

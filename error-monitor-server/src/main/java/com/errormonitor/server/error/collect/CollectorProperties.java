package com.errormonitor.server.error.collect;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "collector")
public class CollectorProperties {
    private String projectId;
    private String githubRepo;
    private String appPackage;
    // 열린 그룹에 다시 알리기까지의 최소 간격 (로그 발생 시각 기준)
    private Duration alertCooldown = Duration.ofHours(1);
}

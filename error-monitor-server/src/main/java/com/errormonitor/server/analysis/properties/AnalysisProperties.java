package com.errormonitor.server.analysis.properties;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "analysis")
public class AnalysisProperties {
    // 하루 자동 분석 상한 (claude -p가 요금제 한도를 공유하므로 제한)
    private int dailyLimit = 20;
}

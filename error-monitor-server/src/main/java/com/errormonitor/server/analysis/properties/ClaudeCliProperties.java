package com.errormonitor.server.analysis.properties;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "claude")
public class ClaudeCliProperties {
    private String command = "claude";
    private String model = "claude-opus-5-5";
    private int timeoutSeconds = 600; // 분석 한 건의 최대 실행 시간 (초)
}

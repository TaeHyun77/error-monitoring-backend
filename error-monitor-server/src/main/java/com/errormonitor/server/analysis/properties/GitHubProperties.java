package com.errormonitor.server.analysis.properties;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "github")
public class GitHubProperties {
    // private 저장소 clone용 (public이면 비워 둔다)
    private String token = "";
    // 지워져도 다음 분석 때 다시 clone한다
    private String cloneDir = System.getProperty("user.home") + "/.error-monitor/repos";
}

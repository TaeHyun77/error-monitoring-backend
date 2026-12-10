package com.errormonitor.server.error.collect;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "collector")
public class CollectorProperties {
    private String projectId;
    private String githubRepo;
    private String appPackage;
}

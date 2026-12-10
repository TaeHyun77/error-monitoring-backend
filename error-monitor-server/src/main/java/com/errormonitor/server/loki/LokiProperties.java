package com.errormonitor.server.loki;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "loki")
public class LokiProperties {
    private String url = "http://localhost:3100";
}

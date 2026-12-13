package com.errormonitor.server.project;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "monitor")
public class ProjectProperties {
    private List<MonitoredProject> projects = new ArrayList<>();

    public Optional<MonitoredProject> find(String projectId) {
        return projects.stream()
                .filter(project -> project.getId().equals(projectId))
                .findFirst();
    }
}

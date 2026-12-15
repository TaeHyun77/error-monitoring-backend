package com.errormonitor.server.project;

import jakarta.annotation.PostConstruct;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "monitor")
public class ProjectProperties {
    // 프로젝트 id는 Alloy가 붙이는 Loki project 라벨 값과 같고 LogQL에 그대로 들어가므로 형식을 제한한다
    private static final Pattern PROJECT_ID = Pattern.compile("^[a-z0-9-]+$");

    private List<MonitoredProject> projects = new ArrayList<>();

    // 잘못된 설정으로 수집이 시작되기 전에 멈추도록 바인딩 직후 확인한다
    @PostConstruct
    public void validate() {
        if (projects.isEmpty()) {
            throw new IllegalStateException("monitor.projects에 프로젝트를 하나 이상 설정해야 합니다");
        }
        Set<String> ids = new HashSet<>();
        for (MonitoredProject project : projects) {
            String id = project.getId();
            if (id == null || !PROJECT_ID.matcher(id).matches()) {
                throw new IllegalStateException("프로젝트 id는 영문 소문자, 숫자, 하이픈만 쓸 수 있습니다: " + id);
            }
            if (!ids.add(id)) {
                throw new IllegalStateException("프로젝트 id가 중복되었습니다: " + id);
            }
        }
    }

    public Optional<MonitoredProject> find(String projectId) {
        return projects.stream()
                .filter(project -> project.getId().equals(projectId))
                .findFirst();
    }
}

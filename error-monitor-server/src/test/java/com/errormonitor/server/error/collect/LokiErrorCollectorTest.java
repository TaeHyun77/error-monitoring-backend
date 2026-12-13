package com.errormonitor.server.error.collect;

import com.errormonitor.server.error.collect.repository.CollectCursorRepository;
import com.errormonitor.server.loki.LokiClient;
import com.errormonitor.server.project.MonitoredProject;
import com.errormonitor.server.project.ProjectProperties;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class LokiErrorCollectorTest {

    @Test
    void 프로젝트가_하나면_시작한다() {
        assertThatCode(() -> collectorWith(project("ecommerce")).resolveProject()).doesNotThrowAnyException();
    }

    // ERROR 로그를 프로젝트 구분 없이 읽으므로 둘 이상이면 어느 프로젝트로 저장할지 정할 수 없다
    @Test
    void 프로젝트가_둘_이상이면_시작하지_않는다() {
        assertThatThrownBy(() -> collectorWith(project("ecommerce"), project("ticketing")).resolveProject())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("현재 2개");
    }

    @Test
    void 프로젝트가_없으면_시작하지_않는다() {
        assertThatThrownBy(() -> collectorWith().resolveProject())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("현재 0개");
    }

    private LokiErrorCollector collectorWith(MonitoredProject... projects) {
        ProjectProperties properties = new ProjectProperties();
        properties.setProjects(List.of(projects));
        return new LokiErrorCollector(mock(LokiClient.class), mock(ErrorCollectService.class),
                mock(CollectCursorRepository.class), properties);
    }

    private MonitoredProject project(String id) {
        return new MonitoredProject(id, "owner/" + id, "com.example." + id);
    }
}

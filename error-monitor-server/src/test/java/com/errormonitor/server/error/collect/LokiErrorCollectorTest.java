package com.errormonitor.server.error.collect;

import com.errormonitor.server.error.collect.repository.CollectCursorRepository;
import com.errormonitor.server.loki.LokiClient;
import com.errormonitor.server.project.MonitoredProject;
import com.errormonitor.server.project.ProjectProperties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.client.RestClientException;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LokiErrorCollectorTest {
    private final LokiClient lokiClient = mock(LokiClient.class);
    private final CollectCursorRepository cursorRepository = mock(CollectCursorRepository.class);

    // Loki를 여러 프로젝트가 함께 쓰므로 다른 프로젝트의 ERROR가 섞이지 않아야 한다
    @Test
    void 프로젝트마다_project_라벨로_나눠_조회한다() {
        when(lokiClient.query(anyString(), anyLong(), anyLong(), anyInt())).thenReturn(List.of());
        when(cursorRepository.findById(anyString())).thenReturn(Optional.empty());

        collectorWith(project("ecommerce"), project("ticketing")).poll();

        verify(lokiClient).query(eq("{project=\"ecommerce\", level=\"ERROR\"}"), anyLong(), anyLong(), anyInt());
        verify(lokiClient).query(eq("{project=\"ticketing\", level=\"ERROR\"}"), anyLong(), anyLong(), anyInt());
    }

    @Test
    void 커서를_프로젝트별로_저장한다() {
        when(lokiClient.query(anyString(), anyLong(), anyLong(), anyInt())).thenReturn(List.of());
        when(cursorRepository.findById(anyString())).thenReturn(Optional.empty());

        collectorWith(project("ecommerce"), project("ticketing")).poll();

        assertThat(savedCursorNames(2)).containsExactly("loki-error:ecommerce", "loki-error:ticketing");
    }

    @Test
    void 한_프로젝트_조회가_실패해도_다른_프로젝트는_수집하고_실패한_커서는_옮기지_않는다() {
        when(lokiClient.query(eq("{project=\"ecommerce\", level=\"ERROR\"}"), anyLong(), anyLong(), anyInt()))
                .thenThrow(new RestClientException("Loki 응답 없음"));
        when(lokiClient.query(eq("{project=\"ticketing\", level=\"ERROR\"}"), anyLong(), anyLong(), anyInt()))
                .thenReturn(List.of());
        when(cursorRepository.findById(anyString())).thenReturn(Optional.empty());

        collectorWith(project("ecommerce"), project("ticketing")).poll();

        assertThat(savedCursorNames(1)).containsExactly("loki-error:ticketing");
    }

    private List<String> savedCursorNames(int expectedSaves) {
        ArgumentCaptor<CollectCursor> captor = ArgumentCaptor.forClass(CollectCursor.class);
        verify(cursorRepository, times(expectedSaves)).save(captor.capture());
        return captor.getAllValues().stream().map(CollectCursor::getName).toList();
    }

    private LokiErrorCollector collectorWith(MonitoredProject... projects) {
        ProjectProperties properties = new ProjectProperties();
        properties.setProjects(List.of(projects));
        return new LokiErrorCollector(lokiClient, mock(ErrorCollectService.class), cursorRepository, properties);
    }

    private MonitoredProject project(String id) {
        return new MonitoredProject(id, "owner/" + id, "com.example." + id);
    }
}

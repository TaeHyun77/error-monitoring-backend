package com.errormonitor.server.error.collect;

import com.errormonitor.server.error.collect.repository.CollectCursorRepository;
import com.errormonitor.server.loki.LokiClient;
import com.errormonitor.server.loki.LokiLogEntry;
import com.errormonitor.server.project.MonitoredProject;
import com.errormonitor.server.project.ProjectProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

// 여러 프로젝트가 Loki 하나를 함께 쓰므로 프로젝트마다 project 라벨로 나눠 조회하고 커서도 따로 둔다
// 늦게 도착하는 로그를 놓치지 않도록 30초를 겹쳐 읽고 중복은 logKey로 거른다 (30초보다 늦으면 누락)
@Slf4j
@RequiredArgsConstructor
@Component
public class LokiErrorCollector {
    private static final String CURSOR_PREFIX = "loki-error:";
    private static final long OVERLAP_NANOS = Duration.ofSeconds(30).toNanos();
    // Loki 기본 상한(max_entries_limit_per_query=5000)보다 작게 두고, 넘치면 이어서 조회한다
    private static final int PAGE_LIMIT = 1000;

    private final LokiClient lokiClient;
    private final ErrorCollectService errorCollectService;
    private final CollectCursorRepository cursorRepository;
    private final ProjectProperties projectProperties;

    @Scheduled(fixedDelayString = "${collector.poll-interval}")
    public void poll() {
        long end = nowNanos();
        for (MonitoredProject project : projectProperties.getProjects()) {
            pollProject(project, end);
        }
    }

    private void pollProject(MonitoredProject project, long end) {
        String cursorName = CURSOR_PREFIX + project.getId();
        CollectCursor cursor = cursorRepository.findById(cursorName)
                .orElseGet(() -> new CollectCursor(cursorName, end));
        long start = cursor.getPositionNanos() - OVERLAP_NANOS;

        try {
            int collected = collectRange(project, start, end);
            if (collected > 0) {
                log.info("[Loki 수집] project={} 새 에러 로그 {}건 저장", project.getId(), collected);
            }
        } catch (RestClientException e) {
            // 다음 주기에 같은 구간부터 다시 읽도록 이 프로젝트의 커서만 옮기지 않고, 다른 프로젝트 수집은 계속한다
            log.warn("[Loki 수집] 조회 실패 - project={}, 다음 주기에 다시 시도합니다: {}", project.getId(), e.getMessage());
            return;
        }

        cursor.moveTo(end);
        cursorRepository.save(cursor);
    }

    private int collectRange(MonitoredProject project, long start, long end) {
        String query = errorQuery(project.getId());
        int collected = 0;
        long pageStart = start;
        while (true) {
            List<LokiLogEntry> entries = lokiClient.query(query, pageStart, end, PAGE_LIMIT);
            for (LokiLogEntry entry : entries) {
                if (collectIsolated(project, entry)) {
                    collected++;
                }
            }
            if (entries.size() < PAGE_LIMIT) {
                return collected;
            }

            long lastTimestamp = entries.get(entries.size() - 1).getTimestampNanos();
            if (lastTimestamp == pageStart) {
                log.warn("[Loki 수집] 같은 시각의 로그가 {}건을 넘어 일부를 건너뜁니다 - project={}, timestampNanos={}",
                        PAGE_LIMIT, project.getId(), lastTimestamp);
                return collected;
            }
            // 같은 시각의 로그가 페이지 경계에서 잘렸을 수 있어 마지막 시각부터 다시 읽는다
            pageStart = lastTimestamp;
        }
    }

    // 프로젝트 id 형식은 ProjectProperties가 기동 시 검증하므로 그대로 넣는다
    private String errorQuery(String projectId) {
        return "{project=\"" + projectId + "\", level=\"ERROR\"}";
    }

    // 한 건의 실패(형식이 다른 로그 등)가 나머지 수집을 막지 않도록 건마다 격리한다
    private boolean collectIsolated(MonitoredProject project, LokiLogEntry entry) {
        try {
            return errorCollectService.collect(project, entry);
        } catch (Exception e) {
            log.error("[Loki 수집] 에러 로그 저장 실패 - project={}, service={}, timestampNanos={}",
                    project.getId(), entry.getService(), entry.getTimestampNanos(), e);
            return false;
        }
    }

    private long nowNanos() {
        Instant now = Instant.now();
        return now.getEpochSecond() * 1_000_000_000L + now.getNano();
    }
}

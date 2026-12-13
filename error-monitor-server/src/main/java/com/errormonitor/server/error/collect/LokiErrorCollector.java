package com.errormonitor.server.error.collect;

import com.errormonitor.server.error.collect.repository.CollectCursorRepository;
import com.errormonitor.server.loki.LokiClient;
import com.errormonitor.server.loki.LokiLogEntry;
import com.errormonitor.server.project.MonitoredProject;
import com.errormonitor.server.project.ProjectProperties;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

// 늦게 도착하는 로그를 놓치지 않도록 30초를 겹쳐 읽고 중복은 logKey로 거른다 (30초보다 늦으면 누락)
@Slf4j
@RequiredArgsConstructor
@Component
public class LokiErrorCollector {
    private static final String CURSOR_NAME = "loki-error";
    private static final String ERROR_QUERY = "{level=\"ERROR\"}";
    private static final long OVERLAP_NANOS = Duration.ofSeconds(30).toNanos();
    // Loki 기본 상한(max_entries_limit_per_query=5000)보다 작게 두고, 넘치면 이어서 조회한다
    private static final int PAGE_LIMIT = 1000;

    private final LokiClient lokiClient;
    private final ErrorCollectService errorCollectService;
    private final CollectCursorRepository cursorRepository;
    private final ProjectProperties projectProperties;

    private MonitoredProject project;

    // ERROR 로그를 프로젝트 구분 없이 읽으므로, 프로젝트가 둘 이상이면 어느 프로젝트의 로그인지 알 수 없다
    // 여러 프로젝트를 수집하려면 프로젝트별 Loki 셀렉터와 커서가 먼저 필요하다
    // 잘못된 프로젝트로 저장하기 전에 멈추도록 스케줄러 시작 전인 @PostConstruct에서 확인한다
    @PostConstruct
    public void resolveProject() {
        List<MonitoredProject> projects = projectProperties.getProjects();
        if (projects.size() != 1) {
            throw new IllegalStateException(
                    "monitor.projects에는 프로젝트를 하나만 설정할 수 있습니다 (현재 " + projects.size() + "개)");
        }
        project = projects.get(0);
    }

    @Scheduled(fixedDelayString = "${collector.poll-interval}")
    public void poll() {
        long end = nowNanos();
        CollectCursor cursor = cursorRepository.findById(CURSOR_NAME)
                .orElseGet(() -> new CollectCursor(CURSOR_NAME, end));
        long start = cursor.getPositionNanos() - OVERLAP_NANOS;

        try {
            int collected = collectRange(start, end);
            if (collected > 0) {
                log.info("[Loki 수집] 새 에러 로그 {}건 저장", collected);
            }
        } catch (RestClientException e) {
            // 다음 주기에 같은 구간부터 다시 읽도록 커서를 옮기지 않는다
            log.warn("[Loki 수집] 조회 실패 - 다음 주기에 다시 시도합니다: {}", e.getMessage());
            return;
        }

        cursor.moveTo(end);
        cursorRepository.save(cursor);
    }

    private int collectRange(long start, long end) {
        int collected = 0;
        long pageStart = start;
        while (true) {
            List<LokiLogEntry> entries = lokiClient.query(ERROR_QUERY, pageStart, end, PAGE_LIMIT);
            for (LokiLogEntry entry : entries) {
                if (collectIsolated(entry)) {
                    collected++;
                }
            }
            if (entries.size() < PAGE_LIMIT) {
                return collected;
            }

            long lastTimestamp = entries.get(entries.size() - 1).getTimestampNanos();
            if (lastTimestamp == pageStart) {
                log.warn("[Loki 수집] 같은 시각의 로그가 {}건을 넘어 일부를 건너뜁니다 - timestampNanos={}",
                        PAGE_LIMIT, lastTimestamp);
                return collected;
            }
            // 같은 시각의 로그가 페이지 경계에서 잘렸을 수 있어 마지막 시각부터 다시 읽는다
            pageStart = lastTimestamp;
        }
    }

    // 한 건의 실패(형식이 다른 로그 등)가 나머지 수집을 막지 않도록 건마다 격리한다
    private boolean collectIsolated(LokiLogEntry entry) {
        try {
            return errorCollectService.collect(project, entry);
        } catch (Exception e) {
            log.error("[Loki 수집] 에러 로그 저장 실패 - service={}, timestampNanos={}",
                    entry.getService(), entry.getTimestampNanos(), e);
            return false;
        }
    }

    private long nowNanos() {
        Instant now = Instant.now();
        return now.getEpochSecond() * 1_000_000_000L + now.getNano();
    }
}

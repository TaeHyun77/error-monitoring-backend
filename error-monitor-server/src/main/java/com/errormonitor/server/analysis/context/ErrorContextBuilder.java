package com.errormonitor.server.analysis.context;

import com.errormonitor.server.error.collect.StackTraceParser;
import com.errormonitor.server.error.event.ErrorEvent;
import com.errormonitor.server.loki.LokiClient;
import com.errormonitor.server.loki.LokiLogEntry;
import com.errormonitor.server.loki.ServiceLog;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

// 에러 이벤트를 AI에게 넘길 입력으로 바꿈. 스택 트레이스를 축약하고 같은 요청의 다른 로그를 Loki에서 찾아 붙임
@Slf4j
@RequiredArgsConstructor
@Component
public class ErrorContextBuilder {
    private static final int SHORT_THRESHOLD = 30;
    private static final int MAX_FRAMES_PER_BLOCK = 5;

    // 관련 로그 조회 범위 - 에러 이전의 호출 흐름이 더 중요해 앞쪽을 넓게 잡는다
    private static final Duration RELATED_LOG_BEFORE = Duration.ofMinutes(5);
    private static final Duration RELATED_LOG_AFTER = Duration.ofMinutes(1);
    private static final int MAX_RELATED_LOGS = 20;
    private static final int MAX_RELATED_MESSAGE_LENGTH = 500;
    // LogQL에 그대로 들어가는 값이라 형식을 제한한다 (requestId는 클라이언트 헤더에서 올 수 있음)
    private static final Pattern SAFE_LABEL_VALUE = Pattern.compile("^[A-Za-z0-9._:-]{1,100}$");
    private static final DateTimeFormatter LOG_TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    private final LokiClient lokiClient;
    private final ObjectMapper objectMapper;

    // 저장된 exceptionType은 예외가 없으면 로거 이름 등으로 채워져 있어, 예외로 오해하지 않도록 스택 트레이스에서 다시 꺼냄
    public ErrorContext build(ErrorEvent event, String appPackage) {
        return new ErrorContext(
                StackTraceParser.exceptionClass(event.getStackTrace()),
                event.getMessage(),
                trimStackTrace(event.getStackTrace(), appPackage),
                event.getSourceClass(),
                event.getService(),
                event.getLevel(),
                event.getLoggerName(),
                event.getErrorCode(),
                event.getRequestMethod(),
                event.getRequestUrl(),
                event.getRequestId(),
                findRelatedLogs(event)
        );
    }

    // AI에게 넘겨줄 정보 1번 : 같은 requestId인 WARN/ERROR 로그 목록을 최대 20건 반환
    private List<String> findRelatedLogs(ErrorEvent event) {
        String projectId = event.getProjectId();
        String requestId = event.getRequestId();
        if (projectId == null || requestId == null || event.getOccurredAt() == null
                || !SAFE_LABEL_VALUE.matcher(projectId).matches() || !SAFE_LABEL_VALUE.matcher(requestId).matches()) {
            return List.of();
        }

        String query = "{project=\"" + projectId + "\", level=~\"WARN|ERROR\"} |= \"" + requestId
                + "\" | json | requestId=\"" + requestId + "\"";
        Instant occurredAt = event.getOccurredAt().atZone(ZoneId.systemDefault()).toInstant();

        try {
            List<LokiLogEntry> entries = lokiClient.query(query,
                    toNanos(occurredAt.minus(RELATED_LOG_BEFORE)), toNanos(occurredAt.plus(RELATED_LOG_AFTER)),
                    MAX_RELATED_LOGS);

            List<String> lines = new ArrayList<>();
            for (LokiLogEntry entry : entries) {
                if (entry.key().equals(event.getLogKey())) {
                    continue;
                }
                ServiceLog related = ServiceLog.parse(entry, objectMapper);
                lines.add(related.occurredAt().format(LOG_TIME_FORMAT) + " [" + related.getService() + "] "
                        + related.getLevel() + " " + related.getLoggerName()
                        + " - " + abbreviate(related.getMessage()));
            }
            return lines;
        } catch (RestClientException | IllegalArgumentException e) {
            log.warn("같은 요청의 다른 서비스 로그 조회 실패 - 관련 로그 없이 분석합니다. requestId={}", requestId, e);
            return List.of();
        }
    }

    private long toNanos(Instant instant) {
        return instant.getEpochSecond() * 1_000_000_000L + instant.getNano();
    }

    private String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() > MAX_RELATED_MESSAGE_LENGTH
                ? text.substring(0, MAX_RELATED_MESSAGE_LENGTH) + "..."
                : text;
    }

    // AI에게 넘겨줄 정보 2번 : StackTrace
    // 30줄 이하는 그대로 유지하고, 초과하면 첫 예외와 각 Caused by를 기준으로 블록을 분리
    // 각 블록은 예외 메시지와 우리 코드 (com.park.xxx) 프레임을 우선으로 최대 5개만 남기고, 나머지는 생략
    String trimStackTrace(String rawStackTrace, String appPackage) {
        if (rawStackTrace == null || rawStackTrace.isBlank()) {
            return rawStackTrace;
        }

        String[] lines = rawStackTrace.split("\n");

        if (lines.length <= SHORT_THRESHOLD) {
            return rawStackTrace;
        }

        try {
            List<List<String>> blocks = new ArrayList<>();
            List<String> currentBlock = new ArrayList<>();

            for (String line : lines) {
                String trimmed = line.trim();
                if (!currentBlock.isEmpty() && trimmed.startsWith("Caused by:")) {
                    blocks.add(currentBlock);
                    currentBlock = new ArrayList<>();
                }
                currentBlock.add(line);
            }
            if (!currentBlock.isEmpty()) {
                blocks.add(currentBlock);
            }

            StringBuilder result = new StringBuilder();
            for (int b = 0; b < blocks.size(); b++) {
                List<String> block = blocks.get(b);
                if (b > 0) {
                    result.append("\n");
                }

                String header = block.get(0);
                result.append(header);

                List<String> appFrames = new ArrayList<>();
                List<String> otherFrames = new ArrayList<>();
                int totalFrames = 0;

                for (int i = 1; i < block.size(); i++) {
                    String frameClass = StackTraceParser.frameClass(block.get(i));
                    if (frameClass == null) {
                        continue;
                    }
                    totalFrames++;
                    if (appPackage != null && frameClass.startsWith(appPackage + ".")) {
                        appFrames.add(block.get(i));
                    } else {
                        otherFrames.add(block.get(i));
                    }
                }

                // 앱 프레임을 먼저 채우고 남은 자리에 프레임워크 프레임을 넣는다
                List<String> selected = new ArrayList<>();
                int appCount = Math.min(appFrames.size(), MAX_FRAMES_PER_BLOCK);
                for (int i = 0; i < appCount; i++) {
                    selected.add(appFrames.get(i));
                }
                int remaining = MAX_FRAMES_PER_BLOCK - selected.size();
                int otherCount = Math.min(otherFrames.size(), remaining);
                for (int i = 0; i < otherCount; i++) {
                    selected.add(otherFrames.get(i));
                }

                for (String frame : selected) {
                    result.append("\n").append(frame);
                }

                int omitted = totalFrames - selected.size();
                if (omitted > 0) {
                    result.append("\n\t... ").append(omitted).append(" more frames (truncated)");
                }
            }

            return result.toString();

        } catch (Exception e) {
            log.warn("스택 트레이스 파싱 실패, 앞 {}줄로 대체", SHORT_THRESHOLD, e);
            List<String> fallback = new ArrayList<>();
            for (int i = 0; i < Math.min(lines.length, SHORT_THRESHOLD); i++) {
                fallback.add(lines[i]);
            }
            return String.join("\n", fallback);
        }
    }
}

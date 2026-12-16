package com.errormonitor.server.notification;

import com.errormonitor.server.analysis.AnalysisStatus;
import com.errormonitor.server.analysis.investigation.ClaudeUsageSummary;
import com.errormonitor.server.analysis.investigation.Verdict;
import com.errormonitor.server.error.event.ErrorEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Service
public class SlackNotificationService {
    private static final Logger log = LoggerFactory.getLogger(SlackNotificationService.class);
    private static final DateTimeFormatter ALERT_TIME_FORMAT = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private final SlackNotificationProperties properties;
    private final HttpClient httpClient;

    public SlackNotificationService(SlackNotificationProperties properties) {
        this.properties = properties;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    public void send(NotificationEvent event) {
        post("eventId: " + event.getErrorEvent().getId(), () -> buildPayload(event));
    }

    public void sendAnalysisResult(AnalysisNotificationEvent event) {
        post("analysisId: " + event.getAnalysisId(), () -> toPayload(buildAnalysisText(event)));
    }

    // 메시지 생성 중 예외도 전송 실패와 같이 기록만 하도록 payload를 try 안에서 만든다
    private void post(String target, Supplier<String> payload) {
        if (!properties.isEnabled() || properties.getWebhookUrl() == null || properties.getWebhookUrl().isBlank()) {
            log.debug("Slack 알림이 비활성화 상태이거나 Webhook URL이 설정되지 않았습니다.");
            return;
        }

        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(properties.getWebhookUrl()))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload.get()))
                    .timeout(Duration.ofSeconds(10))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() != 200) {
                log.warn("Slack 알림 전송 실패 - {}, statusCode: {}, body: {}",
                        target, response.statusCode(), response.body());
            } else {
                log.info("Slack 알림 전송 성공 - {}", target);
            }
        } catch (Exception e) {
            // 알림은 부가 기능이라 실패해도 기록만 하고 끝낸다
            log.warn("Slack 알림 전송 중 오류 발생 - {}", target, e);
        }
    }

    private String buildPayload(NotificationEvent notification) {
        ErrorEvent event = notification.getErrorEvent();
        String request = event.getRequestUrl() != null
                ? Objects.toString(event.getRequestMethod(), "") + " " + event.getRequestUrl()
                : "N/A";

        String text = String.format("🚨 *%s*\n\n"
                        + "*프로젝트:* %s\n"
                        + "*서비스:* %s\n"
                        + "*그룹 ID:* %s\n"
                        + "*예외 타입:* `%s`\n"
                        + "*메시지:* %s\n"
                        + "*요청:* `%s`\n"
                        + "*발생 위치:* `%s`\n"
                        + "*requestId:* `%s`%s",
                notification.getType().getTitle(),
                event.getProjectId(),
                Objects.toString(event.getService(), "N/A"),
                event.getErrorGroup() != null ? event.getErrorGroup().getId() : "N/A",
                event.getExceptionType(),
                truncate(event.getMessage(), 200),
                request.strip(),
                formatSourceLocation(event),
                Objects.toString(event.getRequestId(), "N/A"),
                formatCountSinceLastAlert(notification));

        return toPayload(text);
    }

    // 해결책 본문과 가설 내용은 길어서 대시보드에서 보고, 알림에는 결론과 사용량만 담는다
    String buildAnalysisText(AnalysisNotificationEvent notification) {
        StringBuilder sb = new StringBuilder(analysisTitle(notification)).append("\n\n");
        sb.append("*프로젝트:* ").append(Objects.toString(notification.getProjectId(), "N/A")).append("\n");
        sb.append("*서비스:* ").append(Objects.toString(notification.getService(), "N/A")).append("\n");
        sb.append("*그룹 ID:* ").append(Objects.toString(notification.getGroupId(), "N/A"))
                .append(" (이벤트 ID: ").append(notification.getEventId()).append(")\n");
        sb.append("*예외 타입:* `").append(Objects.toString(notification.getExceptionType(), "N/A")).append("`\n");

        if (notification.getStatus() == AnalysisStatus.FAILED) {
            sb.append("*실패 사유:* ").append(truncate(notification.getFailureReason(), 300)).append("\n");
        } else {
            if (notification.isCauseConfirmed()) {
                sb.append("*원인:* ").append(truncate(notification.getRootCause(), 300)).append("\n");
                if (notification.getRecommendedSolution() != null) {
                    sb.append("*추천 해결책:* ").append(notification.getRecommendedSolution()).append("\n");
                }
            }
            sb.append("*가설:* ").append(formatVerdicts(notification)).append("\n");
        }

        sb.append("*Claude 사용량:* ").append(formatUsage(notification.getUsage())).append("\n");
        sb.append("*소요 시간:* ").append(formatElapsed(notification.getElapsed()));
        return sb.toString();
    }

    private String analysisTitle(AnalysisNotificationEvent notification) {
        if (notification.getStatus() == AnalysisStatus.FAILED) {
            return "⚠️ *AI 분석 실패*";
        }
        return notification.isCauseConfirmed() ? "✅ *AI 분석 완료 - 원인 확정*" : "🔍 *AI 분석 완료 - 원인 미확정*";
    }

    // 예: 6개 (확인됨 2 · 반증됨 3 · 확인 불가 1), 2라운드
    private String formatVerdicts(AnalysisNotificationEvent notification) {
        Map<Verdict, Long> counts = notification.getVerdictCounts();
        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        String byVerdict = Arrays.stream(Verdict.values())
                .map(verdict -> verdict.getLabel() + " " + counts.getOrDefault(verdict, 0L))
                .collect(Collectors.joining(" · "));
        return total + "개 (" + byVerdict + "), " + notification.getRounds() + "라운드";
    }

    // 구독 토큰으로 실행하므로 비용이 실제 청구액으로 읽히지 않도록 환산값임을 함께 적는다
    private String formatUsage(ClaudeUsageSummary usage) {
        if (usage.getCallCount() == 0) {
            return "호출 없음";
        }
        String text = String.format(Locale.ROOT,
                "CLI %d회 · 입력 %,d 토큰 (캐시 읽기 %,d 포함) · 출력 %,d 토큰 · $%.3f (API 정가 환산)",
                usage.getCallCount(), usage.getInputTokens(), usage.getCacheReadInputTokens(),
                usage.getOutputTokens(), usage.getCostUsd());
        if (usage.getUnknownCallCount() > 0) {
            text += " · 응답 없음 " + usage.getUnknownCallCount() + "회(사용량 미포함)";
        }
        return text;
    }

    private String formatElapsed(Duration elapsed) {
        long minutes = elapsed.toMinutes();
        long seconds = elapsed.toSecondsPart();
        return minutes > 0 ? minutes + "분 " + seconds + "초" : seconds + "초";
    }

    private String toPayload(String text) {
        return "{\"text\": \"" + escapeJson(text) + "\"}";
    }

    // 계속 발생 알림에만 지난 알림 이후 건수를 붙인다
    private String formatCountSinceLastAlert(NotificationEvent notification) {
        if (notification.getType() != AlertType.ONGOING) {
            return "";
        }
        String since = notification.getLastAlertedAt() != null
                ? " (" + notification.getLastAlertedAt().format(ALERT_TIME_FORMAT) + " 이후)"
                : "";
        return "\n*지난 알림 이후:* " + notification.getCountSinceLastAlert() + "건" + since;
    }

    private String formatSourceLocation(ErrorEvent event) {
        if (event.getSourceClass() == null) {
            return "알 수 없음";
        }
        String location = event.getSourceClass() + "." + event.getSourceMethod();
        if (event.getSourceLineNumber() != null) {
            location += ":" + event.getSourceLineNumber();
        }
        return location;
    }

    private String truncate(String str, int maxLength) {
        if (str == null) {
            return "N/A";
        }
        return str.length() > maxLength ? str.substring(0, maxLength) + "..." : str;
    }

    private String escapeJson(String str) {
        if (str == null) {
            return "";
        }
        return str.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }
}

package com.errormonitor.server.notification;

import com.errormonitor.server.analysis.AnalysisStatus;
import com.errormonitor.server.analysis.investigation.RootCauseInvestigator.InvestigationResult;
import com.errormonitor.server.analysis.usage.ClaudeUsageSummary;
import com.errormonitor.server.error.event.ErrorEvent;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;

import java.time.Duration;

// AI 분석이 끝났을 때(완료, 실패) 보내는 결과 알림
// 비동기로 보내는 동안 지연 로딩을 건드리지 않도록 엔티티 대신 표시할 값만 담음
@Getter
@Builder(access = AccessLevel.PRIVATE)
public class AnalysisNotificationEvent {
    private final Long analysisId;
    private final Long eventId;
    // 이벤트를 찾지 못해 실패했으면 이벤트 정보(projectId ~ groupId)는 null
    private final String projectId;
    private final String service;
    private final String exceptionType;
    private final Long groupId;
    private final AnalysisStatus status;
    // 완료했을 때만 채움
    private final String rootCause;
    private final String recommendedSolution;
    // 실패했을 때만 채움
    private final String failureReason;
    private final ClaudeUsageSummary usage;
    private final Duration elapsed;

    public static AnalysisNotificationEvent completed(Long analysisId, Long eventId, ErrorEvent event,
                                                      InvestigationResult result, ClaudeUsageSummary usage,
                                                      Duration elapsed) {
        return target(analysisId, eventId, event)
                .status(AnalysisStatus.COMPLETED)
                .rootCause(result.getRootCause())
                .recommendedSolution(result.getRecommendedSolution())
                .usage(usage)
                .elapsed(elapsed)
                .build();
    }

    public static AnalysisNotificationEvent failed(Long analysisId, Long eventId, ErrorEvent event, String reason,
                                                   ClaudeUsageSummary usage, Duration elapsed) {
        return target(analysisId, eventId, event)
                .status(AnalysisStatus.FAILED)
                .failureReason(reason)
                .usage(usage)
                .elapsed(elapsed)
                .build();
    }

    // 그룹은 지연 로딩 프록시지만 Hibernate는 id 조회에는 프록시를 초기화하지 않으므로 세션 밖에서도 읽힘
    private static AnalysisNotificationEventBuilder target(Long analysisId, Long eventId, ErrorEvent event) {
        AnalysisNotificationEventBuilder builder = builder().analysisId(analysisId).eventId(eventId);
        if (event == null) {
            return builder;
        }
        return builder.projectId(event.getProjectId())
                .service(event.getService())
                .exceptionType(event.getExceptionType())
                .groupId(event.getErrorGroup() != null ? event.getErrorGroup().getId() : null);
    }
}

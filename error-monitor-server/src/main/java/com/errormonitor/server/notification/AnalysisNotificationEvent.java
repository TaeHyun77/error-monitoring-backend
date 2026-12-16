package com.errormonitor.server.notification;

import com.errormonitor.server.analysis.AnalysisStatus;
import com.errormonitor.server.analysis.investigation.ClaudeUsageSummary;
import com.errormonitor.server.analysis.investigation.HypothesisVerification;
import com.errormonitor.server.analysis.investigation.RootCauseInvestigator.InvestigationResult;
import com.errormonitor.server.analysis.investigation.Verdict;
import com.errormonitor.server.error.event.ErrorEvent;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;

import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

// AI 분석이 끝났을 때(원인 확정, 원인 미확정, 실패) 보내는 결과 알림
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
    private final boolean causeConfirmed;
    // 원인을 확정했을 때만 채움
    private final String rootCause;
    private final String recommendedSolution;
    // 실패했을 때만 채움
    private final String failureReason;
    // 완료했을 때 가설 판정별 개수와 진행한 라운드 수
    private final Map<Verdict, Long> verdictCounts;
    private final int rounds;
    private final ClaudeUsageSummary usage;
    private final Duration elapsed;

    public static AnalysisNotificationEvent completed(Long analysisId, Long eventId, ErrorEvent event,
                                                      InvestigationResult result, ClaudeUsageSummary usage,
                                                      Duration elapsed) {
        List<HypothesisVerification> verifications = result.getVerifications();
        return target(analysisId, eventId, event)
                .status(AnalysisStatus.COMPLETED)
                .causeConfirmed(result.isCauseConfirmed())
                .rootCause(result.isCauseConfirmed() ? result.getRootCause() : null)
                .recommendedSolution(result.getRecommendedSolution())
                .verdictCounts(verifications.stream().collect(Collectors.groupingBy(
                        verification -> verification.getResult().getVerdict(),
                        () -> new EnumMap<>(Verdict.class),
                        Collectors.counting())))
                .rounds(verifications.stream().mapToInt(HypothesisVerification::getRound).max().orElse(0))
                .usage(usage)
                .elapsed(elapsed)
                .build();
    }

    public static AnalysisNotificationEvent failed(Long analysisId, Long eventId, ErrorEvent event, String reason,
                                                   ClaudeUsageSummary usage, Duration elapsed) {
        return target(analysisId, eventId, event)
                .status(AnalysisStatus.FAILED)
                .failureReason(reason)
                .verdictCounts(Map.of())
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

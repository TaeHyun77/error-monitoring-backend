package com.errormonitor.server.notification;

import com.errormonitor.server.analysis.investigation.ClaudeCallUsage;
import com.errormonitor.server.analysis.investigation.ClaudeUsageSummary;
import com.errormonitor.server.analysis.investigation.Hypothesis;
import com.errormonitor.server.analysis.investigation.HypothesisVerification;
import com.errormonitor.server.analysis.investigation.RootCauseInvestigator.InvestigationResult;
import com.errormonitor.server.analysis.investigation.Verdict;
import com.errormonitor.server.analysis.investigation.VerificationResult;
import com.errormonitor.server.error.event.ErrorEvent;
import com.errormonitor.server.error.group.ErrorGroup;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SlackNotificationServiceTest {
    private final SlackNotificationService service = new SlackNotificationService(new SlackNotificationProperties());

    @Test
    void 원인을_확정한_분석_알림에는_원인과_추천_해결책_가설_판정과_사용량을_담는다() {
        InvestigationResult result = new InvestigationResult(true, "OrderService.cancel에서 결제 상태를 확인하지 않음",
                "[]", "취소 전에 결제 상태 확인", List.of(
                verification(1, Verdict.CONFIRMED), verification(1, Verdict.REFUTED),
                verification(1, Verdict.UNVERIFIABLE)),
                List.of());
        ClaudeUsageSummary usage = ClaudeUsageSummary.of(List.of(
                call(true, 1500, 30000, 4000, 3000, 0.12),
                call(true, 1000, 30000, 5000, 2000, 0.08)));

        String text = service.buildAnalysisText(AnalysisNotificationEvent.completed(
                3L, 11L, event(), result, usage, Duration.ofSeconds(123)));

        assertThat(text)
                .startsWith("✅ *AI 분석 완료 - 원인 확정*")
                .contains("*프로젝트:* ecommerce")
                .contains("*그룹 ID:* 7 (이벤트 ID: 11)")
                .contains("*원인:* OrderService.cancel에서 결제 상태를 확인하지 않음")
                .contains("*추천 해결책:* 취소 전에 결제 상태 확인")
                .contains("*가설:* 3개 (확인됨 1 · 반증됨 1 · 확인 불가 1), 1라운드")
                .contains("*Claude 사용량:* CLI 2회 · 입력 71,500 토큰 (캐시 읽기 60,000 포함) · 출력 5,000 토큰"
                        + " · $0.200 (API 정가 환산)")
                .contains("*소요 시간:* 2분 3초");
    }

    @Test
    void 원인_미확정_알림에는_원인과_해결책_없이_가설_판정만_담는다() {
        InvestigationResult result = new InvestigationResult(false, "원인 미확정 - ...", "[]", null,
                List.of(verification(1, Verdict.REFUTED), verification(3, Verdict.UNVERIFIABLE)), List.of());

        String text = service.buildAnalysisText(AnalysisNotificationEvent.completed(
                3L, 11L, event(), result, ClaudeUsageSummary.of(List.of()), Duration.ofSeconds(45)));

        assertThat(text)
                .startsWith("🔍 *AI 분석 완료 - 원인 미확정*")
                .contains("*가설:* 2개 (확인됨 0 · 반증됨 1 · 확인 불가 1), 3라운드")
                .contains("*소요 시간:* 45초")
                .doesNotContain("*원인:*")
                .doesNotContain("*추천 해결책:*");
    }

    @Test
    void 실패_알림에는_실패_사유와_그때까지의_사용량을_담고_응답_없는_호출을_따로_센다() {
        ClaudeUsageSummary usage = ClaudeUsageSummary.of(List.of(
                call(true, 1500, 30000, 4000, 3000, 0.12),
                call(false, 0, 0, 0, 0, 0)));

        String text = service.buildAnalysisText(AnalysisNotificationEvent.failed(
                3L, 11L, event(), "분석 중 오류 발생: 요금제 한도 초과", usage, Duration.ofSeconds(80)));

        assertThat(text)
                .startsWith("⚠️ *AI 분석 실패*")
                .contains("*실패 사유:* 분석 중 오류 발생: 요금제 한도 초과")
                .contains("CLI 2회 · 입력 35,500 토큰")
                .contains("응답 없음 1회(사용량 미포함)")
                .doesNotContain("*가설:*");
    }

    private ErrorEvent event() {
        ErrorGroup group = mock(ErrorGroup.class);
        when(group.getId()).thenReturn(7L);
        return ErrorEvent.builder()
                .projectId("ecommerce")
                .service("order-service")
                .exceptionType("java.lang.IllegalStateException")
                .errorGroup(group)
                .build();
    }

    private HypothesisVerification verification(int round, Verdict verdict) {
        return new HypothesisVerification(round, new Hypothesis("가설", "맞다면", "틀렸다면"),
                new VerificationResult(verdict, "근거", "이유"));
    }

    private ClaudeCallUsage call(boolean usageKnown, long input, long cacheRead, long cacheCreation, long output,
                                 double costUsd) {
        return ClaudeCallUsage.builder()
                .step("가설 검증")
                .round(1)
                .succeeded(usageKnown)
                .usageKnown(usageKnown)
                .inputTokens(input)
                .cacheReadInputTokens(cacheRead)
                .cacheCreationInputTokens(cacheCreation)
                .outputTokens(output)
                .costUsd(costUsd)
                .build();
    }
}

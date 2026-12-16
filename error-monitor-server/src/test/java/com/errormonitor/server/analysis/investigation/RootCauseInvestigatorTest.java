package com.errormonitor.server.analysis.investigation;

import com.errormonitor.server.analysis.investigation.RootCauseInvestigator.InvestigationResult;
import com.errormonitor.server.analysis.properties.AnalysisProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RootCauseInvestigatorTest {
    private static final Path REPO = Path.of("/tmp/repo");
    private static final ErrorContext CONTEXT = new ErrorContext("java.lang.IllegalStateException", "msg",
            null, null, "payment-service", "ERROR", "logger", null, null, null, null, List.of());
    private static final Hypothesis FIRST = hypothesis("가설1");
    private static final Hypothesis SECOND = hypothesis("가설2");

    private final ClaudeCliClient claudeCliClient = mock(ClaudeCliClient.class);
    private final RootCauseInvestigator investigator =
            new RootCauseInvestigator(claudeCliClient, new AnalysisProperties());

    @AfterEach
    void tearDown() {
        investigator.shutdown();
    }

    @Test
    void 확인된_가설을_심층_분석이_일치로_판정하면_재생성_없이_해결책을_작성한다() throws Exception {
        when(claudeCliClient.generateHypotheses(eq(REPO), eq(CONTEXT), anyList(), anyList()))
                .thenReturn(List.of(FIRST, SECOND));
        when(claudeCliClient.verifyHypothesis(REPO, CONTEXT, FIRST)).thenReturn(verdict(Verdict.REFUTED));
        when(claudeCliClient.verifyHypothesis(REPO, CONTEXT, SECOND)).thenReturn(verdict(Verdict.CONFIRMED));
        RootCauseReview review = new RootCauseReview(1, SECOND, true, "심층 결과", "");
        when(claudeCliClient.reviewRootCause(eq(REPO), eq(CONTEXT), eq(1), anyList())).thenReturn(review);
        when(claudeCliClient.writeSolution(eq(REPO), eq(CONTEXT), eq(review), anyList()))
                .thenReturn(json("{\"rootCause\":\"원인\",\"solutions\":[{\"title\":\"t\"}]}"));

        InvestigationResult result = investigator.investigate(REPO, CONTEXT);

        assertThat(result.isCauseConfirmed()).isTrue();
        assertThat(result.getRootCause()).isEqualTo("원인");
        assertThat(result.getSolutions()).isEqualTo("[{\"title\":\"t\"}]");
        assertThat(result.getReviews()).containsExactly(review);
        verify(claudeCliClient, times(1)).generateHypotheses(any(), any(), anyList(), anyList());
    }

    @Test
    void 확인된_가설이_없으면_심층_분석_없이_이전_판정을_넘겨_가설을_다시_세운다() throws Exception {
        Hypothesis third = hypothesis("가설3");
        when(claudeCliClient.generateHypotheses(eq(REPO), eq(CONTEXT), anyList(), anyList()))
                .thenReturn(List.of(FIRST, SECOND), List.of(third));
        when(claudeCliClient.verifyHypothesis(REPO, CONTEXT, FIRST)).thenReturn(verdict(Verdict.REFUTED));
        when(claudeCliClient.verifyHypothesis(REPO, CONTEXT, SECOND)).thenReturn(verdict(Verdict.UNVERIFIABLE));
        when(claudeCliClient.verifyHypothesis(REPO, CONTEXT, third)).thenReturn(verdict(Verdict.CONFIRMED));
        when(claudeCliClient.reviewRootCause(eq(REPO), eq(CONTEXT), eq(2), anyList()))
                .thenReturn(new RootCauseReview(2, third, true, "심층 결과", ""));
        when(claudeCliClient.writeSolution(eq(REPO), eq(CONTEXT), any(), anyList()))
                .thenReturn(json("{\"rootCause\":\"원인\",\"solutions\":[]}"));

        InvestigationResult result = investigator.investigate(REPO, CONTEXT);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<HypothesisVerification>> previous = ArgumentCaptor.forClass(List.class);
        verify(claudeCliClient, times(2)).generateHypotheses(eq(REPO), eq(CONTEXT), previous.capture(), anyList());
        assertThat(previous.getAllValues().get(0)).isEmpty();
        assertThat(previous.getAllValues().get(1)).extracting(r -> r.getHypothesis().getStatement())
                .containsExactly("가설1", "가설2");
        verify(claudeCliClient, never()).reviewRootCause(any(), any(), eq(1), anyList());
        assertThat(result.isCauseConfirmed()).isTrue();
        assertThat(result.getVerifications()).extracting(HypothesisVerification::getRound).containsExactly(1, 1, 2);
    }

    @Test
    void 심층_분석이_부적합으로_판정하면_그_이유를_넘겨_가설을_다시_세운다() throws Exception {
        Hypothesis third = hypothesis("가설3");
        when(claudeCliClient.generateHypotheses(eq(REPO), eq(CONTEXT), anyList(), anyList()))
                .thenReturn(List.of(FIRST, SECOND), List.of(third));
        when(claudeCliClient.verifyHypothesis(REPO, CONTEXT, FIRST)).thenReturn(verdict(Verdict.CONFIRMED));
        when(claudeCliClient.verifyHypothesis(REPO, CONTEXT, SECOND)).thenReturn(verdict(Verdict.REFUTED));
        when(claudeCliClient.verifyHypothesis(REPO, CONTEXT, third)).thenReturn(verdict(Verdict.CONFIRMED));
        RootCauseReview rejected = new RootCauseReview(1, FIRST, false, "실제로는 다른 원인", "로그 레벨을 설명하지 못함");
        RootCauseReview accepted = new RootCauseReview(2, third, true, "심층 결과", "");
        when(claudeCliClient.reviewRootCause(eq(REPO), eq(CONTEXT), anyInt(), anyList()))
                .thenReturn(rejected, accepted);
        when(claudeCliClient.writeSolution(eq(REPO), eq(CONTEXT), eq(accepted), anyList()))
                .thenReturn(json("{\"rootCause\":\"원인\",\"solutions\":[]}"));

        InvestigationResult result = investigator.investigate(REPO, CONTEXT);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<RootCauseReview>> previousReviews = ArgumentCaptor.forClass(List.class);
        verify(claudeCliClient, times(2))
                .generateHypotheses(eq(REPO), eq(CONTEXT), anyList(), previousReviews.capture());
        assertThat(previousReviews.getAllValues().get(0)).isEmpty();
        assertThat(previousReviews.getAllValues().get(1)).containsExactly(rejected);
        verify(claudeCliClient, never()).writeSolution(any(), any(), eq(rejected), anyList());
        assertThat(result.isCauseConfirmed()).isTrue();
        assertThat(result.getReviews()).containsExactly(rejected, accepted);
    }

    @Test
    void 세_라운드_동안_확정하지_못하면_해결책_없이_원인_미확정으로_끝낸다() {
        when(claudeCliClient.generateHypotheses(eq(REPO), eq(CONTEXT), anyList(), anyList()))
                .thenReturn(List.of(FIRST, SECOND));
        when(claudeCliClient.verifyHypothesis(REPO, CONTEXT, FIRST)).thenReturn(verdict(Verdict.CONFIRMED));
        when(claudeCliClient.verifyHypothesis(REPO, CONTEXT, SECOND)).thenReturn(verdict(Verdict.REFUTED));
        when(claudeCliClient.reviewRootCause(eq(REPO), eq(CONTEXT), anyInt(), anyList()))
                .thenReturn(new RootCauseReview(1, FIRST, false, "다른 원인", "증상을 설명하지 못함"));

        InvestigationResult result = investigator.investigate(REPO, CONTEXT);

        verify(claudeCliClient, times(3)).generateHypotheses(any(), any(), anyList(), anyList());
        verify(claudeCliClient, times(3)).reviewRootCause(any(), any(), anyInt(), anyList());
        verify(claudeCliClient, never()).writeSolution(any(), any(), any(), anyList());
        assertThat(result.isCauseConfirmed()).isFalse();
        assertThat(result.getSolutions()).isEqualTo("[]");
        assertThat(result.getRootCause()).startsWith("원인 미확정")
                .contains("- [확인됨] 가설1")
                .contains("심층 분석 부적합 (1라운드): 증상을 설명하지 못함");
        assertThat(result.getVerifications()).hasSize(6);
    }

    @Test
    void 검증자_일부가_실패하면_그_가설만_확인_불가로_처리한다() {
        when(claudeCliClient.generateHypotheses(eq(REPO), eq(CONTEXT), anyList(), anyList()))
                .thenReturn(List.of(FIRST, SECOND));
        when(claudeCliClient.verifyHypothesis(REPO, CONTEXT, FIRST)).thenThrow(new IllegalStateException("시간 초과"));
        when(claudeCliClient.verifyHypothesis(REPO, CONTEXT, SECOND)).thenReturn(verdict(Verdict.REFUTED));

        InvestigationResult result = investigator.investigate(REPO, CONTEXT);

        HypothesisVerification failed = result.getVerifications().get(0);
        assertThat(failed.getResult().getVerdict()).isEqualTo(Verdict.UNVERIFIABLE);
        assertThat(failed.getResult().getEvidence()).contains("시간 초과");
    }

    @Test
    void 검증자가_모두_실패하면_분석을_실패시킨다() {
        when(claudeCliClient.generateHypotheses(eq(REPO), eq(CONTEXT), anyList(), anyList()))
                .thenReturn(List.of(FIRST, SECOND));
        when(claudeCliClient.verifyHypothesis(eq(REPO), eq(CONTEXT), any()))
                .thenThrow(new IllegalStateException("요금제 한도 초과"));

        assertThatThrownBy(() -> investigator.investigate(REPO, CONTEXT))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("검증이 모두 실패")
                .hasRootCauseMessage("요금제 한도 초과");
        verify(claudeCliClient, times(1)).generateHypotheses(any(), any(), anyList(), anyList());
    }

    private static Hypothesis hypothesis(String statement) {
        return new Hypothesis(statement, "맞다면", "틀렸다면");
    }

    private static VerificationResult verdict(Verdict verdict) {
        return new VerificationResult(verdict, "근거", "이유");
    }

    private static JsonNode json(String raw) throws Exception {
        return new ObjectMapper().readTree(raw);
    }
}

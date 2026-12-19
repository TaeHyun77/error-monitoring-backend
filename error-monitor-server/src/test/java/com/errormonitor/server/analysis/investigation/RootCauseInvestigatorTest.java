package com.errormonitor.server.analysis.investigation;

import com.errormonitor.server.analysis.context.ErrorContext;
import com.errormonitor.server.analysis.investigation.RootCauseInvestigator.InvestigationResult;
import com.errormonitor.server.analysis.usage.ClaudeUsageRecorder;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RootCauseInvestigatorTest {
    private static final Path REPO = Path.of("/tmp/repo");
    private static final ErrorContext CONTEXT = new ErrorContext("java.lang.IllegalStateException", "msg",
            null, null, "payment-service", "ERROR", "logger", null, null, null, null, List.of());

    private final ClaudeCliClient claudeCliClient = mock(ClaudeCliClient.class);
    private final RootCauseInvestigator investigator = new RootCauseInvestigator(claudeCliClient);
    private final ClaudeUsageRecorder usage = new ClaudeUsageRecorder(1L);

    // 사용량은 분석 한 건의 기록 객체에 호출마다 남도록 그대로 넘긴다
    @Test
    void 한_번의_호출로_받은_원인과_해결책을_결과로_바꾼다() throws Exception {
        when(claudeCliClient.analyze(eq(REPO), eq(CONTEXT), same(usage)))
                .thenReturn(json("{\"rootCause\":\"원인\",\"solutions\":"
                        + "[{\"title\":\"t1\",\"recommended\":false},{\"title\":\"t2\",\"recommended\":true}]}"));

        InvestigationResult result = investigator.investigate(REPO, CONTEXT, usage);

        assertThat(result.getRootCause()).isEqualTo("원인");
        assertThat(result.getSolutions())
                .isEqualTo("[{\"title\":\"t1\",\"recommended\":false},{\"title\":\"t2\",\"recommended\":true}]");
        assertThat(result.getRecommendedSolution()).isEqualTo("t2");
        verify(claudeCliClient, times(1)).analyze(any(), any(), any());
    }

    @Test
    void 추천_해결책이_없으면_추천_제목은_null이다() throws Exception {
        when(claudeCliClient.analyze(any(), any(), any()))
                .thenReturn(json("{\"rootCause\":\"원인\",\"solutions\":[{\"title\":\"t1\",\"recommended\":false}]}"));

        assertThat(investigator.investigate(REPO, CONTEXT, usage).getRecommendedSolution()).isNull();
    }

    @Test
    void 분석_호출이_실패하면_예외를_그대로_전달한다() {
        when(claudeCliClient.analyze(any(), any(), any())).thenThrow(new IllegalStateException("요금제 한도 초과"));

        assertThatThrownBy(() -> investigator.investigate(REPO, CONTEXT, usage))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("요금제 한도 초과");
    }

    private static JsonNode json(String raw) throws Exception {
        return new ObjectMapper().readTree(raw);
    }
}

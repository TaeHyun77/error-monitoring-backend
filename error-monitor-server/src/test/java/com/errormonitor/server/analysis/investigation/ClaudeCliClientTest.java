package com.errormonitor.server.analysis.investigation;

import com.errormonitor.server.analysis.command.CommandRunner;
import com.errormonitor.server.analysis.context.ErrorContext;
import com.errormonitor.server.analysis.properties.ClaudeCliProperties;
import com.errormonitor.server.analysis.usage.ClaudeUsageRecorder;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ClaudeCliClientTest {
    private static final ErrorContext CONTEXT = new ErrorContext(null, "Unable to load ...", null, null,
            "gateway-service", "ERROR", "io.netty.resolver.dns.DnsServerAddressStreamProviders",
            null, null, null, null, List.of());
    private static final Hypothesis HYPOTHESIS = new Hypothesis("DNS 설정 오류", "맞다면", "틀렸다면");

    // 보조 모델 사용량이 따로 오는 경우까지 보도록 모델 두 개로 나눈 CLI 결과
    private static final String MODEL_USAGE = "\"total_cost_usd\": 0.1234, \"num_turns\": 6,"
            + " \"modelUsage\": {"
            + "\"claude-sonnet-5-5\": {\"inputTokens\": 1200, \"outputTokens\": 2300,"
            + " \"cacheReadInputTokens\": 30000, \"cacheCreationInputTokens\": 4000, \"costUSD\": 0.12},"
            + "\"claude-haiku-5-5\": {\"inputTokens\": 300, \"outputTokens\": 50,"
            + " \"cacheReadInputTokens\": 0, \"cacheCreationInputTokens\": 0, \"costUSD\": 0.0034}}";

    private final CommandRunner commandRunner = mock(CommandRunner.class);
    private final ClaudeUsageRecorder usage = new ClaudeUsageRecorder(1L);
    private ClaudeCliClient client;

    @BeforeEach
    void setUp() throws IOException {
        client = new ClaudeCliClient(new ClaudeCliProperties(), commandRunner, new ObjectMapper());
    }

    // Hypothesis는 기본 생성자로 만든 뒤 필드를 채우므로, CLI 응답의 키가 그대로 필드로 들어가는지 확인한다
    @Test
    void CLI_응답의_가설_목록을_Hypothesis로_변환한다() {
        String stdout = "{\"type\": \"result\", \"subtype\": \"success\", \"is_error\": false,"
                + " \"structured_output\": {\"hypotheses\": [{\"statement\": \"가설\","
                + " \"expectedEvidence\": \"확인 근거\", \"refutingEvidence\": \"반증 근거\"}]}}";
        when(commandRunner.run(anyList(), any(), anyMap(), anyString(), any()))
                .thenReturn(new CommandRunner.CommandResult(0, stdout, ""));

        List<Hypothesis> hypotheses = client.generateHypotheses(Paths.get("/repo"), CONTEXT, 1,
                Collections.emptyList(), Collections.emptyList(), usage);

        assertThat(hypotheses).singleElement().satisfies(hypothesis -> {
            assertThat(hypothesis.getStatement()).isEqualTo("가설");
            assertThat(hypothesis.getExpectedEvidence()).isEqualTo("확인 근거");
            assertThat(hypothesis.getRefutingEvidence()).isEqualTo("반증 근거");
        });
    }

    @Test
    void 기본_설정은_Sonnet_모델과_effort_high로_실행한다() {
        when(commandRunner.run(anyList(), any(), anyMap(), anyString(), any()))
                .thenReturn(new CommandRunner.CommandResult(0, verificationResult(), ""));

        client.verifyHypothesis(Paths.get("/repo"), CONTEXT, 1, HYPOTHESIS, usage);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> command = ArgumentCaptor.forClass(List.class);
        verify(commandRunner).run(command.capture(), any(), anyMap(), anyString(), any());
        assertThat(command.getValue())
                .containsSequence("--model", "claude-sonnet-5-5")
                .containsSequence("--effort", "high");
    }

    @Test
    void 호출마다_모델별_토큰을_합산하고_비용과_함께_기록한다() {
        when(commandRunner.run(anyList(), any(), anyMap(), anyString(), any()))
                .thenReturn(new CommandRunner.CommandResult(0, verificationResult(), ""));

        client.verifyHypothesis(Paths.get("/repo"), CONTEXT, 2, HYPOTHESIS, usage);

        assertThat(usage.getCalls()).singleElement().satisfies(call -> {
            assertThat(call.getStep()).isEqualTo("가설 검증");
            assertThat(call.getRound()).isEqualTo(2);
            assertThat(call.getModel()).isEqualTo("claude-sonnet-5-5");
            assertThat(call.isSucceeded()).isTrue();
            assertThat(call.isUsageKnown()).isTrue();
            assertThat(call.getInputTokens()).isEqualTo(1500);
            assertThat(call.getCacheReadInputTokens()).isEqualTo(30000);
            assertThat(call.getCacheCreationInputTokens()).isEqualTo(4000);
            assertThat(call.getOutputTokens()).isEqualTo(2350);
            assertThat(call.totalInputTokens()).isEqualTo(35500);
            assertThat(call.getCostUsd()).isEqualTo(0.1234);
            assertThat(call.getTurns()).isEqualTo(6);
        });
    }

    // 한도 초과나 최대 턴 도달처럼 오류로 끝난 호출도 한도를 쓰므로 사용량을 남긴다
    @Test
    void 오류로_끝난_호출도_사용량을_기록하고_실패로_표시한다() {
        String stdout = "{\"type\": \"result\", \"subtype\": \"error_max_turns\", \"is_error\": true,"
                + " \"result\": \"\", " + MODEL_USAGE + "}";
        when(commandRunner.run(anyList(), any(), anyMap(), anyString(), any()))
                .thenReturn(new CommandRunner.CommandResult(1, stdout, ""));

        assertThatThrownBy(() -> client.verifyHypothesis(Paths.get("/repo"), CONTEXT, 1, HYPOTHESIS, usage))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("error_max_turns");

        assertThat(usage.getCalls()).singleElement().satisfies(call -> {
            assertThat(call.isSucceeded()).isFalse();
            assertThat(call.isUsageKnown()).isTrue();
            assertThat(call.getOutputTokens()).isEqualTo(2350);
        });
    }

    @Test
    void 결과_없이_끝난_호출은_사용량_미확인으로_기록한다() {
        when(commandRunner.run(anyList(), any(), anyMap(), anyString(), any()))
                .thenThrow(new IllegalStateException("claude 실행 시간 초과 (600초)"));

        assertThatThrownBy(() -> client.verifyHypothesis(Paths.get("/repo"), CONTEXT, 1, HYPOTHESIS, usage))
                .hasMessageContaining("시간 초과");

        assertThat(usage.getCalls()).singleElement().satisfies(call -> {
            assertThat(call.getStep()).isEqualTo("가설 검증");
            assertThat(call.isSucceeded()).isFalse();
            assertThat(call.isUsageKnown()).isFalse();
            assertThat(call.totalInputTokens()).isZero();
            assertThat(call.getCostUsd()).isZero();
        });
    }

    private static String verificationResult() {
        return "{\"type\": \"result\", \"subtype\": \"success\", \"is_error\": false, \"session_id\": \"s-1\","
                + " \"structured_output\": {\"verdict\": \"REFUTED\", \"evidence\": \"근거\", \"reasoning\": \"이유\"},"
                + " " + MODEL_USAGE + "}";
    }
}

package com.errormonitor.server.analysis.investigation;

import com.errormonitor.server.analysis.CommandRunner;
import com.errormonitor.server.analysis.properties.ClaudeCliProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ClaudeCliClientTest {
    private static final ErrorContext CONTEXT = new ErrorContext(null, "Unable to load ...", null, null,
            "gateway-service", "ERROR", "io.netty.resolver.dns.DnsServerAddressStreamProviders",
            null, null, null, null, List.of());

    private final CommandRunner commandRunner = mock(CommandRunner.class);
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

        List<Hypothesis> hypotheses = client.generateHypotheses(Paths.get("/repo"), CONTEXT,
                Collections.emptyList(), Collections.emptyList());

        assertThat(hypotheses).singleElement().satisfies(hypothesis -> {
            assertThat(hypothesis.getStatement()).isEqualTo("가설");
            assertThat(hypothesis.getExpectedEvidence()).isEqualTo("확인 근거");
            assertThat(hypothesis.getRefutingEvidence()).isEqualTo("반증 근거");
        });
    }

    @Test
    void 예외_없이_남긴_로그는_레벨과_로거를_표시하고_예외_타입은_없음으로_표시한다() {
        StringBuilder sb = new StringBuilder();
        client.appendErrorContext(sb, CONTEXT);

        assertThat(sb.toString())
                .contains("- **로그 레벨**: ERROR")
                .contains("- **로거**: io.netty.resolver.dns.DnsServerAddressStreamProviders")
                .contains("- **예외 타입**: 없음 (예외 없이 남긴 로그)");
    }

    @Test
    void 가설_재생성_요청에는_이전_라운드의_판정과_근거를_넘긴다() {
        HypothesisVerification refuted = new HypothesisVerification(1,
                new Hypothesis("macOS DNS 의존성이 없다", "build.gradle에 의존성 없음", "의존성이 있음"),
                new VerificationResult(Verdict.REFUTED, "UnsatisfiedLinkError는 클래스가 있을 때 난다", "모순"));

        String message = client.buildGenerationMessage(CONTEXT, List.of(refuted), List.of(new RootCauseReview(1,
                new Hypothesis("DNS 서버 설정 오류", "a", "b"), false, "x86_64 jar만 있음", "arm64 프로세스와 맞지 않음")));

        assertThat(message)
                .contains("이전 라운드에서 검증한 가설")
                .contains("- [반증됨] macOS DNS 의존성이 없다")
                .contains("근거: UnsatisfiedLinkError는 클래스가 있을 때 난다")
                .contains("루트 심층 분석에서 부적합 판정된 가설\n- DNS 서버 설정 오류")
                .contains("부적합 이유: arm64 프로세스와 맞지 않음");
    }

    @Test
    void 심층_분석_요청에는_확인된_가설만_번호를_붙여_넘긴다() {
        HypothesisVerification confirmed = new HypothesisVerification(1, new Hypothesis("아키텍처 불일치", "a", "b"),
                new VerificationResult(Verdict.CONFIRMED, "근거1", "이유1"));
        HypothesisVerification refuted = new HypothesisVerification(1, new Hypothesis("의존성 없음", "a", "b"),
                new VerificationResult(Verdict.REFUTED, "근거2", "이유2"));

        String message = client.buildReviewMessage(CONTEXT, List.of(refuted, confirmed), List.of(confirmed));

        assertThat(message)
                .contains("## 검증자가 확인한 가설 (selectedHypothesis는 이 목록의 번호)\n1. 아키텍처 불일치")
                .contains("같은 라운드에서 확인되지 않은 가설 (참고)\n- [반증됨] 의존성 없음");
    }

    @Test
    void 최종_분석_요청에는_확정된_원인과_반증된_가설만_구분해_넘긴다() {
        HypothesisVerification confirmed = new HypothesisVerification(2, new Hypothesis("아키텍처 불일치", "a", "b"),
                new VerificationResult(Verdict.CONFIRMED, "근거1", "이유"));
        HypothesisVerification refuted = new HypothesisVerification(1, new Hypothesis("의존성 없음", "a", "b"),
                new VerificationResult(Verdict.REFUTED, "근거2", "이유"));
        HypothesisVerification unverifiable = new HypothesisVerification(1, new Hypothesis("DNS 설정 오류", "a", "b"),
                new VerificationResult(Verdict.UNVERIFIABLE, "근거3", "이유"));

        RootCauseReview review = new RootCauseReview(2, confirmed.getHypothesis(), true, "심층 결과", "");

        String message = client.buildSolutionMessage(CONTEXT, review, List.of(refuted, unverifiable, confirmed));

        assertThat(message)
                .contains("## 검증과 심층 분석으로 확정된 원인\n- 가설: 아키텍처 불일치\n- 심층 분석 결과: 심층 결과")
                .contains("## 반증된 가설 (원인으로 쓰지 마세요)\n- [반증됨] 의존성 없음")
                .doesNotContain("DNS 설정 오류");
    }
}

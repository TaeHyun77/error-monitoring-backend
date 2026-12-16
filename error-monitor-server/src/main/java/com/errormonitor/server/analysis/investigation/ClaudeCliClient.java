package com.errormonitor.server.analysis.investigation;

import com.errormonitor.server.analysis.CommandRunner.CommandResult;
import com.errormonitor.server.analysis.CommandRunner;
import com.errormonitor.server.analysis.properties.ClaudeCliProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

// 분석 단계(가설 생성, 가설 검증, 루트 심층 분석, 최종 분석)마다 전용 프롬프트와 출력 스키마로 claude -p를 한 번씩 실행
@Slf4j
@Component
public class ClaudeCliClient {
    private static final String EFFORT = "high";
    private static final String ALLOWED_TOOLS = "Read,Grep,Glob";
    private static final int MAX_ERROR_LENGTH = 500;

    private final ClaudeCliProperties properties;
    private final CommandRunner commandRunner;
    private final ObjectMapper objectMapper;
    private final Step generationStep;
    private final Step verificationStep;
    private final Step reviewStep;
    private final Step solutionStep;

    public ClaudeCliClient(
            ClaudeCliProperties properties,
            CommandRunner commandRunner,
            ObjectMapper objectMapper
    ) throws IOException {
        this.properties = properties;
        this.commandRunner = commandRunner;
        this.objectMapper = objectMapper;
        this.generationStep = loadStep("가설 생성", "hypothesis-generation");
        this.verificationStep = loadStep("가설 검증", "hypothesis-verification");
        this.reviewStep = loadStep("루트 심층 분석", "root-cause-review");
        this.solutionStep = loadStep("최종 분석", "error-analysis");
    }

    // 이전 라운드의 판정과 심층 분석 결과를 함께 넘겨, 원인으로 확정되지 않은 가설을 다시 내지 않게 한다
    public List<Hypothesis> generateHypotheses(Path repoDir, ErrorContext context, int round,
                                               List<HypothesisVerification> previousRounds,
                                               List<RootCauseReview> previousReviews,
                                               ClaudeUsageRecorder usage) {
        JsonNode output = call(generationStep, round, repoDir,
                buildGenerationMessage(context, previousRounds, previousReviews), usage);
        return objectMapper.convertValue(output.path("hypotheses"), new TypeReference<List<Hypothesis>>() {
        });
    }

    public VerificationResult verifyHypothesis(Path repoDir, ErrorContext context, int round, Hypothesis hypothesis,
                                               ClaudeUsageRecorder usage) {
        JsonNode output = call(verificationStep, round, repoDir, buildVerificationMessage(context, hypothesis), usage);
        return new VerificationResult(
                Verdict.valueOf(output.path("verdict").asText()),
                output.path("evidence").asText(),
                output.path("reasoning").asText()
        );
    }

    // roundResults에 확인된 가설이 하나 이상 있을 때만 호출
    public RootCauseReview reviewRootCause(Path repoDir, ErrorContext context, int round,
                                           List<HypothesisVerification> roundResults, ClaudeUsageRecorder usage) {
        List<HypothesisVerification> confirmed = roundResults.stream()
                .filter(HypothesisVerification::isConfirmed)
                .toList();
        JsonNode output = call(reviewStep, round, repoDir, buildReviewMessage(context, roundResults, confirmed), usage);

        int selected = output.path("selectedHypothesis").asInt();
        if (selected < 1 || selected > confirmed.size()) {
            throw new IllegalStateException(
                    "루트 심층 분석이 없는 가설 번호를 골랐습니다: " + selected + " (확인된 가설 " + confirmed.size() + "개)");
        }
        return new RootCauseReview(round, confirmed.get(selected - 1).getHypothesis(),
                output.path("consistent").asBoolean(),
                output.path("finding").asText(),
                output.path("mismatchReason").asText());
    }

    // 심층 분석이 일치 판정을 낸 원인으로만 해결책을 작성
    public JsonNode writeSolution(Path repoDir, ErrorContext context, RootCauseReview confirmedCause,
                                  List<HypothesisVerification> results, ClaudeUsageRecorder usage) {
        return call(solutionStep, confirmedCause.getRound(), repoDir,
                buildSolutionMessage(context, confirmedCause, results), usage);
    }

    // 실패한 호출도 한도를 쓰므로 성공 여부와 관계없이 호출마다 한 번 기록
    private JsonNode call(Step step, int round, Path repoDir, String userMessage, ClaudeUsageRecorder usage) {
        long startedAt = System.nanoTime();
        JsonNode output = null;
        boolean succeeded = false;
        try {
            CommandResult result = commandRunner.run(
                    buildCommand(step),
                    repoDir,
                    Map.of(),
                    userMessage,
                    Duration.ofSeconds(properties.getTimeoutSeconds())
            );
            output = readOutput(result);
            JsonNode structured = structuredOutput(step, output);
            succeeded = true;
            return structured;
        } finally {
            recordUsage(step, round, output, succeeded, Duration.ofNanos(System.nanoTime() - startedAt), usage);
        }
    }

    private List<String> buildCommand(Step step) {
        return List.of(
                properties.getCommand(), "-p",
                "--output-format", "json",
                "--model", properties.getModel(),
                "--effort", EFFORT,
                // 서버 사용자의 CLAUDE.md·훅·플러그인·MCP와, clone한 저장소의 .claude 설정을 모두 무시
                "--safe-mode",
                "--restricted",
                "--strict-mcp-config",
                // 코드 실행·파일 수정·웹 도구 없이 읽기 도구만 주고, 파일 접근은 작업 디렉터리(clone 경로) 안으로 제한됨
                "--tools", ALLOWED_TOOLS,
                // 승인이 필요한 동작은 묻지 않고 거부 (비대화형 실행이므로 대기하지 않도록)
                "--permission-prompts", "none",
                "--disable-slash-commands",
                "--system-prompt", step.getSystemPrompt(),
                "--json-schema", step.getOutputSchema()
        );
    }

    private JsonNode readOutput(CommandResult result) {
        if (result.getStdout().isBlank()) {
            throw new IllegalStateException(
                    "Claude CLI 실행 실패 (exit " + result.getExitCode() + "): " + abbreviate(result.getStderr().trim()));
        }

        try {
            return objectMapper.readTree(result.getStdout());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Claude CLI 출력을 JSON으로 파싱할 수 없습니다: " + abbreviate(result.getStdout()), e);
        }
    }

    private JsonNode structuredOutput(Step step, JsonNode output) {
        String subtype = output.path("subtype").asText();
        if (output.path("is_error").asBoolean() || !"success".equals(subtype)) {
            throw new IllegalStateException(
                    "Claude " + step.getName() + " 실패 (" + subtype + "): "
                            + abbreviate(output.path("result").asText()));
        }

        JsonNode structured = output.path("structured_output");
        if (!structured.isObject()) {
            throw new IllegalStateException("Claude " + step.getName() + " 응답에 structured_output이 없습니다.");
        }
        return structured;
    }

    // 토큰은 모델별 누적값인 modelUsage를 합산 (최상위 usage는 마지막 턴의 값만 담길 수 있음)
    // output이 null이면 결과 JSON을 받지 못한 호출이라 사용량을 알 수 없음
    private void recordUsage(Step step, int round, JsonNode output, boolean succeeded, Duration elapsed,
                             ClaudeUsageRecorder usage) {
        JsonNode modelUsage = output != null ? output.path("modelUsage") : MissingNode.getInstance();
        ClaudeCallUsage call = ClaudeCallUsage.builder()
                .step(step.getName())
                .round(round)
                .model(properties.getModel())
                .succeeded(succeeded)
                .usageKnown(modelUsage.isObject() && !modelUsage.isEmpty())
                .inputTokens(sumModelUsage(modelUsage, "inputTokens"))
                .cacheReadInputTokens(sumModelUsage(modelUsage, "cacheReadInputTokens"))
                .cacheCreationInputTokens(sumModelUsage(modelUsage, "cacheCreationInputTokens"))
                .outputTokens(sumModelUsage(modelUsage, "outputTokens"))
                .costUsd(output != null ? output.path("total_cost_usd").asDouble() : 0)
                .durationMs(elapsed.toMillis())
                .turns(output != null ? output.path("num_turns").asInt() : 0)
                .build();
        usage.record(call);

        log.info("[Claude] {} {} - analysisId: {}, round: {}, inputTokens: {}, cacheReadTokens: {}, "
                        + "cacheCreationTokens: {}, outputTokens: {}, costUsd: {}, durationMs: {}, turns: {}, "
                        + "sessionId: {}, permissionDenials: {}",
                step.getName(), succeeded ? "완료" : (output != null ? "오류 응답" : "응답 없음"),
                usage.getAnalysisId(), round,
                call.getInputTokens(), call.getCacheReadInputTokens(), call.getCacheCreationInputTokens(),
                call.getOutputTokens(), call.getCostUsd(), call.getDurationMs(), call.getTurns(),
                output != null ? output.path("session_id").asText() : null,
                output != null ? output.path("permission_denials").size() : 0);
    }

    // 보조 모델을 함께 쓰면 모델별로 나뉘어 오므로 모두 더함
    private long sumModelUsage(JsonNode modelUsage, String field) {
        long sum = 0;
        for (JsonNode perModel : modelUsage) {
            sum += perModel.path(field).asLong();
        }
        return sum;
    }

    String buildGenerationMessage(ErrorContext context, List<HypothesisVerification> previousRounds,
                                  List<RootCauseReview> previousReviews) {
        StringBuilder sb = new StringBuilder("다음 에러의 원인 가설을 세워주세요.\n\n");
        appendErrorContext(sb, context);
        if (!previousRounds.isEmpty()) {
            sb.append("\n## 이전 라운드에서 검증한 가설 (원인으로 확정되지 않았습니다. 같은 원인을 다시 내지 마세요)\n");
            previousRounds.forEach(verification -> appendVerification(sb, verification));
        }
        if (!previousReviews.isEmpty()) {
            sb.append("\n## 검증자가 확인했지만 루트 심층 분석에서 부적합 판정된 가설\n");
            previousReviews.forEach(review -> {
                sb.append("- ").append(review.getSelected().getStatement()).append("\n");
                sb.append("  - 부적합 이유: ").append(review.getMismatchReason()).append("\n");
                sb.append("  - 심층 분석에서 확인한 내용: ").append(review.getFinding()).append("\n");
            });
        }
        sb.append("\n스택 트레이스에 나온 프로젝트 클래스나 관련 설정을 Glob, Grep, Read로 확인한 뒤 가설을 세워주세요.");
        return sb.toString();
    }

    String buildVerificationMessage(ErrorContext context, Hypothesis hypothesis) {
        StringBuilder sb = new StringBuilder("다음 에러의 원인 가설 하나를 검증해주세요.\n\n");
        appendErrorContext(sb, context);
        sb.append("\n## 검증할 가설\n");
        sb.append("- **가설**: ").append(hypothesis.getStatement()).append("\n");
        sb.append("- **맞다면 확인되어야 할 것**: ").append(hypothesis.getExpectedEvidence()).append("\n");
        sb.append("- **틀렸다면 보일 것**: ").append(hypothesis.getRefutingEvidence()).append("\n");
        sb.append("\n반증하는 증거부터 입력과 저장소에서 직접 확인한 뒤 판정해주세요.");
        return sb.toString();
    }

    String buildReviewMessage(ErrorContext context, List<HypothesisVerification> roundResults,
                              List<HypothesisVerification> confirmed) {
        StringBuilder sb = new StringBuilder("다음 에러에 대한 가설 검증 결과를 종합하고, 하나를 골라 심층 분석해주세요.\n\n");
        appendErrorContext(sb, context);
        sb.append("\n## 검증자가 확인한 가설 (selectedHypothesis는 이 목록의 번호)\n");
        for (int i = 0; i < confirmed.size(); i++) {
            HypothesisVerification verification = confirmed.get(i);
            sb.append(i + 1).append(". ").append(verification.getHypothesis().getStatement()).append("\n");
            sb.append("   - 검증 근거: ").append(verification.getResult().getEvidence()).append("\n");
            sb.append("   - 검증 판단: ").append(verification.getResult().getReasoning()).append("\n");
        }
        List<HypothesisVerification> others = roundResults.stream()
                .filter(verification -> !verification.isConfirmed())
                .toList();
        if (!others.isEmpty()) {
            sb.append("\n## 같은 라운드에서 확인되지 않은 가설 (참고)\n");
            others.forEach(verification -> appendVerification(sb, verification));
        }
        sb.append("\n고른 가설을 전제로 두지 말고, 에러 지점부터 원인까지 코드와 설정을 직접 읽어 확인한 뒤 판정해주세요.");
        return sb.toString();
    }

    String buildSolutionMessage(ErrorContext context, RootCauseReview confirmedCause,
                                List<HypothesisVerification> results) {
        StringBuilder sb = new StringBuilder("다음 에러를 분석해주세요.\n\n");
        appendErrorContext(sb, context);
        sb.append("\n## 검증과 심층 분석으로 확정된 원인\n");
        sb.append("- 가설: ").append(confirmedCause.getSelected().getStatement()).append("\n");
        sb.append("- 심층 분석 결과: ").append(confirmedCause.getFinding()).append("\n");
        List<HypothesisVerification> refuted = results.stream()
                .filter(verification -> verification.getResult().getVerdict() == Verdict.REFUTED)
                .toList();
        if (!refuted.isEmpty()) {
            sb.append("\n## 반증된 가설 (원인으로 쓰지 마세요)\n");
            refuted.forEach(verification -> appendVerification(sb, verification));
        }
        sb.append("\n확정된 원인의 근거 파일을 Read로 확인한 뒤 rootCause와 해결책을 작성해주세요.");
        return sb.toString();
    }

    // 모든 단계가 같은 입력을 보도록 에러 정보, 스택, 같은 요청의 로그, 저장소 안내를 한곳에서 만듦
    void appendErrorContext(StringBuilder sb, ErrorContext context) {
        sb.append("## 에러 정보\n");
        appendItem(sb, "서비스", context.getService());
        appendItem(sb, "로그 레벨", context.getLevel());
        appendItem(sb, "로거", context.getLoggerName());
        sb.append("- **예외 타입**: ")
                .append(context.getExceptionType() != null ? context.getExceptionType() : "없음 (예외 없이 남긴 로그)")
                .append("\n");
        sb.append("- **메시지**: ").append(context.getMessage() != null ? context.getMessage() : "없음").append("\n");
        appendItem(sb, "에러 코드", context.getErrorCode());
        if (context.getRequestUri() != null) {
            String method = context.getRequestMethod() != null ? context.getRequestMethod() + " " : "";
            sb.append("- **요청**: ").append(method).append(context.getRequestUri()).append("\n");
        }
        appendItem(sb, "발생 클래스", context.getSourceClass());

        if (context.getStackTrace() != null && !context.getStackTrace().isBlank()) {
            sb.append("\n## 스택 트레이스\n```\n").append(context.getStackTrace()).append("\n```\n");
        }

        if (context.getRelatedLogs() != null && !context.getRelatedLogs().isEmpty()) {
            sb.append("\n## 같은 요청(requestId=").append(context.getRequestId())
                    .append(")에서 남은 WARN/ERROR 로그 (시간순, 이 에러 로그 자체는 제외)\n```\n");
            context.getRelatedLogs().forEach(line -> sb.append(line).append("\n"));
            sb.append("```\n");
            sb.append("이 에러보다 먼저 남은 로그(같은 서비스의 직전 실패나 하위 서비스의 실패)가 실제 원인일 수 있습니다.\n");
        }

        sb.append("\n현재 작업 디렉터리는 이 에러가 발생한 프로젝트의 GitHub 저장소(기본 브랜치 최신 커밋)를 clone한 것입니다.\n");
        if (context.getService() != null && !context.getService().isBlank()) {
            sb.append("여러 서비스가 모인 저장소이며, 서비스 이름은 모듈 디렉터리 이름과 같습니다 (예: ")
                    .append(context.getService()).append("/).\n");
        }
    }

    private void appendVerification(StringBuilder sb, HypothesisVerification verification) {
        sb.append("- [").append(verification.getResult().getVerdict().getLabel()).append("] ")
                .append(verification.getHypothesis().getStatement()).append("\n");
        sb.append("  - 근거: ").append(verification.getResult().getEvidence()).append("\n");
    }

    private void appendItem(StringBuilder sb, String label, String value) {
        if (value != null && !value.isBlank()) {
            sb.append("- **").append(label).append("**: ").append(value).append("\n");
        }
    }

    private String abbreviate(String text) {
        return text.length() > MAX_ERROR_LENGTH ? text.substring(0, MAX_ERROR_LENGTH) + "..." : text;
    }

    private Step loadStep(String name, String promptName) throws IOException {
        String systemPrompt = new ClassPathResource("prompts/" + promptName + "-system.txt")
                .getContentAsString(StandardCharsets.UTF_8);
        String rawSchema = new ClassPathResource("prompts/" + promptName + "-schema.json")
                .getContentAsString(StandardCharsets.UTF_8);
        String outputSchema = objectMapper.readTree(rawSchema).toString();
        return new Step(name, systemPrompt, outputSchema);
    }

    @Getter
    @RequiredArgsConstructor
    private static class Step {
        private final String name;
        private final String systemPrompt;
        private final String outputSchema;
    }
}

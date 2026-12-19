package com.errormonitor.server.analysis.investigation;

import com.errormonitor.server.analysis.command.CommandRunner.CommandResult;
import com.errormonitor.server.analysis.command.CommandRunner;
import com.errormonitor.server.analysis.context.ErrorContext;
import com.errormonitor.server.analysis.properties.ClaudeCliProperties;
import com.errormonitor.server.analysis.usage.ClaudeCallUsage;
import com.errormonitor.server.analysis.usage.ClaudeUsageRecorder;
import com.fasterxml.jackson.core.JsonProcessingException;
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

// 에러 분석용 시스템 프롬프트와 출력 스키마로 claude -p를 실행하고, 호출마다 사용량을 기록
@Slf4j
@Component
public class ClaudeCliClient {
    private static final String EFFORT = "high";
    private static final String ALLOWED_TOOLS = "Read,Grep,Glob";
    private static final int MAX_ERROR_LENGTH = 500;

    private final ClaudeCliProperties properties;
    private final CommandRunner commandRunner;
    private final ObjectMapper objectMapper;
    private final Step analysisStep;

    public ClaudeCliClient(
            ClaudeCliProperties properties,
            CommandRunner commandRunner,
            ObjectMapper objectMapper
    ) throws IOException {
        this.properties = properties;
        this.commandRunner = commandRunner;
        this.objectMapper = objectMapper;
        this.analysisStep = loadStep("원인 분석", "error-analysis");
    }

    // 저장소를 읽을 수 있는 claude에게 에러 정보를 넘겨 원인과 해결책을 한 번에 받음
    public JsonNode analyze(Path repoDir, ErrorContext context, ClaudeUsageRecorder usage) {
        return call(analysisStep, repoDir, InvestigationPrompts.buildAnalysisMessage(context), usage);
    }

    // 실패한 호출도 한도를 쓰므로 성공 여부와 관계없이 호출마다 한 번 기록
    private JsonNode call(Step step, Path repoDir, String userMessage, ClaudeUsageRecorder usage) {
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
            recordUsage(step, output, succeeded, Duration.ofNanos(System.nanoTime() - startedAt), usage);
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
    private void recordUsage(Step step, JsonNode output, boolean succeeded, Duration elapsed,
                             ClaudeUsageRecorder usage) {
        JsonNode modelUsage = output != null ? output.path("modelUsage") : MissingNode.getInstance();
        ClaudeCallUsage call = ClaudeCallUsage.builder()
                .step(step.getName())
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

        log.info("[Claude] {} {} - analysisId: {}, inputTokens: {}, cacheReadTokens: {}, "
                        + "cacheCreationTokens: {}, outputTokens: {}, costUsd: {}, durationMs: {}, turns: {}, "
                        + "sessionId: {}, permissionDenials: {}",
                step.getName(), succeeded ? "완료" : (output != null ? "오류 응답" : "응답 없음"),
                usage.getAnalysisId(),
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

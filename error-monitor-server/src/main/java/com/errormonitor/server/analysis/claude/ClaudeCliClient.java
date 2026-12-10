package com.errormonitor.server.analysis.claude;

import com.errormonitor.server.analysis.CommandRunner;
import com.errormonitor.server.analysis.CommandRunner.CommandResult;
import com.errormonitor.server.analysis.properties.ClaudeCliProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

@Slf4j
@Component
public class ClaudeCliClient {
    private static final String EFFORT = "high";
    private static final String ALLOWED_TOOLS = "Read,Grep,Glob";
    private static final int MAX_ERROR_LENGTH = 500;

    private final ClaudeCliProperties properties;
    private final CommandRunner commandRunner;
    private final ObjectMapper objectMapper;
    private final String systemPrompt;
    private final String outputSchema;

    public ClaudeCliClient(
            ClaudeCliProperties properties,
            CommandRunner commandRunner,
            ObjectMapper objectMapper
    ) throws IOException {
        this.properties = properties;
        this.commandRunner = commandRunner;
        this.objectMapper = objectMapper;
        this.systemPrompt = new ClassPathResource("prompts/error-analysis-system.txt")
                .getContentAsString(StandardCharsets.UTF_8);
        this.outputSchema = objectMapper.readTree(
                new ClassPathResource("prompts/error-analysis-schema.json").getContentAsString(StandardCharsets.UTF_8)
        ).toString();
    }

    public JsonNode analyze(Path repoDir, AnalysisRequest request) {
        CommandResult result = commandRunner.run(
                buildCommand(),
                repoDir,
                Map.of(),
                buildUserMessage(request),
                Duration.ofSeconds(properties.getTimeoutSeconds())
        );
        return parseStructuredOutput(result);
    }

    private List<String> buildCommand() {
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
                "--no-session-persistence",
                "--disable-slash-commands",
                "--system-prompt", systemPrompt,
                "--json-schema", outputSchema
        );
    }

    private JsonNode parseStructuredOutput(CommandResult result) {
        if (result.stdout().isBlank()) {
            throw new IllegalStateException(
                    "Claude CLI 실행 실패 (exit " + result.exitCode() + "): " + abbreviate(result.stderr().trim()));
        }

        JsonNode output;
        try {
            output = objectMapper.readTree(result.stdout());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Claude CLI 출력을 JSON으로 파싱할 수 없습니다: " + abbreviate(result.stdout()), e);
        }

        String subtype = output.path("subtype").asText();
        if (output.path("is_error").asBoolean() || !"success".equals(subtype)) {
            throw new IllegalStateException(
                    "Claude 분석 실패 (" + subtype + "): " + abbreviate(output.path("result").asText()));
        }

        JsonNode structured = output.path("structured_output");
        if (!structured.isObject()) {
            throw new IllegalStateException("Claude 응답에 structured_output이 없습니다.");
        }

        log.info("[Claude] 분석 응답 수신 - turns: {}, durationMs: {}, permissionDenials: {}",
                output.path("num_turns").asInt(),
                output.path("duration_ms").asLong(),
                output.path("permission_denials").size());
        return structured;
    }

    private String buildUserMessage(AnalysisRequest request) {
        StringBuilder sb = new StringBuilder();
        sb.append("다음 에러를 분석해주세요.\n\n");
        sb.append("## 에러 정보\n");
        appendItem(sb, "서비스", request.service());
        sb.append("- **예외 타입**: ").append(request.exceptionType()).append("\n");
        sb.append("- **메시지**: ").append(request.message() != null ? request.message() : "없음").append("\n");
        appendItem(sb, "에러 코드", request.errorCode());
        if (request.requestUri() != null) {
            String method = request.requestMethod() != null ? request.requestMethod() + " " : "";
            sb.append("- **요청**: ").append(method).append(request.requestUri()).append("\n");
        }
        appendItem(sb, "발생 클래스", request.sourceClass());

        if (request.stackTrace() != null && !request.stackTrace().isBlank()) {
            sb.append("\n## 스택 트레이스\n```\n").append(request.stackTrace()).append("\n```\n");
        }

        if (request.relatedLogs() != null && !request.relatedLogs().isEmpty()) {
            sb.append("\n## 같은 요청(requestId=").append(request.requestId())
                    .append(")에서 다른 서비스가 남긴 WARN/ERROR 로그 (시간순)\n```\n");
            request.relatedLogs().forEach(line -> sb.append(line).append("\n"));
            sb.append("```\n");
            sb.append("에러가 난 서비스보다 먼저 실패한 하위 서비스가 있다면 그쪽이 실제 원인일 수 있습니다.\n");
        }

        sb.append("\n현재 작업 디렉터리는 이 에러가 발생한 프로젝트의 GitHub 저장소(기본 브랜치 최신 커밋)를 clone한 것입니다.\n");
        if (request.service() != null && !request.service().isBlank()) {
            sb.append("여러 서비스가 모인 저장소이며, 서비스 이름은 모듈 디렉터리 이름과 같습니다 (예: ")
                    .append(request.service()).append("/).\n");
        }
        sb.append("스택 트레이스에 나온 프로젝트 클래스의 파일을 Glob이나 Grep으로 찾고(예: **/UserService.java, **/UserService.kt), ");
        sb.append("Read로 실제 코드를 확인한 뒤 분석해주세요.");
        return sb.toString();
    }

    private void appendItem(StringBuilder sb, String label, String value) {
        if (value != null && !value.isBlank()) {
            sb.append("- **").append(label).append("**: ").append(value).append("\n");
        }
    }

    private String abbreviate(String text) {
        return text.length() > MAX_ERROR_LENGTH ? text.substring(0, MAX_ERROR_LENGTH) + "..." : text;
    }
}

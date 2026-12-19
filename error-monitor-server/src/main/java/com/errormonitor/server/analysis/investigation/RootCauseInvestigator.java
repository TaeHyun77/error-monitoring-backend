package com.errormonitor.server.analysis.investigation;

import com.errormonitor.server.analysis.context.ErrorContext;
import com.errormonitor.server.analysis.usage.ClaudeUsageRecorder;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.nio.file.Path;

// 저장소를 읽을 수 있는 claude 한 번 호출로 원인과 해결책을 받아 저장·알림에 쓸 값으로 바꿈
// 원인 후보를 여러 단계로 독립 검증하는 구조도 평가했으나(케이스 33건) 정확도가 같거나 낮고 비용이 약 7배라 쓰지 않음
@RequiredArgsConstructor
@Component
public class RootCauseInvestigator {
    private final ClaudeCliClient claudeCliClient;

    // 실패로 끝나도 호출 사용량이 남도록, 사용량은 반환값이 아닌 usage에 기록됨
    public InvestigationResult investigate(Path repoDir, ErrorContext context, ClaudeUsageRecorder usage) {
        JsonNode output = claudeCliClient.analyze(repoDir, context, usage);
        JsonNode solutions = output.path("solutions");
        return new InvestigationResult(output.path("rootCause").asText(), solutions.toString(),
                recommendedTitle(solutions));
    }

    private String recommendedTitle(JsonNode solutions) {
        for (JsonNode solution : solutions) {
            if (solution.path("recommended").asBoolean()) {
                return solution.path("title").asText();
            }
        }
        return null;
    }

    @Getter
    @RequiredArgsConstructor
    public static class InvestigationResult {
        private final String rootCause;
        private final String solutions;
        // 결과 알림에 넣는 추천 해결책 제목
        private final String recommendedSolution;
    }
}

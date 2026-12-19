package com.errormonitor.server.analysis.usage;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

// Claude CLI 호출 한 번의 토큰과 비용. error_analyses.call_usages에 JSON으로 저장하고 상세 화면에 표시
// 이전 버전이 저장한 행에는 round 속성이 남아 있어, 모르는 속성은 무시하고 읽는다
@JsonIgnoreProperties(ignoreUnknown = true)
@Getter
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class ClaudeCallUsage {
    private String step;
    private String model;
    // structured_output까지 받은 호출
    private boolean succeeded;
    private boolean usageKnown;
    private long inputTokens;
    private long cacheReadInputTokens;
    private long cacheCreationInputTokens;
    private long outputTokens;
    private double costUsd;
    private long durationMs;
    private int turns;

    // 저장하는 값이 아니라 합산값이므로 JSON 속성이 되지 않도록 get 접두어를 붙이지 않음
    public long totalInputTokens() {
        return inputTokens + cacheReadInputTokens + cacheCreationInputTokens;
    }
}

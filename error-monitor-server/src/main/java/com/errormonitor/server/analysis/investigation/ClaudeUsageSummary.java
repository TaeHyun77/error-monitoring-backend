package com.errormonitor.server.analysis.investigation;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.List;

// 호출별 사용량의 합계. 응답이 없어 사용량을 모르는 호출은 횟수에만 들어가고 토큰과 비용 합계에서는 빠짐
@Getter
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public class ClaudeUsageSummary {
    private final int callCount;
    private final int unknownCallCount;
    // 캐시 읽기와 쓰기를 포함한 전체 입력
    private final long inputTokens;
    private final long cacheReadInputTokens;
    private final long outputTokens;
    private final double costUsd;

    public static ClaudeUsageSummary of(List<ClaudeCallUsage> calls) {
        return new ClaudeUsageSummary(
                calls.size(),
                (int) calls.stream().filter(call -> !call.isUsageKnown()).count(),
                calls.stream().mapToLong(ClaudeCallUsage::totalInputTokens).sum(),
                calls.stream().mapToLong(ClaudeCallUsage::getCacheReadInputTokens).sum(),
                calls.stream().mapToLong(ClaudeCallUsage::getOutputTokens).sum(),
                calls.stream().mapToDouble(ClaudeCallUsage::getCostUsd).sum()
        );
    }
}

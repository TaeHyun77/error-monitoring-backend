package com.errormonitor.server.analysis.investigation;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.ArrayList;
import java.util.List;

// 분석 한 건에서 실행한 Claude CLI 호출의 사용량을 모음
@RequiredArgsConstructor
public class ClaudeUsageRecorder {
    @Getter
    private final Long analysisId;
    private final List<ClaudeCallUsage> calls = new ArrayList<>();

    public synchronized void record(ClaudeCallUsage call) {
        calls.add(call);
    }

    public synchronized List<ClaudeCallUsage> getCalls() {
        return List.copyOf(calls);
    }
}

package com.errormonitor.server.analysis.investigation;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

// 루트 분석가가 확인된 가설 중 하나를 골라 직접 다시 분석한 결과. consistent가 false면 그 가설은 원인으로 확정하지 않는다
@Getter
@RequiredArgsConstructor
public class RootCauseReview {
    private final int round;
    private final Hypothesis selected;
    private final boolean consistent;
    private final String finding;
    private final String mismatchReason;
}

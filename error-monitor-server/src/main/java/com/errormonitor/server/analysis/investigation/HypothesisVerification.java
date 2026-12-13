package com.errormonitor.server.analysis.investigation;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

// round는 1부터 시작한다
@Getter
@RequiredArgsConstructor
public class HypothesisVerification {
    private final int round;
    private final Hypothesis hypothesis;
    private final VerificationResult result;

    public boolean isConfirmed() {
        return result.getVerdict() == Verdict.CONFIRMED;
    }
}

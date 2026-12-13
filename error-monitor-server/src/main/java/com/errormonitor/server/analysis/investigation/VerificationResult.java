package com.errormonitor.server.analysis.investigation;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public class VerificationResult {
    private final Verdict verdict;
    private final String evidence;
    private final String reasoning;
}

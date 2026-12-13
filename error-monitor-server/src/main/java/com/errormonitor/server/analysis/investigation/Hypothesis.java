package com.errormonitor.server.analysis.investigation;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

// 검증자가 그대로 찾아볼 수 있도록 확인 근거와 반증 근거를 함께 갖는 원인 가설
@Getter
@NoArgsConstructor
@AllArgsConstructor
public class Hypothesis {
    private String statement;
    private String expectedEvidence;
    private String refutingEvidence;
}

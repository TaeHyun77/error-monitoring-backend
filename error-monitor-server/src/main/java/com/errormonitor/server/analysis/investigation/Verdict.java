package com.errormonitor.server.analysis.investigation;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum Verdict {
    CONFIRMED("확인됨"),
    REFUTED("반증됨"),
    // 저장소와 입력만으로 판단할 수 없는 경우. 확인된 것으로 취급하지 않는다
    UNVERIFIABLE("확인 불가");

    private final String label;
}

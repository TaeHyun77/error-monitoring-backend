package com.errormonitor.server.notification;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum AlertType {
    NEW("새 에러 발생"),
    // 해결됨으로 표시한 그룹에 다시 들어온 에러
    REGRESSED("해결된 에러 재발"),
    // 열린 그룹에서 쿨다운이 지난 뒤에도 계속 들어오는 에러
    ONGOING("에러 계속 발생");

    private final String title;
}

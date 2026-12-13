package com.errormonitor.server.exception;

import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public enum ErrorCode {

    // NOT_FOUND
    ERROR_EVENT_NOT_FOUND("에러 이벤트를 찾을 수 없습니다"),
    ERROR_GROUP_NOT_FOUND("에러 그룹을 찾을 수 없습니다"),

    // BAD_REQUEST
    INVALID_GROUP_STATUS("변경할 그룹 상태를 입력해주세요"),

    // ANALYSIS
    ANALYSIS_IN_PROGRESS("이미 분석이 진행 중입니다");

    private final String message;
}

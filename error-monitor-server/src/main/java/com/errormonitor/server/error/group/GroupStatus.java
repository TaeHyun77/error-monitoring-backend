package com.errormonitor.server.error.group;

// 그룹의 알림 상태. RESOLVED 그룹에 새 에러가 들어오면 재발로 보고 OPEN으로 되돌린다
public enum GroupStatus {
    OPEN,
    RESOLVED,
    // 원인을 알고 있어 알림만 시끄러운 그룹. 이벤트는 계속 저장한다
    IGNORED
}

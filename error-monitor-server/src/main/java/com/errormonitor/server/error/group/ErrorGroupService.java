package com.errormonitor.server.error.group;

import com.errormonitor.server.error.group.dto.ErrorGroupResDto;
import com.errormonitor.server.error.group.repository.ErrorGroupRepository;
import com.errormonitor.server.exception.ErrorCode;
import com.errormonitor.server.exception.MonitorException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@RequiredArgsConstructor
@Service
public class ErrorGroupService {
    private final ErrorGroupRepository errorGroupRepository;

    // RESOLVED로 바꾸면 다음 에러부터 재발 알림과 재분석 대상이 되고, IGNORED로 바꾸면 알림을 끈다
    @Transactional
    public ErrorGroupResDto changeStatus(Long groupId, GroupStatus status) {
        if (status == null) {
            throw new MonitorException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_GROUP_STATUS);
        }
        ErrorGroup group = errorGroupRepository.findById(groupId)
                .orElseThrow(() -> new MonitorException(HttpStatus.NOT_FOUND, ErrorCode.ERROR_GROUP_NOT_FOUND));

        GroupStatus before = group.getStatus();
        group.changeStatus(status);
        log.info("[에러 그룹] 상태 변경 groupId={}, {} -> {}", groupId, before, status);
        return ErrorGroupResDto.from(group);
    }
}

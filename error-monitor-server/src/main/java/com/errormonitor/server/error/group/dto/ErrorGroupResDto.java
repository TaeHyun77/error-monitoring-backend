package com.errormonitor.server.error.group.dto;

import com.errormonitor.server.error.group.ErrorGroup;
import com.errormonitor.server.error.group.GroupStatus;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.time.LocalDateTime;

@Getter
@RequiredArgsConstructor
public class ErrorGroupResDto {
    private final Long id;
    private final String service;
    private final String exceptionType;
    private final String sourceClass;
    private final String sourceMethod;
    private final GroupStatus status;
    private final LocalDateTime firstSeenAt;
    private final LocalDateTime lastNotifiedAt;

    public static ErrorGroupResDto from(ErrorGroup group) {
        return new ErrorGroupResDto(group.getId(), group.getService(), group.getExceptionType(),
                group.getSourceClass(), group.getSourceMethod(), group.getStatus(),
                group.getFirstSeenAt(), group.getLastNotifiedAt());
    }
}

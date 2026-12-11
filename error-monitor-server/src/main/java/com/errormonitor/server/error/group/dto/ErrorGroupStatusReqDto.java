package com.errormonitor.server.error.group.dto;

import com.errormonitor.server.error.group.GroupStatus;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@NoArgsConstructor
public class ErrorGroupStatusReqDto {
    private GroupStatus status;
}

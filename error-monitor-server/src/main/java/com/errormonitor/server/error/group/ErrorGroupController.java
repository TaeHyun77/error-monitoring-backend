package com.errormonitor.server.error.group;

import com.errormonitor.server.error.group.dto.ErrorGroupResDto;
import com.errormonitor.server.error.group.dto.ErrorGroupStatusReqDto;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RequiredArgsConstructor
@RestController
@RequestMapping("/api/error-groups")
public class ErrorGroupController {
    private final ErrorGroupService errorGroupService;

    @PatchMapping("/{groupId}/status")
    public ErrorGroupResDto changeStatus(@PathVariable Long groupId, @RequestBody ErrorGroupStatusReqDto reqDto) {
        return errorGroupService.changeStatus(groupId, reqDto.getStatus());
    }
}

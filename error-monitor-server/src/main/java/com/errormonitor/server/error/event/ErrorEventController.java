package com.errormonitor.server.error.event;

import com.errormonitor.server.error.event.dto.ErrorEventResDto;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RequiredArgsConstructor
@RestController
@RequestMapping("/api")
public class ErrorEventController {
    private final ErrorEventService errorEventService;

    @GetMapping("/projects/{projectId}/error-events")
    public List<ErrorEventResDto> getEvents(@PathVariable String projectId) {
        return errorEventService.getEvents(projectId);
    }

    @GetMapping("/error-events/{eventId}")
    public ErrorEventResDto getEvent(@PathVariable Long eventId) {
        return errorEventService.getEvent(eventId);
    }
}

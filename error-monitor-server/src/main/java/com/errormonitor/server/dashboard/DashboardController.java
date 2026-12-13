package com.errormonitor.server.dashboard;

import com.errormonitor.server.analysis.ErrorAnalysisService;
import com.errormonitor.server.error.event.ErrorEventService;
import com.errormonitor.server.project.ProjectProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

@RequiredArgsConstructor
@Controller
public class DashboardController {

    private final ProjectProperties projectProperties;
    private final ErrorEventService errorEventService;
    private final ErrorAnalysisService errorAnalysisService;

    @GetMapping("/")
    public String dashboard(Model model) {
        model.addAttribute("projects", projectProperties.getProjects());
        return "dashboard";
    }

    @GetMapping("/dashboard/{projectId}")
    public String errorEvents(@PathVariable String projectId, Model model) {
        model.addAttribute("projectId", projectId);
        model.addAttribute("events", errorEventService.getEvents(projectId));
        return "error-events";
    }

    @GetMapping("/dashboard/events/{eventId}")
    public String errorEventDetail(@PathVariable Long eventId, Model model) {
        model.addAttribute("event", errorEventService.getEvent(eventId));
        model.addAttribute("analysis", errorAnalysisService.getAnalysis(eventId));
        return "error-event-detail";
    }

    @PostMapping("/dashboard/events/{eventId}/analyze")
    public String analyzeEvent(@PathVariable Long eventId) {
        errorAnalysisService.requestAnalysis(eventId);
        return "redirect:/dashboard/events/" + eventId;
    }
}

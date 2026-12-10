package com.errormonitor.server.project;

import com.errormonitor.server.exception.ErrorCode;
import com.errormonitor.server.exception.MonitorException;
import com.errormonitor.server.project.dto.ProjectReqDto;
import com.errormonitor.server.project.dto.ProjectResDto;
import com.errormonitor.server.project.repository.ProjectRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@RequiredArgsConstructor
@Service
public class ProjectService {
    private final ProjectRepository projectRepository;

    @Transactional
    public ProjectResDto createProject(ProjectReqDto reqDto) {
        if (projectRepository.existsByProjectId(reqDto.getProjectId())) {
            throw new MonitorException(HttpStatus.CONFLICT, ErrorCode.DUPLICATE_PROJECT_ID);
        }

        Project project = Project.builder()
                .projectId(reqDto.getProjectId())
                .apiKey(newApiKey())
                .name(reqDto.getName())
                .description(reqDto.getDescription())
                .build();

        return ProjectResDto.from(projectRepository.save(project));
    }

    // 수집 대상 프로젝트를 등록하고, 분석할 저장소를 설정값으로 맞춘다
    @Transactional
    public void registerProject(String projectId, String githubRepo) {
        Project project = projectRepository.findByProjectId(projectId)
                .orElseGet(() -> projectRepository.save(Project.builder()
                        .projectId(projectId)
                        .apiKey(newApiKey())
                        .name(projectId)
                        .build()));
        project.updateGithubRepo(githubRepo);
    }

    @Transactional
    public List<ProjectResDto> getProjects() {
        return projectRepository.findAll().stream()
                .map(ProjectResDto::from)
                .toList();
    }

    private String newApiKey() {
        return "proj_" + UUID.randomUUID().toString().replace("-", "");
    }
}

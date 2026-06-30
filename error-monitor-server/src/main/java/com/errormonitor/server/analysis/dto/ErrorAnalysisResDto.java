package com.errormonitor.server.analysis.dto;

import com.errormonitor.server.analysis.AnalysisStatus;
import com.errormonitor.server.analysis.ErrorAnalysis;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

@Slf4j
@Getter
@Builder
@AllArgsConstructor
public class ErrorAnalysisResDto {
    private Long id;
    private Long errorGroupId;
    private AnalysisStatus status;
    private String rootCause;
    private List<AnalysisSolutionDto> solutions;
    private String errorMessage;
    private LocalDateTime completedAt;
    private LocalDateTime createdAt;

    private static final ObjectMapper mapper = new ObjectMapper();

    public static ErrorAnalysisResDto from(ErrorAnalysis analysis) {
        List<AnalysisSolutionDto> solutions = parseSolutions(analysis);

        return ErrorAnalysisResDto.builder()
                .id(analysis.getId())
                .errorGroupId(analysis.getErrorGroup().getId())
                .status(analysis.getStatus())
                .rootCause(analysis.getRootCause())
                .solutions(solutions)
                .errorMessage(analysis.getErrorMessage())
                .completedAt(analysis.getCompletedAt())
                .createdAt(analysis.getCreatedAt())
                .build();
    }

    // 해결 방법이 여러 개이고 이 중 한 가지만 추천하기에 이를 parsing 및 정렬
    private static List<AnalysisSolutionDto> parseSolutions(ErrorAnalysis analysis) {
        String rawSolutions = analysis.getSolutions();

        if (rawSolutions == null || rawSolutions.isBlank()) {
            return Collections.emptyList();
        }

        try {
            List<AnalysisSolutionDto> solutions = new ArrayList<>(
                    mapper.readValue(
                            rawSolutions,
                            new TypeReference<List<AnalysisSolutionDto>>() {} // 타입 정보 명시 및 유지
                    )
            );

            solutions.sort(Comparator.comparing(AnalysisSolutionDto::isRecommended).reversed()); // 답변 중 한가지에만 true 되어있음 (추천 해결)
            return solutions;
        } catch (Exception e) {
            log.warn("AI 분석 해결 방안 파싱 실패. analysisId={}", analysis.getId(), e);
            return Collections.emptyList();
        }
    }
}


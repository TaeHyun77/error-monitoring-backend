package com.errormonitor.server.analysis.dto;

import com.errormonitor.server.analysis.AnalysisStatus;
import com.errormonitor.server.analysis.ErrorAnalysis;
import com.errormonitor.server.analysis.investigation.ClaudeCallUsage;
import com.errormonitor.server.analysis.investigation.ClaudeUsageSummary;
import com.fasterxml.jackson.core.JsonProcessingException;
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
    private Long errorEventId;
    private AnalysisStatus status;
    private String rootCause;
    private List<AnalysisSolutionDto> solutions;
    private Boolean causeConfirmed;
    private List<AnalysisHypothesisDto> hypotheses;
    // Claude CLI 호출별 사용량과 합계. 사용량을 기록하기 전의 분석은 빈 목록
    private List<ClaudeCallUsage> calls;
    private ClaudeUsageSummary usage;
    private String errorMessage;
    private LocalDateTime completedAt;
    private LocalDateTime createdAt;

    private static final ObjectMapper mapper = new ObjectMapper();

    public static ErrorAnalysisResDto from(ErrorAnalysis analysis) {
        List<AnalysisSolutionDto> solutions = parseSolutions(analysis);
        List<ClaudeCallUsage> calls = parseCalls(analysis);

        return ErrorAnalysisResDto.builder()
                .id(analysis.getId())
                .errorEventId(analysis.getErrorEvent().getId())
                .status(analysis.getStatus())
                .rootCause(analysis.getRootCause())
                .solutions(solutions)
                .causeConfirmed(analysis.getCauseConfirmed())
                .hypotheses(parseHypotheses(analysis))
                .calls(calls)
                .usage(ClaudeUsageSummary.of(calls))
                .errorMessage(analysis.getErrorMessage())
                .completedAt(analysis.getCompletedAt())
                .createdAt(analysis.getCreatedAt())
                .build();
    }

    private static List<ClaudeCallUsage> parseCalls(ErrorAnalysis analysis) {
        String rawCalls = analysis.getCallUsages();
        if (rawCalls == null || rawCalls.isBlank()) {
            return Collections.emptyList();
        }

        try {
            return mapper.readValue(rawCalls, new TypeReference<List<ClaudeCallUsage>>() {});
        } catch (JsonProcessingException e) {
            log.warn("Claude 호출 사용량 파싱 실패. analysisId={}", analysis.getId(), e);
            return Collections.emptyList();
        }
    }

    private static List<AnalysisHypothesisDto> parseHypotheses(ErrorAnalysis analysis) {
        String rawHypotheses = analysis.getHypotheses();
        if (rawHypotheses == null || rawHypotheses.isBlank()) {
            return Collections.emptyList();
        }

        try {
            return mapper.readValue(rawHypotheses, new TypeReference<List<AnalysisHypothesisDto>>() {});
        } catch (Exception e) {
            log.warn("AI 분석 가설 파싱 실패. analysisId={}", analysis.getId(), e);
            return Collections.emptyList();
        }
    }

    // 추천 해결책(recommended=true, 하나뿐)이 맨 앞에 오도록 정렬한다
    private static List<AnalysisSolutionDto> parseSolutions(ErrorAnalysis analysis) {
        String rawSolutions = analysis.getSolutions();

        if (rawSolutions == null || rawSolutions.isBlank()) {
            return Collections.emptyList();
        }

        try {
            List<AnalysisSolutionDto> solutions = new ArrayList<>(
                    mapper.readValue(
                            rawSolutions,
                            new TypeReference<List<AnalysisSolutionDto>>() {}
                    )
            );

            solutions.sort(Comparator.comparing(AnalysisSolutionDto::isRecommended).reversed());
            return solutions;
        } catch (Exception e) {
            log.warn("AI 분석 해결 방안 파싱 실패. analysisId={}", analysis.getId(), e);
            return Collections.emptyList();
        }
    }
}


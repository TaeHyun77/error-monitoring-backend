package com.errormonitor.server.analysis;

import com.errormonitor.server.analysis.dto.ErrorAnalysisResDto;
import com.errormonitor.server.analysis.repository.ErrorAnalysisRepository;
import com.errormonitor.server.error.event.ErrorEvent;
import com.errormonitor.server.error.event.repository.ErrorEventRepository;
import com.errormonitor.server.exception.ErrorCode;
import com.errormonitor.server.exception.MonitorException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

// 분석을 PENDING으로 예약만 하고, 실행은 ErrorAnalysisExecutor가 맡는다
@RequiredArgsConstructor
@Service
public class ErrorAnalysisService {
    private final ErrorAnalysisRepository analysisRepository;
    private final ErrorEventRepository errorEventRepository;

    @Transactional
    public void requestAnalysis(Long eventId) {
        ErrorEvent event = errorEventRepository.findById(eventId)
                .orElseThrow(() -> new MonitorException(HttpStatus.NOT_FOUND, ErrorCode.ERROR_EVENT_NOT_FOUND));

        Optional<ErrorAnalysis> existing = analysisRepository.findByErrorEventId(eventId);
        if (existing.isPresent()) {
            AnalysisStatus status = existing.get().getStatus();
            if (status == AnalysisStatus.PENDING || status == AnalysisStatus.IN_PROGRESS) {
                throw new MonitorException(HttpStatus.CONFLICT, ErrorCode.ANALYSIS_IN_PROGRESS);
            }

            analysisRepository.delete(existing.get());
            analysisRepository.flush();
        }

        analysisRepository.save(ErrorAnalysis.builder()
                .errorEvent(event)
                .build());
    }

    @Transactional
    public void reserveAutoAnalysis(ErrorEvent event) {
        analysisRepository.save(ErrorAnalysis.builder()
                .errorEvent(event)
                .build());
    }

    @Transactional
    public ErrorAnalysisResDto getAnalysis(Long eventId) {
        return analysisRepository.findByErrorEventId(eventId)
                .map(ErrorAnalysisResDto::from)
                .orElse(null);
    }
}

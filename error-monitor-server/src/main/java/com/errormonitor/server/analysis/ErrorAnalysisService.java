package com.errormonitor.server.analysis;

import com.errormonitor.server.analysis.dto.ErrorAnalysisResDto;
import com.errormonitor.server.analysis.properties.AnalysisProperties;
import com.errormonitor.server.analysis.repository.ErrorAnalysisRepository;
import com.errormonitor.server.error.event.ErrorEvent;
import com.errormonitor.server.error.event.repository.ErrorEventRepository;
import com.errormonitor.server.exception.ErrorCode;
import com.errormonitor.server.exception.MonitorException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Optional;

// 분석을 PENDING으로 예약만 하고, 실행은 ErrorAnalysisExecutor가 맡는다
@Slf4j
@RequiredArgsConstructor
@Service
public class ErrorAnalysisService {
    private final ErrorAnalysisRepository analysisRepository;
    private final ErrorEventRepository errorEventRepository;
    private final AnalysisProperties properties;

    // 사람이 직접 요청한 분석이라 하루 상한을 적용하지 않는다 (상한에 걸린 건을 분석하는 수단)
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

    // 오늘 만든 분석(수동 포함)이 상한에 닿으면 건너뛴다. 재분석은 이전 행을 지우므로 횟수에 잡히지 않는다
    @Transactional
    public void reserveAutoAnalysis(ErrorEvent event) {
        long todayCount = analysisRepository.countByCreatedAtGreaterThanEqual(LocalDate.now().atStartOfDay());
        if (todayCount >= properties.getDailyLimit()) {
            log.warn("[분석] 하루 자동 분석 상한({}건)에 도달해 예약하지 않습니다 - eventId={}",
                    properties.getDailyLimit(), event.getId());
            return;
        }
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

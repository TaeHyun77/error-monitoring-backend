package com.errormonitor.server.analysis;

import com.errormonitor.server.analysis.dto.ErrorAnalysisResDto;
import com.errormonitor.server.analysis.repository.ErrorAnalysisRepository;
import com.errormonitor.server.error.event.ErrorEvent;
import com.errormonitor.server.error.event.repository.ErrorEventRepository;
import com.errormonitor.server.exception.ErrorCode;
import com.errormonitor.server.exception.MonitorException;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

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

    @Transactional(readOnly = true)
    public Optional<AnalysisTarget> findOldestPending() {
        return analysisRepository.findFirstByStatusOrderByIdAsc(AnalysisStatus.PENDING)
                .map(analysis -> new AnalysisTarget(analysis.getId(), analysis.getErrorEvent().getId()));
    }

    // PENDING일 때만 IN_PROGRESS로 바꿈
    @Transactional
    public boolean claim(Long analysisId) {
        return analysisRepository.updateStatusIf(analysisId, AnalysisStatus.PENDING,
                AnalysisStatus.IN_PROGRESS, LocalDateTime.now()) == 1;
    }

    @Transactional
    public void complete(Long analysisId, String rootCause, String solutions, boolean causeConfirmed,
                         String hypotheses, String callUsages) {
        analysisRepository.findById(analysisId).orElseThrow()
                .completeAnalysis(rootCause, solutions, causeConfirmed, hypotheses, callUsages);
    }

    // 실패 기록 중에 다시 예외가 나면 원래 실패 원인이 가려지므로, 분석이 그 사이 지워졌으면 조용히 넘어감
    @Transactional
    public void fail(Long analysisId, String reason, String callUsages) {
        analysisRepository.findById(analysisId).ifPresent(analysis -> analysis.failAnalysis(reason, callUsages));
    }

    // 분석 중 서버가 내려가 IN_PROGRESS로 남은 건은 재요청이 막히므로 실패로 정리
    // 호출 사용량은 메모리에만 있었으므로 함께 사라져 남기지 않음
    @Transactional
    public void failInterrupted() {
        analysisRepository.findByStatus(AnalysisStatus.IN_PROGRESS)
                .forEach(analysis -> analysis.failAnalysis("서버 재시작으로 분석이 중단되었습니다.", null));
    }

    @Getter
    @RequiredArgsConstructor
    public static class AnalysisTarget {
        private final Long analysisId;
        private final Long eventId;
    }
}

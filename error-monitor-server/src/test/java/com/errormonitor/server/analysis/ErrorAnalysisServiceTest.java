package com.errormonitor.server.analysis;

import com.errormonitor.server.analysis.ErrorAnalysisService.AnalysisTarget;
import com.errormonitor.server.analysis.repository.ErrorAnalysisRepository;
import com.errormonitor.server.error.event.ErrorEvent;
import com.errormonitor.server.error.event.repository.ErrorEventRepository;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ErrorAnalysisServiceTest {
    private final ErrorAnalysisRepository analysisRepository = mock(ErrorAnalysisRepository.class);
    private final ErrorAnalysisService service =
            new ErrorAnalysisService(analysisRepository, mock(ErrorEventRepository.class));

    @Test
    void 가장_오래된_PENDING의_분석_id와_이벤트_id를_돌려준다() {
        ErrorEvent event = mock(ErrorEvent.class);
        when(event.getId()).thenReturn(11L);
        ErrorAnalysis analysis = mock(ErrorAnalysis.class);
        when(analysis.getId()).thenReturn(1L);
        when(analysis.getErrorEvent()).thenReturn(event);
        when(analysisRepository.findFirstByStatusOrderByIdAsc(AnalysisStatus.PENDING))
                .thenReturn(Optional.of(analysis));

        Optional<AnalysisTarget> target = service.findOldestPending();

        assertThat(target).isPresent();
        assertThat(target.get().getAnalysisId()).isEqualTo(1L);
        assertThat(target.get().getEventId()).isEqualTo(11L);
    }

    // 조건부 UPDATE가 1행을 바꿨을 때만 이 워커가 가져간 것이다
    @Test
    void PENDING에서_IN_PROGRESS로_바꾼_경우에만_꺼낸_것으로_본다() {
        when(analysisRepository.updateStatusIf(
                eq(1L), eq(AnalysisStatus.PENDING), eq(AnalysisStatus.IN_PROGRESS), any()))
                .thenReturn(1);
        when(analysisRepository.updateStatusIf(
                eq(2L), eq(AnalysisStatus.PENDING), eq(AnalysisStatus.IN_PROGRESS), any()))
                .thenReturn(0);

        assertThat(service.claim(1L)).isTrue();
        assertThat(service.claim(2L)).isFalse();
    }

    @Test
    void 실패를_기록할_분석이_지워졌으면_예외_없이_넘어간다() {
        when(analysisRepository.findById(1L)).thenReturn(Optional.empty());

        service.fail(1L, "분석 중 오류 발생", null);

        verify(analysisRepository).findById(1L);
    }
}

package com.errormonitor.server.analysis.dto;

import com.errormonitor.server.analysis.AnalysisStatus;
import com.errormonitor.server.analysis.ErrorAnalysis;
import com.errormonitor.server.analysis.usage.ClaudeCallUsage;
import com.errormonitor.server.error.event.ErrorEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ErrorAnalysisResDtoTest {

    // 워커가 저장한 JSON을 화면용 DTO가 그대로 읽어야 하므로, 저장 형식과 읽기 형식이 맞는지 확인한다
    @Test
    void 저장한_호출별_사용량_JSON을_읽어_목록과_합계를_만든다() throws Exception {
        String stored = new ObjectMapper().writeValueAsString(List.of(
                ClaudeCallUsage.builder().step("원인 분석").model("claude-sonnet-5-5")
                        .succeeded(true).usageKnown(true).inputTokens(1500).cacheReadInputTokens(30000)
                        .cacheCreationInputTokens(4000).outputTokens(3000).costUsd(0.12).durationMs(26000).turns(8)
                        .build(),
                ClaudeCallUsage.builder().step("원인 분석").model("claude-sonnet-5-5")
                        .succeeded(false).usageKnown(false).durationMs(600000).build()));
        ErrorAnalysis analysis = analysisWithCallUsages(stored);

        ErrorAnalysisResDto dto = ErrorAnalysisResDto.from(analysis);

        assertThat(dto.getCalls()).hasSize(2);
        assertThat(dto.getCalls().get(0)).satisfies(call -> {
            assertThat(call.getStep()).isEqualTo("원인 분석");
            assertThat(call.isSucceeded()).isTrue();
            assertThat(call.totalInputTokens()).isEqualTo(35500);
            assertThat(call.getDurationMs()).isEqualTo(26000);
        });
        assertThat(dto.getCalls().get(1).isUsageKnown()).isFalse();
        assertThat(dto.getUsage().getCallCount()).isEqualTo(2);
        assertThat(dto.getUsage().getUnknownCallCount()).isEqualTo(1);
        assertThat(dto.getUsage().getInputTokens()).isEqualTo(35500);
        assertThat(dto.getUsage().getCostUsd()).isEqualTo(0.12);
    }

    // 이전 버전은 호출마다 round를 함께 저장했으므로, 모르는 속성이 있어도 기존 행의 사용량을 읽어야 한다
    @Test
    void 이전_버전이_저장한_round_속성이_있어도_사용량을_읽는다() {
        String stored = "[{\"step\":\"가설 검증\",\"round\":2,\"succeeded\":true,\"usageKnown\":true,"
                + "\"inputTokens\":100,\"outputTokens\":50,\"costUsd\":0.01}]";

        ErrorAnalysisResDto dto = ErrorAnalysisResDto.from(analysisWithCallUsages(stored));

        assertThat(dto.getCalls()).singleElement().satisfies(call -> assertThat(call.getInputTokens()).isEqualTo(100));
    }

    @Test
    void 사용량을_기록하기_전의_분석은_빈_목록으로_읽는다() {
        ErrorAnalysisResDto dto = ErrorAnalysisResDto.from(analysisWithCallUsages(null));

        assertThat(dto.getCalls()).isEmpty();
        assertThat(dto.getUsage().getCallCount()).isZero();
    }

    private ErrorAnalysis analysisWithCallUsages(String callUsages) {
        ErrorEvent event = mock(ErrorEvent.class);
        when(event.getId()).thenReturn(11L);
        ErrorAnalysis analysis = mock(ErrorAnalysis.class);
        when(analysis.getErrorEvent()).thenReturn(event);
        when(analysis.getStatus()).thenReturn(AnalysisStatus.COMPLETED);
        when(analysis.getCallUsages()).thenReturn(callUsages);
        return analysis;
    }
}

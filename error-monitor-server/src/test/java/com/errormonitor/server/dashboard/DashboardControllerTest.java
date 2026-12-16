package com.errormonitor.server.dashboard;

import com.errormonitor.server.analysis.AnalysisStatus;
import com.errormonitor.server.analysis.ErrorAnalysisService;
import com.errormonitor.server.analysis.dto.ErrorAnalysisResDto;
import com.errormonitor.server.analysis.investigation.ClaudeCallUsage;
import com.errormonitor.server.analysis.investigation.ClaudeUsageSummary;
import com.errormonitor.server.config.SecurityConfig;
import com.errormonitor.server.error.event.ErrorEventService;
import com.errormonitor.server.error.event.dto.ErrorEventResDto;
import com.errormonitor.server.project.ProjectProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.mapping.JpaMetamodelMappingContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 템플릿 식 오류는 렌더링할 때만 드러나므로 상세 화면을 실제로 그려서 확인한다
// 템플릿 주석에도 같은 문구가 있어, 표 제목은 렌더링된 태그(</h3>)까지 포함해 확인한다
@WebMvcTest(DashboardController.class)
@Import(SecurityConfig.class)
class DashboardControllerTest {
    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ProjectProperties projectProperties;
    @MockitoBean
    private ErrorEventService errorEventService;
    @MockitoBean
    private ErrorAnalysisService errorAnalysisService;
    // 메인 클래스의 @EnableJpaAuditing이 웹 슬라이스에서도 JPA 메타모델을 찾으므로 대신 넣어 준다
    @MockitoBean
    private JpaMetamodelMappingContext jpaMetamodelMappingContext;

    @Test
    void 분석_상세에_Claude_호출별_사용량과_합계를_표시한다() throws Exception {
        List<ClaudeCallUsage> calls = List.of(
                ClaudeCallUsage.builder().step("가설 생성").round(1).succeeded(true).usageKnown(true)
                        .inputTokens(1500).cacheReadInputTokens(30000).cacheCreationInputTokens(4000)
                        .outputTokens(3000).costUsd(0.1234).durationMs(26400).build(),
                ClaudeCallUsage.builder().step("가설 검증").round(1).succeeded(false).usageKnown(false)
                        .durationMs(600000).build());
        givenAnalysis(calls);

        mockMvc.perform(get("/dashboard/events/1"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Claude 호출별 사용량</h3>")))
                .andExpect(content().string(containsString("35,500")))
                .andExpect(content().string(containsString("30,000")))
                .andExpect(content().string(containsString("$0.123")))
                .andExpect(content().string(containsString("26.4초")))
                .andExpect(content().string(containsString("응답 없음")))
                .andExpect(content().string(containsString("합계 2회")))
                .andExpect(content().string(containsString("응답 없이 끝난 호출 1회는 사용량을 알 수 없어 합계에서 빠졌습니다.")));
    }

    @Test
    void 사용량을_기록하기_전의_분석은_사용량_표를_표시하지_않는다() throws Exception {
        givenAnalysis(List.of());

        mockMvc.perform(get("/dashboard/events/1"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("근본 원인")))
                .andExpect(content().string(not(containsString("Claude 호출별 사용량</h3>"))));
    }

    private void givenAnalysis(List<ClaudeCallUsage> calls) {
        when(errorEventService.getEvent(1L)).thenReturn(ErrorEventResDto.builder()
                .id(1L)
                .projectId("ecommerce")
                .exceptionType("java.lang.IllegalStateException")
                .message("주문 처리 실패")
                .occurredAt(LocalDateTime.of(2026, 12, 16, 10, 0))
                .build());
        when(errorAnalysisService.getAnalysis(1L)).thenReturn(ErrorAnalysisResDto.builder()
                .id(1L)
                .errorEventId(1L)
                .status(AnalysisStatus.COMPLETED)
                .causeConfirmed(true)
                .rootCause("원인")
                .solutions(List.of())
                .hypotheses(List.of())
                .calls(calls)
                .usage(ClaudeUsageSummary.of(calls))
                .build());
    }
}

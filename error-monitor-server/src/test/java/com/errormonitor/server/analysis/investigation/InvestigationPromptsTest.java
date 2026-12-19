package com.errormonitor.server.analysis.investigation;

import com.errormonitor.server.analysis.context.ErrorContext;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class InvestigationPromptsTest {
    private static final ErrorContext CONTEXT = new ErrorContext(null, "Unable to load ...", null, null,
            "gateway-service", "ERROR", "io.netty.resolver.dns.DnsServerAddressStreamProviders",
            null, null, null, null, List.of());

    @Test
    void 예외_없이_남긴_로그는_레벨과_로거를_표시하고_예외_타입은_없음으로_표시한다() {
        String message = InvestigationPrompts.buildAnalysisMessage(CONTEXT);

        assertThat(message)
                .contains("- **로그 레벨**: ERROR")
                .contains("- **로거**: io.netty.resolver.dns.DnsServerAddressStreamProviders")
                .contains("- **예외 타입**: 없음 (예외 없이 남긴 로그)");
    }

    @Test
    void 분석_요청은_저장소_안내와_코드를_직접_읽으라는_지시로_끝난다() {
        String message = InvestigationPrompts.buildAnalysisMessage(CONTEXT);

        assertThat(message)
                .contains("서비스 이름은 모듈 디렉터리 이름과 같습니다 (예: gateway-service/)")
                .endsWith("Read로 실제 코드를 확인한 뒤 분석해주세요.");
    }
}

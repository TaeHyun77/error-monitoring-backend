package com.errormonitor.server.analysis.investigation;

import com.errormonitor.server.analysis.context.ErrorContext;

// 에러 분석 때 claude에 넘길 사용자 메시지를 만듦 (시스템 프롬프트는 resources/prompts/error-analysis-system.txt)
final class InvestigationPrompts {
    private InvestigationPrompts() {
    }

    static String buildAnalysisMessage(ErrorContext context) {
        StringBuilder sb = new StringBuilder("다음 에러를 분석해주세요.\n\n");
        appendErrorContext(sb, context);
        sb.append("\n스택 트레이스에 나온 프로젝트 클래스의 파일을 Glob이나 Grep으로 찾고, Read로 실제 코드를 확인한 뒤 분석해주세요.");
        return sb.toString();
    }

    // 에러 정보, 스택, 같은 요청의 로그, 저장소 안내
    private static void appendErrorContext(StringBuilder sb, ErrorContext context) {
        sb.append("## 에러 정보\n");
        appendItem(sb, "서비스", context.getService());
        appendItem(sb, "로그 레벨", context.getLevel());
        appendItem(sb, "로거", context.getLoggerName());
        sb.append("- **예외 타입**: ")
                .append(context.getExceptionType() != null ? context.getExceptionType() : "없음 (예외 없이 남긴 로그)")
                .append("\n");
        sb.append("- **메시지**: ").append(context.getMessage() != null ? context.getMessage() : "없음").append("\n");
        appendItem(sb, "에러 코드", context.getErrorCode());
        if (context.getRequestUri() != null) {
            String method = context.getRequestMethod() != null ? context.getRequestMethod() + " " : "";
            sb.append("- **요청**: ").append(method).append(context.getRequestUri()).append("\n");
        }
        appendItem(sb, "발생 클래스", context.getSourceClass());

        if (context.getStackTrace() != null && !context.getStackTrace().isBlank()) {
            sb.append("\n## 스택 트레이스\n```\n").append(context.getStackTrace()).append("\n```\n");
        }

        if (context.getRelatedLogs() != null && !context.getRelatedLogs().isEmpty()) {
            sb.append("\n## 같은 요청(requestId=").append(context.getRequestId())
                    .append(")에서 남은 WARN/ERROR 로그 (시간순, 이 에러 로그 자체는 제외)\n```\n");
            context.getRelatedLogs().forEach(line -> sb.append(line).append("\n"));
            sb.append("```\n");
            sb.append("이 에러보다 먼저 남은 로그(같은 서비스의 직전 실패나 하위 서비스의 실패)가 실제 원인일 수 있습니다.\n");
        }

        sb.append("\n현재 작업 디렉터리는 이 에러가 발생한 프로젝트의 GitHub 저장소(기본 브랜치 최신 커밋)를 clone한 것입니다.\n");
        if (context.getService() != null && !context.getService().isBlank()) {
            sb.append("여러 서비스가 모인 저장소이며, 서비스 이름은 모듈 디렉터리 이름과 같습니다 (예: ")
                    .append(context.getService()).append("/).\n");
        }
    }

    private static void appendItem(StringBuilder sb, String label, String value) {
        if (value != null && !value.isBlank()) {
            sb.append("- **").append(label).append("**: ").append(value).append("\n");
        }
    }

}

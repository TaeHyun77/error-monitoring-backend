package com.errormonitor.server.analysis.investigation;

import com.errormonitor.server.analysis.context.ErrorContext;

import java.util.List;

// 분석 단계(가설 생성, 가설 검증, 루트 심층 분석, 최종 분석)마다 claude에 넘길 사용자 메시지를 만듦
final class InvestigationPrompts {
    private InvestigationPrompts() {
    }

    static String buildGenerationMessage(ErrorContext context, List<HypothesisVerification> previousRounds,
                                  List<RootCauseReview> previousReviews) {
        StringBuilder sb = new StringBuilder("다음 에러의 원인 가설을 세워주세요.\n\n");
        appendErrorContext(sb, context);
        if (!previousRounds.isEmpty()) {
            sb.append("\n## 이전 라운드에서 검증한 가설 (원인으로 확정되지 않았습니다. 같은 원인을 다시 내지 마세요)\n");
            previousRounds.forEach(verification -> appendVerification(sb, verification));
        }
        if (!previousReviews.isEmpty()) {
            sb.append("\n## 검증자가 확인했지만 루트 심층 분석에서 부적합 판정된 가설\n");
            previousReviews.forEach(review -> {
                sb.append("- ").append(review.getSelected().getStatement()).append("\n");
                sb.append("  - 부적합 이유: ").append(review.getMismatchReason()).append("\n");
                sb.append("  - 심층 분석에서 확인한 내용: ").append(review.getFinding()).append("\n");
            });
        }
        sb.append("\n스택 트레이스에 나온 프로젝트 클래스나 관련 설정을 Glob, Grep, Read로 확인한 뒤 가설을 세워주세요.");
        return sb.toString();
    }

    static String buildVerificationMessage(ErrorContext context, Hypothesis hypothesis) {
        StringBuilder sb = new StringBuilder("다음 에러의 원인 가설 하나를 검증해주세요.\n\n");
        appendErrorContext(sb, context);
        sb.append("\n## 검증할 가설\n");
        sb.append("- **가설**: ").append(hypothesis.getStatement()).append("\n");
        sb.append("- **맞다면 확인되어야 할 것**: ").append(hypothesis.getExpectedEvidence()).append("\n");
        sb.append("- **틀렸다면 보일 것**: ").append(hypothesis.getRefutingEvidence()).append("\n");
        sb.append("\n반증하는 증거부터 입력과 저장소에서 직접 확인한 뒤 판정해주세요.");
        return sb.toString();
    }

    static String buildReviewMessage(ErrorContext context, List<HypothesisVerification> roundResults,
                              List<HypothesisVerification> confirmed) {
        StringBuilder sb = new StringBuilder("다음 에러에 대한 가설 검증 결과를 종합하고, 하나를 골라 심층 분석해주세요.\n\n");
        appendErrorContext(sb, context);
        sb.append("\n## 검증자가 확인한 가설 (selectedHypothesis는 이 목록의 번호)\n");
        for (int i = 0; i < confirmed.size(); i++) {
            HypothesisVerification verification = confirmed.get(i);
            sb.append(i + 1).append(". ").append(verification.getHypothesis().getStatement()).append("\n");
            sb.append("   - 검증 근거: ").append(verification.getResult().getEvidence()).append("\n");
            sb.append("   - 검증 판단: ").append(verification.getResult().getReasoning()).append("\n");
        }
        List<HypothesisVerification> others = roundResults.stream()
                .filter(verification -> !verification.isConfirmed())
                .toList();
        if (!others.isEmpty()) {
            sb.append("\n## 같은 라운드에서 확인되지 않은 가설 (참고)\n");
            others.forEach(verification -> appendVerification(sb, verification));
        }
        sb.append("\n고른 가설을 전제로 두지 말고, 에러 지점부터 원인까지 코드와 설정을 직접 읽어 확인한 뒤 판정해주세요.");
        return sb.toString();
    }

    static String buildSolutionMessage(ErrorContext context, RootCauseReview confirmedCause,
                                List<HypothesisVerification> results) {
        StringBuilder sb = new StringBuilder("다음 에러를 분석해주세요.\n\n");
        appendErrorContext(sb, context);
        sb.append("\n## 검증과 심층 분석으로 확정된 원인\n");
        sb.append("- 가설: ").append(confirmedCause.getSelected().getStatement()).append("\n");
        sb.append("- 심층 분석 결과: ").append(confirmedCause.getFinding()).append("\n");
        List<HypothesisVerification> refuted = results.stream()
                .filter(verification -> verification.getResult().getVerdict() == Verdict.REFUTED)
                .toList();
        if (!refuted.isEmpty()) {
            sb.append("\n## 반증된 가설 (원인으로 쓰지 마세요)\n");
            refuted.forEach(verification -> appendVerification(sb, verification));
        }
        sb.append("\n확정된 원인의 근거 파일을 Read로 확인한 뒤 rootCause와 해결책을 작성해주세요.");
        return sb.toString();
    }

    // 모든 단계가 같은 입력을 보도록 에러 정보, 스택, 같은 요청의 로그, 저장소 안내를 한곳에서 만듦
    static void appendErrorContext(StringBuilder sb, ErrorContext context) {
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

    private static void appendVerification(StringBuilder sb, HypothesisVerification verification) {
        sb.append("- [").append(verification.getResult().getVerdict().getLabel()).append("] ")
                .append(verification.getHypothesis().getStatement()).append("\n");
        sb.append("  - 근거: ").append(verification.getResult().getEvidence()).append("\n");
    }

    private static void appendItem(StringBuilder sb, String label, String value) {
        if (value != null && !value.isBlank()) {
            sb.append("- **").append(label).append("**: ").append(value).append("\n");
        }
    }

}

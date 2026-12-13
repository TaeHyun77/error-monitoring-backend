package com.errormonitor.server.analysis.dto;

import com.errormonitor.server.analysis.investigation.HypothesisVerification;
import com.errormonitor.server.analysis.investigation.RootCauseReview;
import com.errormonitor.server.analysis.investigation.Verdict;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.List;

// error_analyses.hypotheses 컬럼에 JSON으로 저장하고 상세 화면에 표시하는 라운드별 가설과 판정.
// 루트 심층 분석 대상으로 선택된 가설만 deepAnalysis 필드가 채워진다
@Getter
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class AnalysisHypothesisDto {
    private int round;
    private String statement;
    private String expectedEvidence;
    private String refutingEvidence;
    private Verdict verdict;
    private String evidence;
    private String reasoning;
    private Boolean deepAnalysisConsistent;
    private String deepAnalysisFinding;
    private String deepAnalysisMismatchReason;

    // 심층 분석은 검증 결과의 가설 객체를 그대로 골라 쓰므로 같은 객체인지로 짝을 찾는다
    public static List<AnalysisHypothesisDto> fromAll(List<HypothesisVerification> results,
                                                      List<RootCauseReview> reviews) {
        return results.stream()
                .map(verification -> from(verification, reviews.stream()
                        .filter(review -> review.getSelected() == verification.getHypothesis())
                        .findFirst()
                        .orElse(null)))
                .toList();
    }

    private static AnalysisHypothesisDto from(HypothesisVerification verification, RootCauseReview review) {
        return AnalysisHypothesisDto.builder()
                .round(verification.getRound())
                .statement(verification.getHypothesis().getStatement())
                .expectedEvidence(verification.getHypothesis().getExpectedEvidence())
                .refutingEvidence(verification.getHypothesis().getRefutingEvidence())
                .verdict(verification.getResult().getVerdict())
                .evidence(verification.getResult().getEvidence())
                .reasoning(verification.getResult().getReasoning())
                .deepAnalysisConsistent(review != null ? review.isConsistent() : null)
                .deepAnalysisFinding(review != null ? review.getFinding() : null)
                .deepAnalysisMismatchReason(review != null ? review.getMismatchReason() : null)
                .build();
    }
}

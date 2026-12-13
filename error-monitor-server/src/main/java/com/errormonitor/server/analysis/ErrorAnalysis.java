package com.errormonitor.server.analysis;

import com.errormonitor.server.common.BaseTime;
import com.errormonitor.server.error.event.ErrorEvent;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

// 에러 이벤트 한 건에 대한 AI 분석의 진행 상태 + 결과
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "error_analyses")
public class ErrorAnalysis extends BaseTime {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "error_event_id", unique = true, nullable = false)
    private ErrorEvent errorEvent;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AnalysisStatus status;

    @Column(columnDefinition = "TEXT")
    private String rootCause;

    @Column(columnDefinition = "TEXT")
    private String solutions;

    @Column(columnDefinition = "TEXT")
    private String errorMessage;

    // 가설 검증으로 원인이 확인됐는지. false면 원인 미확정이라 solutions가 비어 있다. 가설 검증 도입 전 분석은 null
    private Boolean causeConfirmed;

    // 라운드별 가설과 판정 (AnalysisHypothesisDto 목록의 JSON)
    @Column(columnDefinition = "TEXT")
    private String hypotheses;

    private LocalDateTime completedAt;

    @Builder
    public ErrorAnalysis(ErrorEvent errorEvent) {
        this.errorEvent = errorEvent;
        this.status = AnalysisStatus.PENDING;
    }

    public void startAnalysis() {
        this.status = AnalysisStatus.IN_PROGRESS;
    }

    public void completeAnalysis(String rootCause, String solutions, boolean causeConfirmed, String hypotheses) {
        this.status = AnalysisStatus.COMPLETED;
        this.rootCause = rootCause;
        this.solutions = solutions;
        this.causeConfirmed = causeConfirmed;
        this.hypotheses = hypotheses;
        this.completedAt = LocalDateTime.now();
    }

    public void failAnalysis(String errorMessage) {
        this.status = AnalysisStatus.FAILED;
        this.errorMessage = errorMessage;
        this.completedAt = LocalDateTime.now();
    }
}

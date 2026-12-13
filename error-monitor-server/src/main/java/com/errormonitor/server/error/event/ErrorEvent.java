package com.errormonitor.server.error.event;

import com.errormonitor.server.common.BaseTime;
import com.errormonitor.server.error.group.ErrorGroup;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "error_events", indexes = {
        @Index(name = "idx_error_event_project_created", columnList = "projectId, createdAt DESC")
})
public class ErrorEvent extends BaseTime {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String projectId;

    @Column(nullable = false)
    private String exceptionType;

    @Column(length = 1000)
    private String message;

    @Column(columnDefinition = "TEXT")
    private String stackTrace;

    private String requestMethod;

    @Column(length = 2000)
    private String requestUrl;

    @Column(columnDefinition = "TEXT")
    private String requestHeaders;

    @Column(columnDefinition = "TEXT")
    private String requestParameters;

    private String clientIp;

    private String sourceClass;

    private String sourceMethod;

    private Integer sourceLineNumber;

    // requestHeaders, requestParameters, clientIp, environment는 SDK 수집 시기의 이벤트에만 값이 있다
    private String environment;

    private String service;

    // 서비스 간에 공통으로 전달되는 요청 식별자 - 분석 때 같은 요청의 다른 서비스 로그를 찾는다
    private String requestId;

    private String errorCode;

    // AI 분석 입력에 넘기려고 저장한다. 컬럼 추가 이전에 수집된 이벤트는 null
    private String level;

    // 로그를 남긴 클래스. 앱 프레임이 없는 이벤트는 이 값이 그룹 기준의 위치라, 기준을 바꿔 다시 계산할 때 필요하다
    private String loggerName;

    // 로그가 남은 시각 (createdAt은 저장 시각이라 최대 수집 주기만큼 늦다)
    private LocalDateTime occurredAt;

    // 겹쳐 읽은 같은 로그를 다시 저장하지 않기 위한 Loki 로그 식별값
    @Column(unique = true, length = 64)
    private String logKey;

    // 그룹화 도입 전에 저장된 이벤트는 null이다
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "error_group_id")
    private ErrorGroup errorGroup;

    @Builder
    public ErrorEvent(String projectId, String service, String exceptionType,
                      String message, String stackTrace, String sourceClass,
                      String sourceMethod, Integer sourceLineNumber,
                      String requestMethod, String requestUrl, String requestId,
                      String errorCode, String loggerName, String level, LocalDateTime occurredAt, String logKey,
                      ErrorGroup errorGroup) {
        this.projectId = projectId;
        this.service = service;
        this.exceptionType = exceptionType;
        this.message = message;
        this.stackTrace = stackTrace;
        this.sourceClass = sourceClass;
        this.sourceMethod = sourceMethod;
        this.sourceLineNumber = sourceLineNumber;
        this.requestMethod = requestMethod;
        this.requestUrl = requestUrl;
        this.requestId = requestId;
        this.errorCode = errorCode;
        this.loggerName = loggerName;
        this.level = level;
        this.occurredAt = occurredAt;
        this.logKey = logKey;
        this.errorGroup = errorGroup;
    }
}

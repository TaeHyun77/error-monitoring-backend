package com.errormonitor.server.error.group;

import com.errormonitor.server.common.BaseTime;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

// 같은 fingerprint를 가진 에러 이벤트의 묶음. 그룹이 처음 생길 때만 알림과 자동 분석을 한다
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "error_groups")
@Entity
public class ErrorGroup extends BaseTime {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String projectId;

    private String service;

    @Column(nullable = false, unique = true, length = 64)
    private String fingerprint;

    @Column(nullable = false)
    private String exceptionType;

    private String sourceClass;

    private String sourceMethod;

    // 그룹의 첫 로그가 남은 시각 (createdAt은 저장 시각)
    private LocalDateTime firstSeenAt;

    @Builder
    public ErrorGroup(String projectId, String service, String fingerprint, String exceptionType,
                      String sourceClass, String sourceMethod, LocalDateTime firstSeenAt) {
        this.projectId = projectId;
        this.service = service;
        this.fingerprint = fingerprint;
        this.exceptionType = exceptionType;
        this.sourceClass = sourceClass;
        this.sourceMethod = sourceMethod;
        this.firstSeenAt = firstSeenAt;
    }
}

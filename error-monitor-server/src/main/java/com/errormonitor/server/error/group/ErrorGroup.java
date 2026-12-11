package com.errormonitor.server.error.group;

import com.errormonitor.server.common.BaseTime;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Duration;
import java.time.LocalDateTime;

// 같은 fingerprint를 가진 에러 이벤트의 묶음. 알림 여부는 그룹 상태와 마지막 알림 시각으로 정한다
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

    // 컬럼 추가 전에 만들어진 그룹은 null이라 getStatus()에서 OPEN으로 간주한다
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private GroupStatus status;

    // 마지막으로 알린 로그의 발생 시각. 쿨다운을 서버 시각이 아닌 로그 시각으로 재서, 밀린 로그를 따라잡을 때 알림이 몰리지 않는다
    private LocalDateTime lastNotifiedAt;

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
        this.status = GroupStatus.OPEN;
    }

    public GroupStatus getStatus() {
        return status != null ? status : GroupStatus.OPEN;
    }

    public void changeStatus(GroupStatus status) {
        this.status = status;
    }

    public void markNotified(LocalDateTime occurredAt) {
        this.lastNotifiedAt = occurredAt;
    }

    // 마지막 알림 이후 cooldown이 지난 로그인지. 알린 적이 없으면 지난 것으로 본다
    public boolean isCooldownOver(LocalDateTime occurredAt, Duration cooldown) {
        return lastNotifiedAt == null || !occurredAt.isBefore(lastNotifiedAt.plus(cooldown));
    }
}

package com.errormonitor.server.error.collect;

import com.errormonitor.server.analysis.ErrorAnalysisService;
import com.errormonitor.server.error.collect.StackTraceParser.AppFrame;
import com.errormonitor.server.error.event.ErrorEvent;
import com.errormonitor.server.error.event.repository.ErrorEventRepository;
import com.errormonitor.server.error.group.ErrorGroup;
import com.errormonitor.server.error.group.GroupStatus;
import com.errormonitor.server.error.group.repository.ErrorGroupRepository;
import com.errormonitor.server.loki.LokiLogEntry;
import com.errormonitor.server.loki.ServiceLog;
import com.errormonitor.server.notification.AlertType;
import com.errormonitor.server.notification.NotificationEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Optional;

/**
 * ERROR 로그 한 줄을 한 건으로 저장하고 fingerprint로 그룹에 묶은 뒤, 그룹 상태로 알림 여부를 정한다.
 * - 새 그룹: 알림 + 자동 분석
 * - 해결됨 그룹(재발): 쿨다운과 관계없이 알림 + 자동 분석, 그룹을 다시 연다
 * - 열린 그룹: 마지막 알림 이후 쿨다운이 지났을 때만 건수와 함께 알림 (분석 없음)
 * - 무시됨 그룹: 저장만 한다
 * 그룹 생성과 상태 갱신은 수집 스케줄러 한 스레드에서만 일어나 동시성을 고려하지 않는다 (fingerprint unique 제약이 최종 방어).
 */
@Slf4j
@RequiredArgsConstructor
@Service
public class ErrorCollectService {
    private static final int MAX_MESSAGE_LENGTH = 1000;

    private final ErrorEventRepository errorEventRepository;
    private final ErrorGroupRepository errorGroupRepository;
    private final ErrorAnalysisService errorAnalysisService;
    private final CollectorProperties properties;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;

    // 겹쳐 읽어 이미 저장한 로그면 false를 반환한다
    @Transactional
    public boolean collect(LokiLogEntry entry) {
        String logKey = logKey(entry);
        if (errorEventRepository.existsByLogKey(logKey)) {
            return false;
        }

        ServiceLog serviceLog = ServiceLog.parse(entry, objectMapper);
        AppFrame frame = StackTraceParser.firstAppFrame(serviceLog.stackTrace(), properties.getAppPackage());
        String exceptionType = exceptionType(serviceLog);

        String fingerprint = ErrorFingerprint.of(properties.getProjectId(), serviceLog, exceptionType, frame);
        Optional<ErrorGroup> existingGroup = errorGroupRepository.findByFingerprint(fingerprint);
        ErrorGroup group = existingGroup.orElseGet(() -> errorGroupRepository.save(ErrorGroup.builder()
                .projectId(properties.getProjectId())
                .service(serviceLog.service())
                .fingerprint(fingerprint)
                .exceptionType(exceptionType)
                .sourceClass(frame != null ? frame.className() : null)
                .sourceMethod(frame != null ? frame.methodName() : null)
                .firstSeenAt(serviceLog.occurredAt())
                .build()));
        boolean newGroup = existingGroup.isEmpty();

        ErrorEvent event = errorEventRepository.save(ErrorEvent.builder()
                .projectId(properties.getProjectId())
                .service(serviceLog.service())
                .exceptionType(exceptionType)
                .message(truncate(serviceLog.message()))
                .stackTrace(serviceLog.stackTrace())
                .sourceClass(frame != null ? frame.className() : null)
                .sourceMethod(frame != null ? frame.methodName() : null)
                .sourceLineNumber(frame != null ? frame.lineNumber() : null)
                .requestMethod(serviceLog.method())
                .requestUrl(serviceLog.uri())
                .requestId(serviceLog.requestId())
                .errorCode(serviceLog.errorCode())
                .loggerName(serviceLog.loggerName())
                .occurredAt(serviceLog.occurredAt())
                .logKey(logKey)
                .errorGroup(group)
                .build());

        AlertType alertType = decideAlert(group, newGroup, event.getOccurredAt());
        if (alertType != null) {
            alert(group, event, alertType);
        }

        log.info("[에러 수집] service={}, eventId={}, groupId={}, alert={}, requestId={}",
                serviceLog.service(), event.getId(), group.getId(), alertType, serviceLog.requestId());
        return true;
    }

    // 알리지 않으면 null
    private AlertType decideAlert(ErrorGroup group, boolean newGroup, LocalDateTime occurredAt) {
        if (newGroup) {
            return AlertType.NEW;
        }
        return switch (group.getStatus()) {
            case IGNORED -> null;
            case RESOLVED -> AlertType.REGRESSED;
            case OPEN -> group.isCooldownOver(occurredAt, properties.getAlertCooldown()) ? AlertType.ONGOING : null;
        };
    }

    // 같은 에러가 반복될 때마다 분석하지 않도록 새 그룹과 재발에만 분석을 예약한다
    private void alert(ErrorGroup group, ErrorEvent event, AlertType alertType) {
        LocalDateTime lastAlertedAt = group.getLastNotifiedAt();
        long countSinceLastAlert = 0;
        if (alertType == AlertType.ONGOING) {
            // 방금 저장한 이벤트도 포함된다
            countSinceLastAlert = lastAlertedAt == null
                    ? errorEventRepository.countByErrorGroup(group)
                    : errorEventRepository.countByErrorGroupAndOccurredAtGreaterThan(group, lastAlertedAt);
        } else {
            errorAnalysisService.reserveAutoAnalysis(event);
        }
        if (alertType == AlertType.REGRESSED) {
            group.changeStatus(GroupStatus.OPEN);
        }
        group.markNotified(event.getOccurredAt());
        eventPublisher.publishEvent(new NotificationEvent(event, alertType, countSinceLastAlert, lastAlertedAt));
    }

    // Loki가 같은 줄로 취급하는 기준(스트림, 타임스탬프, 본문)으로 중복을 판단한다
    private String logKey(LokiLogEntry entry) {
        String value = entry.service() + "\n" + entry.timestampNanos() + "\n" + entry.line();
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            // 모든 JVM이 SHA-256을 지원해야 하므로 발생하지 않는다
            throw new IllegalStateException(e);
        }
    }

    // 스택 트레이스가 없으면 예외 클래스 대신 errorCode나 로거 이름으로 종류를 표시한다
    private String exceptionType(ServiceLog serviceLog) {
        String exceptionClass = StackTraceParser.exceptionClass(serviceLog.stackTrace());
        if (exceptionClass != null) {
            return exceptionClass;
        }
        if (serviceLog.errorCode() != null) {
            return serviceLog.errorCode();
        }
        return serviceLog.loggerName() != null ? serviceLog.loggerName() : "UNKNOWN";
    }

    private String truncate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() > MAX_MESSAGE_LENGTH ? message.substring(0, MAX_MESSAGE_LENGTH) : message;
    }
}

package com.errormonitor.server.error.collect;

import com.errormonitor.server.analysis.ErrorAnalysisService;
import com.errormonitor.server.error.collect.StackTraceParser.AppFrame;
import com.errormonitor.server.error.event.ErrorEvent;
import com.errormonitor.server.error.event.repository.ErrorEventRepository;
import com.errormonitor.server.error.group.ErrorGroup;
import com.errormonitor.server.error.group.repository.ErrorGroupRepository;
import com.errormonitor.server.loki.LokiLogEntry;
import com.errormonitor.server.loki.ServiceLog;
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
import java.util.HexFormat;
import java.util.Optional;

// ERROR 로그 한 줄을 한 건으로 저장하고 fingerprint로 그룹에 묶는다
// 같은 에러가 반복될 때 알림과 분석이 쏟아지지 않도록, 새 그룹이 생길 때만 Slack 알림과 자동 분석을 예약한다
// 그룹 생성은 수집 스케줄러 한 스레드에서만 일어나 동시 생성을 고려하지 않는다 (fingerprint unique 제약이 최종 방어)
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

        if (newGroup) {
            errorAnalysisService.reserveAutoAnalysis(event);
            eventPublisher.publishEvent(new NotificationEvent(event));
        }

        log.info("[에러 수집] service={}, eventId={}, groupId={}, newGroup={}, requestId={}",
                serviceLog.service(), event.getId(), group.getId(), newGroup, serviceLog.requestId());
        return true;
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

package com.errormonitor.server.notification;

import com.errormonitor.server.error.event.ErrorEvent;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.time.LocalDateTime;

// countSinceLastAlert와 lastAlertedAt은 ONGOING 알림에서만 쓴다 (lastAlertedAt은 알린 적이 없으면 null)
@Getter
@RequiredArgsConstructor
public class NotificationEvent {
    private final ErrorEvent errorEvent;
    private final AlertType type;
    private final long countSinceLastAlert;
    private final LocalDateTime lastAlertedAt;
}

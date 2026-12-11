package com.errormonitor.server.notification;

import com.errormonitor.server.error.event.ErrorEvent;

import java.time.LocalDateTime;

// countSinceLastAlert와 lastAlertedAt은 ONGOING 알림에서만 쓴다 (lastAlertedAt은 알린 적이 없으면 null)
public record NotificationEvent(ErrorEvent errorEvent, AlertType type, long countSinceLastAlert,
                                LocalDateTime lastAlertedAt) {
}

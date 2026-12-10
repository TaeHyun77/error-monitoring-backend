package com.errormonitor.server.notification;

import com.errormonitor.server.error.event.ErrorEvent;

public record NotificationEvent(ErrorEvent errorEvent) {
}

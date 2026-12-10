package com.errormonitor.server.notification;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

// 커밋된 에러만 알리도록 커밋 뒤에, Slack 지연이 수집을 막지 않도록 비동기로 보낸다
@RequiredArgsConstructor
@Component
public class NotificationEventListener {
    private final SlackNotificationService slackNotificationService;

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void handleNotificationEvent(NotificationEvent event) {
        slackNotificationService.send(event);
    }
}

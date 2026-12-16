package com.errormonitor.server.notification;

import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

// Slack 지연이 에러 수집과 분석 워커를 막지 않도록 비동기로 보낸다
@RequiredArgsConstructor
@Component
public class NotificationEventListener {
    private final SlackNotificationService slackNotificationService;

    // 커밋된 에러만 알리도록 커밋 뒤에 보낸다
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void handleNotificationEvent(NotificationEvent event) {
        slackNotificationService.send(event);
    }

    // 분석 워커가 결과를 저장한 뒤 트랜잭션 밖에서 발행하므로, 커밋을 기다리는 리스너로 받으면 이벤트가 버려짐
    @Async
    @EventListener
    public void handleAnalysisNotificationEvent(AnalysisNotificationEvent event) {
        slackNotificationService.sendAnalysisResult(event);
    }
}

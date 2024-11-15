package com.billforge.notification.outbox;

import com.billforge.notification.service.NotificationService;
import com.billforge.shared.event.DomainEvent;
import com.billforge.shared.event.auth.AuthNotificationEvent;
import com.billforge.shared.event.billing.BillingEvent;
import com.billforge.shared.event.outbox.OutboxConsumer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Durable email subscriber. SMTP/template failures propagate to the outbox
 * processor, which retries the delivery with backoff and dead-letters it after
 * the configured attempts instead of discarding it in an async task.
 */
@Component
@RequiredArgsConstructor
public class NotificationOutboxConsumer implements OutboxConsumer {

    private final NotificationService notificationService;

    @Override
    public String name() {
        return "notification";
    }

    @Override
    public boolean supports(DomainEvent event) {
        return event instanceof BillingEvent || event instanceof AuthNotificationEvent;
    }

    @Override
    public void deliver(DomainEvent event) {
        if (event instanceof BillingEvent billingEvent) {
            notificationService.deliverBillingEvent(billingEvent);
        } else if (event instanceof AuthNotificationEvent authEvent) {
            notificationService.deliverAuthEvent(authEvent);
        }
    }
}

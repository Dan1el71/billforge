package com.billforge.billing.event.outbox;

import com.billforge.billing.service.SubscriptionService;
import com.billforge.shared.event.DomainEvent;
import com.billforge.shared.event.billing.PaymentCapturedEvent;
import com.billforge.shared.event.outbox.OutboxConsumer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Durable fallback for subscription activation after a captured payment.
 *
 * <p>{@code PaymentCapturedEventPublisher} also publishes the event in-process
 * so the upgrade can commit in the payment transaction. This consumer makes
 * sure the outbox replay reaches the same idempotent activation if the process
 * died before that listener ran.</p>
 */
@Component
@RequiredArgsConstructor
public class PaymentCapturedOutboxConsumer implements OutboxConsumer {

    private final SubscriptionService subscriptionService;

    @Override
    public String name() {
        return "subscription-upgrade";
    }

    @Override
    public boolean supports(DomainEvent event) {
        return event instanceof PaymentCapturedEvent;
    }

    @Override
    public void deliver(DomainEvent event) {
        subscriptionService.onPaymentCaptured((PaymentCapturedEvent) event);
    }
}

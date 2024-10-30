package com.billforge.billing.event;

import com.billforge.billing.event.outbox.OutboxEventPublisher;
import com.billforge.shared.event.billing.PaymentCapturedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * Publishes {@link PaymentCapturedEvent} reliably.
 *
 * <p>The event is first persisted in the transactional outbox (same database
 * transaction as the payment/invoice update) and then published in-process.
 * The in-process publication lets a subscription upgrade activate immediately
 * within the payment transaction; the outbox entry is the durable fallback and
 * is retried by {@code OutboxEventProcessor} if the process dies before the
 * in-process listener runs. Activation is idempotent, so both paths may run
 * safely.
 *
 * <p>Publication failures are intentionally <strong>not</strong> swallowed:
 * the payment transaction must roll back (or the outbox event must remain
 * pending) so the caller can retry instead of leaving a captured payment
 * without its upgrade.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PaymentCapturedEventPublisher {

    private static final String IDEMPOTENCY_KEY_PREFIX = "payment-captured:invoice:";

    private final OutboxEventPublisher outboxEventPublisher;
    private final ApplicationEventPublisher eventPublisher;

    public void publish(PaymentCapturedEvent event) {
        outboxEventPublisher.save(
                event,
                "Invoice",
                event.getInvoiceId(),
                IDEMPOTENCY_KEY_PREFIX + event.getInvoiceId());

        eventPublisher.publishEvent(event);
        log.debug("Payment captured event published: invoiceId={}", event.getInvoiceId());
    }
}

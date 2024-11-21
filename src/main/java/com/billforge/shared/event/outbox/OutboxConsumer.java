package com.billforge.shared.event.outbox;

import com.billforge.shared.event.DomainEvent;

/**
 * A subscriber that can be driven by the transactional outbox.
 *
 * <p>Implementations are invoked inside the outbox transaction and must throw
 * when delivery failed. The processor persists the failure in
 * {@code outbox_deliveries} and retries only the consumers that have not
 * confirmed. Return normally only after the side effect is durable (row saved,
 * SMTP accepted, upgrade committed in the same transaction, ...).</p>
 */
public interface OutboxConsumer {

    /**
     * Stable, low-cardinality name used in the delivery table and metrics.
     */
    String name();

    boolean supports(DomainEvent event);

    /**
     * Delivers the event. Throwing signals a retryable failure; the processor
     * captures the message and schedules the next attempt.
     */
    void deliver(DomainEvent event) throws Exception;
}

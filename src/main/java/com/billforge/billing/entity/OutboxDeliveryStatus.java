package com.billforge.billing.entity;

/**
 * Delivery state of one outbox event for one subscriber.
 *
 * <p>The outbox event itself is only marked {@code PROCESSED} when every
 * delivery is {@code DELIVERED}. A failed delivery is retried independently of
 * the subscribers that already confirmed, which keeps at-least-once semantics
 * without re-sending successful emails/audit records.</p>
 */
public enum OutboxDeliveryStatus {
    PENDING,
    DELIVERED,
    FAILED
}

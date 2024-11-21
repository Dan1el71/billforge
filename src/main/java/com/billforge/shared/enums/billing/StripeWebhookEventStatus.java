package com.billforge.shared.enums.billing;

/**
 * Lifecycle of a persisted Stripe webhook delivery.
 *
 * RECEIVED  - stored before routing/processing; a retry may pick it up again.
 * PROCESSED - business handling completed and Stripe can be acknowledged.
 * FAILED    - routing or processing failed; Stripe is told to retry.
 */
public enum StripeWebhookEventStatus {
    RECEIVED,
    PROCESSED,
    FAILED
}

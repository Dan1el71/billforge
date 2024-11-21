package com.billforge.billing.entity;

import com.billforge.shared.entity.AuditableEntity;
import com.billforge.shared.enums.billing.StripeWebhookEventStatus;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.SQLRestriction;

import java.time.Instant;

/**
 * Durable ledger for inbound Stripe events.
 *
 * <p>The table lives in the public schema: an event must be persisted before
 * the tenant can be resolved from its metadata. The unique Stripe event id is
 * the idempotency key, so a replay never charges or upgrades a tenant twice.</p>
 */
@Entity
@Table(name = "stripe_webhook_events", schema = "public")
@SQLRestriction("deleted = false")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StripeWebhookEvent extends AuditableEntity {

    @Column(name = "stripe_event_id", nullable = false, unique = true, length = 255)
    private String stripeEventId;

    @Column(name = "event_type", nullable = false, length = 100)
    private String eventType;

    /** Null until the tenant metadata has been resolved and validated. */
    @Column(name = "tenant_id")
    private Long tenantId;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String payload;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    @Builder.Default
    private StripeWebhookEventStatus status = StripeWebhookEventStatus.RECEIVED;

    @Column(nullable = false)
    @Builder.Default
    private Integer attempts = 0;

    @Column(name = "last_error", columnDefinition = "TEXT")
    private String lastError;

    @Column(name = "processed_at")
    private Instant processedAt;
}

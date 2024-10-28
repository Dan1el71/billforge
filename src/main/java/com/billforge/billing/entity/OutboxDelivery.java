package com.billforge.billing.entity;

import com.billforge.shared.entity.AuditableEntity;
import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * Durable per-consumer acknowledgement for an {@link com.billforge.shared.event.outbox.OutboxEvent}.
 *
 * <p>Rows are created by the outbox processor the first time an event is
 * dispatched. Each row tracks one subscriber (audit, notification, subscription
 * activation, ...) so a retry only re-invokes the subscribers that have not
 * confirmed yet.</p>
 */
@Entity
@Table(
        name = "outbox_deliveries",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_outbox_delivery_event_consumer",
                columnNames = {"outbox_event_id", "consumer"}))
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OutboxDelivery extends AuditableEntity {

    @Column(name = "outbox_event_id", nullable = false)
    private Long outboxEventId;

    @Column(name = "consumer", nullable = false, length = 64)
    private String consumer;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    @Builder.Default
    private OutboxDeliveryStatus status = OutboxDeliveryStatus.PENDING;

    @Column(name = "attempts", nullable = false)
    @Builder.Default
    private Integer attempts = 0;

    @Column(name = "max_attempts", nullable = false)
    @Builder.Default
    private Integer maxAttempts = 5;

    @Column(name = "last_error", columnDefinition = "TEXT")
    private String lastError;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    @Column(name = "delivered_at")
    private Instant deliveredAt;

    public void markDelivered() {
        this.status = OutboxDeliveryStatus.DELIVERED;
        this.deliveredAt = Instant.now();
        this.nextAttemptAt = null;
        this.lastError = null;
    }

    /**
     * Records a failed attempt. The delivery stays {@code PENDING} with a
     * backoff until {@code maxAttempts}, then becomes {@code FAILED}
     * (dead-letter) and the parent outbox event is marked FAILED too.
     */
    public void markAttemptFailed(String error, long backoffSeconds) {
        this.attempts = (this.attempts == null ? 0 : this.attempts) + 1;
        this.lastError = error;
        if (this.attempts >= (this.maxAttempts == null ? 5 : this.maxAttempts)) {
            this.status = OutboxDeliveryStatus.FAILED;
            this.nextAttemptAt = null;
        } else {
            this.status = OutboxDeliveryStatus.PENDING;
            this.nextAttemptAt = Instant.now().plusSeconds(backoffSeconds);
        }
    }

    public boolean isDelivered() {
        return this.status == OutboxDeliveryStatus.DELIVERED;
    }

    public boolean isDeadLettered() {
        return this.status == OutboxDeliveryStatus.FAILED;
    }
}

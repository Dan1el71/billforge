package com.billforge.billing.service;

import com.billforge.billing.entity.StripeWebhookEvent;
import com.billforge.billing.metrics.BillingMetrics;
import com.billforge.billing.repository.StripeWebhookEventRepository;
import com.billforge.shared.enums.billing.StripeWebhookEventStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

/**
 * Persists Stripe deliveries before any payment logic runs.
 *
 * <p>This is the application-level replay guard described in
 * docs/03-security/webhook-security.md. The unique index on
 * {@code stripe_event_id} is the final guard when two deliveries race.</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class StripeWebhookEventService {

    private final StripeWebhookEventRepository repository;
    private final BillingMetrics billingMetrics;

    /**
     * Records the delivery and decides whether the controller must process it.
     * A previously PROCESSED event is a duplicate and is acknowledged without
     * touching payments again. A FAILED/RECEIVED event is retried and its
     * attempt counter is incremented.
     */
    public Registration register(String eventId, String eventType, String payload) {
        Optional<StripeWebhookEvent> existing = repository.findByStripeEventId(eventId);
        if (existing.isPresent()) {
            return retryOrDuplicate(existing.get());
        }

        StripeWebhookEvent event = StripeWebhookEvent.builder()
                .stripeEventId(eventId)
                .eventType(eventType)
                .payload(payload)
                .status(StripeWebhookEventStatus.RECEIVED)
                .attempts(1)
                .build();

        try {
            StripeWebhookEvent saved = repository.saveAndFlush(event);
            log.info("Stripe event persisted before processing: eventId={}, type={}",
                    eventId, eventType);
            billingMetrics.webhook(eventType, "received");
            return new Registration(saved, true);
        } catch (DataIntegrityViolationException race) {
            // Another delivery of the same event won the insert race.
            StripeWebhookEvent concurrent = repository.findByStripeEventId(eventId)
                    .orElseThrow(() -> race);
            log.info("Concurrent Stripe delivery detected: eventId={}", eventId);
            return retryOrDuplicate(concurrent);
        }
    }

    @Transactional
    public void markProcessed(String eventId, Long tenantId) {
        StripeWebhookEvent event = requireEvent(eventId);
        event.setTenantId(tenantId);
        event.setStatus(StripeWebhookEventStatus.PROCESSED);
        event.setProcessedAt(Instant.now());
        event.setLastError(null);
        repository.save(event);
        billingMetrics.webhook(event.getEventType(), "processed");
    }

    @Transactional
    public void markFailed(String eventId, Long tenantId, String error) {
        StripeWebhookEvent event = requireEvent(eventId);
        if (tenantId != null) {
            event.setTenantId(tenantId);
        }
        event.setStatus(StripeWebhookEventStatus.FAILED);
        event.setLastError(error);
        repository.save(event);
        billingMetrics.webhook(event.getEventType(), "failed");
    }

    private Registration retryOrDuplicate(StripeWebhookEvent event) {
        if (event.getStatus() == StripeWebhookEventStatus.PROCESSED) {
            log.info("Duplicate Stripe event acknowledged without reprocessing: eventId={}",
                    event.getStripeEventId());
            billingMetrics.webhook(event.getEventType(), "duplicate");
            return new Registration(event, false);
        }

        event.setStatus(StripeWebhookEventStatus.RECEIVED);
        event.setAttempts((event.getAttempts() == null ? 0 : event.getAttempts()) + 1);
        event.setLastError(null);
        repository.save(event);
        log.info("Retrying Stripe event: eventId={}, attempt={}",
                event.getStripeEventId(), event.getAttempts());
        billingMetrics.webhook(event.getEventType(), "retry");
        return new Registration(event, true);
    }

    private StripeWebhookEvent requireEvent(String eventId) {
        return repository.findByStripeEventId(eventId)
                .orElseThrow(() -> new IllegalStateException(
                        "Stripe event was not persisted before processing: " + eventId));
    }

    public record Registration(StripeWebhookEvent event, boolean shouldProcess) {
    }
}

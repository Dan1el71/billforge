package com.billforge.billing.event.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.billforge.billing.repository.OutboxEventRepository;
import com.billforge.shared.event.DomainEvent;
import com.billforge.shared.event.outbox.OutboxEvent;
import com.billforge.shared.event.outbox.OutboxStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Persists domain events in the transactional outbox.
 *
 * <p>By default events are written without an idempotency key. A previous
 * implementation derived the key from the aggregate and the current date,
 * which silently dropped legitimate repeated events (for example two login
 * notifications for the same user on the same day). Callers that need
 * exactly-once semantics must pass an explicit, business-meaningful key.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class OutboxEventPublisher {

    private final OutboxEventRepository outboxRepository;
    private final ObjectMapper objectMapper;

    @Value("${app.outbox.max-retries:5}")
    private int maxRetries;

    public void save(DomainEvent event) {
        save(event, event.getClass().getSimpleName(), null);
    }

    public void save(DomainEvent event, String aggregateType, Object aggregateId) {
        save(event, aggregateType, aggregateId, null);
    }

    /**
     * Saves an event with an explicit idempotency key. The key must identify
     * the business fact (not the event instance) so retries of the same
     * operation are deduplicated while distinct facts are preserved.
     */
    public void save(DomainEvent event, String aggregateType, Object aggregateId,
                     String idempotencyKey) {
        String aggId = aggregateId != null ? aggregateId.toString() : null;

        if (idempotencyKey != null && outboxRepository.existsByIdempotencyKey(idempotencyKey)) {
            log.debug("Duplicate event skipped: type={}, aggregateType={}, aggregateId={}",
                    event.getEventType(), aggregateType, aggId);
            return;
        }

        OutboxEvent outboxEvent = OutboxEvent.builder()
                .eventType(event.getEventType())
                .aggregateType(aggregateType)
                .aggregateId(aggId)
                .eventClass(event.getClass().getName())
                .payload(serialize(event))
                .idempotencyKey(idempotencyKey)
                .status(OutboxStatus.PENDING)
                .retryCount(0)
                .maxRetries(maxRetries)
                .build();

        outboxRepository.save(outboxEvent);
        log.debug("Outbox event saved: type={}, aggregateType={}, aggregateId={}, idempotencyKey={}",
                event.getEventType(), aggregateType, aggId, idempotencyKey);
    }

    /**
     * @deprecated use {@link #save(DomainEvent, String, Object)} - events are
     * no longer deduplicated implicitly.
     */
    @Deprecated
    public void saveWithoutIdempotency(DomainEvent event, String aggregateType, Object aggregateId) {
        save(event, aggregateType, aggregateId, null);
    }

    private String serialize(Object event) {
        try {
            return objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Failed to serialize event: " + event.getClass().getName(), e);
        }
    }
}

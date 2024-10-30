package com.billforge.billing.scheduler.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.billforge.billing.entity.OutboxDelivery;
import com.billforge.billing.metrics.BillingMetrics;
import com.billforge.billing.repository.OutboxDeliveryRepository;
import com.billforge.billing.repository.OutboxEventRepository;
import com.billforge.shared.event.DomainEvent;
import com.billforge.shared.event.outbox.OutboxConsumer;
import com.billforge.shared.event.outbox.OutboxEvent;
import com.billforge.shared.event.outbox.OutboxEvent.ErrorType;
import com.billforge.shared.event.outbox.OutboxStatus;
import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.tenant.entity.Tenant;
import com.billforge.shared.enums.auth.Status;
import com.billforge.tenant.service.TenantService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Polls the per-tenant transactional outbox and delivers events to durable
 * subscribers.
 *
 * <p><strong>Delivery semantics: at-least-once per consumer.</strong> The
 * previous implementation published every event through Spring's
 * {@code ApplicationEventPublisher} and marked it PROCESSED in the same
 * transaction. Async listeners (audit, email) returned immediately and
 * swallowed their exceptions, so a failed audit write or SMTP send was lost
 * forever.</p>
 *
 * <p>This processor keeps a row in {@code outbox_deliveries} for every
 * subscriber that supports the event. Successful subscribers are acknowledged
 * individually; a failing subscriber is retried with backoff while the others
 * are not invoked again. The outbox event becomes PROCESSED only when all
 * deliveries are DELIVERED; if any delivery exhausts its attempts the event is
 * marked FAILED (dead letter) and needs operator attention.</p>
 *
 * <p>Delivery runs synchronously inside the poller transaction. This is a
 * deliberate trade-off: it gives a clear acknowledgement point and lets the
 * audit row commit atomically with the outbox update. Slow SMTP therefore
 * limits throughput; the batch size is configurable
 * ({@code app.outbox.batch-size}) and the poller uses one transaction per
 * tenant batch. Duplicate delivery is possible if the process dies after the
 * external side effect but before the transaction commits; subscribers must
 * therefore be idempotent.</p>
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class OutboxEventProcessor {

    private static final String LOG_PREFIX = "OUTBOX";
    private static final Duration LOCK_DURATION = Duration.ofSeconds(30);

    private final OutboxEventRepository outboxRepository;
    private final OutboxDeliveryRepository deliveryRepository;
    private final TenantService tenantService;
    private final BillingMetrics billingMetrics;
    private final ObjectMapper objectMapper;
    private final List<OutboxConsumer> consumers;
    private final TransactionOperations transactionOperations;

    @Value("${app.outbox.batch-size:100}")
    private int batchSize;

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval-ms:5000}",
            initialDelayString = "${app.outbox.initial-delay-ms:0}")
    public void processOutbox() {
        // PENDING_ONBOARDING tenants already have a migrated schema (signup
        // provisions it before writing the welcome event). Excluding them
        // delayed the welcome email and onboarding audit until activation.
        List<Tenant> tenants = tenantService.getTenantsByStatuses(
                List.of(Status.ACTIVE, Status.PENDING_ONBOARDING));

        long pendingAfterPoll = 0;
        for (Tenant tenant : tenants) {
            try {
                TenantContext.setTenantId(tenant.getId());
                TenantContext.setCurrentSchema(tenant.getSchemaName());

                processOutboxForTenant();
                pendingAfterPoll += outboxRepository.countByStatus(OutboxStatus.PENDING);

            } catch (Exception e) {
                log.error("{} ERROR tenant={} error={}",
                        LOG_PREFIX, tenant.getSchemaName(), e.getMessage(), e);
            } finally {
                TenantContext.clear();
            }
        }
        billingMetrics.setOutboxBacklog(pendingAfterPoll);
    }

    public void processOutboxForTenant() {
        transactionOperations.executeWithoutResult(status -> {
            Instant now = Instant.now();

            int recovered = outboxRepository.resetStaleEvents(now.minus(LOCK_DURATION));
            if (recovered > 0) {
                log.info("{} RECOVERED tenant={} count={}", LOG_PREFIX, TenantContext.getSchemaName(), recovered);
            }

            List<OutboxEvent> events = outboxRepository.findPendingForUpdate(now, batchSize);

            if (events.isEmpty()) {
                return;
            }

            log.info("{} PROCESSING tenant={} count={}", LOG_PREFIX, TenantContext.getSchemaName(), events.size());

            for (OutboxEvent outboxEvent : events) {
                processEvent(outboxEvent);
            }
        });
    }

    @Scheduled(cron = "${app.outbox.cleanup-cron:0 0 3 * * ?}")
    public void cleanupProcessedEvents() {
        List<Tenant> tenants = tenantService.getTenantsByStatuses(
                List.of(Status.ACTIVE, Status.PENDING_ONBOARDING));

        for (Tenant tenant : tenants) {
            try {
                TenantContext.setTenantId(tenant.getId());
                TenantContext.setCurrentSchema(tenant.getSchemaName());

                cleanupProcessedEventsForTenant();

            } catch (Exception e) {
                log.error("{} CLEANUP_ERROR tenant={} error={}",
                        LOG_PREFIX, tenant.getSchemaName(), e.getMessage(), e);
            } finally {
                TenantContext.clear();
            }
        }
    }

    public void cleanupProcessedEventsForTenant() {
        transactionOperations.executeWithoutResult(status -> {
            Instant cutoff = Instant.now().minus(Duration.ofDays(30));
            int deleted = outboxRepository.deleteByStatusAndProcessedAtBefore(
                    OutboxStatus.PROCESSED, cutoff);
            if (deleted > 0) {
                log.info("{} CLEANUP tenant={} deleted={}", LOG_PREFIX, TenantContext.getSchemaName(), deleted);
            }
        });
    }

    private void processEvent(OutboxEvent outboxEvent) {
        String correlationId = UUID.randomUUID().toString().substring(0, 8);

        log.info("{} PICKED correlationId={} eventType={} aggregateType={} aggregateId={} retryCount={}",
                LOG_PREFIX, correlationId, outboxEvent.getEventType(),
                outboxEvent.getAggregateType(), outboxEvent.getAggregateId(),
                outboxEvent.getRetryCount());

        long startTime = System.currentTimeMillis();

        try {
            outboxEvent.markProcessing();
            outboxRepository.save(outboxEvent);

            DomainEvent event = deserialize(outboxEvent);
            List<OutboxDelivery> deliveries = ensureDeliveries(outboxEvent, event);

            if (deliveries.isEmpty()) {
                // No subscriber registered: this is a routing bug, not a
                // successfully delivered event. Dead-letter it so it is visible.
                String error = "No outbox consumer supports event type " + outboxEvent.getEventType();
                log.error("{} NO_CONSUMER correlationId={} eventType={} - dead lettering",
                        LOG_PREFIX, correlationId, outboxEvent.getEventType());
                deadLetter(outboxEvent, error);
                billingMetrics.outboxEvent(outboxEvent.getEventType(), "dead_letter");
                return;
            }

            DeliveryOutcome outcome = deliver(event, deliveries, correlationId);
            if (outcome.allDelivered()) {
                outboxEvent.markProcessed();
                outboxRepository.save(outboxEvent);
                log.info("{} SUCCESS correlationId={} eventType={} deliveries={} durationMs={}",
                        LOG_PREFIX, correlationId, outboxEvent.getEventType(),
                        deliveries.size(), System.currentTimeMillis() - startTime);
                billingMetrics.outboxEvent(outboxEvent.getEventType(), "processed");
            } else if (outcome.deadLettered()) {
                deadLetter(outboxEvent, outcome.lastError());
                billingMetrics.outboxEvent(outboxEvent.getEventType(), "dead_letter");
            } else if (outcome.failedThisRun()) {
                outboxEvent.incrementRetryCount();
                outboxEvent.setLastError(outcome.lastError());
                if (outboxEvent.getRetryCount() >= outboxEvent.getMaxRetries()) {
                    deadLetter(outboxEvent, outcome.lastError());
                } else {
                    long backoffSeconds = calculateBackoff(outboxEvent.getRetryCount());
                    outboxEvent.scheduleRetry(backoffSeconds);
                    outboxRepository.save(outboxEvent);
                    log.warn("{} RETRY_SCHEDULED correlationId={} eventType={} retryCount={} backoffSeconds={} error={}",
                            LOG_PREFIX, correlationId, outboxEvent.getEventType(),
                            outboxEvent.getRetryCount(), backoffSeconds, outcome.lastError());
                    billingMetrics.outboxEvent(outboxEvent.getEventType(), "retry");
                }
            } else {
                // A delivery is still in backoff. Re-arm the event lock only
                // until its next attempt; do not consume event retries.
                long waitSeconds = waitSeconds(outcome.nextAttemptAt());
                outboxEvent.scheduleRetry(waitSeconds);
                outboxRepository.save(outboxEvent);
                log.info("{} WAITING correlationId={} eventType={} nextAttemptInSeconds={}",
                        LOG_PREFIX, correlationId, outboxEvent.getEventType(), waitSeconds);
                billingMetrics.outboxEvent(outboxEvent.getEventType(), "waiting");
            }
        } catch (Exception e) {
            long durationMs = System.currentTimeMillis() - startTime;
            handleFailure(outboxEvent, e, correlationId, durationMs);
        }
    }

    private DeliveryOutcome deliver(DomainEvent event, List<OutboxDelivery> deliveries,
                                    String correlationId) {
        Instant now = Instant.now();
        boolean allDelivered = true;
        boolean deadLettered = false;
        boolean failedThisRun = false;
        String lastError = null;
        Instant nextAttemptAt = null;

        for (OutboxDelivery delivery : deliveries) {
            if (delivery.isDelivered()) {
                continue;
            }
            if (delivery.isDeadLettered()) {
                allDelivered = false;
                deadLettered = true;
                lastError = delivery.getLastError();
                continue;
            }
            if (delivery.getNextAttemptAt() != null && delivery.getNextAttemptAt().isAfter(now)) {
                allDelivered = false;
                if (nextAttemptAt == null || delivery.getNextAttemptAt().isBefore(nextAttemptAt)) {
                    nextAttemptAt = delivery.getNextAttemptAt();
                }
                continue;
            }

            OutboxConsumer consumer = consumerFor(delivery.getConsumer(), event);
            if (consumer == null) {
                // The event class changed or a consumer was removed. Do not
                // silently acknowledge it.
                delivery.markAttemptFailed("No consumer named " + delivery.getConsumer(), 0);
                deliveryRepository.save(delivery);
                billingMetrics.outboxDelivery(delivery.getConsumer(), "failed");
                allDelivered = false;
                deadLettered = true;
                lastError = delivery.getLastError();
                continue;
            }

            try {
                consumer.deliver(event);
                delivery.markDelivered();
                deliveryRepository.save(delivery);
                billingMetrics.outboxDelivery(delivery.getConsumer(), "delivered");
                log.debug("{} DELIVERED correlationId={} consumer={} eventType={}",
                        LOG_PREFIX, correlationId, delivery.getConsumer(), event.getEventType());
            } catch (Exception e) {
                long backoff = calculateBackoff(delivery.getAttempts() + 1);
                delivery.markAttemptFailed(e.getMessage(), backoff);
                deliveryRepository.save(delivery);
                billingMetrics.outboxDelivery(delivery.getConsumer(), "failed");
                allDelivered = false;
                failedThisRun = true;
                lastError = e.getMessage();
                if (!delivery.isDeadLettered() && delivery.getNextAttemptAt() != null) {
                    if (nextAttemptAt == null || delivery.getNextAttemptAt().isBefore(nextAttemptAt)) {
                        nextAttemptAt = delivery.getNextAttemptAt();
                    }
                }
                log.warn("{} DELIVERY_FAILED correlationId={} consumer={} eventType={} attempts={} status={} error={}",
                        LOG_PREFIX, correlationId, delivery.getConsumer(), event.getEventType(),
                        delivery.getAttempts(), delivery.getStatus(), e.getMessage());
                if (delivery.isDeadLettered()) {
                    deadLettered = true;
                }
            }
        }

        return new DeliveryOutcome(allDelivered, deadLettered, failedThisRun, lastError, nextAttemptAt);
    }

    private List<OutboxDelivery> ensureDeliveries(OutboxEvent outboxEvent, DomainEvent event) {
        Map<String, OutboxDelivery> existing = deliveryRepository
                .findByOutboxEventIdOrderByIdAsc(outboxEvent.getId())
                .stream()
                .collect(Collectors.toMap(OutboxDelivery::getConsumer, Function.identity(),
                        (first, ignored) -> first));

        List<OutboxDelivery> deliveries = new ArrayList<>();
        for (OutboxConsumer consumer : consumers) {
            if (!consumer.supports(event)) {
                continue;
            }

            OutboxDelivery delivery = existing.get(consumer.name());
            if (delivery == null) {
                delivery = OutboxDelivery.builder()
                        .outboxEventId(outboxEvent.getId())
                        .consumer(consumer.name())
                        .status(com.billforge.billing.entity.OutboxDeliveryStatus.PENDING)
                        .attempts(0)
                        .maxAttempts(outboxEvent.getMaxRetries())
                        .build();
                delivery = deliveryRepository.save(delivery);
                log.debug("{} DELIVERY_CREATED eventId={} consumer={}",
                        LOG_PREFIX, outboxEvent.getId(), consumer.name());
            }
            deliveries.add(delivery);
        }
        return deliveries;
    }

    private OutboxConsumer consumerFor(String name, DomainEvent event) {
        return consumers.stream()
                .filter(consumer -> consumer.name().equals(name) && consumer.supports(event))
                .findFirst()
                .orElse(null);
    }

    private void deadLetter(OutboxEvent outboxEvent, String error) {
        outboxEvent.markFailed();
        outboxEvent.setLastError(error);
        outboxRepository.save(outboxEvent);
        log.error("{} DEAD_LETTER eventType={} eventId={} aggregateType={} aggregateId={} error={}",
                LOG_PREFIX, outboxEvent.getEventType(), outboxEvent.getId(),
                outboxEvent.getAggregateType(), outboxEvent.getAggregateId(), error);
    }

    private void handleFailure(OutboxEvent outboxEvent, Exception e, String correlationId, long durationMs) {
        ErrorType errorType = classifyError(e);

        log.error("{} FAILED correlationId={} eventType={} errorType={} error={} durationMs={}",
                LOG_PREFIX, correlationId, outboxEvent.getEventType(),
                errorType, e.getMessage(), durationMs);

        outboxEvent.markFailed(errorType, e.getMessage());
        outboxRepository.save(outboxEvent);

        if (outboxEvent.getStatus() == OutboxStatus.FAILED) {
            log.error("{} DEAD_LETTER correlationId={} eventType={} totalRetries={} finalError={}",
                    LOG_PREFIX, correlationId, outboxEvent.getEventType(),
                    outboxEvent.getRetryCount(), e.getMessage());
            billingMetrics.outboxEvent(outboxEvent.getEventType(), "dead_letter");
        } else {
            long backoffSeconds = calculateBackoff(outboxEvent.getRetryCount());
            log.warn("{} RETRY_SCHEDULED correlationId={} eventType={} retryCount={} backoffSeconds={}",
                    LOG_PREFIX, correlationId, outboxEvent.getEventType(),
                    outboxEvent.getRetryCount(), backoffSeconds);
            billingMetrics.outboxEvent(outboxEvent.getEventType(), "retry");
        }
    }

    private ErrorType classifyError(Exception e) {
        if (e instanceof IllegalArgumentException || e instanceof IllegalStateException) {
            return ErrorType.VALIDATION;
        }
        if (e instanceof jakarta.mail.MessagingException) {
            return ErrorType.TRANSIENT;
        }
        if (e.getCause() instanceof java.net.SocketTimeoutException ||
            e.getCause() instanceof java.net.ConnectException) {
            return ErrorType.TRANSIENT;
        }
        if (e instanceof RuntimeException && e.getMessage() != null &&
            e.getMessage().contains("Failed to deserialize")) {
            return ErrorType.PERMANENT;
        }
        return ErrorType.UNKNOWN;
    }

    private long calculateBackoff(int retryCount) {
        if (retryCount <= 1) {
            return 60;
        }
        return (long) Math.pow(5, retryCount - 1) * 60;
    }

    private long waitSeconds(Instant nextAttemptAt) {
        if (nextAttemptAt == null) {
            return 60;
        }
        long seconds = Duration.between(Instant.now(), nextAttemptAt).getSeconds();
        return Math.max(1, seconds);
    }

    private DomainEvent deserialize(OutboxEvent outboxEvent) {
        try {
            Class<?> clazz = Class.forName(outboxEvent.getEventClass());
            Object event = objectMapper.readValue(outboxEvent.getPayload(), clazz);
            if (!(event instanceof DomainEvent domainEvent)) {
                throw new IllegalStateException("Event class does not implement DomainEvent: "
                        + outboxEvent.getEventClass());
            }
            return domainEvent;
        } catch (Exception e) {
            throw new RuntimeException("Failed to deserialize outbox event: " +
                    outboxEvent.getEventType() + " - " + e.getMessage(), e);
        }
    }

    private record DeliveryOutcome(boolean allDelivered, boolean deadLettered,
                                   boolean failedThisRun, String lastError,
                                   Instant nextAttemptAt) {
    }
}

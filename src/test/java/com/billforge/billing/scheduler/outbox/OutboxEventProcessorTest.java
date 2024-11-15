package com.billforge.billing.scheduler.outbox;

import com.billforge.billing.entity.OutboxDelivery;
import com.billforge.billing.entity.OutboxDeliveryStatus;
import com.billforge.billing.metrics.BillingMetrics;
import com.billforge.billing.repository.OutboxDeliveryRepository;
import com.billforge.billing.repository.OutboxEventRepository;
import com.billforge.shared.event.DomainEvent;
import com.billforge.shared.event.billing.BillingEvent;
import com.billforge.shared.event.outbox.OutboxConsumer;
import com.billforge.shared.event.outbox.OutboxEvent;
import com.billforge.shared.event.outbox.OutboxStatus;
import com.billforge.tenant.service.TenantService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Docker-free tests for the durable outbox delivery semantics.
 *
 * <p>The processor is driven directly with a no-op transaction template and
 * deterministic fake consumers. This is the "lost race"/"SMTP down" contract:
 * an event must stay pending until every subscriber confirms, and a retry must
 * only re-invoke the subscriber that failed.</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("Outbox processor durable delivery")
class OutboxEventProcessorTest {

    private static final Long EVENT_ID = 100L;

    @Mock private OutboxEventRepository outboxRepository;
    @Mock private OutboxDeliveryRepository deliveryRepository;
    @Mock private TenantService tenantService;

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final List<OutboxDelivery> deliveryRows = new ArrayList<>();
    private OutboxEventProcessor processor;
    private OutboxEvent event;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        TransactionOperations noTx = new TransactionOperations() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                return action.doInTransaction(mock(TransactionStatus.class));
            }
        };

        processor = new OutboxEventProcessor(
                outboxRepository,
                deliveryRepository,
                tenantService,
                new BillingMetrics(meterRegistry),
                objectMapper,
                List.of(),
                noTx);
        ReflectionTestUtils.setField(processor, "batchSize", 10);

        event = OutboxEvent.builder()
                .eventType("PAYMENT_SUCCEEDED")
                .aggregateType("Payment")
                .aggregateId("7")
                .eventClass(BillingEvent.class.getName())
                .payload("{\"eventType\":\"PAYMENT_SUCCEEDED\",\"tenantId\":1}")
                .status(OutboxStatus.PENDING)
                .retryCount(0)
                .maxRetries(3)
                .build();
        ReflectionTestUtils.setField(event, "id", EVENT_ID);

        lenient().when(outboxRepository.resetStaleEvents(any())).thenReturn(0);
        lenient().when(outboxRepository.findPendingForUpdate(any(), anyInt()))
                .thenReturn(List.of(event));
        lenient().when(outboxRepository.save(any(OutboxEvent.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        lenient().when(deliveryRepository.findByOutboxEventIdOrderByIdAsc(EVENT_ID))
                .thenAnswer(invocation -> List.copyOf(deliveryRows));
        lenient().when(deliveryRepository.save(any(OutboxDelivery.class)))
                .thenAnswer(invocation -> {
                    OutboxDelivery delivery = invocation.getArgument(0);
                    if (delivery.getId() == null) {
                        ReflectionTestUtils.setField(delivery, "id", (long) deliveryRows.size() + 1);
                        deliveryRows.add(delivery);
                    } else {
                        deliveryRows.removeIf(row -> row.getId().equals(delivery.getId()));
                        deliveryRows.add(delivery);
                    }
                    return delivery;
                });
    }

    @Test
    @DisplayName("all consumers confirm before the event is marked PROCESSED")
    void allConsumersConfirm_eventProcessed() {
        FakeConsumer audit = new FakeConsumer("audit", false);
        FakeConsumer email = new FakeConsumer("notification", false);
        processorWith(audit, email);

        processor.processOutboxForTenant();

        assertEquals(OutboxStatus.PROCESSED, event.getStatus());
        assertNotNull(event.getProcessedAt());
        assertEquals(2, deliveryRows.size());
        assertEquals(OutboxDeliveryStatus.DELIVERED, deliveryRows.get(0).getStatus());
        assertEquals(OutboxDeliveryStatus.DELIVERED, deliveryRows.get(1).getStatus());
        assertEquals(1, audit.calls.get());
        assertEquals(1, email.calls.get());
        assertEquals(1.0, meterRegistry.get("billforge.outbox.events")
                .tag("outcome", "processed").counter().count());
    }

    @Test
    @DisplayName("a failed consumer keeps the event pending and retries only that consumer")
    void failedConsumer_isRetriedWithoutDuplicatingSuccessfulOne() {
        FakeConsumer audit = new FakeConsumer("audit", false);
        FakeConsumer email = new FakeConsumer("notification", true);
        processorWith(audit, email);

        processor.processOutboxForTenant();

        assertEquals(OutboxStatus.PENDING, event.getStatus(),
                "the event must not be acknowledged while a delivery is pending");
        assertEquals(1, audit.calls.get());
        assertEquals(1, email.calls.get());

        OutboxDelivery emailDelivery = deliveryRows.stream()
                .filter(d -> d.getConsumer().equals("notification"))
                .findFirst()
                .orElseThrow();
        assertEquals(OutboxDeliveryStatus.PENDING, emailDelivery.getStatus());
        assertEquals(1, emailDelivery.getAttempts());
        assertEquals(1.0, meterRegistry.get("billforge.outbox.deliveries")
                .tag("consumer", "notification").tag("outcome", "failed").counter().count());

        // The delivery backoff has elapsed; the event is polled again.
        email.fail = false;
        emailDelivery.setNextAttemptAt(java.time.Instant.now().minusSeconds(1));

        processor.processOutboxForTenant();

        assertEquals(OutboxStatus.PROCESSED, event.getStatus());
        assertEquals(1, audit.calls.get(), "a confirmed consumer must not be invoked twice");
        assertEquals(2, email.calls.get(), "only the failed consumer is retried");
        assertEquals(OutboxDeliveryStatus.DELIVERED, emailDelivery.getStatus());
    }

    @Test
    @DisplayName("a consumer that exhausts its attempts dead-letters the event")
    void exhaustedConsumer_deadLettersEvent() {
        event.setMaxRetries(1);
        FakeConsumer email = new FakeConsumer("notification", true);
        processorWith(email);

        processor.processOutboxForTenant();

        assertEquals(OutboxStatus.FAILED, event.getStatus());
        assertEquals(OutboxDeliveryStatus.FAILED, deliveryRows.get(0).getStatus());
        assertEquals(1.0, meterRegistry.get("billforge.outbox.events")
                .tag("outcome", "dead_letter").counter().count());
    }

    @Test
    @DisplayName("an event with no registered consumer is dead-lettered, not silently acknowledged")
    void noConsumer_deadLettersEvent() {
        processorWith();

        processor.processOutboxForTenant();

        assertEquals(OutboxStatus.FAILED, event.getStatus());
        assertEquals("No outbox consumer supports event type PAYMENT_SUCCEEDED", event.getLastError());
    }

    @Test
    @DisplayName("an undeserializable payload is dead-lettered as a permanent failure")
    void deserializationFailure_isDeadLettered() {
        event.setPayload("{not-json");
        processorWith(new FakeConsumer("audit", false));

        processor.processOutboxForTenant();

        assertEquals(OutboxStatus.FAILED, event.getStatus());
        assertEquals(1, event.getRetryCount());
        assertNotNull(event.getLastError());
    }

    private void processorWith(OutboxConsumer... consumers) {
        processor = new OutboxEventProcessor(
                outboxRepository,
                deliveryRepository,
                tenantService,
                new BillingMetrics(meterRegistry),
                new ObjectMapper().findAndRegisterModules(),
                List.of(consumers),
                new TransactionOperations() {
                    @Override
                    public <T> T execute(TransactionCallback<T> action) {
                        return action.doInTransaction(mock(TransactionStatus.class));
                    }
                });
        ReflectionTestUtils.setField(processor, "batchSize", 10);
    }

    private static final class FakeConsumer implements OutboxConsumer {
        private final String name;
        private boolean fail;
        private final AtomicInteger calls = new AtomicInteger();

        private FakeConsumer(String name, boolean fail) {
            this.name = name;
            this.fail = fail;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public boolean supports(DomainEvent event) {
            return event instanceof BillingEvent;
        }

        @Override
        public void deliver(DomainEvent event) {
            calls.incrementAndGet();
            if (fail) {
                throw new IllegalStateException("SMTP unavailable");
            }
        }
    }
}

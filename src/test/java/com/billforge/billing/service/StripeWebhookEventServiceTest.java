package com.billforge.billing.service;

import com.billforge.billing.entity.StripeWebhookEvent;
import com.billforge.billing.metrics.BillingMetrics;
import com.billforge.billing.repository.StripeWebhookEventRepository;
import com.billforge.shared.enums.billing.StripeWebhookEventStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("StripeWebhookEventService idempotency")
class StripeWebhookEventServiceTest {

    @Mock
    private StripeWebhookEventRepository repository;
    @Mock
    private BillingMetrics billingMetrics;

    @InjectMocks
    private StripeWebhookEventService service;

    @Test
    @DisplayName("a new delivery is persisted before processing")
    void newEvent_isPersisted() {
        when(repository.saveAndFlush(any(StripeWebhookEvent.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        var registration = service.register("evt_new", "payment_intent.succeeded", "{}");

        assertTrue(registration.shouldProcess());
        assertEquals(1, registration.event().getAttempts());
        assertEquals(StripeWebhookEventStatus.RECEIVED, registration.event().getStatus());
        verify(repository).saveAndFlush(any(StripeWebhookEvent.class));
    }

    @Test
    @DisplayName("an already processed event is acknowledged, not reprocessed")
    void processedEvent_isDuplicate() {
        StripeWebhookEvent processed = StripeWebhookEvent.builder()
                .stripeEventId("evt_done")
                .status(StripeWebhookEventStatus.PROCESSED)
                .attempts(1)
                .build();
        when(repository.findByStripeEventId("evt_done")).thenReturn(Optional.of(processed));

        var registration = service.register("evt_done", "payment_intent.succeeded", "{}");

        assertFalse(registration.shouldProcess());
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("a failed event is retried and its attempt counter increases")
    void failedEvent_isRetried() {
        StripeWebhookEvent failed = StripeWebhookEvent.builder()
                .stripeEventId("evt_failed")
                .status(StripeWebhookEventStatus.FAILED)
                .attempts(2)
                .lastError("payment not found")
                .build();
        when(repository.findByStripeEventId("evt_failed")).thenReturn(Optional.of(failed));

        var registration = service.register("evt_failed", "payment_intent.succeeded", "{}");

        assertTrue(registration.shouldProcess());
        assertEquals(3, registration.event().getAttempts());
        assertEquals(StripeWebhookEventStatus.RECEIVED, registration.event().getStatus());
        assertEquals(null, registration.event().getLastError());
    }

    @Test
    @DisplayName("a concurrent insert race falls back to the stored event")
    void concurrentInsert_isDeduplicated() {
        StripeWebhookEvent existing = StripeWebhookEvent.builder()
                .stripeEventId("evt_race")
                .status(StripeWebhookEventStatus.RECEIVED)
                .attempts(1)
                .build();
        when(repository.findByStripeEventId("evt_race"))
                .thenReturn(Optional.empty(), Optional.of(existing));
        when(repository.saveAndFlush(any(StripeWebhookEvent.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate event id"));

        var registration = service.register("evt_race", "payment_intent.succeeded", "{}");

        assertTrue(registration.shouldProcess());
        assertEquals(2, registration.event().getAttempts());
    }

    @Test
    @DisplayName("markProcessed records tenant, timestamp and status")
    void markProcessed_recordsTerminalState() {
        StripeWebhookEvent event = StripeWebhookEvent.builder()
                .stripeEventId("evt_ok")
                .status(StripeWebhookEventStatus.RECEIVED)
                .attempts(1)
                .build();
        when(repository.findByStripeEventId("evt_ok")).thenReturn(Optional.of(event));

        service.markProcessed("evt_ok", 9L);

        ArgumentCaptor<StripeWebhookEvent> captor = ArgumentCaptor.forClass(StripeWebhookEvent.class);
        verify(repository).save(captor.capture());
        assertEquals(StripeWebhookEventStatus.PROCESSED, captor.getValue().getStatus());
        assertEquals(9L, captor.getValue().getTenantId());
        assertTrue(captor.getValue().getProcessedAt() != null);
    }

    @Test
    @DisplayName("markFailed stores the routing error for retry diagnostics")
    void markFailed_recordsError() {
        StripeWebhookEvent event = StripeWebhookEvent.builder()
                .stripeEventId("evt_bad")
                .status(StripeWebhookEventStatus.RECEIVED)
                .attempts(1)
                .build();
        when(repository.findByStripeEventId("evt_bad")).thenReturn(Optional.of(event));

        service.markFailed("evt_bad", 9L, "payment missing");

        assertEquals(StripeWebhookEventStatus.FAILED, event.getStatus());
        assertEquals("payment missing", event.getLastError());
        assertEquals(9L, event.getTenantId());
    }
}

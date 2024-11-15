package com.billforge.billing.event.outbox;

import com.billforge.billing.repository.OutboxEventRepository;
import com.billforge.shared.enums.notification.NotificationEvent;
import com.billforge.shared.event.billing.BillingEvent;
import com.billforge.shared.event.billing.PaymentCapturedEvent;
import com.billforge.shared.event.outbox.OutboxEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("OutboxEventPublisher")
class OutboxEventPublisherTest {

    @Mock
    private OutboxEventRepository outboxRepository;

    private OutboxEventPublisher publisher;

    @BeforeEach
    void setUp() {
        publisher = new OutboxEventPublisher(outboxRepository, new ObjectMapper().findAndRegisterModules());
        ReflectionTestUtils.setField(publisher, "maxRetries", 5);
    }

    @Test
    @DisplayName("repeated legitimate events for the same aggregate are not dropped")
    void repeatedEvents_areNotDropped() {
        BillingEvent login = BillingEvent.builder()
                .eventType(NotificationEvent.USER_LOGIN)
                .build();

        publisher.save(login, "User", 7L);
        publisher.save(login, "User", 7L);

        ArgumentCaptor<OutboxEvent> captor = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxRepository, times(2)).save(captor.capture());
        List<OutboxEvent> saved = captor.getAllValues();
        assertNull(saved.get(0).getIdempotencyKey());
        assertNull(saved.get(1).getIdempotencyKey());
        verify(outboxRepository, never()).existsByIdempotencyKey(any());
    }

    @Test
    @DisplayName("an explicit business key deduplicates retries")
    void explicitKey_deduplicates() {
        when(outboxRepository.existsByIdempotencyKey("payment-captured:invoice:42"))
                .thenReturn(true);
        BillingEvent event = BillingEvent.builder()
                .eventType(NotificationEvent.PAYMENT_CAPTURED)
                .build();

        publisher.save(event, "Invoice", 42L, "payment-captured:invoice:42");

        verify(outboxRepository, never()).save(any());
    }

    @Test
    @DisplayName("the explicit key is persisted when it is new")
    void explicitKey_isPersisted() {
        when(outboxRepository.existsByIdempotencyKey("payment-captured:invoice:42"))
                .thenReturn(false);
        BillingEvent event = BillingEvent.builder()
                .eventType(NotificationEvent.PAYMENT_CAPTURED)
                .build();

        publisher.save(event, "Invoice", 42L, "payment-captured:invoice:42");

        ArgumentCaptor<OutboxEvent> captor = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxRepository).save(captor.capture());
        assertEquals("payment-captured:invoice:42", captor.getValue().getIdempotencyKey());
        assertEquals("Invoice", captor.getValue().getAggregateType());
        assertEquals("42", captor.getValue().getAggregateId());
    }

    @Test
    @DisplayName("payment captured events survive an outbox round-trip")
    void paymentCapturedEvent_roundTrips() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        PaymentCapturedEvent event = PaymentCapturedEvent.builder()
                .eventType(NotificationEvent.PAYMENT_CAPTURED)
                .tenantId(1L)
                .invoiceId(42L)
                .build();

        String payload = mapper.writeValueAsString(event);
        PaymentCapturedEvent restored = mapper.readValue(payload, PaymentCapturedEvent.class);

        assertEquals(1L, restored.getTenantId());
        assertEquals(42L, restored.getInvoiceId());
        assertEquals("PAYMENT_CAPTURED", restored.getEventType());
    }
}

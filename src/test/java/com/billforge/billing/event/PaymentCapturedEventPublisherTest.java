package com.billforge.billing.event;

import com.billforge.billing.event.outbox.OutboxEventPublisher;
import com.billforge.shared.enums.notification.NotificationEvent;
import com.billforge.shared.event.billing.PaymentCapturedEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
@DisplayName("PaymentCapturedEventPublisher")
class PaymentCapturedEventPublisherTest {

    @Mock
    private OutboxEventPublisher outboxEventPublisher;
    @Mock
    private ApplicationEventPublisher eventPublisher;

    @InjectMocks
    private PaymentCapturedEventPublisher publisher;

    @Test
    @DisplayName("persists in the outbox and publishes the in-process event")
    void publish_writesOutboxAndPublishesEvent() {
        PaymentCapturedEvent event = event(42L);

        publisher.publish(event);

        ArgumentCaptor<PaymentCapturedEvent> captor = ArgumentCaptor.forClass(PaymentCapturedEvent.class);
        verify(outboxEventPublisher).save(
                captor.capture(),
                eq("Invoice"),
                eq(42L),
                eq("payment-captured:invoice:42"));
        assertEquals(42L, captor.getValue().getInvoiceId());
        verify(eventPublisher).publishEvent(event);
    }

    @Test
    @DisplayName("outbox failure is not swallowed and nothing is published in-process")
    void publish_outboxFailure_propagates() {
        doThrow(new IllegalStateException("outbox unavailable"))
                .when(outboxEventPublisher).save(any(), any(), any(), any());

        assertThrows(IllegalStateException.class, () -> publisher.publish(event(42L)));

        verify(eventPublisher, never()).publishEvent(any());
    }

    private static PaymentCapturedEvent event(Long invoiceId) {
        return PaymentCapturedEvent.builder()
                .eventType(NotificationEvent.PAYMENT_CAPTURED)
                .tenantId(1L)
                .invoiceId(invoiceId)
                .build();
    }
}

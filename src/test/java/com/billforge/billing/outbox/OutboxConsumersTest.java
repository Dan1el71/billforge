package com.billforge.billing.outbox;

import com.billforge.admin.outbox.AuditOutboxConsumer;
import com.billforge.admin.service.AuditLogWriter;
import com.billforge.billing.event.outbox.PaymentCapturedOutboxConsumer;
import com.billforge.billing.service.SubscriptionService;
import com.billforge.notification.outbox.NotificationOutboxConsumer;
import com.billforge.notification.service.NotificationService;
import com.billforge.shared.event.audit.AuditLogEvent;
import com.billforge.shared.event.auth.AuthNotificationEvent;
import com.billforge.shared.event.billing.BillingEvent;
import com.billforge.shared.event.billing.PaymentCapturedEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@DisplayName("Outbox consumer adapters")
class OutboxConsumersTest {

    @Test
    @DisplayName("audit consumer writes the audit row and propagates failures")
    void auditConsumer_propagatesFailure() {
        AuditLogWriter writer = mock(AuditLogWriter.class);
        AuditOutboxConsumer consumer = new AuditOutboxConsumer(writer);
        AuditLogEvent event = AuditLogEvent.builder().description("test").build();

        assertTrue(consumer.supports(event));
        assertFalse(consumer.supports(BillingEvent.builder().build()));
        consumer.deliver(event);
        verify(writer).write(event);

        doThrow(new IllegalStateException("db down")).when(writer).write(any());
        assertThrows(IllegalStateException.class, () -> consumer.deliver(event));
    }

    @Test
    @DisplayName("notification consumer routes billing and auth events synchronously")
    void notificationConsumer_routesBothTypes() {
        NotificationService notificationService = mock(NotificationService.class);
        NotificationOutboxConsumer consumer = new NotificationOutboxConsumer(notificationService);

        BillingEvent billing = BillingEvent.builder().build();
        AuthNotificationEvent auth = AuthNotificationEvent.builder().build();

        consumer.deliver(billing);
        consumer.deliver(auth);

        verify(notificationService).deliverBillingEvent(billing);
        verify(notificationService).deliverAuthEvent(auth);
        assertFalse(consumer.supports(AuditLogEvent.builder().build()));
    }

    @Test
    @DisplayName("subscription consumer forwards payment-captured events")
    void paymentCapturedConsumer_forwardsEvent() {
        SubscriptionService subscriptionService = mock(SubscriptionService.class);
        PaymentCapturedOutboxConsumer consumer =
                new PaymentCapturedOutboxConsumer(subscriptionService);
        PaymentCapturedEvent event = new PaymentCapturedEvent();
        event.setInvoiceId(42L);

        assertTrue(consumer.supports(event));
        consumer.deliver(event);

        verify(subscriptionService).onPaymentCaptured(event);
    }
}

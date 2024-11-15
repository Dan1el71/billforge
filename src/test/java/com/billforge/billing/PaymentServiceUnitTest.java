package com.billforge.billing;

import com.billforge.billing.dto.PaymentIntentResult;
import com.billforge.billing.dto.PaymentResponse;
import com.billforge.billing.dto.RefundResult;
import com.billforge.billing.dto.VerifyPaymentRequest;
import com.billforge.billing.entity.Invoice;
import com.billforge.billing.entity.Payment;
import com.billforge.billing.event.PaymentCapturedEventPublisher;
import com.billforge.billing.event.outbox.OutboxEventPublisher;
import com.billforge.billing.gateway.PaymentGatewayPort;
import com.billforge.billing.mapper.PaymentMapper;
import com.billforge.billing.metrics.BillingMetrics;
import com.billforge.billing.repository.InvoiceRepository;
import com.billforge.billing.repository.PaymentRepository;
import com.billforge.billing.repository.SubscriptionRepository;
import com.billforge.billing.service.InvoiceService;
import com.billforge.billing.service.PaymentService;
import com.billforge.shared.enums.billing.InvoiceStatus;
import com.billforge.shared.enums.billing.PaymentStatus;
import com.billforge.shared.event.billing.PaymentCapturedEvent;
import com.billforge.shared.exception.PaymentException;
import com.billforge.shared.exception.ResourceException;
import com.billforge.tenant.service.TenantService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Pure unit tests for the payment state machine and the payment -> upgrade
 * bridge. No Spring context / Docker required.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("PaymentService unit tests")
class PaymentServiceUnitTest {

    private static final String PAYMENT_INTENT = "pi_unit_test";

    @Mock
    private PaymentRepository paymentRepository;
    @Mock
    private InvoiceRepository invoiceRepository;
    @Mock
    private InvoiceService invoiceService;
    @Mock
    private PaymentCapturedEventPublisher paymentCapturedEventPublisher;
    @Mock
    private PaymentGatewayPort paymentGateway;
    @Mock
    private OutboxEventPublisher outboxEventPublisher;
    @Mock
    private SubscriptionRepository subscriptionRepository;
    @Mock
    private TenantService tenantService;
    @Mock
    private PaymentMapper paymentMapper;
    @Mock
    private BillingMetrics billingMetrics;

    @InjectMocks
    private PaymentService paymentService;

    private Payment payment;

    @BeforeEach
    void setUp() {
        payment = Payment.builder()
                .invoiceId(10L)
                .amount(new BigDecimal("100.00"))
                .currency("USD")
                .status(PaymentStatus.PENDING)
                .stripePaymentIntentId(PAYMENT_INTENT)
                .idempotencyKey("pay-1-10")
                .retryCount(0)
                .refundedAmount(BigDecimal.ZERO)
                .build();
        setId(payment, 1L);

        lenient().when(paymentMapper.toResponse(any(Payment.class))).thenAnswer(invocation -> {
            Payment source = invocation.getArgument(0);
            return PaymentResponse.builder()
                    .id(source.getId())
                    .invoiceId(source.getInvoiceId())
                    .status(source.getStatus())
                    .refundedAmount(source.getRefundedAmount())
                    .build();
        });
    }

    @Nested
    @DisplayName("webhook / verify ordering")
    class PaymentOrderingTests {

        @Test
        @DisplayName("webhook first captures payment and publishes the captured event")
        void webhookFirst_publishesCapturedEvent() {
            when(paymentRepository.findByStripePaymentIntentId(PAYMENT_INTENT))
                    .thenReturn(Optional.of(payment));

            paymentService.handlePaymentSuccess(PAYMENT_INTENT);

            assertEquals(PaymentStatus.SUCCEEDED, payment.getStatus());
            assertNotNull(payment.getPaidAt());
            verify(invoiceService).markInvoicePaid(eq(10L), eq(PAYMENT_INTENT), any());
            verify(paymentCapturedEventPublisher).publish(any(PaymentCapturedEvent.class));
        }

        @Test
        @DisplayName("verify after webhook does not capture or publish twice")
        void verifyAfterWebhook_doesNotDuplicateActivation() {
            when(paymentRepository.findByStripePaymentIntentId(PAYMENT_INTENT))
                    .thenReturn(Optional.of(payment));
            paymentService.handlePaymentSuccess(PAYMENT_INTENT);

            VerifyPaymentRequest request = VerifyPaymentRequest.builder()
                    .paymentIntentId(PAYMENT_INTENT)
                    .build();
            PaymentResponse response = paymentService.verifyAndCapturePayment(request);

            assertEquals(PaymentStatus.SUCCEEDED, response.getStatus());
            verify(paymentGateway, never()).verifyPayment(anyString());
            verify(invoiceService, times(1)).markInvoicePaid(eq(10L), eq(PAYMENT_INTENT), any());
            verify(paymentCapturedEventPublisher, times(1)).publish(any(PaymentCapturedEvent.class));
        }

        @Test
        @DisplayName("success webhook for an unknown payment fails so Stripe retries")
        void missingPayment_throwsInsteadOfBeingAcknowledged() {
            when(paymentRepository.findByStripePaymentIntentId("pi_unknown"))
                    .thenReturn(Optional.empty());

            assertThrows(ResourceException.class,
                    () -> paymentService.handlePaymentSuccess("pi_unknown"));

            verify(invoiceService, never()).markInvoicePaid(anyLong(), anyString(), any());
            verify(paymentCapturedEventPublisher, never()).publish(any());
        }

        @Test
        @DisplayName("failure webhook for an unknown payment fails so Stripe retries")
        void missingPaymentFailure_throwsInsteadOfBeingAcknowledged() {
            when(paymentRepository.findByStripePaymentIntentId("pi_unknown"))
                    .thenReturn(Optional.empty());

            assertThrows(ResourceException.class,
                    () -> paymentService.handlePaymentFailure("pi_unknown", "card_declined", "declined"));

            verify(outboxEventPublisher, never()).save(any(), anyString(), any());
        }

        @Test
        @DisplayName("duplicate success webhook is idempotent")
        void duplicateSuccessWebhook_isIdempotent() {
            when(paymentRepository.findByStripePaymentIntentId(PAYMENT_INTENT))
                    .thenReturn(Optional.of(payment));

            paymentService.handlePaymentSuccess(PAYMENT_INTENT);
            paymentService.handlePaymentSuccess(PAYMENT_INTENT);

            verify(paymentCapturedEventPublisher, times(1)).publish(any(PaymentCapturedEvent.class));
        }

        @Test
        @DisplayName("publication failure is not swallowed so the transaction can roll back")
        void publicationFailure_propagates() {
            when(paymentRepository.findByStripePaymentIntentId(PAYMENT_INTENT))
                    .thenReturn(Optional.of(payment));
            doThrow(new IllegalStateException("outbox unavailable"))
                    .when(paymentCapturedEventPublisher).publish(any(PaymentCapturedEvent.class));

            assertThrows(IllegalStateException.class,
                    () -> paymentService.handlePaymentSuccess(PAYMENT_INTENT));

            verify(paymentCapturedEventPublisher).publish(any(PaymentCapturedEvent.class));
        }

        @Test
        @DisplayName("late failure webhook cannot degrade a captured payment")
        void lateFailure_doesNotDegradeCapturedPayment() {
            payment.setStatus(PaymentStatus.SUCCEEDED);
            payment.setPaidAt(java.time.Instant.now());
            when(paymentRepository.findByStripePaymentIntentId(PAYMENT_INTENT))
                    .thenReturn(Optional.of(payment));

            paymentService.handlePaymentFailure(PAYMENT_INTENT, "card_declined", "declined");

            assertEquals(PaymentStatus.SUCCEEDED, payment.getStatus());
            assertNull(payment.getFailureCode());
            verify(outboxEventPublisher, never()).save(any(), anyString(), any());
        }

        @Test
        @DisplayName("failure before success still allows the later success to capture")
        void failureThenSuccess_captures() {
            when(paymentRepository.findByStripePaymentIntentId(PAYMENT_INTENT))
                    .thenReturn(Optional.of(payment));

            paymentService.handlePaymentFailure(PAYMENT_INTENT, "card_declined", "declined");
            assertEquals(PaymentStatus.FAILED, payment.getStatus());

            paymentService.handlePaymentSuccess(PAYMENT_INTENT);

            assertEquals(PaymentStatus.SUCCEEDED, payment.getStatus());
            verify(paymentCapturedEventPublisher).publish(any(PaymentCapturedEvent.class));
        }
    }

    @Nested
    @DisplayName("processPayment")
    class ProcessPaymentTests {

        @Test
        @DisplayName("charges the invoice total, which is the upgrade quote")
        void processPayment_chargesInvoiceTotal() {
            Invoice invoice = Invoice.builder()
                    .subscriptionId(5L)
                    .invoiceNumber("INV-UPGRADE-1")
                    .status(InvoiceStatus.OPEN)
                    .subtotal(new BigDecimal("1234.56"))
                    .totalAmount(new BigDecimal("1234.56"))
                    .currency("USD")
                    .build();
            setId(invoice, 10L);

            when(invoiceRepository.findById(10L)).thenReturn(Optional.of(invoice));
            when(paymentRepository.findByIdempotencyKey("pay-1-10")).thenReturn(Optional.empty());
            when(paymentGateway.createPaymentIntent(123456L, "USD", "pay-1-10", 1L))
                    .thenReturn(PaymentIntentResult.builder()
                            .paymentIntentId("pi_upgrade")
                            .amount(123456L)
                            .currency("USD")
                            .build());

            com.billforge.shared.multitenancy.TenantContext.setTenantId(1L);
            try {
                PaymentIntentResult result = paymentService.processPayment(10L);

                assertEquals(123456L, result.getAmount());
                ArgumentCaptor<Payment> paymentCaptor = ArgumentCaptor.forClass(Payment.class);
                verify(paymentRepository).save(paymentCaptor.capture());
                assertEquals(new BigDecimal("1234.56"), paymentCaptor.getValue().getAmount());
                assertEquals("USD", paymentCaptor.getValue().getCurrency());
            } finally {
                com.billforge.shared.multitenancy.TenantContext.clear();
            }
        }
    }

    @Nested
    @DisplayName("refunds")
    class RefundTests {

        @BeforeEach
        void markCaptured() {
            payment.setStatus(PaymentStatus.SUCCEEDED);
            payment.setPaidAt(java.time.Instant.now());
        }

        @Test
        @DisplayName("partial refund accumulates and keeps the remainder refundable")
        void partialRefund_thenSecondPartial_reachesRefunded() {
            when(paymentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(payment));
            when(paymentGateway.refundPayment(PAYMENT_INTENT, 4000L))
                    .thenReturn(RefundResult.builder().success(true).amountRefunded(4000L).build());
            when(paymentGateway.refundPayment(PAYMENT_INTENT, 6000L))
                    .thenReturn(RefundResult.builder().success(true).amountRefunded(6000L).build());

            PaymentResponse first = paymentService.refundPayment(1L, 40L);

            assertEquals(PaymentStatus.PARTIALLY_REFUNDED, first.getStatus());
            assertEquals(new BigDecimal("40.00"), payment.getRefundedAmount());

            PaymentResponse second = paymentService.refundPayment(1L, 60L);

            assertEquals(PaymentStatus.REFUNDED, second.getStatus());
            assertEquals(new BigDecimal("100.00"), payment.getRefundedAmount());
            verify(paymentGateway).refundPayment(PAYMENT_INTENT, 4000L);
            verify(paymentGateway).refundPayment(PAYMENT_INTENT, 6000L);
        }

        @Test
        @DisplayName("refund above the remaining amount is rejected before calling Stripe")
        void excessiveRefund_isRejected() {
            payment.setStatus(PaymentStatus.PARTIALLY_REFUNDED);
            payment.setRefundedAmount(new BigDecimal("40.00"));
            when(paymentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(payment));

            assertThrows(ResourceException.class, () -> paymentService.refundPayment(1L, 70L));

            verify(paymentGateway, never()).refundPayment(anyString(), anyLong());
            assertEquals(new BigDecimal("40.00"), payment.getRefundedAmount());
            assertEquals(PaymentStatus.PARTIALLY_REFUNDED, payment.getStatus());
        }

        @Test
        @DisplayName("amount zero refunds the full remaining amount (controller contract)")
        void zeroAmount_refundsRemaining() {
            payment.setStatus(PaymentStatus.PARTIALLY_REFUNDED);
            payment.setRefundedAmount(new BigDecimal("20.00"));
            when(paymentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(payment));
            when(paymentGateway.refundPayment(PAYMENT_INTENT, 8000L))
                    .thenReturn(RefundResult.builder().success(true).amountRefunded(8000L).build());

            PaymentResponse response = paymentService.refundPayment(1L, 0L);

            assertEquals(PaymentStatus.REFUNDED, response.getStatus());
            assertEquals(new BigDecimal("100.00"), payment.getRefundedAmount());
        }

        @Test
        @DisplayName("null amount refunds the full remaining amount")
        void nullAmount_refundsRemaining() {
            when(paymentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(payment));
            when(paymentGateway.refundPayment(PAYMENT_INTENT, 10000L))
                    .thenReturn(RefundResult.builder().success(true).amountRefunded(10000L).build());

            PaymentResponse response = paymentService.refundPayment(1L, null);

            assertEquals(PaymentStatus.REFUNDED, response.getStatus());
            assertEquals(new BigDecimal("100.00"), payment.getRefundedAmount());
        }

        @Test
        @DisplayName("pending payments cannot be refunded")
        void pendingPayment_cannotBeRefunded() {
            payment.setStatus(PaymentStatus.PENDING);
            payment.setPaidAt(null);
            when(paymentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(payment));

            assertThrows(ResourceException.class, () -> paymentService.refundPayment(1L, 10L));
            verify(paymentGateway, never()).refundPayment(anyString(), anyLong());
        }

        @Test
        @DisplayName("a fully refunded payment cannot be refunded again")
        void fullyRefunded_cannotBeRefundedAgain() {
            payment.setStatus(PaymentStatus.REFUNDED);
            payment.setRefundedAmount(new BigDecimal("100.00"));
            when(paymentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(payment));

            assertThrows(ResourceException.class, () -> paymentService.refundPayment(1L, 10L));

            verify(paymentGateway, never()).refundPayment(anyString(), anyLong());
        }

        @Test
        @DisplayName("gateway failure leaves the payment unchanged")
        void gatewayFailure_leavesPaymentUnchanged() {
            when(paymentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(payment));
            when(paymentGateway.refundPayment(PAYMENT_INTENT, 4000L))
                    .thenReturn(RefundResult.builder().success(false).failureReason("declined").build());

            assertThrows(PaymentException.class, () -> paymentService.refundPayment(1L, 40L));

            assertEquals(BigDecimal.ZERO, payment.getRefundedAmount());
            assertEquals(PaymentStatus.SUCCEEDED, payment.getStatus());
        }
    }

    private static void setId(Object entity, Long id) {
        org.springframework.test.util.ReflectionTestUtils.setField(entity, "id", id);
    }
}

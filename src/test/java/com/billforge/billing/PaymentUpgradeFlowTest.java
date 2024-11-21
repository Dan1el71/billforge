package com.billforge.billing;

import com.billforge.billing.dto.PaymentResponse;
import com.billforge.billing.dto.VerifyPaymentRequest;
import com.billforge.billing.entity.Payment;
import com.billforge.billing.entity.Subscription;
import com.billforge.billing.event.PaymentCapturedEventPublisher;
import com.billforge.billing.event.outbox.OutboxEventPublisher;
import com.billforge.billing.gateway.PaymentGatewayPort;
import com.billforge.billing.mapper.PaymentMapper;
import com.billforge.billing.mapper.SubscriptionMapper;
import com.billforge.billing.metrics.BillingMetrics;
import com.billforge.billing.repository.InvoiceRepository;
import com.billforge.billing.repository.PaymentRepository;
import com.billforge.billing.repository.SubscriptionRepository;
import com.billforge.billing.service.InvoiceService;
import com.billforge.billing.service.PaymentService;
import com.billforge.billing.service.ProrationService;
import com.billforge.billing.service.SubscriptionService;
import com.billforge.shared.enums.billing.BillingCycle;
import com.billforge.shared.enums.billing.PaymentStatus;
import com.billforge.shared.enums.billing.SubscriptionStatus;
import com.billforge.shared.event.billing.PaymentCapturedEvent;
import com.billforge.tenant.entity.Plan;
import com.billforge.tenant.repository.PlanRepository;
import com.billforge.tenant.service.PlanService;
import com.billforge.tenant.service.TenantService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * End-to-end (no Spring context) regression test for the webhook/verify race:
 * a captured payment must activate the pending subscription upgrade exactly
 * once, regardless of which path processes it first.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("Payment captured -> subscription upgrade")
class PaymentUpgradeFlowTest {

    private static final String PAYMENT_INTENT = "pi_flow_test";
    private static final Long INVOICE_ID = 10L;

    @Mock
    private PaymentRepository paymentRepository;
    @Mock
    private InvoiceRepository invoiceRepository;
    @Mock
    private InvoiceService invoiceService;
    @Mock
    private PaymentGatewayPort paymentGateway;
    @Mock
    private OutboxEventPublisher outboxEventPublisher;
    @Mock
    private TenantService tenantService;
    @Mock
    private PaymentMapper paymentMapper;
    @Mock
    private PlanService planService;
    @Mock
    private PlanRepository planRepository;
    @Mock
    private ProrationService prorationService;
    @Mock
    private SubscriptionMapper subscriptionMapper;

    private SubscriptionRepository subscriptionRepository;
    private Subscription subscription;
    private Payment payment;
    private PaymentService paymentService;

    @BeforeEach
    void setUp() {
        Plan freePlan = Plan.builder().code("FREE").name("FREE").displayName("Free").isActive(true).build();
        setId(freePlan, 1L);
        Plan proPlan = Plan.builder().code("PRO").name("PRO").displayName("Pro").isActive(true).build();
        setId(proPlan, 2L);

        subscription = Subscription.builder()
                .planId(1L)
                .status(SubscriptionStatus.ACTIVE)
                .billingCycle(BillingCycle.MONTHLY)
                .upgradePendingInvoiceId(INVOICE_ID)
                .upgradePendingPlanId(2L)
                .upgradePendingPaymentIntentId(PAYMENT_INTENT)
                .build();
        setId(subscription, 5L);

        payment = Payment.builder()
                .invoiceId(INVOICE_ID)
                .amount(new BigDecimal("999.00"))
                .currency("USD")
                .status(PaymentStatus.PENDING)
                .stripePaymentIntentId(PAYMENT_INTENT)
                .idempotencyKey("pay-1-" + INVOICE_ID)
                .retryCount(0)
                .refundedAmount(BigDecimal.ZERO)
                .build();
        setId(payment, 1L);

        subscriptionRepository = mock(SubscriptionRepository.class);
        when(subscriptionRepository.findByUpgradePendingInvoiceId(any()))
                .thenAnswer(invocation -> pendingLookup(invocation.getArgument(0)));
        when(subscriptionRepository.findByUpgradePendingInvoiceIdForUpdate(any()))
                .thenAnswer(invocation -> pendingLookup(invocation.getArgument(0)));
        when(subscriptionRepository.save(any(Subscription.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        when(planService.getPlanById(1L)).thenReturn(freePlan);
        when(planService.getPlanById(2L)).thenReturn(proPlan);
        when(planService.getPriceMonthly(2L)).thenReturn(new BigDecimal("999"));
        when(tenantService.fetchTenantName()).thenReturn("Acme");

        when(paymentRepository.findByStripePaymentIntentId(PAYMENT_INTENT))
                .thenReturn(Optional.of(payment));
        when(paymentGateway.verifyPayment(PAYMENT_INTENT)).thenReturn(true);
        when(paymentMapper.toResponse(any(Payment.class))).thenAnswer(invocation -> {
            Payment source = invocation.getArgument(0);
            return PaymentResponse.builder()
                    .id(source.getId())
                    .invoiceId(source.getInvoiceId())
                    .status(source.getStatus())
                    .build();
        });

        SubscriptionService subscriptionService = new SubscriptionService(
                subscriptionRepository,
                planService,
                planRepository,
                tenantService,
                invoiceService,
                mock(PaymentService.class),
                prorationService,
                outboxEventPublisher,
                subscriptionMapper,
                new BillingMetrics(new io.micrometer.core.instrument.simple.SimpleMeterRegistry()));

        ApplicationEventPublisher eventPublisher = event -> {
            if (event instanceof PaymentCapturedEvent captured) {
                subscriptionService.onPaymentCaptured(captured);
            }
        };
        PaymentCapturedEventPublisher capturedPublisher =
                new PaymentCapturedEventPublisher(outboxEventPublisher, eventPublisher);

        paymentService = new PaymentService(
                paymentRepository,
                invoiceRepository,
                invoiceService,
                capturedPublisher,
                paymentGateway,
                outboxEventPublisher,
                subscriptionRepository,
                tenantService,
                paymentMapper,
                new BillingMetrics(new io.micrometer.core.instrument.simple.SimpleMeterRegistry()));
    }

    @Test
    @DisplayName("webhook first activates the upgrade; verify afterwards does not duplicate it")
    void webhookFirst_activatesUpgrade_andVerifyDoesNotDuplicate() {
        paymentService.handlePaymentSuccess(PAYMENT_INTENT);

        assertEquals(PaymentStatus.SUCCEEDED, payment.getStatus());
        assertEquals(2L, subscription.getPlanId());
        assertNull(subscription.getUpgradePendingInvoiceId());
        assertNull(subscription.getUpgradePendingPlanId());

        PaymentResponse response = paymentService.verifyAndCapturePayment(
                VerifyPaymentRequest.builder().paymentIntentId(PAYMENT_INTENT).build());

        assertEquals(PaymentStatus.SUCCEEDED, response.getStatus());
        assertEquals(2L, subscription.getPlanId());
        verify(paymentGateway, never()).verifyPayment(anyString());
        verify(subscriptionRepository, times(1)).save(subscription);
    }

    @Test
    @DisplayName("verify first activates the upgrade; a later webhook does not duplicate it")
    void verifyFirst_activatesUpgrade_andWebhookDoesNotDuplicate() {
        paymentService.verifyAndCapturePayment(
                VerifyPaymentRequest.builder().paymentIntentId(PAYMENT_INTENT).build());

        assertEquals(PaymentStatus.SUCCEEDED, payment.getStatus());
        assertEquals(2L, subscription.getPlanId());

        paymentService.handlePaymentSuccess(PAYMENT_INTENT);

        assertEquals(2L, subscription.getPlanId());
        verify(invoiceService, times(1))
                .markInvoicePaid(eq(INVOICE_ID), eq(PAYMENT_INTENT), any());
        verify(subscriptionRepository, times(1)).save(subscription);
    }

    @Test
    @DisplayName("regular invoice payment does not change the subscription")
    void regularPayment_doesNotTouchSubscription() {
        subscription.clearPendingUpgrade();
        when(paymentGateway.verifyPayment(PAYMENT_INTENT)).thenReturn(true);

        paymentService.verifyAndCapturePayment(
                VerifyPaymentRequest.builder().paymentIntentId(PAYMENT_INTENT).build());

        assertEquals(1L, subscription.getPlanId());
        verify(subscriptionRepository, never()).save(any(Subscription.class));
    }

    private Optional<Subscription> pendingLookup(Long requested) {
        Long pending = subscription.getUpgradePendingInvoiceId();
        return pending != null && pending.equals(requested)
                ? Optional.of(subscription)
                : Optional.empty();
    }

    private static void setId(Object entity, Long id) {
        org.springframework.test.util.ReflectionTestUtils.setField(entity, "id", id);
    }
}

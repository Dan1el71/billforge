package com.billforge.billing;

import com.billforge.billing.entity.Subscription;
import com.billforge.billing.event.outbox.OutboxEventPublisher;
import com.billforge.billing.mapper.SubscriptionMapper;
import com.billforge.billing.metrics.BillingMetrics;
import com.billforge.billing.repository.SubscriptionRepository;
import com.billforge.billing.service.InvoiceService;
import com.billforge.billing.service.PaymentService;
import com.billforge.billing.service.ProrationService;
import com.billforge.billing.service.SubscriptionService;
import com.billforge.shared.enums.billing.BillingCycle;
import com.billforge.shared.enums.billing.SubscriptionStatus;
import com.billforge.shared.enums.notification.NotificationEvent;
import com.billforge.shared.event.billing.PaymentCapturedEvent;
import com.billforge.tenant.entity.Plan;
import com.billforge.tenant.repository.PlanRepository;
import com.billforge.tenant.service.PlanService;
import com.billforge.tenant.service.TenantService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("SubscriptionService payment-captured listener")
class SubscriptionServicePaymentListenerTest {

    @Mock
    private SubscriptionRepository subscriptionRepository;
    @Mock
    private PlanService planService;
    @Mock
    private PlanRepository planRepository;
    @Mock
    private TenantService tenantService;
    @Mock
    private InvoiceService invoiceService;
    @Mock
    private PaymentService paymentService;
    @Mock
    private ProrationService prorationService;
    @Mock
    private OutboxEventPublisher outboxEventPublisher;
    @Mock
    private SubscriptionMapper subscriptionMapper;
    @Mock
    private BillingMetrics billingMetrics;

    @InjectMocks
    private SubscriptionService subscriptionService;

    private Plan freePlan;
    private Plan proPlan;
    private Subscription subscription;

    @BeforeEach
    void setUp() {
        freePlan = Plan.builder().code("FREE").name("FREE").displayName("Free").isActive(true).build();
        setId(freePlan, 1L);
        proPlan = Plan.builder().code("PRO").name("PRO").displayName("Pro").isActive(true).build();
        setId(proPlan, 2L);

        subscription = Subscription.builder()
                .planId(1L)
                .status(SubscriptionStatus.ACTIVE)
                .billingCycle(BillingCycle.MONTHLY)
                .upgradePendingInvoiceId(10L)
                .upgradePendingPlanId(2L)
                .upgradePendingPaymentIntentId("pi_upgrade")
                .build();
        setId(subscription, 5L);

        when(planService.getPlanById(1L)).thenReturn(freePlan);
        when(planService.getPlanById(2L)).thenReturn(proPlan);
        when(planService.getPriceMonthly(2L)).thenReturn(new BigDecimal("999"));
        when(tenantService.fetchTenantName()).thenReturn("Acme");
        when(subscriptionRepository.save(subscription)).thenReturn(subscription);
        when(subscriptionRepository.findByUpgradePendingInvoiceId(any()))
                .thenAnswer(invocation -> pendingLookup(invocation.getArgument(0)));
        when(subscriptionRepository.findByUpgradePendingInvoiceIdForUpdate(any()))
                .thenAnswer(invocation -> pendingLookup(invocation.getArgument(0)));
    }

    @Test
    @DisplayName("captured invoice activates the pending upgrade")
    void capturedInvoice_activatesUpgrade() {
        subscriptionService.onPaymentCaptured(event(10L));

        assertEquals(2L, subscription.getPlanId());
        assertEquals(SubscriptionStatus.ACTIVE, subscription.getStatus());
        assertNull(subscription.getUpgradePendingInvoiceId());
        assertNull(subscription.getUpgradePendingPlanId());
        assertNull(subscription.getUpgradePendingPaymentIntentId());
        verify(subscriptionRepository).save(subscription);
        verify(outboxEventPublisher, times(2))
                .save(any(), eq("Subscription"), eq(5L));
    }

    @Test
    @DisplayName("duplicate captured event is a no-op after activation")
    void duplicateCapturedEvent_isNoOp() {
        subscriptionService.onPaymentCaptured(event(10L));
        subscriptionService.onPaymentCaptured(event(10L));

        verify(subscriptionRepository, times(1)).save(subscription);
        verify(outboxEventPublisher, times(2))
                .save(any(), eq("Subscription"), eq(5L));
    }

    @Test
    @DisplayName("captured invoice without a pending upgrade is ignored")
    void capturedInvoiceWithoutUpgrade_isIgnored() {
        assertDoesNotThrow(() -> subscriptionService.onPaymentCaptured(event(99L)));

        verify(subscriptionRepository, times(0)).save(any());
    }

    private Optional<Subscription> pendingLookup(Long requested) {
        Long pending = subscription.getUpgradePendingInvoiceId();
        return pending != null && pending.equals(requested)
                ? Optional.of(subscription)
                : Optional.empty();
    }

    private static PaymentCapturedEvent event(Long invoiceId) {
        return PaymentCapturedEvent.builder()
                .eventType(NotificationEvent.PAYMENT_CAPTURED)
                .tenantId(1L)
                .invoiceId(invoiceId)
                .build();
    }

    private static void setId(Object entity, Long id) {
        org.springframework.test.util.ReflectionTestUtils.setField(entity, "id", id);
    }
}

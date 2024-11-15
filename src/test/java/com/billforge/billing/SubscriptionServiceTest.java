package com.billforge.billing;

import com.billforge.billing.dto.InvoiceResponse;
import com.billforge.billing.dto.PaymentIntentResult;
import com.billforge.billing.dto.subscription.CycleChangeRequest;
import com.billforge.billing.dto.subscription.SubscriptionOrderResponse;
import com.billforge.billing.dto.subscription.SubscriptionResponse;
import com.billforge.billing.dto.subscription.UpgradeRequest;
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
import com.billforge.shared.exception.ResourceException;
import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.tenant.entity.Plan;
import com.billforge.tenant.repository.PlanRepository;
import com.billforge.tenant.service.PlanService;
import com.billforge.tenant.service.TenantService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the subscription upgrade/activation flow.
 *
 * These tests exist specifically to prevent the regression where the upgrade
 * invoice was built from the current subscription (old plan/cycle) instead of
 * the target plan/cycle, and where activation swapped the plan but not the
 * billing cycle.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("SubscriptionService upgrade and cycle tests")
class SubscriptionServiceTest {

    private static final Long SUBSCRIPTION_ID = 10L;
    private static final Long FREE_ID = 1L;
    private static final Long PRO_ID = 2L;
    private static final Long ENTERPRISE_ID = 3L;
    private static final Long INVOICE_ID = 77L;

    @Mock private SubscriptionRepository subscriptionRepository;
    @Mock private PlanService planService;
    @Mock private PlanRepository planRepository;
    @Mock private TenantService tenantService;
    @Mock private InvoiceService invoiceService;
    @Mock private PaymentService paymentService;
    @Mock private ProrationService prorationService;
    @Mock private OutboxEventPublisher outboxEventPublisher;
    @Mock private SubscriptionMapper subscriptionMapper;
    @Mock private BillingMetrics billingMetrics;

    private SubscriptionService subscriptionService;
    private Plan freePlan;
    private Plan proPlan;
    private Plan enterprisePlan;

    @BeforeEach
    void setUp() {
        subscriptionService = new SubscriptionService(
                subscriptionRepository,
                planService,
                planRepository,
                tenantService,
                invoiceService,
                paymentService,
                prorationService,
                outboxEventPublisher,
                subscriptionMapper,
                billingMetrics);

        ReflectionTestUtils.setField(subscriptionService, "stripePublishableKey", "pk_test_unit");

        freePlan = plan(FREE_ID, "FREE", "Free");
        proPlan = plan(PRO_ID, "PRO", "Pro");
        enterprisePlan = plan(ENTERPRISE_ID, "ENTERPRISE", "Enterprise");

        when(planService.getPlanById(FREE_ID)).thenReturn(freePlan);
        when(planService.getPlanById(PRO_ID)).thenReturn(proPlan);
        when(planService.getPlanById(ENTERPRISE_ID)).thenReturn(enterprisePlan);
        when(planService.getPlanEntityByCode("PRO")).thenReturn(proPlan);
        when(planService.getPlanEntityByCode("ENTERPRISE")).thenReturn(enterprisePlan);
        when(planService.getPriceMonthly(anyLong())).thenReturn(new BigDecimal("999.00"));
        when(planService.getPriceAnnual(anyLong())).thenReturn(new BigDecimal("9999.00"));
        when(tenantService.fetchTenantName()).thenReturn("Acme");
        when(subscriptionRepository.save(any(Subscription.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        TenantContext.setTenantId(1L);
        TenantContext.setCurrentSchema("tenant_1");
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Nested
    @DisplayName("initiateUpgrade")
    class InitiateUpgradeTests {

        @Test
        @DisplayName("FREE -> PRO creates an invoice for the PRO price, not zero")
        void freeToPro_invoiceUsesTargetPlanAndCharge() {
            Subscription subscription = subscription(FREE_ID, BillingCycle.MONTHLY);
            stubActiveSubscription(subscription);

            BigDecimal charge = new BigDecimal("999.00");
            when(prorationService.calculateChargeAmount(subscription, proPlan, BillingCycle.MONTHLY))
                    .thenReturn(charge);
            when(prorationService.toCents(charge)).thenReturn(99900L);
            stubInvoiceAndPayment(charge);

            SubscriptionOrderResponse result = subscriptionService.initiateUpgradeToPro(
                    UpgradeRequest.builder().billingCycle(BillingCycle.MONTHLY).build());

            assertEquals(INVOICE_ID, result.getInvoiceId());
            assertEquals(new BigDecimal("999.00"), result.getChargeAmount());
            assertEquals(99900L, result.getAmountCents());
            assertNotNull(result.getChargeAmount());
            assertTrue(result.getChargeAmount().compareTo(BigDecimal.ZERO) > 0,
                    "FREE -> PRO must never produce a zero charge");

            // The invoice is created with the TARGET plan, TARGET cycle and the
            // same prorated amount returned in the quote.
            verify(invoiceService).generateUpgradeInvoice(
                    eq(SUBSCRIPTION_ID), eq(PRO_ID), eq(BillingCycle.MONTHLY),
                    eq(charge), any(Instant.class), any(Instant.class));

            // planId and billingCycle are still the old ones until payment.
            assertEquals(FREE_ID, subscription.getPlanId());
            assertEquals(BillingCycle.MONTHLY, subscription.getBillingCycle());
            assertEquals(INVOICE_ID, subscription.getUpgradePendingInvoiceId());
            assertEquals(PRO_ID, subscription.getUpgradePendingPlanId());
            assertEquals(BillingCycle.MONTHLY, subscription.getUpgradePendingBillingCycle());
        }

        @Test
        @DisplayName("PRO -> ENTERPRISE invoices the ENTERPRISE prorated charge, not the PRO price")
        void proToEnterprise_invoiceUsesEnterpriseCharge() {
            Subscription subscription = subscription(PRO_ID, BillingCycle.MONTHLY);
            stubActiveSubscription(subscription);

            BigDecimal charge = new BigDecimal("2099.67");
            when(prorationService.calculateChargeAmount(subscription, enterprisePlan, BillingCycle.MONTHLY))
                    .thenReturn(charge);
            when(prorationService.toCents(charge)).thenReturn(209967L);
            stubInvoiceAndPayment(charge);

            SubscriptionOrderResponse result = subscriptionService.initiateUpgradeToEnterprise(
                    UpgradeRequest.builder().billingCycle(BillingCycle.MONTHLY).build());

            assertEquals(charge, result.getChargeAmount());
            assertEquals(209967L, result.getAmountCents());

            verify(invoiceService).generateUpgradeInvoice(
                    eq(SUBSCRIPTION_ID), eq(ENTERPRISE_ID), eq(BillingCycle.MONTHLY),
                    eq(charge), any(Instant.class), any(Instant.class));
            assertEquals(BillingCycle.MONTHLY, subscription.getUpgradePendingBillingCycle());
        }

        @Test
        @DisplayName("an upgrade already in flight is rejected")
        void pendingUpgrade_rejected() {
            Subscription subscription = subscription(FREE_ID, BillingCycle.MONTHLY);
            subscription.setUpgradePendingInvoiceId(INVOICE_ID);
            subscription.setUpgradePendingPaymentIntentId("pi_pending");
            stubActiveSubscription(subscription);

            assertThrows(RuntimeException.class, () -> subscriptionService.initiateUpgradeToPro(
                    UpgradeRequest.builder().billingCycle(BillingCycle.MONTHLY).build()));

            verify(invoiceService, never()).generateUpgradeInvoice(
                    anyLong(), anyLong(), any(), any(), any(), any());
        }
    }

    @Nested
    @DisplayName("changeBillingCycle")
    class ChangeBillingCycleTests {

        @Test
        @DisplayName("MONTHLY -> ANNUAL quotes the annual charge and keeps monthly until payment")
        void monthlyToAnnual_returnsTargetCycleQuote() {
            Subscription subscription = subscription(PRO_ID, BillingCycle.MONTHLY);
            stubActiveSubscription(subscription);

            BigDecimal charge = new BigDecimal("8000.00");
            when(prorationService.calculateChargeAmount(subscription, proPlan, BillingCycle.ANNUAL))
                    .thenReturn(charge);
            when(prorationService.toCents(charge)).thenReturn(800000L);
            stubInvoiceAndPayment(charge);

            Object result = subscriptionService.changeBillingCycle(
                    CycleChangeRequest.builder().newBillingCycle(BillingCycle.ANNUAL).build());

            assertTrue(result instanceof SubscriptionOrderResponse);
            SubscriptionOrderResponse order = (SubscriptionOrderResponse) result;
            assertEquals(BillingCycle.ANNUAL, order.getBillingCycle());
            assertEquals(charge, order.getChargeAmount());
            assertEquals(BillingCycle.ANNUAL, subscription.getUpgradePendingBillingCycle());
            assertEquals(BillingCycle.MONTHLY, subscription.getBillingCycle());
        }

        @Test
        @DisplayName("ANNUAL -> MONTHLY schedules the change without payment")
        void annualToMonthly_schedulesChange() {
            Subscription subscription = subscription(PRO_ID, BillingCycle.ANNUAL);
            stubActiveSubscription(subscription);
            when(subscriptionMapper.toResponseWithPlan(any(Subscription.class), any(Plan.class)))
                    .thenAnswer(invocation -> {
                        Subscription source = invocation.getArgument(0);
                        return SubscriptionResponse.builder()
                                .id(source.getId())
                                .planId(source.getPlanId())
                                .billingCycle(source.getBillingCycle())
                                .scheduledBillingCycle(source.getScheduledBillingCycle())
                                .build();
                    });

            SubscriptionResponse result = (SubscriptionResponse) subscriptionService.changeBillingCycle(
                    CycleChangeRequest.builder().newBillingCycle(BillingCycle.MONTHLY).build());

            assertEquals(BillingCycle.ANNUAL, result.getBillingCycle());
            assertEquals(BillingCycle.MONTHLY, result.getScheduledBillingCycle());
            assertEquals(BillingCycle.MONTHLY, subscription.getScheduledBillingCycle());
            verify(paymentService, never()).processPayment(anyLong());
        }
    }

    @Nested
    @DisplayName("activateUpgradeAfterPayment")
    class ActivateUpgradeTests {

        @Test
        @DisplayName("MONTHLY -> ANNUAL activates ANNUAL and a 365-day period")
        void monthlyToAnnual_updatesBillingCycle() {
            Subscription subscription = subscription(PRO_ID, BillingCycle.MONTHLY);
            subscription.setUpgradePendingInvoiceId(INVOICE_ID);
            subscription.setUpgradePendingPlanId(PRO_ID);
            subscription.setUpgradePendingBillingCycle(BillingCycle.ANNUAL);
            subscription.setUpgradePendingPaymentIntentId("pi_cycle");
            stubLockedSubscription(subscription);

            Instant before = Instant.now();
            subscriptionService.activateUpgradeAfterPayment(INVOICE_ID);

            assertEquals(PRO_ID, subscription.getPlanId());
            assertEquals(BillingCycle.ANNUAL, subscription.getBillingCycle());
            assertEquals(SubscriptionStatus.ACTIVE, subscription.getStatus());
            assertNull(subscription.getUpgradePendingBillingCycle());
            assertNull(subscription.getUpgradePendingInvoiceId());
            assertNull(subscription.getScheduledBillingCycle());
            assertTrue(subscription.getCurrentPeriodEnd()
                    .isAfter(before.plus(Duration.ofDays(364))));
        }

        @Test
        @DisplayName("ANNUAL -> MONTHLY activates MONTHLY and a 30-day period")
        void annualToMonthly_updatesBillingCycle() {
            Subscription subscription = subscription(ENTERPRISE_ID, BillingCycle.ANNUAL);
            subscription.setUpgradePendingInvoiceId(INVOICE_ID);
            subscription.setUpgradePendingPlanId(ENTERPRISE_ID);
            subscription.setUpgradePendingBillingCycle(BillingCycle.MONTHLY);
            subscription.setUpgradePendingPaymentIntentId("pi_cycle");
            subscription.setScheduledBillingCycle(BillingCycle.ANNUAL);
            stubLockedSubscription(subscription);

            Instant before = Instant.now();
            subscriptionService.activateUpgradeAfterPayment(INVOICE_ID);

            assertEquals(BillingCycle.MONTHLY, subscription.getBillingCycle());
            assertNull(subscription.getUpgradePendingBillingCycle());
            assertNull(subscription.getScheduledBillingCycle());
            assertTrue(subscription.getCurrentPeriodEnd()
                    .isAfter(before.plus(Duration.ofDays(29))));
            assertTrue(subscription.getCurrentPeriodEnd()
                    .isBefore(before.plus(Duration.ofDays(31))));
        }

        @Test
        @DisplayName("activating the same invoice twice is a no-op after the first activation")
        void activation_isIdempotent() {
            Subscription subscription = subscription(PRO_ID, BillingCycle.MONTHLY);
            subscription.setUpgradePendingInvoiceId(INVOICE_ID);
            subscription.setUpgradePendingPlanId(PRO_ID);
            subscription.setUpgradePendingBillingCycle(BillingCycle.ANNUAL);
            stubLockedSubscription(subscription);

            subscriptionService.activateUpgradeAfterPayment(INVOICE_ID);

            when(subscriptionRepository.findByUpgradePendingInvoiceIdForUpdate(INVOICE_ID))
                    .thenReturn(Optional.empty());

            assertThrows(ResourceException.class,
                    () -> subscriptionService.activateUpgradeAfterPayment(INVOICE_ID));
            verify(subscriptionRepository).save(subscription);
        }
    }

    // ── Fixtures ──────────────────────────────────────────────────────────────

    private void stubActiveSubscription(Subscription subscription) {
        when(subscriptionRepository.findFirstByStatusIn(any()))
                .thenReturn(Optional.of(subscription));
    }

    private void stubLockedSubscription(Subscription subscription) {
        when(subscriptionRepository.findByUpgradePendingInvoiceIdForUpdate(INVOICE_ID))
                .thenReturn(Optional.of(subscription));
    }

    private void stubInvoiceAndPayment(BigDecimal charge) {
        InvoiceResponse invoice = invoiceResponse(charge);
        when(invoiceService.generateUpgradeInvoice(
                eq(SUBSCRIPTION_ID), anyLong(), any(BillingCycle.class), eq(charge),
                any(Instant.class), any(Instant.class))).thenReturn(invoice);
        when(invoiceService.finalizeInvoice(INVOICE_ID)).thenReturn(invoice);
        when(paymentService.processPayment(INVOICE_ID)).thenReturn(PaymentIntentResult.builder()
                .paymentIntentId("pi_upgrade")
                .clientSecret("cs_upgrade")
                .amount(99900L)
                .currency("USD")
                .status("requires_confirmation")
                .build());
    }

    private InvoiceResponse invoiceResponse(BigDecimal charge) {
        return InvoiceResponse.builder()
                .id(INVOICE_ID)
                .subscriptionId(SUBSCRIPTION_ID)
                .invoiceNumber("INV-1-202611-0001")
                .totalAmount(charge)
                .subtotal(charge)
                .currency("USD")
                .build();
    }

    private Subscription subscription(Long planId, BillingCycle cycle) {
        Subscription subscription = Subscription.builder()
                .planId(planId)
                .status(SubscriptionStatus.ACTIVE)
                .billingCycle(cycle)
                .currentPeriodStart(Instant.now().minus(Duration.ofDays(15)))
                .currentPeriodEnd(Instant.now().plus(Duration.ofDays(15)))
                .build();
        ReflectionTestUtils.setField(subscription, "id", SUBSCRIPTION_ID);
        return subscription;
    }

    private Plan plan(Long id, String code, String displayName) {
        Plan plan = Plan.builder()
                .code(code)
                .name(code)
                .displayName(displayName)
                .isActive(true)
                .build();
        ReflectionTestUtils.setField(plan, "id", id);
        return plan;
    }
}

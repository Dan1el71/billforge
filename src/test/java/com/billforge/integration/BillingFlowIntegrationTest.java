package com.billforge.integration;

import com.billforge.app.BillforgeApplication;
import com.billforge.billing.dto.subscription.SubscriptionOrderResponse;
import com.billforge.billing.dto.subscription.SubscriptionResponse;
import com.billforge.billing.dto.subscription.UpgradePreviewResponse;
import com.billforge.billing.dto.subscription.UpgradeRequest;
import com.billforge.billing.dto.subscription.DowngradeRequest;
import com.billforge.billing.dto.subscription.CycleChangeRequest;
import com.billforge.billing.entity.Invoice;
import com.billforge.billing.entity.Subscription;
import com.billforge.billing.gateway.PaymentGatewayPort;
import com.billforge.billing.repository.InvoiceRepository;
import com.billforge.billing.repository.SubscriptionRepository;
import com.billforge.billing.service.SubscriptionService;
import com.billforge.shared.enums.billing.BillingCycle;
import com.billforge.shared.enums.billing.SubscriptionStatus;
import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.support.TestDataBuilder;
import com.billforge.support.TestSchemaHelper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SpringBootTest(classes = BillforgeApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(BillingFlowIntegrationTest.TestConfig.class)
@ActiveProfiles("test")
@DisplayName("Billing Flow Integration Tests")
class BillingFlowIntegrationTest {

    @TestConfiguration
    static class TestConfig {
        @Bean
        @Primary
        public PaymentGatewayPort paymentGatewayPort() {
            PaymentGatewayPort mock = mock(PaymentGatewayPort.class);
            when(mock.createPaymentIntent(anyLong(), anyString(), anyString(), anyLong()))
                .thenReturn(com.billforge.billing.dto.PaymentIntentResult.builder()
                    .paymentIntentId("pi_test_" + System.currentTimeMillis())
                    .clientSecret("cs_test_secret")
                    .amount(99900L)
                    .currency("USD")
                    .publishableKey("pk_test_public")
                    .build());
            when(mock.retrievePaymentIntent(anyString()))
                .thenAnswer(invocation -> com.billforge.billing.dto.PaymentIntentResult.builder()
                    .paymentIntentId(invocation.getArgument(0))
                    .clientSecret("cs_test_secret")
                    .amount(99900L)
                    .currency("USD")
                    .publishableKey("pk_test_public")
                    .build());
            when(mock.verifyPayment(anyString())).thenReturn(true);
            return mock;
        }
    }

    @Autowired
    private SubscriptionService subscriptionService;

    @Autowired
    private SubscriptionRepository subscriptionRepository;

    @Autowired
    private InvoiceRepository invoiceRepository;

    @Autowired
    private TestSchemaHelper testSchemaHelper;

    @Autowired
    private TestDataBuilder testDataBuilder;

    private String currentSchema;

    @BeforeEach
    void setUp() {
        currentSchema = testSchemaHelper.createFreshSchema();
        TenantContext.setTenantId(1L);
        TenantContext.setCurrentSchema(currentSchema);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        testSchemaHelper.dropSchema(currentSchema);
    }

    @Nested
    @DisplayName("Full upgrade flow - FREE to PRO MONTHLY")
    class FullUpgradeFlowTests {

        @Test
        @DisplayName("fullUpgradeFlow freeToProMonthly")
        void fullUpgradeFlow_freeToProMonthly() {
            // Step 1: Auto-subscribe to FREE
            SubscriptionResponse subResponse = subscriptionService.autoSubscribeToFreePlan();

            assertNotNull(subResponse);
            assertEquals(SubscriptionStatus.ACTIVE, subResponse.getStatus());
            assertEquals("Free", subResponse.getPlanName());

            // Step 2: Get upgrade preview
            UpgradePreviewResponse preview = subscriptionService.previewUpgrade(
                testDataBuilder.getProPlan().getId(),
                BillingCycle.MONTHLY
            );

            assertNotNull(preview);
            assertEquals(testDataBuilder.getProPlan().getId(), preview.getTargetPlanId());
            assertNotNull(preview.getChargeAmount());

            // Step 3: Initiate upgrade
            UpgradeRequest upgradeRequest = UpgradeRequest.builder()
                .billingCycle(BillingCycle.MONTHLY)
                .build();

            SubscriptionOrderResponse orderResponse = subscriptionService.initiateUpgradeToPro(upgradeRequest);

            assertNotNull(orderResponse);
            assertNotNull(orderResponse.getPaymentIntentId());
            assertNotNull(orderResponse.getAmountCents());
            assertTrue(orderResponse.getChargeAmount().compareTo(BigDecimal.ZERO) > 0,
                "FREE -> PRO must not produce a zero charge");

            // The persisted invoice must bill the TARGET plan/cycle and match
            // the quote exactly; PaymentService charges invoice.totalAmount.
            Invoice upgradeInvoice = invoiceRepository.findById(orderResponse.getInvoiceId())
                .orElseThrow();
            assertEquals(0, upgradeInvoice.getTotalAmount()
                .compareTo(orderResponse.getChargeAmount()));
            assertEquals("Pro", preview.getTargetPlanName());
            assertEquals(BillingCycle.MONTHLY, orderResponse.getBillingCycle());

            // Verify subscription still shows FREE (not changed yet)
            Subscription sub = subscriptionRepository.findFirstByStatusIn(
                java.util.List.of(SubscriptionStatus.ACTIVE, SubscriptionStatus.TRIALING)
            ).orElseThrow();

            assertEquals(testDataBuilder.getFreePlan().getId(), sub.getPlanId());
            assertEquals(BillingCycle.MONTHLY, sub.getBillingCycle());
            assertEquals(BillingCycle.MONTHLY, sub.getUpgradePendingBillingCycle());
            assertNotNull(sub.getUpgradePendingInvoiceId());
            assertNotNull(sub.getUpgradePendingPlanId());

            // Step 4: Simulate payment verification - activate upgrade
            subscriptionService.activateUpgradeAfterPayment(orderResponse.getInvoiceId());

            // Verify subscription is now PRO
            Subscription upgradedSub = subscriptionRepository.findFirstByStatusIn(
                java.util.List.of(SubscriptionStatus.ACTIVE, SubscriptionStatus.TRIALING)
            ).orElseThrow();

            assertEquals(testDataBuilder.getProPlan().getId(), upgradedSub.getPlanId());
            assertNull(upgradedSub.getUpgradePendingInvoiceId());
            assertNull(upgradedSub.getUpgradePendingPlanId());
            assertNull(upgradedSub.getUpgradePendingBillingCycle());
            assertNull(upgradedSub.getUpgradePendingPaymentIntentId());
        }

        @Test
        @DisplayName("fullUpgradeFlow proToEnterpriseMonthly bills the enterprise charge")
        void fullUpgradeFlow_proToEnterpriseMonthly() {
            Subscription proSub = testDataBuilder.subscription()
                .plan(testDataBuilder.getProPlan())
                .billingCycle(BillingCycle.MONTHLY)
                .build();

            UpgradePreviewResponse preview = subscriptionService.previewUpgrade(
                testDataBuilder.getEnterprisePlan().getId(),
                BillingCycle.MONTHLY
            );
            BigDecimal quote = preview.getChargeAmount();

            SubscriptionOrderResponse order = subscriptionService.initiateUpgradeToEnterprise(
                UpgradeRequest.builder().billingCycle(BillingCycle.MONTHLY).build());

            assertNotNull(order);
            assertEquals(0, quote.compareTo(order.getChargeAmount()));

            Invoice invoice = invoiceRepository.findById(order.getInvoiceId()).orElseThrow();
            assertEquals(0, invoice.getTotalAmount().compareTo(order.getChargeAmount()),
                "enterprise upgrade invoice must not use the PRO price");
            assertEquals(0, invoice.getTotalAmount().compareTo(quote));

            Subscription pending = subscriptionRepository.findById(proSub.getId()).orElseThrow();
            assertEquals(testDataBuilder.getProPlan().getId(), pending.getPlanId());
            assertEquals(testDataBuilder.getEnterprisePlan().getId(),
                pending.getUpgradePendingPlanId());
        }
    }

    @Nested
    @DisplayName("Downgrade flow - PRO to FREE at period end")
    class DowngradeFlowTests {

        @Test
        @DisplayName("downgradeFlow proToFree atPeriodEnd")
        void downgradeFlow_proToFree_atPeriodEnd() {
            // Create PRO subscription
            Subscription sub = testDataBuilder.subscription()
                .plan(testDataBuilder.getProPlan())
                .billingCycle(BillingCycle.MONTHLY)
                .build();

            // Step 1: Initiate downgrade at period end
            DowngradeRequest request = DowngradeRequest.builder()
                .atPeriodEnd(true)
                .reason("Testing downgrade")
                .build();

            SubscriptionResponse response = subscriptionService.downgradeToFree(request);

            // Verify plan still PRO (not changed yet)
            assertEquals(testDataBuilder.getProPlan().getId(), response.getPlanId());
            assertEquals("Free", response.getScheduledDowngradePlan());

            // Verify in DB
            Subscription dbSub = subscriptionRepository.findById(sub.getId()).orElseThrow();
            assertEquals(testDataBuilder.getFreePlan().getId(), dbSub.getScheduledDowngradePlanId());

            // Step 2: Execute scheduled downgrade
            subscriptionService.executeScheduledDowngrade(sub.getId());

            // Verify plan is now FREE
            Subscription downgradedSub = subscriptionRepository.findById(sub.getId()).orElseThrow();
            assertEquals(testDataBuilder.getFreePlan().getId(), downgradedSub.getPlanId());
            assertNull(downgradedSub.getScheduledDowngradePlanId());
        }

        @Test
        @DisplayName("downgradeFlow immediate")
        void downgradeFlow_immediate() {
            // Create PRO subscription
            Subscription sub = testDataBuilder.subscription()
                .plan(testDataBuilder.getProPlan())
                .build();

            // Immediate downgrade
            DowngradeRequest request = DowngradeRequest.builder()
                .atPeriodEnd(false)
                .build();

            SubscriptionResponse response = subscriptionService.downgradeToFree(request);

            // Verify plan changed immediately to FREE
            assertEquals(testDataBuilder.getFreePlan().getId(), response.getPlanId());
            assertNull(response.getScheduledDowngradePlan());
        }
    }

    @Nested
    @DisplayName("Billing cycle change flow")
        class CycleChangeFlowTests {

        @Test
        @DisplayName("cycleChangeFlow monthlyToAnnual requires payment")
        void cycleChangeFlow_monthlyToAnnual_requiresPayment() {
            // Create MONTHLY PRO subscription
            Subscription sub = testDataBuilder.subscription()
                .plan(testDataBuilder.getProPlan())
                .billingCycle(BillingCycle.MONTHLY)
                .build();

            // Step 1: Request cycle change to ANNUAL
            CycleChangeRequest request = CycleChangeRequest.builder()
                .newBillingCycle(BillingCycle.ANNUAL)
                .build();

            Object response = subscriptionService.changeBillingCycle(request);

            // Should return order response (payment required)
            assertTrue(response instanceof SubscriptionOrderResponse);
            SubscriptionOrderResponse orderResponse = (SubscriptionOrderResponse) response;
            assertNotNull(orderResponse.getPaymentIntentId());
            assertTrue(orderResponse.getAmountCents() > 0);

            // Current cycle still MONTHLY until payment
            Subscription dbSub = subscriptionRepository.findById(sub.getId()).orElseThrow();
            assertEquals(BillingCycle.MONTHLY, dbSub.getBillingCycle());
        }

        @Test
        @DisplayName("cycleChangeFlow annualToMonthly no payment")
        void cycleChangeFlow_annualToMonthly_noPayment() {
            // Create ANNUAL PRO subscription
            Subscription sub = testDataBuilder.subscription()
                .plan(testDataBuilder.getProPlan())
                .billingCycle(BillingCycle.ANNUAL)
                .build();

            // Request cycle change to MONTHLY (downgrade - no payment)
            CycleChangeRequest request = CycleChangeRequest.builder()
                .newBillingCycle(BillingCycle.MONTHLY)
                .build();

            Object response = subscriptionService.changeBillingCycle(request);

            // Should return subscription response (no payment needed)
            assertTrue(response instanceof SubscriptionResponse);
            SubscriptionResponse subResponse = (SubscriptionResponse) response;

            // Current billing cycle still ANNUAL
            assertEquals(BillingCycle.ANNUAL, subResponse.getBillingCycle());
            // But scheduled to change to MONTHLY
            assertEquals(BillingCycle.MONTHLY, subResponse.getScheduledBillingCycle());

            // Step 2: Apply scheduled cycle change
            subscriptionService.applyScheduledCycleChange(sub.getId());

            // Verify cycle is now MONTHLY
            Subscription updatedSub = subscriptionRepository.findById(sub.getId()).orElseThrow();
            assertEquals(BillingCycle.MONTHLY, updatedSub.getBillingCycle());
            assertNull(updatedSub.getScheduledBillingCycle());
        }
    }
}

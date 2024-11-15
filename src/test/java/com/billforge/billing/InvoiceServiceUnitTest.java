package com.billforge.billing;

import com.billforge.billing.dto.InvoiceResponse;
import com.billforge.billing.entity.Invoice;
import com.billforge.billing.entity.InvoiceLineItem;
import com.billforge.billing.mapper.InvoiceLineItemMapper;
import com.billforge.billing.metrics.BillingMetrics;
import com.billforge.billing.mapper.InvoiceMapper;
import com.billforge.billing.repository.InvoiceLineItemRepository;
import com.billforge.billing.repository.InvoiceRepository;
import com.billforge.billing.repository.SubscriptionRepository;
import com.billforge.billing.service.InvoiceService;
import com.billforge.billing.service.UsageOverageService;
import com.billforge.billing.event.outbox.OutboxEventPublisher;
import com.billforge.shared.enums.billing.BillingCycle;
import com.billforge.shared.enums.billing.LineItemType;
import com.billforge.shared.exception.ResourceException;
import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.tenant.entity.Plan;
import com.billforge.tenant.service.PlanService;
import com.billforge.tenant.service.TenantService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the dedicated upgrade invoice path. The invoice must be built
 * from the target plan/cycle and the quoted prorated charge, never from the
 * still-unchanged subscription.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("InvoiceService upgrade invoice")
class InvoiceServiceUnitTest {

    private static final Long SUBSCRIPTION_ID = 10L;
    private static final Long TARGET_PLAN_ID = 3L;
    private static final Long INVOICE_ID = 77L;

    @Mock private InvoiceRepository invoiceRepository;
    @Mock private InvoiceLineItemRepository lineItemRepository;
    @Mock private SubscriptionRepository subscriptionRepository;
    @Mock private PlanService planService;
    @Mock private OutboxEventPublisher outboxEventPublisher;
    @Mock private TenantService tenantService;
    @Mock private InvoiceMapper invoiceMapper;
    @Mock private InvoiceLineItemMapper lineItemMapper;
    @Mock private UsageOverageService usageOverageService;
    @Mock private BillingMetrics billingMetrics;

    private InvoiceService invoiceService;

    @BeforeEach
    void setUp() {
        invoiceService = new InvoiceService(
                invoiceRepository,
                lineItemRepository,
                subscriptionRepository,
                planService,
                outboxEventPublisher,
                tenantService,
                invoiceMapper,
                lineItemMapper,
                usageOverageService,
                billingMetrics);

        Plan target = Plan.builder()
                .code("ENTERPRISE")
                .name("ENTERPRISE")
                .displayName("Enterprise")
                .isActive(true)
                .build();
        ReflectionTestUtils.setField(target, "id", TARGET_PLAN_ID);

        when(planService.getPlanById(TARGET_PLAN_ID)).thenReturn(target);
        when(planService.getCurrencyForPlan(TARGET_PLAN_ID)).thenReturn("EUR");
        when(subscriptionRepository.findById(SUBSCRIPTION_ID)).thenReturn(Optional.of(
                com.billforge.billing.entity.Subscription.builder()
                        .planId(2L)
                        .build()));
        when(invoiceRepository.countByStatus(any())).thenReturn(0L);
        when(invoiceRepository.save(any(Invoice.class))).thenAnswer(invocation -> {
            Invoice invoice = invocation.getArgument(0);
            ReflectionTestUtils.setField(invoice, "id", INVOICE_ID);
            return invoice;
        });
        when(lineItemRepository.save(any(InvoiceLineItem.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(lineItemRepository.findByInvoiceId(INVOICE_ID)).thenReturn(List.of());
        when(invoiceMapper.toResponse(any(Invoice.class))).thenAnswer(invocation -> {
            Invoice invoice = invocation.getArgument(0);
            return InvoiceResponse.builder()
                    .id(invoice.getId())
                    .subscriptionId(invoice.getSubscriptionId())
                    .invoiceNumber(invoice.getInvoiceNumber())
                    .subtotal(invoice.getSubtotal())
                    .totalAmount(invoice.getTotalAmount())
                    .currency(invoice.getCurrency())
                    .build();
        });
        when(tenantService.fetchTenantName()).thenReturn("Acme");

        TenantContext.setTenantId(1L);
        TenantContext.setCurrentSchema("tenant_1");
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("uses target plan, target cycle, prorated amount and target currency")
    void generateUpgradeInvoice_usesTargetPlanAndCharge() {
        Instant start = Instant.now();
        Instant end = start.plusSeconds(365L * 24 * 60 * 60);

        InvoiceResponse response = invoiceService.generateUpgradeInvoice(
                SUBSCRIPTION_ID, TARGET_PLAN_ID, BillingCycle.ANNUAL,
                new BigDecimal("1234.56"), start, end);

        assertEquals(INVOICE_ID, response.getId());

        ArgumentCaptor<Invoice> invoiceCaptor = ArgumentCaptor.forClass(Invoice.class);
        verify(invoiceRepository).save(invoiceCaptor.capture());
        Invoice invoice = invoiceCaptor.getValue();
        assertEquals(new BigDecimal("1234.56"), invoice.getTotalAmount());
        assertEquals(new BigDecimal("1234.56"), invoice.getSubtotal());
        assertEquals("EUR", invoice.getCurrency());
        assertEquals(start, invoice.getBillingPeriodStart());
        assertEquals(end, invoice.getBillingPeriodEnd());

        ArgumentCaptor<InvoiceLineItem> itemCaptor = ArgumentCaptor.forClass(InvoiceLineItem.class);
        verify(lineItemRepository).save(itemCaptor.capture());
        InvoiceLineItem item = itemCaptor.getValue();
        assertEquals(new BigDecimal("1234.56"), item.getUnitPrice());
        assertEquals(new BigDecimal("1234.56"), item.getTotalPrice());
        assertEquals(LineItemType.SUBSCRIPTION, item.getLineItemType());
        assertTrue(item.getDescription().contains("Enterprise"));
        assertTrue(item.getDescription().contains("annual upgrade"));

        // An upgrade is not a renewal: no usage overage is added.
        verify(usageOverageService, never()).calculate(any(), any(), any());
    }

    @Test
    @DisplayName("rejects a negative charge instead of issuing a credit invoice")
    void negativeCharge_rejected() {
        assertThrows(ResourceException.class, () -> invoiceService.generateUpgradeInvoice(
                SUBSCRIPTION_ID, TARGET_PLAN_ID, BillingCycle.MONTHLY,
                new BigDecimal("-1.00"), Instant.now(), Instant.now()));

        verify(invoiceRepository, never()).save(any(Invoice.class));
    }

    @Test
    @DisplayName("rejects an unknown subscription")
    void unknownSubscription_rejected() {
        when(subscriptionRepository.findById(SUBSCRIPTION_ID)).thenReturn(Optional.empty());

        assertThrows(ResourceException.class, () -> invoiceService.generateUpgradeInvoice(
                SUBSCRIPTION_ID, TARGET_PLAN_ID, BillingCycle.MONTHLY,
                new BigDecimal("1.00"), Instant.now(), Instant.now()));

        verify(invoiceRepository, never()).save(any(Invoice.class));
    }
}

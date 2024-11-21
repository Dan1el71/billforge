package com.billforge.billing.service;

import com.billforge.billing.dto.InvoiceLineItemResponse;
import com.billforge.billing.dto.InvoiceResponse;
import com.billforge.billing.entity.Invoice;
import com.billforge.billing.entity.InvoiceLineItem;
import com.billforge.billing.mapper.InvoiceMapper;
import com.billforge.billing.mapper.InvoiceLineItemMapper;
import com.billforge.billing.metrics.BillingMetrics;
import com.billforge.billing.repository.SubscriptionRepository;
import com.billforge.tenant.entity.Plan;
import com.billforge.billing.entity.Subscription;
import com.billforge.shared.enums.billing.BillingCycle;
import com.billforge.shared.enums.billing.InvoiceStatus;
import com.billforge.shared.enums.billing.LineItemType;
import com.billforge.shared.enums.notification.NotificationEvent;
import com.billforge.shared.event.billing.BillingEvent;
import com.billforge.billing.event.outbox.OutboxEventPublisher;
import com.billforge.shared.event.audit.AuditLogEvent;
import com.billforge.shared.enums.audit.AuditAction;
import com.billforge.shared.enums.audit.AuditEntityType;
import com.billforge.shared.exception.ResourceException;
import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.billing.repository.InvoiceLineItemRepository;
import com.billforge.billing.repository.InvoiceRepository;
import com.billforge.tenant.service.PlanService;
import com.billforge.tenant.service.TenantService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Manages the invoice lifecycle.
 *
 * Public API surface (exposed via InvoiceController):
 *  - getInvoiceById(Long)        → GET  /api/invoices/{id}
 *  - listInvoices(Pageable)      → GET  /api/invoices
 *  - voidInvoice(Long, String)   → POST /api/invoices/{id}/void
 *  - generatePdf handled by InvoicePdfService → GET /api/invoices/{id}/download
 *
 * Internal-only (called by BillingCycleJob or PaymentService - no controller):
 *  - generateInvoice(Long, Instant, Instant)
 *  - finalizeInvoice(Long)
 *  - markInvoicePaid(Long, String, Instant)
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class InvoiceService {

    private final InvoiceRepository invoiceRepository;
    private final InvoiceLineItemRepository lineItemRepository;
    private final SubscriptionRepository subscriptionRepository;
    private final PlanService planService;
    private final OutboxEventPublisher outboxEventPublisher;
    private final TenantService tenantService;
    private final InvoiceMapper invoiceMapper;
    private final InvoiceLineItemMapper lineItemMapper;
    private final UsageOverageService usageOverageService;
    private final BillingMetrics billingMetrics;

    // ── Internal - called by BillingCycleJob ──────────────────────────────────

    /**
     * Generates a DRAFT invoice for the current subscription billing period.
     * Adds a single subscription line item priced at the plan's monthly/annual rate.
     * Called only by BillingCycleJob - never from a controller.
     */
    @Transactional
    public InvoiceResponse generateInvoice(Long subscriptionId, Instant periodStart, Instant periodEnd) {
        Subscription subscription = subscriptionRepository.findById(subscriptionId)
                .orElseThrow(() -> ResourceException.notFound("Subscription", subscriptionId));

        if (subscription == null) {
            throw ResourceException.notFound("Subscription", subscriptionId);
        }

        Plan plan = planService.getPlanById(subscription.getPlanId());

        BigDecimal price = subscription.getBillingCycle().name().equals("ANNUAL")
                ? planService.getPriceAnnual(plan.getId())
                : planService.getPriceMonthly(plan.getId());

        UsageOverageService.Overage overage = usageOverageService.calculate(plan, periodStart, periodEnd);
        BigDecimal invoiceTotal = price.add(overage.amount());

        Invoice invoice = Invoice.builder()
                .subscriptionId(subscriptionId)
                .invoiceNumber(generateInvoiceNumber())
                .status(InvoiceStatus.DRAFT)
                .subtotal(invoiceTotal)
                .taxAmount(BigDecimal.ZERO)
                .discountAmount(BigDecimal.ZERO)
                .totalAmount(invoiceTotal)
                .currency(planService.getCurrencyForPlan(plan.getId()))
                .billingPeriodStart(periodStart)
                .billingPeriodEnd(periodEnd)
                .build();

        Invoice saved = invoiceRepository.save(invoice);

        // Add subscription line item
        InvoiceLineItem lineItem = InvoiceLineItem.builder()
                .invoice(saved)
                .description(plan.getDisplayName() + " - "
                        + subscription.getBillingCycle().name().toLowerCase() + " subscription")
                .quantity(BigDecimal.ONE)
                .unitPrice(price)
                .totalPrice(price)
                .lineItemType(LineItemType.SUBSCRIPTION)
                .build();

        lineItemRepository.save(lineItem);

        if (overage.hasCharges()) {
            InvoiceLineItem usageLine = InvoiceLineItem.builder()
                    .invoice(saved)
                    .description("API calls overage: " + overage.excessCalls() + " calls over the included limit")
                    .quantity(overage.units())
                    .unitPrice(overage.amount().divide(overage.units(), 2, java.math.RoundingMode.HALF_UP))
                    .totalPrice(overage.amount())
                    .lineItemType(LineItemType.USAGE)
                    .build();
            lineItemRepository.save(usageLine);
        }

        log.info("Invoice generated - invoiceId={}, number={}, subscriptionId={}",
                saved.getId(), saved.getInvoiceNumber(), subscriptionId);
        billingMetrics.invoiceGenerated("cycle");

        fireInvoiceEvent(NotificationEvent.INVOICE_GENERATED, saved, plan);

        outboxEventPublisher.save(AuditLogEvent.builder()
                .action(AuditAction.INVOICE_GENERATED)
                .entityType(AuditEntityType.INVOICE)
                .entityId(saved.getId())
                .entityName(saved.getInvoiceNumber())
                .contextTenantId(TenantContext.getTenantId())
                .contextTenantName(tenantService.fetchTenantName())
                .changesAfter(Map.of("invoiceNumber", saved.getInvoiceNumber(), "amount", saved.getTotalAmount().toString(), "currency", saved.getCurrency()))
                .description("Invoice generated: " + saved.getInvoiceNumber())
                .module("BILLING")
                .build(), "Invoice", saved.getId());

        return mapToInvoiceResponse(saved);
    }

    /**
     * Generates the invoice for a plan upgrade or a MONTHLY → ANNUAL cycle
     * change.
     *
     * <p>Unlike {@link #generateInvoice(Long, Instant, Instant)}, the plan and
     * billing cycle cannot be read from the current subscription: the
     * subscription still points at the old plan until the payment is verified.
     * The caller passes the target plan, target cycle and the already prorated
     * charge, so the invoice total is exactly the amount quoted to the user
     * (and therefore exactly what {@code PaymentService} charges).
     *
     * <p>Usage overage is deliberately excluded: the upgrade charge is a
     * prorated subscription price, not a renewal.
     *
     * @param subscriptionId subscription being upgraded
     * @param planId         target plan id
     * @param billingCycle   target billing cycle
     * @param chargeAmount   prorated amount to charge (after credit and Stripe minimum)
     * @param periodStart    start of the new billing period
     * @param periodEnd      end of the new billing period
     */
    @Transactional
    public InvoiceResponse generateUpgradeInvoice(Long subscriptionId,
                                                  Long planId,
                                                  BillingCycle billingCycle,
                                                  BigDecimal chargeAmount,
                                                  Instant periodStart,
                                                  Instant periodEnd) {
        subscriptionRepository.findById(subscriptionId)
                .orElseThrow(() -> ResourceException.notFound("Subscription", subscriptionId));

        if (planId == null) {
            throw ResourceException.invalid("A target plan is required for an upgrade invoice");
        }
        if (billingCycle == null) {
            throw ResourceException.invalid("A target billing cycle is required for an upgrade invoice");
        }
        if (chargeAmount == null || chargeAmount.compareTo(BigDecimal.ZERO) < 0) {
            throw ResourceException.invalid("Upgrade charge amount must be zero or positive");
        }

        Plan plan = planService.getPlanById(planId);
        BigDecimal amount = chargeAmount.setScale(2, RoundingMode.HALF_UP);
        String currency = planService.getCurrencyForPlan(plan.getId());

        Invoice invoice = Invoice.builder()
                .subscriptionId(subscriptionId)
                .invoiceNumber(generateInvoiceNumber())
                .status(InvoiceStatus.DRAFT)
                .subtotal(amount)
                .taxAmount(BigDecimal.ZERO)
                .discountAmount(BigDecimal.ZERO)
                .totalAmount(amount)
                .currency(currency)
                .billingPeriodStart(periodStart)
                .billingPeriodEnd(periodEnd)
                .build();

        Invoice saved = invoiceRepository.save(invoice);

        InvoiceLineItem lineItem = InvoiceLineItem.builder()
                .invoice(saved)
                .description(plan.getDisplayName() + " - "
                        + billingCycle.name().toLowerCase() + " upgrade (prorated)")
                .quantity(BigDecimal.ONE)
                .unitPrice(amount)
                .totalPrice(amount)
                .lineItemType(LineItemType.SUBSCRIPTION)
                .build();
        lineItemRepository.save(lineItem);

        log.info("Upgrade invoice generated - invoiceId={}, number={}, subscriptionId={}, " +
                        "targetPlanId={}, cycle={}, amount={} {}",
                saved.getId(), saved.getInvoiceNumber(), subscriptionId,
                planId, billingCycle, amount, currency);
        billingMetrics.invoiceGenerated("upgrade");

        fireInvoiceEvent(NotificationEvent.INVOICE_GENERATED, saved, plan);

        outboxEventPublisher.save(AuditLogEvent.builder()
                .action(AuditAction.INVOICE_GENERATED)
                .entityType(AuditEntityType.INVOICE)
                .entityId(saved.getId())
                .entityName(saved.getInvoiceNumber())
                .contextTenantId(TenantContext.getTenantId())
                .contextTenantName(tenantService.fetchTenantName())
                .changesAfter(Map.of(
                        "invoiceNumber", saved.getInvoiceNumber(),
                        "amount", amount.toPlainString(),
                        "currency", currency,
                        "targetPlanId", String.valueOf(planId),
                        "billingCycle", billingCycle.name()))
                .description("Upgrade invoice generated: " + saved.getInvoiceNumber())
                .module("BILLING")
                .build(), "Invoice", saved.getId());

        return mapToInvoiceResponse(saved);
    }

    /**
     * Moves a DRAFT invoice to OPEN status and sets a 7-day payment due date.
     * Called only by BillingCycleJob - never from a controller.
     */
    @Transactional
    public InvoiceResponse finalizeInvoice(Long invoiceId) {
        Invoice invoice = getInvoiceEntity(invoiceId);

        if (invoice.getStatus() != InvoiceStatus.DRAFT) {
            throw ResourceException.invalid("Only DRAFT invoices can be finalized");
        }

        if (lineItemRepository.findByInvoiceId(invoiceId).isEmpty()) {
            throw ResourceException.invalid("An invoice needs at least one line item before it can be finalized");
        }

        invoice.setStatus(InvoiceStatus.OPEN);
        invoice.setDueDate(Instant.now().plusSeconds(7 * 24 * 60 * 60)); // +7 days
        Invoice saved = invoiceRepository.save(invoice);

        log.info("Invoice finalized - invoiceId={}, dueDate={}", saved.getId(), saved.getDueDate());

        outboxEventPublisher.save(AuditLogEvent.builder()
                .action(AuditAction.INVOICE_SENT)
                .entityType(AuditEntityType.INVOICE)
                .entityId(saved.getId())
                .entityName(saved.getInvoiceNumber())
                .contextTenantId(TenantContext.getTenantId())
                .contextTenantName(tenantService.fetchTenantName())
                .changesBefore(Map.of("status", "DRAFT"))
                .changesAfter(Map.of("status", "OPEN"))
                .description("Invoice finalized and sent: " + saved.getInvoiceNumber())
                .module("BILLING")
                .build(), "Invoice", saved.getId());

        return mapToInvoiceResponse(saved);
    }

    /**
     * Marks an invoice PAID. Called by PaymentService after successful capture.
     * Never called from a controller.
     */
    @Transactional
    public void markInvoicePaid(Long invoiceId, String paymentIntentId, Instant paidAt) {
        Invoice invoice = getInvoiceEntity(invoiceId);
        invoice.setStatus(InvoiceStatus.PAID);
        invoice.setStripePaymentIntentId(paymentIntentId);
        invoice.setPaidAt(paidAt);
        invoiceRepository.save(invoice);

        Plan plan = resolveInvoicePlan(invoice);
        fireInvoiceEvent(NotificationEvent.INVOICE_PAID, invoice, plan);

        log.info("Invoice marked PAID - invoiceId={}, paymentIntentId={}", invoiceId, paymentIntentId);
    }

    // ── Public API - exposed via InvoiceController ────────────────────────────

    public InvoiceResponse getInvoiceById(Long invoiceId) {
        return mapToInvoiceResponse(getInvoiceEntity(invoiceId));
    }

    public Page<InvoiceResponse> listInvoices(Pageable pageable) {
        return invoiceRepository.findAll(pageable).map(this::mapToInvoiceResponse);
    }

    /**
     * Voids an OPEN or DRAFT invoice. Cannot void a PAID invoice.
     * Exposed via POST /api/invoices/{id}/void.
     */
    @Transactional
    public InvoiceResponse voidInvoice(Long invoiceId) {
        Invoice invoice = getInvoiceEntity(invoiceId);

        if (invoice.getStatus() == InvoiceStatus.PAID) {
            throw ResourceException.invalid("PAID invoices cannot be voided. Use refund instead.");
        }
        if (invoice.getStatus() == InvoiceStatus.VOID) {
            throw ResourceException.invalid("Invoice is already voided");
        }

        invoice.setStatus(InvoiceStatus.VOID);
        Invoice saved = invoiceRepository.save(invoice);

        log.info("Invoice voided - invoiceId={}", invoiceId);

        outboxEventPublisher.save(AuditLogEvent.builder()
                .action(AuditAction.INVOICE_VOIDED)
                .entityType(AuditEntityType.INVOICE)
                .entityId(saved.getId())
                .entityName(saved.getInvoiceNumber())
                .contextTenantId(TenantContext.getTenantId())
                .contextTenantName(tenantService.fetchTenantName())
                .changesBefore(Map.of("status", invoice.getStatus().name()))
                .changesAfter(Map.of("status", "VOID"))
                .description("Invoice voided: " + saved.getInvoiceNumber())
                .module("BILLING")
                .severity("WARN")
                .build(), "Invoice", saved.getId());

        return mapToInvoiceResponse(saved);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /**
     * Generates a sequence-based invoice number.
     * Format: INV-{tenantId}-{YYYYMM}-{seq}
     * seq = count of invoices in the current month + 1, zero-padded to 4 digits.
     */
    public String generateInvoiceNumber() {
        String yearMonth = YearMonth.now(ZoneOffset.UTC)
                .format(DateTimeFormatter.ofPattern("yyyyMM"));
        Long tenantId = TenantContext.getTenantId();

        long count = invoiceRepository.countByStatus(InvoiceStatus.DRAFT)
                + invoiceRepository.countByStatus(InvoiceStatus.OPEN)
                + invoiceRepository.countByStatus(InvoiceStatus.PAID)
                + 1;

        return String.format("INV-%d-%s-%04d", tenantId, yearMonth, count);
    }

    private Invoice getInvoiceEntity(Long invoiceId) {
        return invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> ResourceException.notFound("Invoice", invoiceId));
    }

    private Plan resolveInvoicePlan(Invoice invoice) {
        try {
            Subscription sub = subscriptionRepository.findById(invoice.getSubscriptionId())
                    .orElseThrow(() -> ResourceException.notFound("Subscription", invoice.getSubscriptionId()));

            if (sub != null) {
                return planService.getPlanById(sub.getPlanId());
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private void fireInvoiceEvent(NotificationEvent eventType, Invoice invoice, Plan plan) {
        try {
            BillingEvent.BillingEventBuilder builder = BillingEvent.builder()
                    .eventType(eventType)
                    .invoiceNumber(invoice.getInvoiceNumber())
                    .invoiceAmount(invoice.getTotalAmount())
                    .currency(invoice.getCurrency())
                    .invoiceDueDate(invoice.getDueDate());

            if (plan != null) {
                builder.planName(plan.getName());
            }

            outboxEventPublisher.save(builder.build(), "Invoice", invoice.getId());
        } catch (Exception e) {
            log.warn("Failed to fire {} event for invoiceId={}: {}", eventType, invoice.getId(), e.getMessage());
        }
    }

    // ── Response mapping ──────────────────────────────────────────────────────

    private InvoiceResponse mapToInvoiceResponse(Invoice invoice) {
        InvoiceResponse response = invoiceMapper.toResponse(invoice);

        List<InvoiceLineItemResponse> items = lineItemRepository
                .findByInvoiceId(invoice.getId())
                .stream()
                .map(lineItemMapper::toResponse)
                .collect(Collectors.toList());

        response.setLineItems(items);
        return response;
    }
}

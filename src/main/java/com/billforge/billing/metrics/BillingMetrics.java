package com.billforge.billing.metrics;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Low-cardinality business and outbox meters exposed through
 * {@code /actuator/prometheus}.
 *
 * <p>Tag values are deliberately bounded (outcome, event type, plan code,
 * consumer) and never include tenantId, userId, invoiceId or other unbounded
 * identifiers.</p>
 */
@Component
public class BillingMetrics {

    private final MeterRegistry meterRegistry;
    private final AtomicLong outboxBacklog = new AtomicLong();

    public BillingMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        Gauge.builder("billforge.outbox.backlog", outboxBacklog, AtomicLong::get)
                .description("Pending outbox events across the tenant schemas seen by the last poll")
                .register(meterRegistry);
    }

    public void setOutboxBacklog(long pending) {
        outboxBacklog.set(Math.max(0, pending));
    }

    public void outboxEvent(String eventType, String outcome) {
        meterRegistry.counter("billforge.outbox.events",
                        "event_type", safe(eventType), "outcome", safe(outcome))
                .increment();
    }

    public void outboxDelivery(String consumer, String outcome) {
        meterRegistry.counter("billforge.outbox.deliveries",
                        "consumer", safe(consumer), "outcome", safe(outcome))
                .increment();
    }

    public void invoiceGenerated(String type) {
        meterRegistry.counter("billforge.billing.invoices.generated", "type", safe(type))
                .increment();
    }

    public void upgradeInitiated(String targetPlan) {
        meterRegistry.counter("billforge.billing.upgrades.initiated", "target_plan", safe(targetPlan))
                .increment();
    }

    public void upgradeCompleted(String targetPlan) {
        meterRegistry.counter("billforge.billing.upgrades.completed", "target_plan", safe(targetPlan))
                .increment();
    }

    public void payment(String operation, String outcome, String currency) {
        meterRegistry.counter("billforge.payments",
                        "operation", safe(operation),
                        "outcome", safe(outcome),
                        "currency", safe(currency))
                .increment();
    }

    public void webhook(String eventType, String outcome) {
        meterRegistry.counter("billforge.webhooks",
                        "event_type", safe(eventType), "outcome", safe(outcome))
                .increment();
    }

    private String safe(String value) {
        return value == null || value.isBlank() ? "unknown" : value;
    }
}

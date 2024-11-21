---
version: 2.0
date: 2026-11-26
author: Engineering Team
status: Implemented - hardening in progress
tags:
  - events
  - outbox
  - notifications
  - audit
  - billing
related_documents:
  - ./outbox-pattern.md
  - ./system-design.md
---

# Event Flow

## Executive Summary

Billforge uses the **transactional outbox** as the only durable path for domain
events. A service writes the business row and an `outbox_events` row in the same
database transaction. A scheduled processor (`OutboxEventProcessor`) polls the
outbox of every active tenant and delivers each event to the `OutboxConsumer`
beans that support it, recording one `outbox_deliveries` row per consumer.

There is **no `ApplicationEventPublisher` fan-out** for billing, auth, audit or
notification events in this revision. The old publisher/listener classes were
removed because they swallowed failures and could not be retried. The one
in-process publication that remains is `PaymentCapturedEventPublisher`: it also
publishes a `PaymentCapturedEvent` through Spring so an upgrade can activate in
the payment transaction, but the outbox row is always written first and
`PaymentCapturedOutboxConsumer` replays the upgrade if the process dies.

## Event producers

| Producer | Event | Outbox aggregate |
|----------|-------|------------------|
| `SignupService`, `TenantAuthService`, `PasswordResetService`, `UserService` | `AuthNotificationEvent` (welcome, login, password changed/reset) | `User` / `Tenant` |
| `SubscriptionService`, `OnboardingCompletionService`, `TrialEndingSoonJob` | `BillingEvent` (trial, renewal, cancellation, plan change, onboarding completed) | `Subscription` / `Tenant` |
| `InvoiceService`, `PaymentService` | `BillingEvent` (invoice generated/paid/overdue, payment succeeded/failed/refunded) | `Invoice` / `Payment` |
| `BusinessInvoiceService`, `BusinessPaymentService` | `BillingEvent` (business invoice sent, business payment recorded) | `BusinessInvoice` / `BusinessPayment` |
| All write services | `AuditLogEvent` | entity type |
| `PaymentCapturedEventPublisher` | `PaymentCapturedEvent` | `Invoice` |
| `TenantService`, admin services | `AuditLogEvent` | `Tenant` / `User` |

All producers call `OutboxEventPublisher.save(...)` from inside their
transaction. The publisher serializes the event to JSON and stores the concrete
class name so the processor can deserialize it later.

## Consumers

| Consumer | Supported events | Side effect |
|----------|------------------|-------------|
| `NotificationOutboxConsumer` | `BillingEvent`, `AuthNotificationEvent` | Renders a Thymeleaf template and sends email through `NotificationService.deliver*()` |
| `AuditOutboxConsumer` | `AuditLogEvent` | Writes `public.audit_logs` through `AuditLogWriter` |
| `PaymentCapturedOutboxConsumer` | `PaymentCapturedEvent` | Calls `SubscriptionService.onPaymentCaptured()`; idempotent |

A consumer must throw when delivery fails. Returning normally means the side
effect is durable. The processor then marks that consumer's delivery
`DELIVERED`; an event becomes `PROCESSED` only when every delivery is
`DELIVERED`.

## Flow

```
Domain service (same database transaction)
  ├─ save business row (invoice, payment, subscription, user, ...)
  └─ OutboxEventPublisher.save(event)
        ├─ outbox_events: PENDING
        └─ COMMIT

OutboxEventProcessor (every app.outbox.poll-interval-ms, default 5s)
  ├─ for each ACTIVE or PENDING_ONBOARDING tenant:
  │    ├─ set TenantContext (tenantId + schemaName)
  │    ├─ reset stale locks (locked_until < now - 30s)
  │    ├─ SELECT ... FOR UPDATE SKIP LOCKED LIMIT batch-size
  │    ├─ create missing outbox_deliveries rows (one per supporting consumer)
  │    ├─ invoke each PENDING delivery
  │    │    ├─ success → DELIVERED
  │    │    └─ failure → retry_count++, next_retry_at = backoff(...)
  │    └─ all deliveries DELIVERED → outbox_events.PROCESSED
  │         any delivery exhausted retries → outbox_events.FAILED (dead letter)
  └─ clear TenantContext in a finally block
```

`OutboxEventProcessor` deliberately does **not** use Spring application events.
Delivery is a direct, synchronous call to each consumer inside the poller
transaction. That gives a clear acknowledgement point and lets a failed email
retry without re-running the audit consumer.

## Configuration

```yaml
app:
  outbox:
    poll-interval-ms: 5000     # how often every tenant outbox is polled
    initial-delay-ms: 0        # delay before the first poll
    batch-size: 100            # events locked per tenant and poll
    max-retries: 5             # attempts before the event is FAILED
    cleanup-cron: "0 0 3 * * ?" # purge PROCESSED events
```

Tests disable the poller (`initial-delay-ms` and `poll-interval-ms` beyond the
suite duration) so a test that drops a schema cannot race the processor.

## Rules / Constraints

1. **Write the outbox row in the same transaction as the business row.** If the
   transaction rolls back, the event disappears with it; if it commits, the
   event is guaranteed to exist.
2. **Never publish a business event directly through `ApplicationEventPublisher`.**
   It is not durable and its listeners cannot be retried individually.
3. **Consumers are idempotent.** At-least-once delivery can repeat a consumer if
   the process dies after the side effect but before the delivery row commits.
4. **Consumers throw on failure.** Catching and logging inside a consumer would
   acknowledge a delivery that never happened.
5. **Explicit idempotency keys identify a business fact**, not an event
   instance. `OutboxEventPublisher` does not derive keys from dates because that
   silently dropped legitimate repeated events.
6. **Tenant context is mandatory.** The outbox lives in each tenant schema;
   the processor sets `TenantContext` per tenant and clears it in `finally`.

## Failure scenarios

| Scenario | Behaviour |
|----------|-----------|
| Process dies after commit, before delivery | Event remains `PENDING`; next poll delivers it |
| Consumer throws (SMTP down, audit insert fails) | That delivery is retried with backoff; other consumers keep their `DELIVERED` state |
| Retries exhausted | Event becomes `FAILED`; `billforge_outbox_events_total{outcome="dead_letter"}` increments and `BillforgeOutboxDeadLetter` fires |
| Stale `PROCESSING` lock (instance crash) | `resetStaleEvents` returns it to `PENDING` after 30s |
| Duplicate delivery | Possible at-least-once; consumers must be idempotent |
| Invalid schema name in tenant row | Processor logs the tenant error; `SchemaNameValidator` prevents SQL injection in connection routing |

## Known limitations

- Delivery is in-process; there is no Kafka/RabbitMQ bus, so a consumer that
  needs another service is out of scope for this revision.
- No event replay for newly added consumers.
- Slow SMTP limits poller throughput because deliveries run synchronously inside
  the poll transaction. Increase `batch-size`, run more instances with
  `SKIP LOCKED`, or move notification delivery to a dedicated worker before
  scaling email volume.
- `FAILED` events require operator intervention; there is no automatic DLQ
  replay command yet.

## Code references

| Class | Responsibility |
|-------|----------------|
| `OutboxEventPublisher` | Serialize an event and insert `outbox_events` in the caller's transaction |
| `OutboxEventProcessor` | Poll per tenant, lock events, create deliveries, invoke consumers, ack |
| `OutboxConsumer` | Contract implemented by durable subscribers |
| `NotificationOutboxConsumer` | Email delivery through `NotificationService` |
| `AuditOutboxConsumer` | Audit-log delivery through `AuditLogWriter` |
| `PaymentCapturedOutboxConsumer` | Idempotent subscription upgrade replay |
| `TenantAwareTaskDecorator` | Propagates tenant context to Spring `@Async` work |

See [outbox-pattern.md](./outbox-pattern.md) for the table schema and the
delivery state machine.

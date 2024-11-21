---
version: 0.2
date: 2024-12-04
author: Engineering Team
status: Implemented - hardening in progress
tags:
  - index
  - navigation
  - overview
---

# Documentation Index

Start here:

| Document | Audience | Purpose |
|----------|----------|---------|
| [README.md](./README.md) | Developers, operators | What Billforge is, quick start, defaults, security notes |
| [PROJECT_SUMMARY.md](./PROJECT_SUMMARY.md) | Everyone | Honest status: implemented, locally verified, pending, roadmap |
| [TECH_STACK.md](./TECH_STACK.md) | Developers | Frameworks and dependencies actually present in `pom.xml` |

Topic guides:

| Area | Documents |
|------|-----------|
| Architecture | [system design](../01-architecture/system-design.md), [request flow](../01-architecture/request-flow.md), [events](../01-architecture/event-flow.md), [outbox](../01-architecture/outbox-pattern.md) |
| Multi-tenancy | [strategy](../02-multi-tenancy/multi-tenancy-strategy.md), [context lifecycle](../02-multi-tenancy/tenant-context-lifecycle.md), [schema provisioning](../02-multi-tenancy/schema-provisioning.md), [cross-tenant safety](../02-multi-tenancy/cross-tenant-safety.md) |
| Security | [authentication](../03-security/authentication.md), [RBAC](../03-security/authorization-rbac.md), [JWT lifecycle](../03-security/jwt-token-lifecycle.md), [webhooks](../03-security/webhook-security.md) |
| Business modules | [invoices](../04-business-modules/business-invoices.md), [payments](../04-business-modules/business-payments.md), [customers](../04-business-modules/customers.md), [products](../04-business-modules/products.md), [reporting](../04-business-modules/reporting.md) |
| Platform billing | [subscriptions](../05-platform-billing/subscription-lifecycle.md), [invoices](../05-platform-billing/invoice.md), [payments](../05-platform-billing/payment-processing.md), [proration](../05-platform-billing/proration.md), [plan changes](../05-platform-billing/plan-change-flow.md) |
| API | [auth](../06-api/auth-api.md), [billing](../06-api/billing-api.md), [business](../06-api/business-api.md), [errors](../06-api/error-handling.md) |
| Data | [entities](../07-data-model/entities.md), [migrations](../07-data-model/schema-migrations.md), [Redis](../07-data-model/redis-data-model.md) |
| Events and jobs | [domain events](../08-events/domain-events.md), [notifications](../08-events/notification-module.md), [schedulers](../09-jobs/scheduler-jobs.md), [retries](../09-jobs/retry-mechanisms.md) |
| Operations | [runbook](../13-operations/runbook.md), [Helm chart](../../deploy/helm/billforge/README.md), [configuration](../10-non-functional/configuration-reference.md), [observability](../10-non-functional/observability.md), [performance](../10-non-functional/performance.md), [scalability](../10-non-functional/scalability.md) |
| Testing | [strategy](../11-testing/testing-strategy.md), [billing flows](../11-testing/billing-flow-tests.md), [tenant isolation](../11-testing/tenant-isolation-tests.md) |
| Decisions | [schema per tenant](../12-decisions/ADR-001-schema-per-tenant.md), [outbox](../12-decisions/ADR-002-outbox-pattern.md), [Stripe PaymentIntents](../12-decisions/ADR-003-stripe-payment-intents.md) |

## Documentation status

- `docs/00-overview/*` and `docs/11-testing/*` were rewritten during the hardening pass to
  match the code and measured results.
- Topic guides describe intended behavior and implementation details, but some were written
  before the hardening pass. When a guide conflicts with code, `pom.xml`, Flyway migrations or
  the current tests, the code wins.
- No document should be read as a production readiness statement. See
  [PROJECT_SUMMARY.md](./PROJECT_SUMMARY.md).

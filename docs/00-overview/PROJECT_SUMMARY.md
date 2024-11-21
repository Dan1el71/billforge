---
version: 0.2
date: 2024-12-04
author: Engineering Team
status: Pre-production - hardening in progress
tags:
  - executive-summary
  - project-scope
  - current-status
  - roadmap
---

# Billforge - Project Summary

## What Billforge is

Billforge is a multi-tenant SaaS billing platform built with Spring Boot 3.3.6 and Java 21.
It manages tenants, plans, subscriptions, invoices, usage-based charges, Stripe payments and
email notifications. Tenant data is isolated with a PostgreSQL schema per tenant; platform
data (tenants, plans, platform admins and audit log) lives in the `public` schema.

## Current status

**Not production-ready.** This is a pre-production codebase under a security and testing
hardening pass. The core flows are implemented and compile, but the project does not yet meet
the bar for a production release:

- Integration tests have only recently been moved to Testcontainers and are executed in CI.
  They have not been exercised against every deployment target.
- Several test classes are disabled or incomplete (see [Testing status](#testing-status)).
- CSRF protection, tenant-aware Stripe webhook routing, forced super-admin password rotation
  and tenant timezones were added during the hardening pass and still need end-to-end
  verification in CI.
- No load, soak, chaos or penetration test results exist for this revision.
- No production SLA, on-call rotation, backup/restore drill or incident process is in place.

Treat every number in this document as a target or an observed local result, never as a
production guarantee.

## Implemented capabilities

| Area | Status | Notes |
|------|--------|-------|
| Tenant provisioning | Implemented | Flyway creates and migrates a schema per tenant |
| Schema-per-tenant isolation | Implemented | Hibernate `SCHEMA` multi-tenancy + explicit `TenantContext` lifecycle |
| Plans and pricing | Implemented | Seeded FREE/PRO/ENTERPRISE; prices stored per cycle/currency. Default currency is **USD**; the `Currency` enum also supports **EUR**, but seeded plans are USD |
| Subscriptions | Implemented | MONTHLY and ANNUAL cycles, trials, upgrade/downgrade/cancel flows |
| Proration | Implemented | Pure calculation service with `$1` Stripe minimum |
| Platform invoices | Implemented | Per billing period with line items and statuses |
| Business invoicing | Implemented | Tenant-issued invoices, customers, products, PDF generation |
| Usage-based billing | Implemented | API calls above plan limit billed in blocks |
| Stripe payments | Implemented | PaymentIntent + hosted Checkout links; webhook signature verification |
| Stripe webhook routing | Implemented (hardening) | Tenant resolved from PaymentIntent metadata; missing/invalid tenant is rejected; failures return 5xx so Stripe retries |
| Notifications | Implemented | Email templates rendered from domain events |
| Scheduling | Implemented | Quartz jobs for billing cycles, retries, trial/subscription expiry |
| Auth / RBAC | Implemented | JWT access tokens, rotating refresh tokens, per-tenant permissions |
| CSRF and security headers | Implemented (hardening) | Cookie-based CSRF token; HSTS, frame-deny, CSP, referrer and permissions headers |
| Super-admin bootstrap | Implemented (hardening) | No default account; `SUPERADMIN_*` env bootstrap with forced password change |
| Tenant timezones | Implemented (hardening) | IANA zone validated at onboarding; emails/PDFs use tenant zone; fallback UTC |
| Audit log | Implemented | Outbox-backed audit events |
| Observability | Partial | Actuator health/metrics/Prometheus and Grafana provisioning; no production dashboards or alerting validated |
| Docker Compose stack | Implemented | App, PostgreSQL 16, Redis 7, optional Prometheus/Grafana |

## Verified locally (this revision)

These are the only test results measured while Docker was unavailable. They must not be read
as full-suite coverage.

| Check | Command | Result |
|-------|---------|--------|
| Compilation | `MAVEN_OPTS="-Xmx512m" ./mvnw -o -q -DskipTests test-compile` | Passed |
| Targeted unit suite | `-Dtest=SubscriptionServiceTest,InvoiceServiceUnitTest,PasswordResetServiceTest,SuperAdminAuthServiceTest,JwtTokenProviderTest,ArchitectureRulesTest,PaymentServiceUnitTest,PaymentUpgradeFlowTest,SubscriptionServicePaymentListenerTest,SignupServiceTest,ProrationServiceTest,JwtAuthenticationFilterTest,CookieConfigurationTest,QuartzProductionSchemaTest,UsageOverageServiceTest` | 83 tests passed |
| `SignupServiceTest` | `-Dtest=SignupServiceTest` | 4 tests passed |
| `SubscriptionServiceTest` | `-Dtest=SubscriptionServiceTest` | 8 tests passed |
| `InvoiceServiceUnitTest` | `-Dtest=InvoiceServiceUnitTest` | 3 tests passed |
| `PasswordResetServiceTest` | `-Dtest=PasswordResetServiceTest` | 3 tests passed |
| `SuperAdminAuthServiceTest` | `-Dtest=SuperAdminAuthServiceTest` | 2 tests passed |
| `JwtTokenProviderTest` | `-Dtest=JwtTokenProviderTest` | 4 tests passed |
| `ArchitectureRulesTest` | `-Dtest=ArchitectureRulesTest` | 5 ArchUnit rules passed |
| `QuartzProductionSchemaTest` | `-Dtest=QuartzProductionSchemaTest` | 2 tests passed |
| `CookieConfigurationTest` | `-Dtest=CookieConfigurationTest` | 4 tests passed |
| `ProrationServiceTest` | `-Dtest=ProrationServiceTest` | 21 tests passed |
| `JwtAuthenticationFilterTest` | `-Dtest=JwtAuthenticationFilterTest` | 4 tests passed |
| `UsageOverageServiceTest` | `-Dtest=UsageOverageServiceTest` | 3 tests passed |

The full suite (`./mvnw verify`) requires Docker for Testcontainers (PostgreSQL 16 + Redis 7).
It was not run in this revision; integration test results are therefore not claimed here.

## Testing status

Test sources: 28 classes and 172 `@Test`-annotated methods, 0 disabled. The count is still not
the same as verified behavior: only the unit tests above were executed locally.

- **Unit tests runnable without Docker:** `SignupServiceTest`, `SubscriptionServiceTest`,
  `InvoiceServiceUnitTest`, `PasswordResetServiceTest`, `SuperAdminAuthServiceTest`,
  `JwtTokenProviderTest`, `ArchitectureRulesTest` (real ArchUnit rules),
  `PaymentServiceUnitTest`, `PaymentUpgradeFlowTest`, `ProrationServiceTest`,
  `JwtAuthenticationFilterTest`, `UsageOverageServiceTest`, `QuartzProductionSchemaTest`,
  `CookieConfigurationTest`.
- **Integration tests (Testcontainers, CI only):** `MultiTenancyIntegrationTest` (real
  cross-schema assertions), `InvoiceServiceTest`, `PaymentServiceTest`, `CustomerServiceTest`,
  `BusinessInvoiceServiceTest` (fixtures now create the required customer),
  `BillingFlowIntegrationTest`, `WebhookIntegrationTest`,
  `TenantFlywayMigrationServiceTest`, `BillforgeApplicationTests`.
- **Missing for the hardening goals:** signed webhook tests for correct/wrong/missing tenant,
  replay idempotency, RBAC denial and cross-tenant API access.
- **Coverage:** no full-suite coverage figure is claimed. JaCoCo publishes `target/site/jacoco`
  in CI and enforces a deliberately conservative ratchet of **22% line / 10% branch** while the
  suite is rebuilt. The threshold was not changed in this revision because the complete
  Testcontainers suite was not executed; targeted unit coverage is not comparable to the
  bundle-wide floor. The previous "82%" figure was not measured and has been removed.

## Security model (current)

- Access and refresh tokens travel in `HttpOnly` cookies; state-changing requests require the
  CSRF token issued by `GET /api/v1/auth/csrf` and sent as `X-XSRF-TOKEN`.
- The JWT filter clears `TenantContext` and `SecurityContextHolder` in a `finally` block on
  every path, including super-admin and rejected-token paths.
- Stripe webhooks are public but signature-verified; they require a numeric `tenantId` in
  PaymentIntent metadata and set/clear `TenantContext` around processing.
- No default super-admin exists. `SUPERADMIN_BOOTSTRAP_ENABLED=true` plus
  `SUPERADMIN_EMAIL`/`SUPERADMIN_PASSWORD` creates the first admin with
  `must_change_password=true`; all other admin endpoints are blocked until the password is
  changed.
- Tenant timezones are validated as IANA identifiers at onboarding; invalid values are
  rejected with HTTP 400 and missing values fall back to UTC.

## Explicit non-goals / roadmap

Not implemented or not verified in this revision:

- Multi-region deployment, Kubernetes manifests, Helm charts and Terraform (intentionally out
  of scope).
- Read replicas, Redis Cluster and database sharding.
- Distributed tracing, ELK integration, PagerDuty and production alert routing.
- Automated GDPR export/deletion, tax calculation by country and multi-currency invoices.
- Dunning beyond the fixed retry schedule, coupons, loyalty points and mobile apps.
- Load, soak, chaos, penetration and disaster-recovery testing.

Near-term engineering work:

1. Run the full Testcontainers suite in CI and raise the JaCoCo ratchet from measured data.
2. Add signed webhook, replay, RBAC and cross-tenant API tests.
3. Add HTTP-level coverage for the upgrade invoice and password-reset flows.
5. Validate security headers, CSRF flow and the super-admin bootstrap in an end-to-end test.
6. Finish operational hardening: non-root image, healthchecks, dashboards and runbooks.

## Defaults and configuration

| Setting | Default | Notes |
|---------|---------|-------|
| Currency | `USD` | Seeded plans are USD; `EUR` is accepted by the pricing/currency model |
| Tenant timezone | `UTC` | Configurable per tenant with an IANA identifier such as `Europe/Madrid` |
| Access token TTL | 15 minutes | Configurable through `JWT_EXPIRATION` |
| Refresh token TTL | 7 days | Rotating refresh tokens in Redis |
| Billing cycles | `MONTHLY`, `ANNUAL` | No quarterly cycle |
| Super-admin bootstrap | Disabled | Enable with `SUPERADMIN_BOOTSTRAP_ENABLED=true` |

## License

MIT. See `LICENSE`.

---

**Last updated:** 2024-12-04
**Maintained by:** Engineering Team

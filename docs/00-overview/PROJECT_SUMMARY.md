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
- The suite has no `@Disabled` tests; remaining gaps are explicitly listed in [Testing status](#testing-status).
- CSRF protection, tenant-aware Stripe webhook routing, forced super-admin password rotation
  and tenant timezones were added during the hardening pass and still need end-to-end
  verification in CI.
- No load, soak, chaos or penetration test results exist for this revision.
- No production SLA, on-call rotation, backup/restore drill or incident process has been
  executed. A provisioning/backup/migration runbook now exists in
  [docs/13-operations/runbook.md](13-operations/runbook.md); it has not been rehearsed
  against a real production database.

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
| Observability | Implemented (hardening) | Actuator health/info public, metrics token-protected; custom outbox/billing/payment meters, Prometheus alerts and a provisioned Grafana dashboard |
| Docker Compose stack | Implemented | App, PostgreSQL 16, Redis 7, optional Prometheus/Grafana |
| Kubernetes packaging | Implemented (pre-production) | Helm chart in `deploy/helm/billforge` with probes, resources, external Secret reference and optional HPA; `helm lint`/`helm template` run in CI without a cluster. No cluster deployment has been validated |

## Verified locally (this revision)

These are the only test results measured while Docker was unavailable. They must not be read
as full-suite coverage.

| Check | Command | Result |
|-------|---------|--------|
| Compilation | `MAVEN_OPTS="-Xmx512m" ./mvnw -o -q -DskipTests test-compile` | Passed |
| Unit suite (all non-Spring tests) | 39 classes listed in `docs/11-testing/testing-strategy.md` | 175 tests passed |
| Admin tenant users | `-Dtest=AdminTenantServiceTest,AdminTenantUsersHttpTest` | 5 tests passed (schema context, clear on success/failure, HTTP contract) |
| Onboarding atomicity | `-Dtest=OnboardingCompletionServiceTest` | 4 tests passed (commit order, rollback on activation/subscription failure) |
| Connection provider / schema validation | `-Dtest=SchemaBasedMultiTenantConnectionProviderTest` | 7 tests passed (statement close, injection rejection, reset failure) |
| Operational assets | `-Dtest=OperationalAssetsTest` | 4 tests passed (Prometheus env expansion, Helm manifests, CI, runbook) |
| Helm chart | `helm lint --strict deploy/helm/billforge` and `helm template ...` | Passed with Helm 3.16.4; default and HPA/PDB renders produced the expected kinds (no cluster) |
| `SignupServiceTest` | `-Dtest=SignupServiceTest` | 4 tests passed |
| `SubscriptionServiceTest` | `-Dtest=SubscriptionServiceTest` | 8 tests passed |
| `InvoiceServiceUnitTest` | `-Dtest=InvoiceServiceUnitTest` | 3 tests passed |
| `PasswordResetServiceTest` | `-Dtest=PasswordResetServiceTest` | 3 tests passed |
| `SuperAdminAuthServiceTest` | `-Dtest=SuperAdminAuthServiceTest` | 2 tests passed |
| `JwtTokenProviderTest` | `-Dtest=JwtTokenProviderTest` | 4 tests passed |
| `ArchitectureRulesTest` | `-Dtest=ArchitectureRulesTest` | 6 ArchUnit rules passed (including tenant → billing persistence) |
| `QuartzProductionSchemaTest` | `-Dtest=QuartzProductionSchemaTest` | 2 tests passed |
| `CookieConfigurationTest` | `-Dtest=CookieConfigurationTest` | 4 tests passed |
| `ProrationServiceTest` | `-Dtest=ProrationServiceTest` | 21 tests passed |
| `JwtAuthenticationFilterTest` | `-Dtest=JwtAuthenticationFilterTest` | 4 tests passed |
| `UsageOverageServiceTest` | `-Dtest=UsageOverageServiceTest` | 3 tests passed |
| `ClientIpResolverTest` | `-Dtest=ClientIpResolverTest` | 6 tests passed |
| `UserServiceTokenRevocationTest` | `-Dtest=UserServiceTokenRevocationTest` | 4 tests passed |
| `StripeWebhookEventServiceTest` | `-Dtest=StripeWebhookEventServiceTest` | 6 tests passed |
| `TestSchemaHelperTest` | `-Dtest=TestSchemaHelperTest` | 3 tests passed |
| `DocumentationConsistencyTest` / `LegacyNamingGuardTest` | `-Dtest=DocumentationConsistencyTest,LegacyNamingGuardTest` | 8 tests passed (including dead-code, refresh-token and event-flow guards) |
| `OutboxEventProcessorTest` | `-Dtest=OutboxEventProcessorTest` | 5 durable-delivery tests passed |
| `RefreshTokenServiceTest` | `-Dtest=RefreshTokenServiceTest` | 8 tests passed (including lost rotation race) |
| `SubscriptionControllerHttpTest` / `PasswordResetHttpContractTest` / `StripeWebhookControllerHttpTest` | `-Dtest=...` | 10 HTTP contract tests passed |
| `ManagementTokenFilterTest` / `SecurityConfigActuatorPolicyTest` | `-Dtest=...` | 5 actuator-access tests passed |
| `ControllerAuthorizationTest` | `-Dtest=ControllerAuthorizationTest` | 1 RBAC annotation guard passed |
| `OutboxConsumersTest` / `BillingLookupAdapterTest` | `-Dtest=...` | 5 adapter tests passed |

The full suite (`./mvnw verify`) requires Docker for Testcontainers (PostgreSQL 16 + Redis 7).
It was not run in this revision; integration test results are therefore not claimed here.

## Testing status

Test sources: 55 classes and 266 `@Test`-annotated methods, 0 disabled. The count is still not
the same as verified behavior: only the unit tests above were executed locally; the
Testcontainers integration tests run in CI.

- **Unit tests runnable without Docker:** `SignupServiceTest`, `SubscriptionServiceTest`,
  `InvoiceServiceUnitTest`, `PasswordResetServiceTest`, `SuperAdminAuthServiceTest`,
  `JwtTokenProviderTest`, `ArchitectureRulesTest` (real ArchUnit rules, including the
  tenant → billing persistence boundary), `PaymentServiceUnitTest`, `PaymentUpgradeFlowTest`,
  `ProrationServiceTest`, `JwtAuthenticationFilterTest`, `UsageOverageServiceTest`,
  `QuartzProductionSchemaTest`, `TenantSchemaMigrationRunnerTest`, `CookieConfigurationTest`, `OutboxEventProcessorTest`
  (durable per-consumer delivery and dead letter), `OutboxConsumersTest`,
  `RefreshTokenServiceTest` (atomic rotation), `BillingLookupAdapterTest`,
  `ManagementTokenFilterTest`, `SecurityConfigActuatorPolicyTest`,
  `SubscriptionControllerHttpTest`, `PasswordResetHttpContractTest`,
  `StripeWebhookControllerHttpTest`, `ControllerAuthorizationTest`,
  `AdminTenantServiceTest`, `AdminTenantUsersHttpTest`,
  `OnboardingCompletionServiceTest`, `SchemaBasedMultiTenantConnectionProviderTest`,
  `OperationalAssetsTest`.
- **Integration tests (Testcontainers, CI only):** `MultiTenancyIntegrationTest` (real
  cross-schema assertions), `InvoiceServiceTest`, `PaymentServiceTest`, `CustomerServiceTest`,
  `BusinessInvoiceServiceTest` (fixtures now create the required customer),
  `BillingFlowIntegrationTest`, `WebhookIntegrationTest`,
  `StripeWebhookHttpIntegrationTest` (signed webhook, missing payment, replay, wrong tenant),
  `UpgradeHttpIntegrationTest` (upgrade invoice/order over HTTP and EMPLOYEE denial),
  `PasswordResetHttpIntegrationTest` (single-use reset over HTTP),
  `OutboxDeliveryIntegrationTest` (real-schema delivery ledger and audit consumer),
  `RbacCrossTenantIntegrationTest` (RBAC denial and cross-tenant HTTP access),
  `AccessRevocationIntegrationTest` (role/status/password token revocation),
  `TenantFlywayMigrationServiceTest`, `BillforgeApplicationTests`.
- **Docker-free contract tests:** `DocumentationConsistencyTest` guards schema naming,
  migration counts and the "no disabled tests" claim; `ClientIpResolverTest` covers
  trusted-proxy handling; `UserServiceTokenRevocationTest` and
  `StripeWebhookEventServiceTest` cover revocation and webhook idempotency;
  `TestSchemaHelperTest` covers the SQLState-40P01 teardown retry policy.
- **Coverage:** the Docker-free non-Spring suite (39 classes, 175 tests) measured
  **32.91% line / 22.69% branch** in this workspace (`target/site/jacoco/jacoco.csv`).
  The old tests alone measured 30.69%/21.82% on the current code; the new admin,
  onboarding-atomicity, connection-provider, operational-assets and documentation tests
  added about two line points and one branch point. The JaCoCo ratchet is now
  **32% line / 22% branch**, just below the measured baseline; CI adds the Testcontainers
  suite on top. The report is not a full-suite measurement and must not be presented as one.
  The previous "82%" figure was not measured and has been removed.

## Security model (current)

- Access and refresh tokens travel in `HttpOnly` cookies; state-changing requests require the
  CSRF token issued by `GET /api/v1/auth/csrf` and sent as `X-XSRF-TOKEN`.
- The JWT filter clears `TenantContext` and `SecurityContextHolder` in a `finally` block on
  every path, including super-admin and rejected-token paths.
- Stripe webhooks are public but signature-verified; every handled event is persisted in
  `public.stripe_webhook_events` before processing, they require a numeric `tenantId` in
  PaymentIntent metadata, and set/clear `TenantContext` around processing. A missing payment
  returns a retryable non-2xx instead of a silent 200.
- Access tokens carry a `tokenVersion`; role changes, status changes and own password changes
  increment it, and the JWT filter rejects stale tokens with 401 `TOKEN_REVOKED`. An own
  password change also deletes the user's refresh tokens, so a stolen refresh token cannot
  survive the credential rotation.
- Login rate limiting uses `remoteAddr` unless the immediate peer is in the configured
  `TRUSTED_PROXIES` list. A direct client cannot spoof `X-Forwarded-For` to change buckets.
- No default super-admin exists. `SUPERADMIN_BOOTSTRAP_ENABLED=true` plus
  `SUPERADMIN_EMAIL`/`SUPERADMIN_PASSWORD` creates the first admin with
  `must_change_password=true`; all other admin endpoints are blocked until the password is
  changed.
- Tenant timezones are validated as IANA identifiers at onboarding; invalid values are
  rejected with HTTP 400 and missing values fall back to UTC.

## Explicit non-goals / roadmap

Not implemented or not verified in this revision:

- Multi-region deployment, Terraform and production cluster deployment (a minimal Helm chart
  exists in `deploy/helm/billforge`, but it has only been linted/rendered, never applied).
- Read replicas, Redis Cluster and database sharding.
- Distributed tracing, ELK integration, PagerDuty and production alert routing.
- Automated GDPR export/deletion, tax calculation by country and multi-currency invoices.
- Dunning beyond the fixed retry schedule, coupons, loyalty points and mobile apps.
- Load, soak, chaos, penetration and disaster-recovery testing.

Near-term engineering work:

1. Run the full Testcontainers suite in CI and raise the JaCoCo ratchet from measured data.
2. Run the new `UpgradeHttpIntegrationTest` and `PasswordResetHttpIntegrationTest` in CI.
3. Validate security headers, CSRF flow and the super-admin bootstrap in an end-to-end test.
4. Add Alertmanager routing and on-call rotation; rehearse the new
   [operations runbook](13-operations/runbook.md) (provisioning, backup/restore, migrations)
   against a production-like database.

## Defaults and configuration

| Setting | Default | Notes |
|---------|---------|-------|
| Currency | `USD` | Seeded plans are USD; `EUR` is accepted by the pricing/currency model |
| Tenant timezone | `UTC` | Configurable per tenant with an IANA identifier such as `Europe/Madrid` |
| Access token TTL | 15 minutes | Configurable through `JWT_EXPIRATION` |
| Refresh token TTL | 7 days | Rotating refresh tokens in the tenant schema (`refresh_tokens`); Redis is only a cache |
| Billing cycles | `MONTHLY`, `ANNUAL` | No quarterly cycle |
| Super-admin bootstrap | Disabled | Enable with `SUPERADMIN_BOOTSTRAP_ENABLED=true` |

## License

MIT. See `LICENSE`.

---

**Last updated:** 2024-12-04
**Maintained by:** Engineering Team

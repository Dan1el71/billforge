---
version: 0.2
date: 2024-12-04
author: Engineering Team
status: Implemented - hardening in progress
tags:
  - testing
  - testcontainers
  - jacoco
  - archunit
  - ci
---

# Testing Strategy

## Purpose and current state

This document describes how Billforge is tested today, not an aspirational target. The project
is in a pre-production hardening pass; the suite has no `@Disabled` tests and the gaps that
remain are listed explicitly below.

**Test location:** `src/test/java/com/billforge/`

What is true in this revision:

- Unit tests use JUnit 5 and Mockito. Tests that need no Spring context run without Docker.
- Spring integration tests use **Testcontainers** with PostgreSQL 16 and Redis 7. They require
  a Docker daemon and run in CI.
- `MultiTenancyIntegrationTest` queries real repositories in two schemas and asserts that data
  is invisible across tenants. It no longer ends with `assertTrue(true)`.
- `ProrationServiceTest` is enabled again and covers charge calculation, credits, Stripe's
  minimum and preview output.
- `JwtAuthenticationFilterTest` covers request-context cleanup on the tenant path, the
  super-admin path, token-less requests and revoked tokens.
- `BusinessInvoiceServiceTest` is enabled again and now creates the customer fixture required
  by the schema-per-tenant model. It still runs only in the Testcontainers suite.
- `SubscriptionServiceTest` covers upgrade invoicing, MONTHLY↔ANNUAL activation and activation
  idempotency without Docker.
- `InvoiceServiceUnitTest` covers the dedicated upgrade invoice path (target plan/cycle,
  prorated amount, target currency).
- `PasswordResetServiceTest` covers wildcard-token rejection, hashed deterministic keys and
  single-use consumption.
- `SuperAdminAuthServiceTest` covers refresh-token revocation on logout and password change.
- `JwtTokenProviderTest` covers issuer/audience validation.
- `ArchitectureRulesTest` now enforces real ArchUnit rules (controllers → repositories,
  repositories → services/controllers, services/controllers cycle) and runs without Docker.
- `StripeWebhookHttpIntegrationTest` covers signed HTTP deliveries: valid signature, missing
  payment (non-2xx), replay, wrong tenant and invalid signature.
- `RbacCrossTenantIntegrationTest` proves tenant A only lists tenant A users, tenant B cannot
  read an id that exists only in tenant A, and EMPLOYEE cannot manage users.
- `AccessRevocationIntegrationTest` proves role, status and own-password changes make the old
  access token unusable at the HTTP layer.
- `UserServiceTokenRevocationTest` and `StripeWebhookEventServiceTest` cover the same
  contracts as fast, Docker-free unit tests.
- `OutboxEventProcessorTest` proves at-least-once delivery per consumer: a successful audit
  is not re-sent when SMTP fails, the event stays pending, retries only the failed consumer
  and dead-letters after the attempt limit.
- `RefreshTokenServiceTest` includes the lost-rate race: the conditional update returns 0,
  the family is revoked and no second replacement is issued.
- `SubscriptionControllerHttpTest`, `PasswordResetHttpContractTest` and
  `StripeWebhookControllerHttpTest` cover the HTTP contract and validation without Docker;
  `UpgradeHttpIntegrationTest` and `PasswordResetHttpIntegrationTest` cover the real filter
  chain and Redis flow in the Testcontainers suite.
- `ControllerAuthorizationTest` fails if a mutating admin/billing/business endpoint loses its
  `@PreAuthorize`; `ManagementTokenFilterTest` and `SecurityConfigActuatorPolicyTest` guard
  the actuator access policy.
- `ArchitectureRulesTest` also rejects tenant-module dependencies on billing repositories and
  entities; billing state now reaches the tenant module through `BillingLookupPort`.
- `AdminTenantServiceTest` and `AdminTenantUsersHttpTest` pin the cross-tenant user endpoint:
  both `tenantId` and `schemaName` are set before the scoped repository runs, and the
  context is cleared on success and failure.
- `OnboardingCompletionServiceTest` proves the subscription and tenant/onboarding activation
  share one transaction, commit in order, and roll back when either step fails.
- `SchemaBasedMultiTenantConnectionProviderTest` proves the `Statement` is closed on every
  path, the connection is closed when `SET search_path` fails, and unsafe schema names are
  rejected before a connection is borrowed.
- `OperationalAssetsTest` statically checks the Prometheus environment expansion, Helm
  manifests, CI Helm step and the operations runbook without Docker or a cluster.
- JaCoCo publishes a report in CI and enforces a ratchet of 32% line / 22% branch, set just
  below the measured Docker-free baseline; see the coverage policy below.

## Test levels

### Unit tests (no Docker)

Use JUnit 5 + Mockito for pure calculations and request-scoped infrastructure. Examples:

- `com.billforge.billing.ProrationServiceTest`
- `com.billforge.billing.SubscriptionServiceTest` (upgrade quote/invoice, cycle activation)
- `com.billforge.billing.InvoiceServiceUnitTest` (upgrade invoice contract)
- `com.billforge.billing.PaymentServiceUnitTest` (payment state machine and refunds)
- `com.billforge.billing.PaymentUpgradeFlowTest` (webhook/verify race)
- `com.billforge.auth.PasswordResetServiceTest` (token validation, hashing, single use)
- `com.billforge.auth.SuperAdminAuthServiceTest` (refresh revocation)
- `com.billforge.auth.JwtAuthenticationFilterTest`
- `com.billforge.auth.JwtTokenProviderTest` (issuer/audience)
- `com.billforge.billing.UsageOverageServiceTest`
- `com.billforge.auth.SignupServiceTest` (slug derivation and collision suffix)
- `com.billforge.tenant.QuartzProductionSchemaTest` (public QRTZ_ migration and prod profile)
- `com.billforge.tenant.config.TenantSchemaMigrationRunnerTest` (existing-schema startup sweep)
- `com.billforge.app.config.CookieConfigurationTest` (Secure cookie defaults per profile)
- `com.billforge.app.security.ClientIpResolverTest` (trusted-proxy handling for rate limiting)
- `com.billforge.auth.UserServiceTokenRevocationTest` (role/status/password revocation)
- `com.billforge.billing.service.StripeWebhookEventServiceTest` (event ledger idempotency)
- `com.billforge.arch.DocumentationConsistencyTest` (schema naming, migration counts and test claims)
- `com.billforge.support.TestSchemaHelperTest` (deadlock-only teardown retry)
- `com.billforge.arch.ArchitectureRulesTest` (real ArchUnit rules and module boundary)
- `com.billforge.arch.ControllerAuthorizationTest` (mutating endpoints need `@PreAuthorize`)
- `com.billforge.billing.scheduler.outbox.OutboxEventProcessorTest` (durable delivery, retry, DLQ)
- `com.billforge.billing.outbox.OutboxConsumersTest` (audit/notification/subscription adapters)
- `com.billforge.billing.adapter.BillingLookupAdapterTest` (tenant → billing port)
- `com.billforge.auth.service.RefreshTokenServiceTest` (atomic rotation and lost race)
- `com.billforge.app.security.ManagementTokenFilterTest` (actuator bearer token)
- `com.billforge.auth.config.SecurityConfigActuatorPolicyTest` (health/info only public)
- `com.billforge.billing.controller.SubscriptionControllerHttpTest` (upgrade HTTP contract)
- `com.billforge.auth.controller.auth.PasswordResetHttpContractTest` (reset HTTP contract)
- `com.billforge.billing.controller.webhook.StripeWebhookControllerHttpTest` (webhook replay)

Run a single class without starting a Spring context:

```bash
MAVEN_OPTS="-Xmx512m" ./mvnw -o -B -Dtest=ProrationServiceTest test
```

### Spring integration tests (Testcontainers)

`TestContainersInitializer` is registered in `src/test/resources/META-INF/spring.factories`.
It starts one PostgreSQL 16 container and one Redis 7 container per JVM and injects their
coordinates as high-priority properties. `application-test.yaml` therefore contains no
`localhost` database or Redis coordinates.

Requirements:

- Docker (or a compatible container runtime) available to the test JVM.
- The PostgreSQL and Redis images `postgres:16-alpine` and `redis:7-alpine`.

The integration suite includes:

- `MultiTenancyIntegrationTest` - repository-level isolation between two tenant schemas.
- `InvoiceServiceTest`, `PaymentServiceTest`, `CustomerServiceTest`,
  `BusinessInvoiceServiceTest`, `TenantFlywayMigrationServiceTest`.
- `BillingFlowIntegrationTest`, `WebhookIntegrationTest`.
- `StripeWebhookHttpIntegrationTest` - signed webhook HTTP contract and event ledger.
- `UpgradeHttpIntegrationTest` - upgrade invoice/order over HTTP and EMPLOYEE denial.
- `PasswordResetHttpIntegrationTest` - single-use reset token over HTTP.
- `OutboxDeliveryIntegrationTest` - V23 ledger, audit consumer and PROCESSED state on a real schema.
- `RbacCrossTenantIntegrationTest` - HTTP RBAC and cross-tenant access.
- `AccessRevocationIntegrationTest` - old access tokens after role/status/password changes.
- `BillforgeApplicationTests` - context load.

`ArchitectureRulesTest` no longer needs a Spring context: it runs as a pure ArchUnit test and
therefore does not require Docker.

Each Spring integration test creates its own `test_schema_<random>` schema through
`TestSchemaHelper` and drops it in `@AfterEach`. Before dropping, the helper waits for
`taskExecutor` and `auditEventExecutor` to drain. The DROP is retried only for PostgreSQL
SQLState `40P01` (`deadlock_detected`) with short backoff; any other SQL error fails
immediately with the schema name and SQLState. The test profile also keeps the scheduled
outbox processor and Quartz jobs out of the teardown window.

### Architecture tests

`com.tngtech.archunit:archunit-junit5` is enforced by `ArchitectureRulesTest`:

- controllers do not depend directly on repositories;
- repositories do not depend on services or controllers;
- services do not depend on controllers;
- shared code does not depend on controllers;
- JPA entities live in `entity` packages (the outbox entity is the documented exception).

## Test data

- `TestSchemaHelper` creates and drops isolated schemas and sets/clears `TenantContext`.
- `TestDataBuilder` builds users, subscriptions and plans inside the active schema.
- Public-schema plans (`FREE`, `PRO`, `ENTERPRISE`) are seeded by Flyway and visible from any
  tenant schema.

## Coverage policy

JaCoCo runs during `verify` and publishes:

- HTML: `target/site/jacoco/index.html`
- XML: `target/site/jacoco/jacoco.xml`

The current enforcement floor is a ratchet:

| Counter | Minimum |
|---------|---------|
| LINE | 32% |
| BRANCH | 22% |

In the Docker-free workspace used for this revision, the non-Spring suite (39 classes,
175 tests) measured **32.91% line / 22.69% branch**. The floor is set just below that
measurement; CI runs the Testcontainers suite on top, so the full-suite number can only be
higher. The old tests alone measured 30.69%/21.82% on the current code, so the new
regression tests added about two line points and one branch point. Raise the floor again
only after reviewing a fresh report. The previously documented "82% coverage" was not backed
by a report and has been removed.

## CI execution

`.github/workflows/ci.yml` runs:

1. Maven build and tests with Testcontainers.
2. JaCoCo report and threshold check.
3. Spotless style check.
4. Trivy filesystem/configuration scan.
5. Gitleaks secret scan.
6. Naming and documentation-consistency guards.
7. A Docker image build plus a smoke check that the jar is present and the
   runtime user is non-root. `docker compose config` validates the local stack.
8. `helm lint --strict` and `helm template` for `deploy/helm/billforge`, with
   and without HPA/PDB, without a Kubernetes cluster.

The workflow does not deploy anything.

## Known gaps

| Gap | Impact |
|-----|--------|
| Integration suite not run without Docker | Only unit tests were measured in this workspace; CI runs the Testcontainers suite |
| No mutation/fault-injection tests | The suite checks known regressions, not arbitrary faults |
| No load/soak/chaos tests | No performance or resilience evidence |

These gaps are tracked in `docs/00-overview/PROJECT_SUMMARY.md` and must not be reported as
passing tests.

## Local commands

```bash
# Compile main and test sources without running tests
MAVEN_OPTS="-Xmx512m" ./mvnw -o -q -DskipTests test-compile

# Targeted unit tests (no Docker)
MAVEN_OPTS="-Xmx512m" ./mvnw -o -B -Dtest=SubscriptionServiceTest,InvoiceServiceUnitTest,PasswordResetServiceTest,SuperAdminAuthServiceTest,JwtTokenProviderTest,ArchitectureRulesTest,ControllerAuthorizationTest,DocumentationConsistencyTest,LegacyNamingGuardTest,TestSchemaHelperTest,ClientIpResolverTest,UserServiceTokenRevocationTest,StripeWebhookEventServiceTest,PaymentServiceUnitTest,PaymentUpgradeFlowTest,SignupServiceTest,ProrationServiceTest,JwtAuthenticationFilterTest,CookieConfigurationTest,QuartzProductionSchemaTest,UsageOverageServiceTest,RefreshTokenServiceTest,OutboxEventProcessorTest,OutboxConsumersTest,BillingLookupAdapterTest,ManagementTokenFilterTest,SecurityConfigActuatorPolicyTest,SubscriptionControllerHttpTest,PasswordResetHttpContractTest,StripeWebhookControllerHttpTest,TenantSchemaMigrationRunnerTest,AdminTenantServiceTest,AdminTenantUsersHttpTest,OnboardingCompletionServiceTest,SchemaBasedMultiTenantConnectionProviderTest,OperationalAssetsTest test

# Helm chart without a cluster
helm lint --strict deploy/helm/billforge
helm template billforge deploy/helm/billforge --namespace billforge > /tmp/billforge.yaml

# Full suite (Docker required: Testcontainers)
./mvnw verify

# Coverage report only
./mvnw jacoco:report
```

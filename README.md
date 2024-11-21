# Billforge

[![CI](https://github.com/Dan1el71/billforge/actions/workflows/ci.yml/badge.svg)](https://github.com/Dan1el71/billforge/actions/workflows/ci.yml)


[English](README.md) · [Español](README.es.md)

A multi-tenant billing platform for SaaS products: tenants, plans, subscriptions, proration,
invoices, payments through Stripe and signature-verified webhooks, on one deployable with a
PostgreSQL schema per tenant.

> **Status:** pre-production, hardening in progress. The core flows are implemented, but the
> integration suite and security hardening are still being completed. See
> [PROJECT_SUMMARY.md](docs/00-overview/PROJECT_SUMMARY.md) before treating any behavior as
> production-ready.

## What it does

- **Tenant onboarding** with its own schema, created and migrated on demand.
- **Plans and pricing** with features, limits and prices per currency.
- **Subscriptions** with billing cycles, trials, plan changes and cancellation.
- **Proration** when a subscription changes mid-cycle.
- **Invoices** per period, with line items, taxes and status transitions.
- **Usage-based invoicing**: API calls above the plan limit are billed in blocks of 1,000.
- **Payments** through Stripe, with HMAC-verified webhooks and idempotent handling.
- **Notifications** by email from domain events, plus scheduled jobs through Quartz.
- **Administration**: tenants, users, metrics and audit log.
- **Authentication** with JWT access tokens, rotating refresh tokens and permissions per tenant.

## Architecture

A modular monolith: each module owns its entities, services and controllers, and modules talk
through service interfaces and domain events rather than each other's repositories.

```mermaid
flowchart LR
    API["REST API + OpenAPI"] --> Auth["auth"]
    API --> Billing["billing"]
    API --> Tenant["tenant"]
    API --> Business["business"]
    API --> Admin["admin"]
    Tenant --> PG[("PostgreSQL: schema per tenant")]
    Billing --> PG
    Auth --> PG
    Billing --> Redis[("Redis cache")]
    Billing --> Stripe["Stripe API"]
    Stripe -->|webhook| API
    Billing --> Quartz["Quartz jobs"]
    Quartz --> Mail["SMTP"]
```

**Schema per tenant.** Hibernate resolves the schema for every request from the tenant context, and
Flyway creates and migrates each tenant schema when the tenant is provisioned. The `public` schema
holds platform data: tenants, plans, users and the audit log.

Details in [docs/](docs/): [architecture](docs/01-architecture), [multi-tenancy](docs/02-multi-tenancy),
[security](docs/03-security), [billing](docs/05-platform-billing), [API](docs/06-api),
[decisions](docs/12-decisions).

## Quick start

```bash
cp .env.example .env       # set POSTGRES_PASSWORD and the three Stripe values
docker compose up --build
```

| What | URL |
|---|---|
| API | http://localhost:8080 |
| OpenAPI / Swagger UI | http://localhost:8080/swagger-ui.html |
| Health | http://localhost:8080/actuator/health |

The stack starts the app, PostgreSQL 16 and Redis 7. The app refuses to start without
`POSTGRES_PASSWORD`, `STRIPE_PUBLISHABLE_KEY`, `STRIPE_SECRET_KEY` and `STRIPE_WEBHOOK_SECRET`.
The app is published directly, so leave `TRUSTED_PROXIES` empty; set it only when a
reverse proxy in front of the app should be allowed to supply `X-Forwarded-For`.

## Local development

```bash
docker compose up postgres redis

export DATABASE_URL=jdbc:postgresql://localhost:5432/billforge
export DATABASE_USERNAME=billforge_user
export DATABASE_PASSWORD=...
export REDIS_HOST=localhost REDIS_PORT=6379

./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

Java 21 and the Maven wrapper are required. Public Flyway migrations run on startup through
`FlywayConfig`; the `dev` profile adds SQL logging and lets Spring Boot initialize the local
Quartz JDBC schema.

## Testing

```bash
./mvnw verify
```

Unit tests run without Docker. Integration tests use Testcontainers for PostgreSQL 16 and
Redis 7, so a working Docker daemon is required locally; CI runs the same suite. JaCoCo,
Spotless, Trivy and Gitleaks also run in CI. The suite includes signed Stripe webhook
tests (valid signature, missing payment, replay, wrong tenant), upgrade/reset HTTP flows,
RBAC/cross-tenant HTTP tests, access-token revocation tests, atomic refresh-token rotation
and the durable outbox delivery policy. JaCoCo publishes the report and enforces a
ratchet of 32% line / 22% branch coverage; that is a floor, not a quality target.

```bash
# No Docker: compile and targeted unit tests
MAVEN_OPTS="-Xmx512m" ./mvnw -o -q -DskipTests test-compile
MAVEN_OPTS="-Xmx512m" ./mvnw -o -B -Dtest=SignupServiceTest,ProrationServiceTest,JwtAuthenticationFilterTest test
```

See [docs/11-testing/testing-strategy.md](docs/11-testing/testing-strategy.md).

## Defaults

- Currency: **USD** for seeded plans. Plan pricing is stored per currency and the model also
  supports **EUR**.
- Billing cycles: `MONTHLY` and `ANNUAL`.
- Tenant timezone: **UTC** unless the tenant sets a valid IANA zone such as `Europe/Madrid`.
  Emails and PDFs use the tenant zone.
- First super admin: no default account; bootstrap from `SUPERADMIN_*` variables and rotate the
  password on first login.

## API reference

| Overview | Endpoint detail |
|---|---|
| ![API overview](docs/screenshots/01-api-overview.png) | ![Endpoint detail](docs/screenshots/02-endpoint.png) |


The OpenAPI document is served at `/api-docs` and the interactive reference at
`/swagger-ui/index.html` once the application is running.

## Demo data

Start the application with the `demo` profile:

```bash
SPRING_PROFILES_ACTIVE=dev,demo ./mvnw spring-boot:run
```

The seeder creates the `Demo Co` tenant with its own schema, the owner
`owner@demo.billforge.local` / `Demo12345!`, an active PRO subscription and one
draft invoice. It is idempotent: if the tenant already exists, nothing is recreated.

With Compose, add the profile to the app service:

```bash
SPRING_PROFILES_ACTIVE=dev,demo docker compose up -d
```

## Observability and load

The application exposes Micrometer metrics at `/actuator/prometheus`. Only
`/actuator/health` and `/actuator/info` are public; the scrape endpoint requires
either a super-admin JWT or the `MANAGEMENT_METRICS_TOKEN` bearer token described in
`.env.example`. The monitoring profile adds Prometheus (with the outbox/billing/payment
alert rules) and a provisioned Grafana dashboard. Prometheus runs with
`--config.expand-env` so the bearer token in `prometheus/prometheus.yml` is
expanded from the environment instead of being sent literally (which would get a 401):

```bash
docker compose --profile monitoring up -d prometheus grafana
# Prometheus: http://localhost:9090  (alerts.yml loaded)
# Grafana:    http://localhost:3000  (Billforge Overview dashboard)
```

```bash
k6 run perf/billforge-load.js
```

Ten virtual users read the public plans and health endpoints for 30 seconds; the
run fails if p95 exceeds 500 ms or errors exceed 1%. Reference results are in
[docs/performance.md](docs/performance.md).

## Tech stack

| Area | Technologies |
|---|---|
| Backend | Java 21, Spring Boot 3.3.6, Spring Security, Spring Data JPA, Flyway, MapStruct, Quartz |
| Data | PostgreSQL 16 (schema per tenant), Redis |
| Payments | Stripe Java SDK, HMAC webhooks, idempotency keys |
| Docs | springdoc OpenAPI, 13 documentation sections |
| Delivery | Docker Compose, GitHub Actions |

## Repository layout

```
src/main/java/com/billforge/
  admin/          tenants, users, metrics and audit
  app/            entry point, filters and cross-cutting configuration
  auth/           users, roles, JWT and refresh tokens
  billing/        plans, subscriptions, proration, invoices, payments, webhooks
  business/       customers, products and business invoices
  notification/   email notifications and templates
  shared/         enums, tenant context, errors and utilities
  tenant/         tenant lifecycle, plans and per-tenant Flyway migrations
docs/             13 sections: architecture, data model, events, jobs, decisions
```

## Known limitations

- One deployable: modules are separated by package and interface, not by network boundary.
- Stripe is the only payment provider; there is no card vaulting.
- No web interface; the API is the product surface.
- Email goes to SMTP directly, without a delivery provider or bounce handling.
- A minimal Helm chart is included under `deploy/helm/billforge` (linted/rendered in CI), but
  no live Kubernetes deployment has been validated; the local Compose stack is the supported
  runtime.

## License

MIT. See [LICENSE](LICENSE).

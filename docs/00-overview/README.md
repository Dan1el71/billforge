---
version: 0.2
date: 2024-12-04
author: Engineering Team
status: Implemented - hardening in progress
---

# Billforge - Overview

Billforge is a multi-tenant billing platform for SaaS products: tenants, plans, subscriptions,
proration, platform invoices, tenant-issued business invoices, Stripe payments and email
notifications. Each tenant has its own PostgreSQL schema; platform data lives in `public`.

> **Status:** pre-production, hardening in progress. See
> [PROJECT_SUMMARY.md](./PROJECT_SUMMARY.md) for the implemented/tested/roadmap breakdown.
> Do not treat this revision as production-ready.

## Requirements

- Java 21
- PostgreSQL 14+ (CI and Testcontainers use PostgreSQL 16)
- Redis 7 (CI and Testcontainers)
- Maven 3.8+ or the bundled `./mvnw`
- Docker for the Compose stack or the integration test suite

## Quick start

```bash
cp .env.example .env
# fill POSTGRES_PASSWORD, STRIPE_PUBLISHABLE_KEY, STRIPE_SECRET_KEY and
# STRIPE_WEBHOOK_SECRET (and optionally the SUPERADMIN_* bootstrap values)

docker compose up --build
```

| What | URL |
|---|---|
| API | http://localhost:8080 |
| OpenAPI / Swagger UI | http://localhost:8080/swagger-ui.html |
| Health | http://localhost:8080/actuator/health |
| Prometheus (optional profile) | http://localhost:9090 |
| Grafana (optional profile) | http://localhost:3000 |

The application container waits for PostgreSQL and Redis healthchecks and runs as a non-root
user. Start the optional monitoring stack with:

```bash
docker compose --profile monitoring up -d
```

## Local development

```bash
docker compose up -d postgres redis

export DATABASE_URL=jdbc:postgresql://localhost:5432/billforge
export DATABASE_USERNAME=billforge_user
export DATABASE_PASSWORD=...
export REDIS_HOST=localhost REDIS_PORT=6379

./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

The `dev` profile enables Flyway and SQL logging. The `demo` profile can seed a demo tenant; see
the root README.

## Configuration defaults

| Setting | Default |
|---|---|
| Currency | **USD** |
| Plan pricing | Stored per billing cycle and currency. Seeded plans are USD; **EUR** is supported by the currency model |
| Billing cycles | `MONTHLY`, `ANNUAL` |
| Tenant timezone | **UTC** when not configured; tenants may set any valid IANA zone (e.g. `Europe/Madrid`) |
| Access token | 15-minute JWT in an HttpOnly cookie |
| Refresh token | 7-day rotating token |
| Super-admin bootstrap | Disabled by default; enable with `SUPERADMIN_BOOTSTRAP_ENABLED=true` |

Invalid IANA timezones are rejected with HTTP 400 during onboarding. Emails and PDFs are
formatted with the tenant zone, falling back to UTC.

## Implemented modules

| Module | Responsibility |
|---|---|
| `auth` | Signup/login, JWT cookies, refresh rotation, permissions, CSRF token endpoint |
| `tenant` | Tenant onboarding, schema provisioning, plans, tenant timezones |
| `billing` | Subscriptions, proration, platform invoices, payments, usage, Stripe webhooks |
| `business` | Tenant-issued invoices, customers, products, recorded payments, PDFs |
| `notification` | Event-driven email rendering and delivery |
| `admin` | Platform tenants, users, metrics and audit log |
| `shared` | Multitenancy context, exceptions, outbox events, audit primitives |
| `app` | Bootstrap, filters, security/JPA/Redis/Quartz configuration |

## Testing

```bash
# Compile only
MAVEN_OPTS="-Xmx512m" ./mvnw -o -q -DskipTests test-compile

# Targeted unit tests (no Docker)
MAVEN_OPTS="-Xmx512m" ./mvnw -o -B -Dtest=SignupServiceTest,ProrationServiceTest,JwtAuthenticationFilterTest test

# Full suite with Testcontainers (Docker required)
./mvnw verify
```

Integration tests use Testcontainers for PostgreSQL 16 and Redis 7; they do not depend on
local services. CI also runs JaCoCo, Spotless, Trivy and Gitleaks. See
[testing strategy](../11-testing/testing-strategy.md).

## Security notes

- Access/refresh tokens are HttpOnly cookies. Mutations require the CSRF token from
  `GET /api/v1/auth/csrf`, sent as `X-XSRF-TOKEN`.
- The JWT filter clears tenant and security context in `finally` on every path.
- Stripe webhooks are public but signature-verified; they resolve the tenant from PaymentIntent
  metadata and reject requests without a valid tenant.
- There is no seeded super admin. Bootstrap one from environment variables and rotate the
  password on first login.
- Security headers include HSTS, frame deny, CSP, referrer policy and a restrictive
  Permissions-Policy.

## Documentation map

- [Project summary](./PROJECT_SUMMARY.md) - status, implemented vs roadmap
- [Architecture](../01-architecture/system-design.md)
- [Multi-tenancy](../02-multi-tenancy/multi-tenancy-strategy.md)
- [Security](../03-security/authentication.md)
- [Billing](../05-platform-billing/subscription-lifecycle.md)
- [API](../06-api/auth-api.md)
- [Testing](../11-testing/testing-strategy.md)
- [ADRs](../12-decisions/ADR-001-schema-per-tenant.md)

## License

MIT. See `LICENSE`.

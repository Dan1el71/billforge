---
version: 1.0
date: 2024-09-20
author: Daniel Rangel
status: Implemented - hardening in progress
tags:
  - technology-stack
  - dependencies
  - frameworks
  - libraries
  - infrastructure
  - deployment
---

# Technology Stack - Complete Reference

## 📋 Quick Reference

| Category | Technology | Version | Purpose |
|----------|-----------|---------|---------|
| **Runtime** | Java | 21 LTS | Application runtime |
| **Framework** | Spring Boot | 3.3.6 | Web application framework |
| **Language Features** | Java 21 | Records, Sealed Classes | Modern language features |
| **Build Tool** | Maven | 3.8+ | Dependency management, build |
| **Database** | PostgreSQL | 16 (Compose, tests, CI) | Primary data store |
| **Cache** | Redis | 7 | In-memory cache and token/schema caches |
| **Payment** | Stripe Java SDK | 29.5.0 | Payment gateway integration |
| **Scheduler** | Quartz | 2.3.2 (Spring Boot starter) | Job scheduling |
| **Authentication** | JWT (JJWT) | 0.12.6 | Token-based security |
| **Testing** | JUnit 5 | Latest | Unit testing framework |
| **Containers** | Docker | 24+ | Containerization |
| **Orchestration** | Docker Compose / Helm | - | Compose for the local stack; minimal Helm chart in `deploy/helm/billforge` (lint/render only, no live cluster). No Terraform |

---

## 🏗️ Core Framework Stack

### Spring Boot Ecosystem

#### Spring Boot 3.3.6 (Parent)
```xml
<groupId>org.springframework.boot</groupId>
<artifactId>spring-boot-starter-parent</artifactId>
<version>3.3.6</version>
```

**Spring Boot Starters Used:**

| Starter | Purpose | Key Classes |
|---------|---------|-------------|
| `spring-boot-starter-web` | REST APIs, servlet | `RestController`, `RequestMapping` |
| `spring-boot-starter-data-jpa` | ORM, database access | `Repository`, `Entity` |
| `spring-boot-starter-security` | Authentication, authorization | `SecurityFilterChain`, `@Secured` |
| `spring-boot-starter-validation` | Input validation | `@Valid`, `Validator` |
| `spring-boot-starter-actuator` | Health checks, metrics | `/actuator/health`, `/actuator/metrics` |
| `spring-boot-starter-aop` | Aspect-oriented programming | `@Aspect`, `@Around` |
| `spring-boot-starter-data-redis` | Redis integration | `RedisTemplate`, `StringRedisTemplate` |
| `spring-boot-starter-quartz` | Job scheduling | `Job`, `Trigger` |

#### Spring Data Ecosystem
- **Spring Data JPA** - ORM abstraction over Hibernate
- **Spring Data Redis** - Redis client integration
- **Spring Data Commons** - Shared data layer abstractions

#### Spring Security
- **Authentication Provider** - Custom JWT authentication
- **Authorization** - Role-based access control (RBAC)
- **Filters** - Request/response filtering chain
- **CORS** - Cross-origin resource sharing configuration

---

## 🗄️ Data Layer

### PostgreSQL Database

**Version:** PostgreSQL 16 is used by Docker Compose, Testcontainers and CI.

**Key Features Used:**
- **Schemas:** Public schema (shared) + per-tenant schemas (separate)
- **Connection Pooling:** HikariCP (configured in `application.yaml`)
- **Migrations:** Flyway, with one history table per schema

**Roadmap (not implemented in this revision):** table partitioning, read replicas,
multi-AZ replication and automated failover.

**Core Tables (actual migrations):**

| Schema | Table | Purpose |
|--------|-------|---------|
| public | `tenants` | Tenant metadata and schema name |
| public | `permissions` | Platform permission catalog |
| public | `plans`, `plan_pricing`, `plan_features`, `plan_limits` | Normalized plan catalog |
| public | `platform_admins` | Super-admin accounts (no seeded default) |
| public | `tenant_onboarding` | Onboarding and KYC state |
| public | `audit_logs` | Audit trail |
| public | `QRTZ_*` | Quartz JDBC JobStore (V10, production) |
| tenant | `roles`, `users`, `refresh_tokens`, `role_permissions` | Tenant auth and RBAC |
| tenant | `subscriptions`, `usage_records`, `usage_summaries` | Subscriptions and usage |
| tenant | `invoices`, `invoice_line_items`, `payments` | Platform invoices and payments |
| tenant | `customers`, `products`, `business_invoices`, `business_invoice_items`, `business_payments` | Tenant-issued business invoicing |
| tenant | `outbox_events`, `outbox_deliveries` | Transactional outbox and durable per-consumer acknowledgements |

There are no `webhook_events`, `notification_delivery_log` or `credit_log` tables in this
revision; those are roadmap designs. Row-count estimates are intentionally omitted because
they were not measured.

**Flyway Migrations (actual files):**
```
src/main/resources/db/migration/
├── public/
│   ├── V1__create_tenants.sql
│   ├── V2__create_permissions.sql
│   ├── V3__create_plans.sql
│   ├── V4__seed_permissions.sql
│   ├── V5__seed_plans.sql
│   ├── V6__seed_super_admin.sql
│   ├── V7__add_tenant_onboarding.sql
│   ├── V8__create_audit_logs.sql
│   ├── V9__harden_super_admin.sql
│   ├── V10__create_quartz_tables.sql
│   └── V11__create_stripe_webhook_events.sql
└── tenant/
    ├── V1__create_roles.sql
    ├── V2__create_users.sql
    ├── V3__create_refresh_tokens.sql
    ├── V4__create_role_permissions.sql
    ├── V5__create_subscriptions.sql
    ├── V6__create_usage_records.sql
    ├── V7__create_usage_summaries.sql
    ├── V8__create_invoices.sql
    ├── V9__create_invoice_line_items.sql
    ├── V10__create_payments.sql
    ├── V11__create_quartz_tables.sql
    ├── V12__seed_roles.sql
    ├── V13__seed_role_permissions.sql
    ├── V14__create_customers.sql
    ├── V15__create_products.sql
    ├── V16__create_business_invoices.sql
    ├── V17__create_business_invoice_item.sql
    ├── V18__create_business_payments.sql
    ├── V19__create_outbox_events.sql
    ├── V20__add_payment_refund_tracking.sql
    ├── V21__harden_refresh_tokens.sql
    ├── V22__add_pending_upgrade_billing_cycle.sql
    └── V23__create_outbox_deliveries.sql
```

Public and tenant migrations are applied separately: `FlywayConfig` migrates `public` on
startup, and `TenantFlywayMigrationService` creates each tenant schema and runs the `tenant`
directory against it. Each schema keeps its own `flyway_schema_history`, so the public V10 and
the tenant V11 do not collide.

### Hibernate ORM

**Version:** Hibernate ORM 6.5.3 (via Spring Boot 3.3.6)

**Features:**
- **Entity Mapping** - JPA annotations (@Entity, @Column, @ManyToOne)
- **Relationships** - OneToMany, ManyToOne, ManyToMany
- **Lazy Loading** - LAZY fetching with explicit eager loading via @EntityGraph
- **Query Language** - HQL and Criteria API
- **Validation** - @Valid triggers Bean Validation

**Performance Optimizations:**
```java
// Eager loading to prevent N+1
@EntityGraph(attributePaths = {"subscription", "tenant"})
List<Invoice> findByTenant(Tenant tenant);

// Batch fetching
@BatchSize(size = 20)
List<Payment> payments;
```

### HikariCP Connection Pool

**Configuration (from `application.yaml`):**
```yaml
spring:
  datasource:
    hikari:
      maximum-pool-size: 10
      minimum-idle: 2
      connection-timeout: 20000
      idle-timeout: 300000
      max-lifetime: 1200000
```

`auto-commit` and `leak-detection-threshold` are not configured in this revision.

**Scaling in Production:**
- The repository ships a single pool size (10 connections per instance).
- Larger per-instance pools, read replicas and external poolers are roadmap items; no
  production sizing has been measured.

---

## 💾 Cache Layer

### Redis 7

**Architecture:**
- **Standalone** - Single Redis instance in Compose; no Redis Cluster or replication is
  configured in this repository.
- Cluster, multi-AZ replication and an explicit eviction policy are roadmap/operations work.

**Spring Data Redis Configuration (from `application.yaml`):**
```yaml
spring:
  data:
    redis:
      host: ${REDIS_HOST}
      port: ${REDIS_PORT}
      timeout: 6000ms
  cache:
    type: redis
```

The client is Spring Data Redis's default (Lettuce); there is no `jedis` pool block or Redis
password in the current configuration.

**Data Model (actual keys/caches):**

| Key / cache | Value | TTL | Use Case |
|-------------|-------|-----|----------|
| `schema:{tenantId}` | Schema name | 1h | Tenant schema resolution |
| `tslug:{slug}` | Tenant ID | 1h | Slug-to-tenant lookup |
| `perms:{schemaName}:{userId}` | Permissions | 15m | Permission cache |
| `tokver:{schemaName}:{userId}` | Token version | 15m | Revoked-token detection |
| `login_attempts:{ip}` | Counter | 15m window | Login rate limiting |
| `api:{tenantId}:{yyyy-MM}` | Counter | 32d | Monthly API usage |
| `super_admin_refresh:{token}` | Admin ID | 7d default | Super-admin refresh |
| `super_admin_refresh_index:{adminId}` | Token set | 7d default | Revoke all sessions on password change |
| `pwd_reset:{slug}:{sha256(token)}` | User ID | 15m | Password reset (single use) |
| `pwd_reset_active:{slug}:{userId}` | Token hash | 15m | Invalidate previous reset token |
| Spring cache `plans` | Plan data | 1h | Configured in `RedisConfig` |
| Spring cache `usage` / `dashboard` | Aggregates | 5m | Configured in `RedisConfig` |
| Spring cache `admin-metrics` | Metrics | 15m | Configured in `RedisConfig` |

`RedisConfig` also sets a 10-minute default TTL for caches without an explicit entry.

**Serialization:**
```java
// Redis-only ObjectMapper; HTTP responses keep a clean mapper.
ObjectMapper mapper = new ObjectMapper();
mapper.registerModule(new JavaTimeModule());
mapper.activateDefaultTyping(
    LaissezFaireSubTypeValidator.instance,
    ObjectMapper.DefaultTyping.NON_FINAL,
    JsonTypeInfo.As.PROPERTY
);
```

**Cache Eviction Policy:** not configured in the repository. Production `maxmemory` and
`maxmemory-policy` are deployment concerns and remain roadmap items.

---

## 🔐 Authentication & Security

### JWT (JSON Web Tokens)

**Library:** JJWT 0.12.6
```xml
<dependency>
    <groupId>io.jsonwebtoken</groupId>
    <artifactId>jjwt-api</artifactId>
    <version>0.12.6</version>
</dependency>
```

**Token Specifications:**

| Property | Value | Notes |
|----------|-------|-------|
| **Algorithm** | HS256 (HMAC-SHA256) | Symmetric key signing |
| **Secret Key** | 256+ bits | ${JWT_SECRET} env var |
| **Issuer (iss)** | `${JWT_REFRESH_ISSUER}` (example: `billforge`) | Application identifier |
| **Subject (sub)** | userId | User unique ID |
| **Access Token TTL** | 15 minutes | Configurable through `JWT_EXPIRATION` |
| **Refresh Token TTL** | 7 days | Configurable through `JWT_REFRESH_EXPIRATION` |
| **Issued At (iat)** | Unix timestamp | Token creation time |
| **Expiration (exp)** | Unix timestamp | Token expiry time |

**Custom Claims:**
```json
{
  "iss": "billforge",
  "sub": "123",
  "tenantId": 42,
  "roleId": 3,
  "tokenVersion": 1,
  "typ": "ACCESS",
  "aud": ["billforge-web"],
  "iat": 1234567890,
  "exp": 1234568790
}
```

**HttpOnly Cookies:**
```java
// CookieUtils: tokens are never exposed to JavaScript.
ResponseCookie cookie = ResponseCookie
    .from("access_token", jwtToken)
    .httpOnly(true)
    .secure(cookieSecure)   // true in prod, false in dev/test
    .path("/")
    .maxAge(900)            // 15 minutes
    .sameSite("Lax")        // CSRF protection combined with the X-XSRF-TOKEN header
    .build();
```

The refresh token uses the same flags with path `/api/v1/auth/refresh` and a 7-day
lifetime. Production sets `app.cookie.secure: true`; only the dev and test profiles opt out
for plain-HTTP localhost.

### OAuth2 / OpenID Connect (Future)
- **Support for:** Google, GitHub, Microsoft login
- **Library:** Spring Security OAuth2
- **Status:** On roadmap for Q4 2026

---

## 💳 Payment Integration

### Stripe SDK

**Library:** stripe-java 29.5.0
```xml
<dependency>
    <groupId>com.stripe</groupId>
    <artifactId>stripe-java</artifactId>
    <version>29.5.0</version>
</dependency>
```

**API Methods Used:**

| Operation | Implementation | Notes |
|-----------|----------------|-------|
| Create/retrieve PaymentIntent | `StripePaymentGateway` | Idempotency key `pay-{tenantId}-{invoiceId}` |
| Verify PaymentIntent | `StripePaymentGateway.verifyPayment` | Confirms status after Stripe.js |
| Refund | `StripePaymentGateway.refundPayment` | Amount in cents |
| Verify webhook | `Webhook.constructEvent` | `Stripe-Signature` header |

**Webhook Handling:**
```
POST /api/v1/webhooks/stripe
Header: Stripe-Signature: <signature>
Body: Stripe Event JSON
```

**Security:**
- **Signature Verification:** Stripe SDK `Webhook.constructEvent` with `STRIPE_WEBHOOK_SECRET`
- **Tenant routing:** numeric `tenantId` in PaymentIntent metadata; missing/invalid metadata is rejected
- **Idempotency:** PaymentIntent idempotency keys; unhandled event types are ignored
- **Retry Logic:** failed processing returns 5xx so Stripe retries; `PaymentRetryJob` retries failed
  payments up to 3 times
- **Not implemented:** IP whitelisting and a persisted webhook-event deduplication table

---

## 📧 Email & Notification

### Spring Mail Integration

**Library:** spring-boot-starter-mail

**SMTP Configuration:**
```yaml
spring:
  mail:
    host: ${MAIL_HOST:smtp.gmail.com}
    port: ${MAIL_PORT:587}
    username: ${MAIL_USERNAME}
    password: ${MAIL_PASSWORD}
    properties:
      mail.smtp.auth: true
      mail.smtp.starttls.enable: true
      mail.smtp.starttls.required: true
      mail.smtp.connectiontimeout: 5000
      mail.smtp.timeout: 5000
```

### Thymeleaf Template Engine

**Library:** spring-boot-starter-thymeleaf

**Email Templates:**
```html
<!-- src/main/resources/templates/emails/subscription-created.html -->
<h2>Welcome to [[${planName}]]</h2>
<p>Your subscription is active starting [[${startDate}]]</p>
<table>
  <tr>
    <td>Plan</td>
    <td>[[${planName}]]</td>
  </tr>
  <tr>
    <td>Price</td>
    <td>$[[${#numbers.formatDecimal(price, 0, 'US', 2)}]]</td>
  </tr>
</table>
```

**Features:**
- Variable substitution: `[[${variable}]]`
- Localization: `#{message.key}`
- Conditional rendering: `th:if`, `th:unless`
- Iteration: `th:each`
- Formatting: `#numbers`, `#dates`

---

## 📊 Monitoring & Observability

### Micrometer Metrics

**Library:** spring-boot-starter-actuator (includes Micrometer)

**Metrics Exposed:**
```
/actuator/metrics
/actuator/prometheus
```

The application exposes the default Micrometer/Actuator meters (JVM, HTTP server, Hikari,
cache, etc.) plus these low-cardinality domain counters:

| Meter | Tags | Meaning |
|-------|------|---------|
| `billforge_outbox_events_total` | `event_type`, `outcome` | Outbox processed / retry / waiting / dead-letter |
| `billforge_outbox_backlog` | none | Pending outbox events after the last poll (gauge) |
| `billforge_outbox_deliveries_total` | `consumer`, `outcome` | Durable per-consumer delivery result |
| `billforge_billing_invoices_generated_total` | `type` | Cycle or upgrade invoices generated |
| `billforge_billing_upgrades_initiated_total` | `target_plan` | Upgrade checkout started |
| `billforge_billing_upgrades_completed_total` | `target_plan` | Upgrade activated after payment |
| `billforge_payments_total` | `operation`, `outcome`, `currency` | Capture, retry and refund results |
| `billforge_webhooks_total` | `event_type`, `outcome` | Stripe delivery ledger outcomes |

Only `/actuator/health` and `/actuator/info` are public. `/actuator/prometheus` and the other
management endpoints require a `SUPER_ADMIN` JWT or the `MANAGEMENT_METRICS_TOKEN` bearer token.
`prometheus/prometheus.yml` sends that token and `prometheus/alerts.yml` contains the outbox,
billing, payment, webhook and platform alerts. `grafana/provisioning/dashboards/billforge-overview.json`
provides the matching dashboard.

**Export target:** Prometheus at `/actuator/prometheus`. CloudWatch, Datadog and InfluxDB
exporters are not configured in this repository.

### Distributed tracing

Not implemented. There is no Spring Cloud Sleuth/Zipkin/Jaeger dependency or trace propagation
in this revision. Request correlation currently relies on MDC fields populated by the logging
filters.

### Structured Logging (Logback + SLF4J)

**Configuration:** the repository uses Spring Boot's default Logback console appender with the
pattern in `application.yaml`:

```
%d{yyyy-MM-dd HH:mm:ss.SSS} [%thread] [%X{tenantId}] [%X{userId}] %-5level %logger{36} - %msg%n
```

Development adds method/URI MDC fields and optionally writes `logs/app.log`. JSON/logstash
encoding is **not implemented**; it is roadmap work for centralized log ingestion.

---

## 🔄 Scheduler & Job Processing

### Quartz Scheduler

**Library:** spring-boot-starter-quartz

**Configuration:**
```yaml
# application.yaml (default)
spring:
  quartz:
    job-store-type: memory
    properties:
      org.quartz.threadPool.threadCount: 5

# application-prod.yaml
spring:
  quartz:
    job-store-type: jdbc
    jdbc:
      initialize-schema: never   # public Flyway V10 owns the QRTZ_ tables
    properties:
      org.quartz.jobStore.driverDelegateClass: org.quartz.impl.jdbcjobstore.PostgreSQLDelegate
      org.quartz.jobStore.tablePrefix: QRTZ_
      org.quartz.jobStore.isClustered: true
```

The `dev` profile also uses JDBC with `initialize-schema: always`; tests use the in-memory
store.

**Scheduled Jobs (actual `QuartzConfig`):**

| Job | Trigger | Frequency | Purpose |
|-----|---------|-----------|---------|
| `BillingCycleJob` | Cron `0 0 0 * * ?` | Daily at 00:00 | Generate invoices for completed periods |
| `SubscriptionExpiryJob` | Cron `0 0 * * * ?` | Hourly | Expire PAST_DUE subscriptions |
| `SubscriptionCancelJob` | Cron `0 0 * * * ?` | Hourly | Apply `cancelAtPeriodEnd` |
| `PaymentRetryJob` | Cron `0 0 */6 * * ?` | Every 6 hours | Retry failed payments (max 3) |
| `TrialExpiryJob` | Cron `0 0 0 * * ?` | Daily at 00:00 | Expire ended trials |
| `TrialEndingSoonJob` | Cron `0 0 8 * * ?` | Daily at 08:00 | Trial-ending notifications |

`OutboxEventProcessor` is a Spring `@Scheduled` poller (`app.outbox.poll-interval-ms`), not a
Quartz job.

**Distributed Locking:**
```sql
-- public V10 creates the QRTZ_* tables used by the clustered JDBC store.
CREATE TABLE IF NOT EXISTS public.QRTZ_LOCKS (
  SCHED_NAME VARCHAR(120) NOT NULL,
  LOCK_NAME  VARCHAR(40) NOT NULL,
  PRIMARY KEY (SCHED_NAME, LOCK_NAME)
);
```

The in-memory store used by default and by tests does **not** provide distributed locking;
only the production JDBC store does.

---

## 📑 PDF Generation

### iText Library

**Library:** iText 8.0.5 (`kernel`, `layout`, `io`)
```xml
<dependency>
    <groupId>com.itextpdf</groupId>
    <artifactId>kernel</artifactId>
    <version>8.0.5</version>
</dependency>
<dependency>
    <groupId>com.itextpdf</groupId>
    <artifactId>layout</artifactId>
    <version>8.0.5</version>
</dependency>
<dependency>
    <groupId>com.itextpdf</groupId>
    <artifactId>io</artifactId>
    <version>8.0.5</version>
</dependency>
```

**Features:**
- PDF creation from scratch
- HTML to PDF conversion
- Table layouts, page headers/footers
- Image embedding
- Digital signatures (optional)

**Invoice PDF Generation:**
```java
PdfWriter writer = new PdfWriter(outputStream);
PdfDocument pdf = new PdfDocument(writer);
Document document = new Document(pdf, PageSize.A4);

// Add header, items table, totals, footer
document.add(new Paragraph("INVOICE #INV-123"));
document.add(new Table(/* column widths */));

document.close();
```

---

## 🧪 Testing Framework

### JUnit 5 (Jupiter)

**Library:** spring-boot-starter-test (includes JUnit 5)

**Test Structure:**
```java
@SpringBootTest                    // Integration test
@Transactional                     // Rollback after test
@DisplayName("Invoice Generation") // Test display name
class InvoiceServiceTest {
  
  @Test
  @DisplayName("Should generate invoice when subscription renews")
  void testInvoiceGeneration() { }
}
```

### Testcontainers

**Library:** testcontainers 1.21.4

**Containers Used (from `TestContainersInitializer`):**
```xml
<dependency>
    <groupId>org.testcontainers</groupId>
    <artifactId>postgresql</artifactId>
    <version>1.21.4</version>
    <scope>test</scope>
</dependency>
```

The suite starts `postgres:16-alpine` and `redis:7-alpine`. Toxiproxy is not a dependency.

**Usage:**
```java
@Container
static PostgreSQLContainer<?> postgres =
    new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine"))
        .withDatabaseName("testdb")
        .withUsername("test")
        .withPassword("test");

@DynamicPropertySource
static void setProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", postgres::getJdbcUrl);
    registry.add("spring.datasource.username", postgres::getUsername);
    registry.add("spring.datasource.password", postgres::getPassword);
}
```

### Mockito

**Library:** mockito-core (included via spring-boot-starter-test)

**Usage:**
```java
@Mock
private StripePaymentGateway paymentGateway;

@InjectMocks
private PaymentService paymentService;

@Test
void testPaymentCapture() {
    when(paymentGateway.capturePayment(any()))
        .thenReturn(captureResponse);
    
    paymentService.capturePayment(...);
    
    verify(paymentGateway).capturePayment(any());
}
```

---

## 🐳 Containerization & Orchestration

### Docker

**Dockerfile (actual shape):**
```dockerfile
FROM eclipse-temurin:21-jdk-alpine AS builder
WORKDIR /app
COPY pom.xml .
COPY .mvn .mvn
COPY mvnw .
RUN chmod +x mvnw && ./mvnw -B -ntp dependency:go-offline
COPY src ./src
RUN ./mvnw -B -ntp package -DskipTests

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S -g 10001 billforge \
    && adduser -S -D -H -u 10001 -G billforge billforge
COPY --from=builder --chown=billforge:billforge /app/target/*.jar /app/app.jar
USER billforge
EXPOSE 8080
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
```

**Image Specifications:**
- **Base:** `eclipse-temurin:21-jre-alpine`
- **Runtime user:** non-root (`billforge`, UID 10001)
- **Healthcheck:** `/actuator/health`
- **Registry:** not configured; the image is built locally by Compose

### Docker Compose (Development)

**Services (simplified from the repository file):**
```yaml
services:
  app:
    build: .
    ports: ["8080:8080"]
    environment:
      SPRING_PROFILES_ACTIVE: dev
      SPRING_DATASOURCE_URL: jdbc:postgresql://postgres:5432/billforge
      SPRING_DATA_REDIS_HOST: redis
      COOKIE_SECURE: "false"       # dev only; prod forces true
      STRIPE_PUBLISHABLE_KEY: ${STRIPE_PUBLISHABLE_KEY}
    depends_on:
      postgres:
        condition: service_healthy
      redis:
        condition: service_healthy

  postgres:
    image: postgres:16-alpine
    environment:
      POSTGRES_DB: billforge
      POSTGRES_USER: billforge_user
      POSTGRES_PASSWORD: ${POSTGRES_PASSWORD}

  redis:
    image: redis:7-alpine
    ports: ["6379:6379"]
```

### Deployment (current scope)

The Docker Compose stack in `docker-compose.yml` is the supported local/runtime path. It
starts the application (non-root, JVM flags, healthcheck), PostgreSQL 16 and Redis 7, and
optionally Prometheus and Grafana under the `monitoring` profile. A minimal Helm chart lives
in `deploy/helm/billforge` and is linted/rendered in CI, but has not been applied to a live
cluster. Terraform is not part of this repository.

## 📚 Development Tools

### Build & Dependency Management

| Tool | Version | Purpose |
|------|---------|---------|
| Maven | 3.9+ (wrapper included) | Build automation, dependency management |
| Maven Compiler Plugin | 3.13.0 | Java 21 compilation (`java.version=21`) |
| Maven Surefire Plugin | 3.2.5 | Unit and integration test execution |
| JaCoCo | 0.8.12 | Coverage report; 32% line / 22% branch ratchet |
| Spotless | 2.43.0 | Trailing-whitespace, final-newline and import cleanliness gate |

### Code Quality

| Tool | Purpose | Integration |
|------|---------|-------------|
| Spotless | Deterministic style gate (no formatter or Checkstyle) | Maven plugin, CI |
| JaCoCo | Code coverage | Maven plugin, CI |
| ArchUnit | Architecture and module-boundary rules | Test dependency |
| Trivy | Dependency/filesystem scan (report-only) | GitHub Actions |
| Gitleaks | Secret scan | GitHub Actions |

Checkstyle is **not** configured in this repository; earlier documentation that claimed a
Checkstyle gate was inaccurate.

### IDE Support

**Recommended IDEs:**
- **IntelliJ IDEA** - Best-in-class Spring support, debugging
- **VS Code** - Lightweight, with Spring Boot extensions
- **Eclipse** - Free, with Spring Tools Suite plugin

**Essential Plugins:**
- Lombok (annotation processing)
- MapStruct (DTO mapping generation)
- Spring Boot Tools
- REST Client (HTTP testing)

---

## 📊 Library Summary

The authoritative list is `pom.xml`. Main dependencies:

- **Core:** Spring Boot web, data-jpa, security, validation, actuator, aop, quartz, redis, mail.
- **Database:** PostgreSQL driver, Flyway, Hibernate (via Spring Data JPA), HikariCP.
- **Security:** JJWT 0.12.6, Spring Security.
- **Integration:** Stripe Java SDK 29.5.0, iText 8.0.5, Jackson, Thymeleaf.
- **Testing:** JUnit 5, Mockito, AssertJ, Spring Security Test, Testcontainers
  (PostgreSQL + Redis), ArchUnit.
- **Utilities:** Lombok, MapStruct.

Not present: Spring Cloud Sleuth, SonarQube, SpotBugs, REST Assured, embedded databases,
Bouncy Castle as a direct dependency.

## 🔄 Version Management

### Dependency Updates
- **Spring Boot:** 3.3.6 is the pinned version in this revision; a 3.4+ upgrade is roadmap work
- **Java:** 21 (`java.version`)
- **Database:** PostgreSQL 16 is the supported and tested target
- **Security Patches:** Applied as part of dependency upgrades; no fixed SLA is enforced

### Breaking Changes Policy
- **Major Version:** Community discussion + ADR
- **Minor Version:** Backward compatible, deprecated features notified
- **Patch Version:** Bug fixes only, no API changes

---

## 📈 Performance Specifications

### Performance evidence

There is **no benchmark evidence** for this revision. Previous numbers in this table were not
produced by a reproducible test and have been removed. Performance work and load testing are
roadmap items; see `docs/00-overview/PROJECT_SUMMARY.md`.

---

## 📞 Version History

| Version | Date | Changes |
|---------|------|---------|
| 1.0 | September 2024 | Initial release |

**Last Updated:** May 22, 2026  
**Maintained By:** Engineering Team

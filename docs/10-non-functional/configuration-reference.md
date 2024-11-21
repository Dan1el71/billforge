---
version: 1.0
date: 2024-09-20
author: Daniel Rangel
status: Implemented - hardening in progress
tags:
  - configuration
  - properties
  - environment-variables
  - profiles
  - secrets-management
  - application-yaml
  - deployment
related_documents:
  - ../ENTERPRISE_REFACTORING_SUMMARY.md
  - ./observability.md
  - ./scalability.md
  - ./payment-processing.md
---

# Configuration Reference: Properties, Environment Variables, & Profiles

## Executive Summary

Billforge uses **Spring Boot profiles** (dev, test, prod) with environment-specific `application-{profile}.yaml` files. All sensitive values (API keys, DB passwords, JWT secrets) are injected via environment variables, never committed to Git.

This document serves as a comprehensive reference for all configurable properties, their purposes, recommended values, and how to override them.

---

## Configuration Hierarchy

Spring Boot resolves configuration in this order (later overrides earlier):

```
1. application.yaml (default)
2. application-{profile}.yaml (dev/test/prod)
3. Environment variables (highest priority)
4. System properties (-D flags)
```

**Example: Database URL**

```yaml
# application.yaml
spring.datasource.url: jdbc:postgresql://localhost:5432/billforge

# application-prod.yaml (overrides)
spring.datasource.url: jdbc:postgresql://prod-db.rds.amazonaws.com:5432/billforge

# Environment variable (highest priority)
export SPRING_DATASOURCE_URL=jdbc:postgresql://prod-db-replica.rds.amazonaws.com/billforge
```

---

## Core Application Configuration

### Server Settings

```yaml
server:
  port: 8080  # HTTP port
  servlet:
    context-path: /api  # Base path for all endpoints
    encoding:
      charset: UTF-8
      force: true
  
  compression:
    enabled: true
    min-response-size: 1024  # Compress responses >1KB
    mime-types: text/html,application/json,text/css
  
  shutdown: graceful  # Wait for requests to complete
  tomcat:
    threads:
      max: 200  # Max request processing threads
      min-spare: 10
    connection-timeout: 20000ms
    accept-count: 100  # Queue size when threads maxed
```

**Environment Override:**
```bash
export SERVER_PORT=9090
export SERVER_SERVLET_CONTEXT_PATH=/v1/api
```

### Spring Framework Core

```yaml
spring:
  application:
    name: billforge  # Application name for logs
  
  profiles:
    active: dev  # Active profile (dev/test/prod)
  
  jackson:
    serialization:
      write-dates-as-timestamps: false  # ISO 8601 format
      fail-on-empty-beans: false
    deserialization:
      fail-on-unknown-properties: false  # Ignore extra JSON fields
  
  lifecycle:
    timeout-per-shutdown-phase: 30s  # Graceful shutdown timeout
```

---

## Database Configuration

### Primary Database (PostgreSQL)

```yaml
spring:
  datasource:
    url: ${DATABASE_URL}
    username: ${DATABASE_USERNAME}
    password: ${DATABASE_PASSWORD}
    driver-class-name: org.postgresql.Driver

    hikari:
      maximum-pool-size: 10
      minimum-idle: 2
      connection-timeout: 20000
      idle-timeout: 300000
      max-lifetime: 1200000

  jpa:
    open-in-view: false
    show-sql: false
    hibernate:
      ddl-auto: none
    properties:
      hibernate:
        dialect: org.hibernate.dialect.PostgreSQLDialect
        format_sql: false
        multiTenancy: SCHEMA
        multi_tenant_connection_provider: com.billforge.shared.multitenancy.SchemaBasedMultiTenantConnectionProvider
        tenant_identifier_resolver: com.billforge.shared.multitenancy.CurrentTenantIdentifierResolverImpl

  flyway:
    enabled: false  # Spring Boot auto-configuration is disabled; FlywayConfig runs public migrations
```

**Development Override (application-dev.yaml):**
```yaml
spring:
  jpa:
    show-sql: true
    properties:
      hibernate:
        format_sql: true
```

The dev profile adds SQL logging and enables local Quartz schema initialization; it does not
change the datasource URL.

**Production Override (application-prod.yaml):**
```yaml
spring:
  quartz:
    job-store-type: jdbc
    jdbc:
      initialize-schema: never
app:
  cookie:
    secure: true
```

Production keeps the same Hikari pool as the base configuration unless environment variables
override it. There is no separate prod datasource block in the repository.

**Environment Variables (Production):**
```bash
export DB_HOST=prod-db.rds.amazonaws.com
export DB_PORT=5432
export DB_NAME=billforge
export DB_USER=${SECRETS_MANAGER_DB_USER}
export DB_PASSWORD=${SECRETS_MANAGER_DB_PASSWORD}
```

---

## Redis Configuration

### Cache & Session Store

```yaml
spring:
  redis:
    host: localhost
    port: 6379
    password: ${REDIS_PASSWORD}  # Empty if no auth
    timeout: 2000  # Connection timeout
    database: 0
    
    ssl: false  # Enable in prod
    
    jedis:
      pool:
        max-active: 20  # Max active connections
        max-idle: 10
        min-idle: 2
        max-wait: Duration: 2000
    
    # For Redis Cluster
    # cluster:
    #   nodes:
    #     - cluster-node-1:6379
    #     - cluster-node-2:6379
  
  cache:
    type: redis
    redis:
      time-to-live: 300000  # 5 min default cache TTL
  
  session:
    store-type: redis
    timeout: 1800s  # 30 min session timeout
    redis:
      namespace: billforge:session
      flush-mode: on-save
```

**Production Override:**
```yaml
spring:
  redis:
    host: redis-cluster.internal
    port: 6379
    password: ${REDIS_PASSWORD}
    ssl: true
    jedis:
      pool:
        max-active: 50  # Higher in prod
```

---

## JPA & Hibernate Configuration

### Entity Scanning & Lazy Loading

```yaml
spring:
  jpa:
    hibernate:
      naming:
        physical-strategy: org.hibernate.boot.model.naming.PhysicalNamingStrategyStandardImpl
    show-sql: false
    properties:
      hibernate:
        enable_lazy_load_no_trans: false  # Prevent lazy loading outside transaction
        dialect: org.hibernate.dialect.PostgreSQL10Dialect
        format_sql: false
        jdbc:
          batch_size: 20
          batch_versioned_data: true
          fetch_size: 50
        default_batch_fetch_size: 25
        use_sql_comments: true  # Add /* HQL comments */ in SQL
```

---

## Authentication & JWT

### JWT Token Configuration

```yaml
app:
  jwt:
    secret: ${JWT_SECRET}  # Min 256 bits for HS256
    access-token-expiry: 15m  # Access token: 15 minutes
    refresh-token-expiry: 7d  # Refresh token: 7 days
    issuer: https://billforge.example.com
    audience: billforge-app
    
  security:
    cors:
      allowed-origins:
        - http://localhost:3000  # Dev frontend
        - https://app.example.com  # Prod frontend
      allowed-methods: GET,POST,PUT,DELETE,OPTIONS
      allowed-headers: "*"
      expose-headers: X-Correlation-ID,X-Total-Count
      allow-credentials: true
      max-age: 3600
```

**Environment Override:**
```bash
export JWT_SECRET=$(openssl rand -base64 32)  # Generate random secret
# Output: 8+h6K9L2M3n4O5P6Q7R8S9T0U1V2W3X4Y5Z=
```

---

## Payment Gateway (Stripe)

### API & Webhook Configuration

```yaml
stripe:
  enabled: true
  publishable-key: ${STRIPE_PUBLISHABLE_KEY}  # Public key
  secret-key: ${STRIPE_SECRET_KEY}  # Secret key
  webhook-secret: ${STRIPE_WEBHOOK_SECRET}  # Webhook HMAC secret
  api-base-url: https://api.stripe.com
  
  # Business rules
  currency: USD
  minimum-amount: 1.0  # Minimum $1
  maximum-amount: 999999.99  # Maximum $999,999.99
  receipt-prefix: Billforge-
  
  # Timeout settings
  connect-timeout: 10000  # 10s
  read-timeout: 30000  # 30s
  
  # Retry policy
  max-retries: 3
  retry-backoff-ms: 1000
```

**Environment Override (Production):**
```bash
export STRIPE_PUBLISHABLE_KEY=${SECRETS_MANAGER_STRIPE_PUBLISHABLE_KEY}
export STRIPE_SECRET_KEY=${SECRETS_MANAGER_STRIPE_SECRET_KEY}
export STRIPE_WEBHOOK_SECRET=${SECRETS_MANAGER_STRIPE_WEBHOOK_SECRET}
```

**Webhook Endpoint Configuration:**
```yaml
stripe:
  webhook-secret: ${STRIPE_WEBHOOK_SECRET}
```

The endpoint is `/api/v1/webhooks/stripe`. It is authenticated only by the
`Stripe-Signature` HMAC (there is no IP allowlist in the code). Every handled
delivery is recorded in `public.stripe_webhook_events` before processing; see
[webhook-security.md](../03-security/webhook-security.md).

---

## Email Configuration

### SMTP Settings for Notifications

```yaml
mail:
  smtp:
    host: ${SMTP_HOST}  # smtp.gmail.com for Gmail
    port: ${SMTP_PORT}  # 587 for TLS, 465 for SSL
    username: ${SMTP_USERNAME}
    password: ${SMTP_PASSWORD}
    
    properties:
      mail:
        smtp:
          auth: true
          starttls:
            enable: true  # Enable STARTTLS
            required: true
          connectiontimeout: 10000
          timeout: 30000
          writetimeout: 30000
        from: noreply@example.com
        from-name: Billforge Billing
  
  # Thread pool for async email sending
  executor:
    thread-pool-size: 10
    queue-capacity: 1000
    keep-alive-seconds: 300
```

**Environment Override (Gmail):**
```bash
export SMTP_HOST=smtp.gmail.com
export SMTP_PORT=587
export SMTP_USERNAME=your-email@gmail.com
export SMTP_PASSWORD=app-specific-password  # Not regular password
```

**Environment Override (AWS SES):**
```bash
export SMTP_HOST=email-smtp.us-east-1.amazonaws.com
export SMTP_PORT=587
export SMTP_USERNAME=${SES_SMTP_USERNAME}
export SMTP_PASSWORD=${SES_SMTP_PASSWORD}
```

---

## Quartz Scheduler

### Job Configuration

**Default profile (`application.yaml`):**
```yaml
spring:
  quartz:
    job-store-type: memory
    properties:
      org.quartz.scheduler.instanceName: BILLFORGEScheduler
      org.quartz.threadPool.class: org.quartz.simpl.SimpleThreadPool
      org.quartz.threadPool.threadCount: 5
      org.quartz.threadPool.threadPriority: 5
```

**Development profile (`application-dev.yaml`):**
```yaml
spring:
  quartz:
    job-store-type: jdbc
    jdbc:
      initialize-schema: always
    properties:
      org.quartz.scheduler.instanceName: BILLFORGEScheduler-Dev
      org.quartz.jobStore.driverDelegateClass: org.quartz.impl.jdbcjobstore.PostgreSQLDelegate
      org.quartz.jobStore.isClustered: false
      org.quartz.threadPool.threadCount: 3
```

**Production profile (`application-prod.yaml`):**
```yaml
spring:
  quartz:
    job-store-type: jdbc
    jdbc:
      initialize-schema: never   # public Flyway V10 creates QRTZ_*
    properties:
      org.quartz.scheduler.instanceName: BILLFORGEScheduler
      org.quartz.scheduler.instanceId: AUTO
      org.quartz.jobStore.driverDelegateClass: org.quartz.impl.jdbcjobstore.PostgreSQLDelegate
      org.quartz.jobStore.useProperties: true
      org.quartz.jobStore.tablePrefix: QRTZ_
      org.quartz.jobStore.isClustered: true
      org.quartz.jobStore.clusterCheckinInterval: 15000

app:
  cookie:
    secure: true
```

The `app.jobs.*` block used in earlier drafts of this document is not present in the code.
Jobs and triggers are registered in `QuartzConfig`; the outbox processor uses Spring
`@Scheduled`, not Quartz.

### Cookie Security

| Profile | `app.cookie.secure` | Reason |
|---------|---------------------|--------|
| base / prod | `true` | HTTPS-only auth cookies; the prod profile hard-codes `true` |
| dev | `${COOKIE_SECURE:false}` | plain-HTTP localhost |
| test | `false` | MockMvc requests use HTTP |

`CookieUtils` also sets `HttpOnly` and `SameSite=Lax` on access and refresh cookies.

---

## Logging Configuration

### SLF4J + Logback

```yaml
logging:
  level:
    root: WARN  # Default level
    com.billforge: INFO
    com.billforge.billing: DEBUG  # Sensitive module
    org.springframework.web: WARN
    org.springframework.security: INFO
    org.hibernate: WARN
  
  pattern:
    console: "%d{ISO8601} %highlight(%-5level) [%X{tenantId}] [%X{correlationId}] %logger{36} : %msg%n"
    file: "%d{ISO8601} %-5level [%X{tenantId}] [%X{correlationId}] %logger{36} : %msg%n"
  
  file:
    name: logs/billforge.log
    max-size: 100MB
    max-history: 30  # Keep 30 days of logs
    total-size-cap: 10GB  # Total log size before cleanup
```

**JSON Logging (Production):**

```yaml
# application-prod.yaml
logging:
  config: classpath:logback-spring.xml  # Custom XML config

# logback-spring.xml
<configuration>
  <appender name="json-file" class="ch.qos.logback.core.rolling.RollingFileAppender">
    <file>logs/billforge.json</file>
    <rollingPolicy class="ch.qos.logback.core.rolling.SizeAndTimeBasedRollingPolicy">
      <fileNamePattern>logs/billforge-%d{yyyy-MM-dd}.%i.json.gz</fileNamePattern>
      <maxFileSize>100MB</maxFileSize>
      <maxHistory>30</maxHistory>
    </rollingPolicy>
    <encoder class="net.logstash.logback.encoder.LogstashEncoder" />
  </appender>
  
  <root level="INFO">
    <appender-ref ref="json-file" />
  </root>
</configuration>
```

---

## Monitoring & Management Endpoints

### Actuator Configuration

```yaml
management:
  endpoints:
    web:
      exposure:
        include: health,info,metrics,prometheus
      base-path: /actuator

  endpoint:
    health:
      show-details: never              # never leak component details publicly

app:
  management:
    metrics-token: ${MANAGEMENT_METRICS_TOKEN:}
```

**Access policy (SecurityConfig + ManagementTokenFilter):**

| Path | Access |
|------|--------|
| `/actuator/health`, `/actuator/health/**`, `/actuator/info` | Public |
| `/actuator/prometheus`, `/actuator/metrics`, other actuator paths | `SUPER_ADMIN` JWT or `Authorization: Bearer ${MANAGEMENT_METRICS_TOKEN}` |

If `MANAGEMENT_METRICS_TOKEN` is blank, token access is disabled and only a
super-admin JWT can read the metrics. Prometheus gets the token from the same
environment variable (`prometheus/prometheus.yml`). Do not publish the token to
browsers or commit a real value to `.env`.

**Health Endpoints:**

```bash
# Basic health check
GET /actuator/health
{
  "status": "UP",
  "components": {
    "db": {"status": "UP"},
    "redis": {"status": "UP"}
  }
}

# Liveness probe (K8s uses this)
GET /actuator/health/live
{
  "status": "UP"
}

# Readiness probe (K8s uses this)
GET /actuator/health/ready
{
  "status": "UP"
}

# Metrics (requires SUPER_ADMIN JWT or MANAGEMENT_METRICS_TOKEN)
GET /actuator/prometheus
Authorization: Bearer <MANAGEMENT_METRICS_TOKEN>
# (Prometheus format output)
```

---

## Multi-Tenancy Settings

### Tenant Context Configuration

The tenant is resolved from the JWT (`tenantId` claim), then from the public
`tenants` table and the Redis schema cache. The only configurable fallback is
the public schema used when no tenant is in scope:

```yaml
app:
  tenancy:
    default-schema: public
```

Tenant schema names are generated at signup as
`schema_<slug>_<epoch-millis>` and stored in `tenants.schema_name`; there is no
`schema-prefix` or tenant HTTP header in the implementation.

---

## Security Settings

### CORS, CSRF, Rate Limiting

```yaml
cors:
  allowed-origins: ${CORS_ALLOWED_ORIGINS}   # comma-separated list

app:
  http:
    # Only these proxies may supply X-Forwarded-For / X-Real-IP.
    # Empty = trust nobody and always use request.remoteAddr.
    trusted-proxies: ${TRUSTED_PROXIES:}
  auth:
    rate-limit:
      max-attempts: 5
      window-minutes: 15
  cookie:
    secure: ${COOKIE_SECURE:true}
```

- **CSRF is enabled** for cookie-authenticated mutations. The SPA obtains a
  token from `GET /api/v1/auth/csrf` and sends `X-XSRF-TOKEN`. Stripe webhooks
  are the only ignored path because they cannot carry a browser token.
- **Login rate limiting** keys on the resolved client IP. With an empty
  trusted-proxy list, a direct client cannot change its bucket by sending a
  spoofed `X-Forwarded-For`. Set `TRUSTED_PROXIES` only to the addresses/CIDRs
  of your reverse proxies.
- CORS is configured in `SecurityConfig`, not through an `app.security` block.

---

## Feature Flags

The application has **no `app.features.*` feature-flag block**. Behavior is selected through
Spring profiles (`dev`, `test`, `prod`, `demo`) and environment variables. Feature flags,
SMS notifications and IP whitelisting shown in earlier drafts are roadmap designs, not
configuration keys in this revision.

---

## Environment-Specific Profiles

### Development (application-dev.yaml)

```yaml
spring:
  jpa:
    show-sql: true
    properties:
      hibernate:
        format_sql: true
  flyway:
    enabled: true          # informational; FlywayConfig owns public migrations
  mail:
    properties:
      mail:
        smtp:
          auth: true
          starttls:
            enable: true
  quartz:
    job-store-type: jdbc
    jdbc:
      initialize-schema: always
    properties:
      org.quartz.scheduler.instanceName: BILLFORGEScheduler-Dev
      org.quartz.jobStore.driverDelegateClass: org.quartz.impl.jdbcjobstore.PostgreSQLDelegate
      org.quartz.jobStore.isClustered: false
      org.quartz.threadPool.threadCount: 3

app:
  cookie:
    secure: ${COOKIE_SECURE:false}
  auth:
    rate-limit:
      max-attempts: 15

logging:
  level:
    com.billforge: DEBUG
    org.hibernate.SQL: DEBUG
  file:
    name: logs/app.log
```

The dev datasource and Redis coordinates still come from environment variables
(`DATABASE_*`, `REDIS_*`); the profile does not hard-code localhost.

### Test (application-test.yaml)

```yaml
spring:
  jpa:
    hibernate:
      ddl-auto: none
    show-sql: true
  flyway:
    enabled: false          # FlywayConfig runs public migrations
  data:
    redis:
      timeout: 2000ms
  quartz:
    job-store-type: memory

app:
  cookie:
    secure: false
```

PostgreSQL 16 and Redis 7 coordinates are injected by `TestContainersInitializer`; there is no
H2 or embedded database dependency.

### Production (application-prod.yaml)

```yaml
spring:
  quartz:
    job-store-type: jdbc
    jdbc:
      initialize-schema: never
    properties:
      org.quartz.scheduler.instanceName: BILLFORGEScheduler
      org.quartz.scheduler.instanceId: AUTO
      org.quartz.jobStore.driverDelegateClass: org.quartz.impl.jdbcjobstore.PostgreSQLDelegate
      org.quartz.jobStore.useProperties: true
      org.quartz.jobStore.tablePrefix: QRTZ_
      org.quartz.jobStore.isClustered: true
      org.quartz.jobStore.clusterCheckinInterval: 15000

app:
  cookie:
    secure: true
```

The prod profile does not override the datasource, Redis or logging; it inherits the base
configuration and environment variables. The QRTZ_* tables are created by public Flyway V10
before the scheduler starts.

---

## Configuration for Deployment

### Docker Environment

The repository builds a Java 21 image with the bundled Maven wrapper and runs it as a non-root
user:

```dockerfile
FROM eclipse-temurin:21-jdk-alpine AS builder
# ... ./mvnw package -DskipTests
FROM eclipse-temurin:21-jre-alpine
USER billforge
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75"
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
```

**Docker Compose:** the supported local stack runs the `dev` profile, PostgreSQL 16 and Redis 7:

```yaml
services:
  app:
    build: .
    environment:
      SPRING_PROFILES_ACTIVE: dev
      SPRING_DATASOURCE_URL: jdbc:postgresql://postgres:5432/billforge
      SPRING_DATA_REDIS_HOST: redis
      COOKIE_SECURE: "false"
      JWT_SECRET: ${JWT_SECRET}
      STRIPE_PUBLISHABLE_KEY: ${STRIPE_PUBLISHABLE_KEY}
    ports:
      - "8080:8080"
    depends_on:
      postgres:
        condition: service_healthy
      redis:
        condition: service_healthy

  postgres:
    image: postgres:16-alpine
    environment:
      POSTGRES_USER: billforge_user
      POSTGRES_PASSWORD: ${POSTGRES_PASSWORD}
      POSTGRES_DB: billforge

  redis:
    image: redis:7-alpine
```

### Kubernetes Deployment

> The repository now includes a minimal Helm chart in `deploy/helm/billforge`
> (Deployment, Service, ConfigMap, external Secret reference, probes, resources and optional
> HPA/PDB; `helm lint`/`helm template` run in CI). It has not been applied to a real cluster.
> Terraform is not included. The snippet below is still an illustrative sketch, not the chart.

```yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: billforge-app
spec:
  replicas: 3
  template:
    spec:
      containers:
      - name: app
        image: billforge:v1.0.0
        ports:
        - containerPort: 8080
        env:
        - name: SPRING_PROFILES_ACTIVE
          value: "prod"
        - name: DB_HOST
          valueFrom:
            configMapKeyRef:
              name: billforge-config
              key: db-host
        - name: DB_PASSWORD
          valueFrom:
            secretKeyRef:
              name: billforge-secrets
              key: db-password
        - name: JWT_SECRET
          valueFrom:
            secretKeyRef:
              name: billforge-secrets
              key: jwt-secret
```

---

## Configuration Validation

### At Startup

Spring Boot validates all `@ConfigurationProperties` at startup:

```java
@Configuration
@ConfigurationProperties(prefix = "app.jwt")
@Validated
public class JwtConfig {
    
    @NotBlank(message = "JWT secret must not be blank")
    @Length(min = 32, message = "JWT secret must be at least 32 characters")
    private String secret;
    
    @NotNull(message = "Access token expiry must be set")
    private Duration accessTokenExpiry;
}

// If validation fails at startup, app refuses to start
// Error example: "JWT secret must not be blank"
```

---

## Known Issues / Limitations

1. **Secrets in Git** - Environment variables not in Git (good), but developers sometimes commit passwords to `application-dev.yaml`. Use `.gitignore` to prevent.

2. **Property Name Mapping** - `snake_case` vs `camelCase`. Spring converts both: `stripe.publishable-key` = `stripe.keyId`. Can be confusing.

3. **Profile-Specific Logging** - If you forget `logging.level.com.billforge: DEBUG` in application-dev.yaml, dev environment logs at INFO level (surprising).

4. **Circular Property References** - `${some.property}` can reference other properties, but cycles cause errors.

---

## Related Documents

- [ENTERPRISE_REFACTORING_SUMMARY.md](../00-overview/README.md) - Architecture overview
- [observability.md](./observability.md) - Logging and metrics configuration
- [payment-processing.md](../05-platform-billing/payment-processing.md) - Stripe integration config

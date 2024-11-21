---
version: 1.0
date: 2026-11-26
author: Engineering Team
status: Pre-production - runbook not rehearsed
tags:
  - operations
  - runbook
  - provisioning
  - backup
  - restore
  - migrations
related_documents:
  - ../02-multi-tenancy/schema-provisioning.md
  - ../07-data-model/schema-migrations.md
  - ../10-non-functional/observability.md
  - ../../deploy/helm/billforge/README.md
---

# Operations Runbook

> **Status:** pre-production. The commands below describe the intended
> operational procedure. No backup/restore or migration rehearsal has been
> executed against a production-like database, and no on-call process exists
> yet. Validate every step in staging before trusting it.

This runbook covers the application-level operations that are specific to
Billforge's schema-per-tenant design:

1. Provisioning a tenant schema
2. Backup and restore (whole database and one tenant)
3. Applying migrations
4. Deploying/rolling back the application
5. First checks during an incident

PostgreSQL 16, Redis 7, SMTP, Kubernetes and the monitoring stack are external
services; their own runbooks still apply.

## 1. Tenant provisioning

### Normal path (preferred)

1. `POST /api/v1/auth/signup` creates the `public.tenants` row, the
   `public.tenant_onboarding` row and the tenant schema
   (`schema_<slug>_<epoch-millis>`), then runs every tenant Flyway migration.
2. The onboarding steps (`/api/v1/onboarding/...`) write business/KYC data and,
   on step 3, create the first subscription inside the tenant schema.
3. Onboarding completion atomically activates the tenant and creates the
   subscription (see `OnboardingCompletionService`).

Signup is the only supported provisioning path. Do not create `tenants` rows by
hand unless you are recovering from a failed signup.

### Verify a provisioning

Connect as the application database user and run:

```sql
-- Tenant row and schema name
SELECT id, name, schema_name, status, onboarding_step
FROM public.tenants
WHERE id = :tenant_id;

-- Flyway history exists and reached the latest tenant migration
SELECT installed_rank, version, description, success
FROM "<schema_name>".flyway_schema_history
ORDER BY installed_rank DESC
LIMIT 5;

-- Core tables exist
SELECT tablename
FROM pg_tables
WHERE schemaname = '<schema_name>'
ORDER BY tablename;
```

Expected: `status = PENDING_ONBOARDING` (or `ACTIVE` after onboarding),
`flyway_schema_history.success = true`, and the tenant schema contains
`users`, `roles`, `subscriptions`, `invoices`, `payments`, `outbox_events` and
`outbox_deliveries`.

From the admin API, `GET /api/v1/admin/tenants/{id}` and
`GET /api/v1/admin/tenants/{id}/users` verify the tenant and its user count. The
users endpoint must set both `tenantId` and `schemaName` in `TenantContext`;
otherwise `public.users` is queried and the request fails.

### Failed provisioning / retry

`TenantFlywayMigrationService.createSchemaAndMigrate()` is idempotent:
`CREATE SCHEMA IF NOT EXISTS` plus `baselineOnMigrate=true`, and it rejects any
schema name that does not match `^[a-z0-9_]+$` (≤63 chars) before touching SQL.
To retry, restart
the application with `TENANT_MIGRATE_ON_STARTUP=true`; the startup runner walks
every non-deleted tenant and re-runs migrations. If the failure is a bad
migration file, fix forward with a new version; do not edit an applied file.

If the schema exists but the tenant row does not, capture the schema name,
inspect it, then either drop it (only after confirming it has no real data) or
insert/repair the tenant row through a reviewed SQL change. Never drop a schema
while the application is writing to it.

### Decommissioning

`DELETE /api/v1/admin/tenants/{id}` is a **soft delete** of the public row. The
tenant schema and its data remain. Dropping a schema is an explicit,
irreversible operator action:

```sql
-- REQUIRED: verified backup first
DROP SCHEMA IF EXISTS "<schema_name>" CASCADE;
```

## 2. Backup and restore

### What is the source of truth?

- PostgreSQL contains all business data, including refresh tokens and the
  outbox. A Redis flush is safe: caches are rebuilt, and refresh tokens live in
  each tenant schema's `refresh_tokens` table.
- The outbox tables are per tenant. A restore that omits a tenant schema loses
  its pending notifications and audit events.

### Whole-database logical backup

Use a superuser or a role with `pg_read_all_data` and connect with the native
PostgreSQL URL (not the JDBC URL):

```bash
export PGHOST=postgres.example.internal
export PGPORT=5432
export PGDATABASE=billforge
export PGUSER=backup_user

pg_dump --format=custom --no-owner --no-acl \
  --file="billforge-$(date -u +%Y%m%dT%H%M%SZ).dump"

# Include roles/ownership only when restoring into the same cluster:
# pg_dumpall --roles-only --file=roles.sql
```

This includes `public` and every `schema_<slug>_<epoch>` schema. Verify the dump
is readable:

```bash
pg_restore --list billforge-YYYYMMDDTHHMMSSZ.dump | head -50
```

Schedule at least daily full dumps plus PostgreSQL WAL archiving for
point-in-time recovery. **WAL archiving/PITR is not configured in this
repository**; without it, the recovery point is the last dump.

### Restore the whole database

Prefer a fresh database, then cut the application over:

```bash
createdb -h "$PGHOST" -U "$PGUSER" billforge_restore
pg_restore --no-owner --no-acl --dbname=billforge_restore billforge-YYYY.dump

# Validate before switching
psql -d billforge_restore -c "SELECT count(*) FROM public.tenants;"
psql -d billforge_restore -c "SELECT count(*) FROM public.audit_logs;"
```

Do not restore over a live database unless you have stopped every application
instance. After restoring, point `DATABASE_URL` at the restored database and
start one instance with `TENANT_MIGRATE_ON_STARTUP=false` to validate first.

### Restore one tenant schema

Useful for a bad tenant-level change or a partially lost schema:

```bash
# 1. Backup the damaged schema first (forensics)
pg_dump --format=custom --schema="<schema_name>" \
  --file="tenant-before-restore.dump"

# 2. Extract only that schema from the last full dump
pg_restore --no-owner --no-acl \
  --schema="<schema_name>" \
  --dbname=billforge billforge-YYYY.dump

# 3. Verify Flyway history and row counts
psql -d billforge -c 'SELECT version, success FROM "<schema_name>".flyway_schema_history ORDER BY installed_rank DESC LIMIT 3;'
```

A schema-only restore may conflict with existing objects. For a clean restore,
drop/recreate the schema in a maintenance window (with the backup verified),
then restore and run `TENANT_MIGRATE_ON_STARTUP=true`.

### Redis

Redis is a cache. After a restore or a Redis outage, expect a cold-cache period
(slug/schema/permission lookups hit PostgreSQL) but no data loss. Do not restore
Redis from backup unless you have a specific cache-poisoning concern.

## 3. Migrations

### Layout and ordering

- `src/main/resources/db/migration/public/` — platform tables (`V1` to `V11`)
- `src/main/resources/db/migration/tenant/` — one copy applied to every tenant
  schema (`V1` to `V23`)
- Never edit or renumber an applied migration. Add the next version.
- Every tenant migration must be safe to run on an empty schema and on every
  existing schema.

### When migrations run

- Public schema: `FlywayConfig.publicFlyway()` runs at application startup.
- New tenants: signup calls `TenantFlywayMigrationService.createSchemaAndMigrate()`.
- Existing tenants: `TenantSchemaMigrationRunner` runs at startup when
  `TENANT_MIGRATE_ON_STARTUP=true` (default). It fails the deployment if any
  tenant cannot be migrated, which prevents running with a missing table.

Flyway takes a lock per schema, so multiple replicas can start concurrently.
Still, roll out migrations during a maintenance window when a migration is
long-running or rewrites a large table.

### Recommended sequence for a risky migration

1. Take a full backup and record the current image tag.
2. Apply to a staging copy of production data.
3. Deploy one instance with `TENANT_MIGRATE_ON_STARTUP=true`; watch
   `/actuator/health` and application logs for tenant migration failures.
4. Scale the rest of the replicas only after the first one is healthy.
5. If a migration fails, stop the rollout. Do **not** edit the applied file;
   ship a corrective `V<N+1>` migration or restore the backup.

### Rollback

Application code rolls back by redeploying the previous image. Database
migrations are forward-only; Flyway has no automatic down migrations in this
project. If a migration is destructive or incorrect, restore the verified
backup/PITR snapshot. Keep the pre-deploy dump until the new version has been
stable for the agreed window.

## 4. Deploy and roll back the application

### Docker Compose (local/staging)

```bash
docker compose up --build -d
docker compose ps
curl -fsS http://localhost:8080/actuator/health
```

### Helm (cluster packaging; untested on a real cluster)

```bash
helm lint --strict deploy/helm/billforge
helm template billforge deploy/helm/billforge --namespace billforge > /tmp/rendered.yaml
helm upgrade --install billforge deploy/helm/billforge \
  --namespace billforge --create-namespace \
  --set image.repository=ghcr.io/your-org/billforge \
  --set image.tag=<tag>
kubectl -n billforge rollout status deployment/billforge
```

Before declaring success:

- `/actuator/health` returns `UP` for every replica.
- Logs show public and tenant Flyway migrations completed.
- `GET /api/v1/admin/tenants/{id}/users` works for a known tenant (regression
  guard for the schema-context bug).
- Prometheus can scrape `/actuator/prometheus` (the monitoring profile uses
  `--config.expand-env`; a literal `${MANAGEMENT_METRICS_TOKEN}` in the
  Authorization header produces 401).

Rollback: `helm rollback billforge <revision>` or redeploy the previous tag.
Then verify health and the admin users endpoint again.

## 5. Incident first checks

| Symptom | First checks |
|---------|--------------|
| 401 from Prometheus | `MANAGEMENT_METRICS_TOKEN` set in `.env`; Prometheus has `--config.expand-env`; token matches the app |
| `relation "public.users" does not exist` | A cross-tenant admin path set `tenantId` but not `schemaName`; check `AdminTenantService.getTenantUsers` |
| `relation "<table>" does not exist` for one tenant | Tenant schema missing a migration; check `flyway_schema_history` and `TENANT_MIGRATE_ON_STARTUP` |
| Outbox backlog grows | `OutboxEventProcessor` logs, `outbox_deliveries` failures, SMTP reachability; alert `BillforgeOutboxBacklogHigh` |
| Events dead-lettered | `outbox_events.status='FAILED'`; inspect `last_error` and `outbox_deliveries`; fix the consumer then replay with a reviewed SQL update |
| Login works then 401 | Token version/permission caches; Redis reachable; refresh token row still valid |
| Stripe webhook 5xx | Signature secret, tenant metadata, `stripe_webhook_events` ledger; Stripe retries on 5xx |

## 6. Pre-production checklist

Before calling any environment production-ready:

- [ ] Restore drill completed from a full dump into a clean database, with a
      measured RTO/RPO.
- [ ] WAL archiving/PITR configured and tested.
- [ ] Migration rehearsal on a production-sized copy.
- [ ] Helm chart applied to a staging cluster (currently only lint/render is
      tested).
- [ ] Alertmanager routing and an on-call rotation exist (rules are in
      `prometheus/alerts.yml`; routing is not configured).
- [ ] Secret management (External Secrets/Vault/Sealed Secrets) replaces
      hand-created Kubernetes Secrets.
- [ ] Load, soak, chaos and penetration tests have results.
- [ ] Tenant decommissioning and GDPR deletion procedures are approved.

# Billforge Helm chart

Minimal, production-oriented packaging for the Billforge application. The chart
deploys **only the Spring Boot application**; PostgreSQL 16, Redis 7, SMTP, an
ingress controller and the monitoring stack are external.

> Status: pre-production. The chart is linted and rendered in CI, but it has
> not been applied to a real cluster. Treat the values below as a starting
> point, not a production guarantee.

## Requirements

- Kubernetes 1.25+ (`autoscaling/v2`, `policy/v1`)
- An existing Secret (default name `billforge-secrets`) with the keys below
- A reachable PostgreSQL database and Redis instance
- The image published by the project Dockerfile (runs as UID/GID 10001)

## Required Secret keys

The Deployment loads the whole Secret with `envFrom`. It must contain:

| Key | Purpose |
|-----|---------|
| `DATABASE_URL` | JDBC URL, e.g. `jdbc:postgresql://postgres:5432/billforge` |
| `DATABASE_USERNAME` | Database user |
| `DATABASE_PASSWORD` | Database password |
| `JWT_SECRET` | HS256 secret, at least 32 bytes |
| `STRIPE_PUBLISHABLE_KEY` | Stripe publishable key |
| `STRIPE_SECRET_KEY` | Stripe secret key |
| `STRIPE_WEBHOOK_SECRET` | Stripe signing secret |
| `MAIL_USERNAME` | SMTP username (may be empty) |
| `MAIL_PASSWORD` | SMTP password (may be empty) |
| `MANAGEMENT_METRICS_TOKEN` | Bearer token for `/actuator/prometheus` (may be empty only if scrapers use a super-admin JWT) |
| `SUPERADMIN_PASSWORD` | Initial super-admin password when bootstrap is enabled |

Create it out of band, for example:

```bash
kubectl create namespace billforge
kubectl -n billforge create secret generic billforge-secrets \
  --from-literal=DATABASE_URL='jdbc:postgresql://postgres:5432/billforge' \
  --from-literal=DATABASE_USERNAME='billforge_user' \
  --from-literal=DATABASE_PASSWORD='...' \
  --from-literal=JWT_SECRET="$(openssl rand -hex 32)" \
  --from-literal=STRIPE_PUBLISHABLE_KEY='pk_live_...' \
  --from-literal=STRIPE_SECRET_KEY='sk_live_...' \
  --from-literal=STRIPE_WEBHOOK_SECRET='whsec_...' \
  --from-literal=MAIL_USERNAME='' \
  --from-literal=MAIL_PASSWORD='' \
  --from-literal=MANAGEMENT_METRICS_TOKEN="$(openssl rand -hex 32)" \
  --from-literal=SUPERADMIN_PASSWORD='...'
```

Do not commit real values to `values.yaml`.

## Install

```bash
helm lint deploy/helm/billforge
helm template billforge deploy/helm/billforge --namespace billforge > /tmp/billforge.yaml
helm upgrade --install billforge deploy/helm/billforge \
  --namespace billforge --create-namespace \
  --set image.repository=ghcr.io/your-org/billforge \
  --set image.tag=0.0.1
```

No cluster is needed for linting or rendering; the CI job does exactly that.

## Configuration notes

- `config.*` values become the release ConfigMap. They are non-secret.
- `existingSecret` is loaded as `envFrom`; set it to `""` only when every
  required variable comes from `extraEnv`/an external mutating webhook.
- `readOnlyRootFilesystem` is enabled. `/tmp` and `/app/logs` are `emptyDir`
  volumes.
- Probes hit `/actuator/health`, which is public. If you enable separate
  liveness/readiness groups, change `probes.*.path`.
- `autoscaling.enabled=true` removes `replicas` from the Deployment and creates
  an `autoscaling/v2` HPA. The application is stateless; PostgreSQL and Redis
  remain external.
- `podDisruptionBudget.enabled=true` is recommended once replicas >= 2.
- The outbox poller runs in every replica and uses `FOR UPDATE SKIP LOCKED`, so
  scaling out does not duplicate events. Consumers are idempotent by contract.

## Not included

- PostgreSQL/Redis/SMTP deployments or operators
- Ingress/TLS, cert-manager, external-dns
- Prometheus/Grafana (use the Compose monitoring profile or your platform stack)
- Schema-per-tenant backups and restores: see
  [docs/13-operations/runbook.md](../../../docs/13-operations/runbook.md)

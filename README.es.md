# Billforge

[![CI](https://github.com/Dan1el71/billforge/actions/workflows/ci.yml/badge.svg)](https://github.com/Dan1el71/billforge/actions/workflows/ci.yml)


[English](README.md) · **Español**

Una plataforma de facturación multi-tenant para productos SaaS: inquilinos, planes, suscripciones,
prorrateo, facturas y pagos con Stripe y webhooks verificados por firma, todo en un único
desplegable con un esquema de PostgreSQL por inquilino.

> **Estado:** preproducción, endurecimiento en curso. Los flujos principales están
> implementados, pero la suite de integración y el endurecimiento de seguridad todavía se están
> completando. Consulta [PROJECT_SUMMARY.md](docs/00-overview/PROJECT_SUMMARY.md) antes de tratar
> cualquier comportamiento como listo para producción.

## Qué hace

- **Alta de inquilinos** con su propio esquema, creado y migrado bajo demanda.
- **Planes y precios** con funcionalidades, límites y precios por moneda.
- **Suscripciones** con ciclos de facturación, pruebas, cambios de plan y cancelación.
- **Prorrateo** cuando una suscripción cambia a mitad de ciclo.
- **Facturas** por periodo, con líneas, impuestos y transiciones de estado.
- **Facturación por uso**: las llamadas a la API por encima del límite del plan se cobran en bloques de 1.000.
- **Pagos** con Stripe, webhooks verificados con HMAC y manejo idempotente.
- **Notificaciones** por email a partir de eventos, y trabajos programados con Quartz.
- **Administración**: inquilinos, usuarios, métricas y registro de auditoría.
- **Autenticación** con JWT, refresh rotatorio y permisos por inquilino.

## Arquitectura

Un monolito modular: cada módulo tiene sus entidades, servicios y controladores, y se comunican por
interfaces y eventos de dominio, no accediendo a los repositorios de otros módulos.

```mermaid
flowchart LR
    API["API REST + OpenAPI"] --> Auth["auth"]
    API --> Billing["billing"]
    API --> Tenant["tenant"]
    API --> Business["business"]
    API --> Admin["admin"]
    Tenant --> PG[("PostgreSQL: esquema por inquilino")]
    Billing --> PG
    Auth --> PG
    Billing --> Redis[("Caché Redis")]
    Billing --> Stripe["API de Stripe"]
    Stripe -->|webhook| API
    Billing --> Quartz["Trabajos Quartz"]
    Quartz --> Mail["SMTP"]
```

**Un esquema por inquilino.** Hibernate resuelve el esquema de cada petición a partir del contexto
del inquilino, y Flyway crea y migra cada esquema al darlo de alta. El esquema `public` guarda los
datos de plataforma: inquilinos, planes, usuarios y auditoría.

Detalle en [docs/](docs/): [arquitectura](docs/01-architecture), [multi-tenancy](docs/02-multi-tenancy),
[seguridad](docs/03-security), [facturación](docs/05-platform-billing), [API](docs/06-api),
[decisiones](docs/12-decisions).

## Inicio rápido

```bash
cp .env.example .env       # define POSTGRES_PASSWORD y los tres valores de Stripe
docker compose up --build
```

| Qué | URL |
|---|---|
| API | http://localhost:8080 |
| OpenAPI / Swagger UI | http://localhost:8080/swagger-ui.html |
| Salud | http://localhost:8080/actuator/health |

El stack levanta la app, PostgreSQL 16 y Redis 7. La aplicación no arranca sin `POSTGRES_PASSWORD`,
`STRIPE_PUBLISHABLE_KEY`, `STRIPE_SECRET_KEY` ni `STRIPE_WEBHOOK_SECRET`.
La app se publica directamente, así que deja `TRUSTED_PROXIES` vacío; configúralo solo si
un proxy inverso delante de la app debe poder enviar `X-Forwarded-For`.

## Desarrollo local

```bash
docker compose up postgres redis

export DATABASE_URL=jdbc:postgresql://localhost:5432/billforge
export DATABASE_USERNAME=billforge_user
export DATABASE_PASSWORD=...
export REDIS_HOST=localhost REDIS_PORT=6379

./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

Requiere Java 21 y el wrapper de Maven. Las migraciones públicas de Flyway se ejecutan al
arrancar mediante `FlywayConfig`; el perfil `dev` añade el log de SQL y deja que Spring Boot
inicialice el esquema local de Quartz.

## Pruebas

```bash
./mvnw verify
```

Las pruebas unitarias se ejecutan sin Docker. Las de integración usan Testcontainers con
PostgreSQL 16 y Redis 7, por lo que necesitan un demonio Docker; la CI ejecuta la misma suite.
La CI también ejecuta JaCoCo, Spotless, Trivy y Gitleaks. La suite incluye pruebas HTTP de
webhooks firmados de Stripe (firma válida, pago ausente, replay y tenant incorrecto),
pruebas RBAC/de aislamiento entre tenants y pruebas de revocación de access tokens. JaCoCo
publica el informe y exige un mínimo de 32% de líneas y 22% de ramas; es un suelo, no un
objetivo de calidad.

```bash
# Sin Docker: compilación y tests unitarios dirigidos
MAVEN_OPTS="-Xmx512m" ./mvnw -o -q -DskipTests test-compile
MAVEN_OPTS="-Xmx512m" ./mvnw -o -B -Dtest=SignupServiceTest,ProrationServiceTest,JwtAuthenticationFilterTest test
```

Ver [docs/11-testing/testing-strategy.md](docs/11-testing/testing-strategy.md).

## Valores por defecto

- Moneda: **USD** para los planes sembrados. El precio se guarda por moneda y el modelo también
  admite **EUR**.
- Ciclos de facturación: `MONTHLY` y `ANNUAL`.
- Zona horaria del inquilino: **UTC** salvo que configure una zona IANA válida como
  `Europe/Madrid`. Los correos y PDFs usan la zona del inquilino.
- Primer superadministrador: no hay cuenta por defecto; se crea desde variables `SUPERADMIN_*`
  y debe cambiar la contraseña en el primer acceso.

## Referencia de la API

| Vista general | Detalle de un endpoint |
|---|---|
| ![Vista general](docs/screenshots/01-api-overview.png) | ![Detalle](docs/screenshots/02-endpoint.png) |


El documento OpenAPI se sirve en `/api-docs` y la referencia interactiva en
`/swagger-ui/index.html` con la aplicación en marcha.

## Datos de demostración

Arranca la aplicación con el perfil `demo`:

```bash
SPRING_PROFILES_ACTIVE=dev,demo ./mvnw spring-boot:run
```

El seeder crea el inquilino `Demo Co` con su esquema, el propietario
`owner@demo.billforge.local` / `Demo12345!`, una suscripción PRO activa y una factura
en borrador. Es idempotente: si el inquilino ya existe, no recrea nada.

Con Compose, añade el perfil al servicio de la app:

```bash
SPRING_PROFILES_ACTIVE=dev,demo docker compose up -d
```

## Observabilidad y carga

La aplicación expone métricas de Micrometer en `/actuator/prometheus`. Solo
`/actuator/health` y `/actuator/info` son públicos; el endpoint de scrape exige un JWT
de superadministrador o el token bearer `MANAGEMENT_METRICS_TOKEN` descrito en
`.env.example`. El perfil de monitorización añade Prometheus (con las alertas de outbox,
facturación y pagos) y un dashboard de Grafana provisionado. Prometheus arranca con
`--config.expand-env` para expandir el token bearer de `prometheus/prometheus.yml`
desde el entorno en lugar de enviarlo literal (lo que devolvería un 401):

```bash
docker compose --profile monitoring up -d prometheus grafana
# Prometheus: http://localhost:9090  (carga alerts.yml)
# Grafana:    http://localhost:3000  (dashboard Billforge Overview)
```

```bash
k6 run perf/billforge-load.js
```

Diez usuarios virtuales leen los endpoints públicos de planes y salud durante 30
segundos; falla si el p95 supera 500 ms o los errores pasan del 1%. Los resultados de
referencia están en [docs/performance.md](docs/performance.md).

## Tecnologías

| Área | Tecnologías |
|---|---|
| Backend | Java 21, Spring Boot 3.3.6, Spring Security, Spring Data JPA, Flyway, MapStruct, Quartz |
| Datos | PostgreSQL 16 (esquema por inquilino), Redis |
| Pagos | SDK de Stripe, webhooks HMAC, claves de idempotencia |
| Documentación | springdoc OpenAPI, 13 secciones de documentación |
| Entrega | Docker Compose, GitHub Actions |

## Estructura del repositorio

```
src/main/java/com/billforge/
  admin/          inquilinos, usuarios, métricas y auditoría
  app/            punto de entrada, filtros y configuración transversal
  auth/           usuarios, roles, JWT y refresh tokens
  billing/        planes, suscripciones, prorrateo, facturas, pagos, webhooks
  business/       clientes, productos y facturas B2B
  notification/   notificaciones por email y plantillas
  shared/         enums, contexto de inquilino, errores y utilidades
  tenant/         ciclo de vida del inquilino, planes y migraciones por esquema
docs/             13 secciones: arquitectura, modelo de datos, eventos, trabajos, decisiones
```

## Limitaciones conocidas

- Un único desplegable: los módulos se separan por paquete e interfaz, no por red.
- Stripe es el único proveedor de pago; no hay bóveda de tarjetas.
- No hay interfaz web; la API es la superficie del producto.
- El email va directo a SMTP, sin proveedor de entrega ni gestión de rebotes.
- Se incluye un chart Helm mínimo en `deploy/helm/billforge` (validado con lint/render en CI),
  pero no se ha validado un despliegue real en Kubernetes; el stack Compose local es el
  entorno soportado.

## Licencia

MIT. Ver [LICENSE](LICENSE).

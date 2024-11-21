---
version: 2.0
date: 2024-09-20
author: Daniel Rangel
status: Implemented - hardening in progress
tags:
  - security
  - webhooks
  - stripe
related_documents:
  - ../05-platform-billing/payment-processing.md
  - ../12-decisions/ADR-003-stripe-payment-intents.md
---

# Webhook Security

## Endpoint

`POST /api/v1/webhooks/stripe`

The endpoint is public. Stripe calls it from its own infrastructure, so it
cannot require a JWT. Authentication comes from the `Stripe-Signature` header.

## Verification

```java
Event event = Webhook.constructEvent(payload, signature, webhookSecret);
```

`Webhook.constructEvent` does three things:

1. Recomputes the HMAC-SHA256 of the raw request body with the webhook secret.
2. Compares it with the signature using a constant-time comparison.
3. Rejects the payload when the timestamp is outside the tolerance window.

A failure returns 400 and no business logic runs.

## Why the raw body matters

The signature covers the exact bytes Stripe sent. Reading the body through a
framework binding that reformats JSON, or validating a parsed object instead of
the raw string, invalidates the signature. The controller takes `@RequestBody
String payload` deliberately.

## Replay protection and the event ledger

Stripe includes a timestamp in the signature header. The SDK rejects events
older than the default tolerance, which prevents an attacker from replaying a
captured request indefinitely.

Application-level idempotency is the second layer. After the signature is
verified and before any payment logic runs, the controller inserts the event in
`public.stripe_webhook_events`:

| Column | Purpose |
|--------|---------|
| `stripe_event_id` | Unique idempotency key (one row per Stripe event) |
| `event_type` | `payment_intent.succeeded` / `payment_intent.payment_failed` |
| `tenant_id` | Resolved tenant, nullable until routing happens |
| `payload` | Raw verified payload for forensics/replay |
| `status` | `RECEIVED`, `PROCESSED` or `FAILED` |
| `attempts` | Number of deliveries/processing attempts |
| `last_error` | Last routing or processing failure |
| `processed_at` | Set only when business processing completes |

A replay of a `PROCESSED` event returns `200 duplicate` without touching the
payment. A `FAILED` or unfinished event is retried, and its `attempts` counter
is incremented. The unique index on `stripe_event_id` also protects against two
deliveries racing each other.

`PaymentService.handlePaymentSuccess` no longer silently ignores an unknown
PaymentIntent: it throws `ResourceException.notFound`, so the controller can
return a non-2xx and Stripe retries instead of losing the payment.

## Events

| Event | Handling |
|---|---|
| `payment_intent.succeeded` | Mark payment SUCCEEDED, invoice PAID |
| `payment_intent.payment_failed` | Record failure code, schedule retry |
| Anything else | Acknowledge with 200 and ignore |

## Failure policy

| Case | HTTP | Event ledger | Stripe |
|------|------|--------------|--------|
| Invalid signature | 400 | not persisted | retries with backoff |
| Unknown event type | 200 | not persisted | stops |
| Missing payment in tenant schema | 404 | `FAILED`, error recorded | retries |
| Unknown/incorrect tenant | 404 | `FAILED`, tenant id recorded when available | retries |
| Missing/invalid tenant metadata | 400 | `FAILED` | retries until it gives up |
| Unexpected processing error | 503 | `FAILED`, error recorded | retries |

Only a successfully processed event or an explicitly ignored event type returns
200. This is deliberate: acknowledging a payment we could not apply would lose
money silently.

## Secrets

`STRIPE_WEBHOOK_SECRET` is separate from the API secret key. It is provisioned
per endpoint and rotated independently. The application fails at startup when it
is missing.

## Local testing

```bash
stripe listen --forward-to localhost:8080/api/v1/webhooks/stripe
```

The CLI prints the webhook secret for the session. Use that value as
`STRIPE_WEBHOOK_SECRET` while testing.

## Checklist

- [x] Signature verified before parsing business fields
- [x] Raw body preserved
- [x] Replay window enforced by the SDK
- [x] Handler is idempotent through the `stripe_webhook_events` ledger
- [x] Secret loaded from environment, never committed
- [x] Webhook path excluded from JWT authentication but not from signature checks

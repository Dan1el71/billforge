-- V11: Stripe webhook event ledger in the public schema.
--
-- Every signature-verified event is recorded before processing so duplicates
-- can be acknowledged idempotently and failed deliveries can be retried by
-- Stripe without losing the payment notification. The event is public (not
-- tenant-scoped) because the tenant is resolved from the payload metadata
-- after the event has already been persisted.

CREATE TABLE IF NOT EXISTS public.stripe_webhook_events (
    id              BIGSERIAL       PRIMARY KEY,
    deleted         BOOLEAN         NOT NULL DEFAULT FALSE,
    deleted_at      TIMESTAMPTZ,
    version         BIGINT          NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    created_by      BIGINT,
    updated_by      BIGINT,

    stripe_event_id VARCHAR(255)    NOT NULL,
    event_type      VARCHAR(100)    NOT NULL,
    tenant_id       BIGINT,
    payload         TEXT            NOT NULL,
    status          VARCHAR(20)     NOT NULL DEFAULT 'RECEIVED'
                                    CHECK (status IN ('RECEIVED', 'PROCESSED', 'FAILED')),
    attempts        INTEGER         NOT NULL DEFAULT 0,
    last_error      TEXT,
    processed_at    TIMESTAMPTZ
);

-- One row per Stripe event id: the database is the final replay guard.
CREATE UNIQUE INDEX IF NOT EXISTS uk_stripe_webhook_events_event_id
    ON public.stripe_webhook_events (stripe_event_id);

CREATE INDEX IF NOT EXISTS idx_stripe_webhook_events_tenant
    ON public.stripe_webhook_events (tenant_id);

CREATE INDEX IF NOT EXISTS idx_stripe_webhook_events_status
    ON public.stripe_webhook_events (status, created_at);

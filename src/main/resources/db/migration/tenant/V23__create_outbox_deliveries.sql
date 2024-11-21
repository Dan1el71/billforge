-- V23: Durable per-consumer acknowledgements for the transactional outbox.
-- An outbox event is only marked PROCESSED after every consumer confirms.
-- Failed deliveries are retried with backoff and end in FAILED (dead letter).

CREATE TABLE IF NOT EXISTS outbox_deliveries (
    id                  BIGSERIAL       PRIMARY KEY,
    deleted             BOOLEAN         NOT NULL DEFAULT FALSE,
    deleted_at          TIMESTAMPTZ,
    version             BIGINT          NOT NULL DEFAULT 0,
    created_at          TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    created_by          BIGINT,
    updated_by          BIGINT,

    outbox_event_id     BIGINT          NOT NULL
        REFERENCES outbox_events(id) ON DELETE CASCADE,
    consumer            VARCHAR(64)     NOT NULL,
    status              VARCHAR(20)     NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'DELIVERED', 'FAILED')),
    attempts            INTEGER         NOT NULL DEFAULT 0,
    max_attempts        INTEGER         NOT NULL DEFAULT 5,
    last_error          TEXT,
    next_attempt_at     TIMESTAMPTZ,
    delivered_at        TIMESTAMPTZ,

    CONSTRAINT uk_outbox_delivery_event_consumer UNIQUE (outbox_event_id, consumer)
);

CREATE INDEX IF NOT EXISTS idx_outbox_deliveries_pending
    ON outbox_deliveries (status, next_attempt_at)
    WHERE status = 'PENDING';

CREATE INDEX IF NOT EXISTS idx_outbox_deliveries_failed
    ON outbox_deliveries (status)
    WHERE status = 'FAILED';

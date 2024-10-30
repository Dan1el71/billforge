-- V20: Track partial refunds on payments
-- A payment may be refunded multiple times until its full amount is returned.
-- refunded_amount accumulates the refunded total; status becomes
-- PARTIALLY_REFUNDED or REFUNDED accordingly.

ALTER TABLE payments
    ADD COLUMN IF NOT EXISTS refunded_amount NUMERIC(12,2) NOT NULL DEFAULT 0;

ALTER TABLE payments
    ADD CONSTRAINT chk_payments_refunded_amount
    CHECK (refunded_amount >= 0 AND refunded_amount <= amount);

CREATE INDEX IF NOT EXISTS idx_payments_status_refund
    ON payments (status)
    WHERE status IN ('PARTIALLY_REFUNDED', 'REFUNDED');

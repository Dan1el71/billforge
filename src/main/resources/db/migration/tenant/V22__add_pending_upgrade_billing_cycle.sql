-- V22: Persist the target billing cycle while an upgrade is pending.
-- plan_id and billing_cycle must not change until the upgrade invoice is paid.
-- Without this column a MONTHLY -> ANNUAL upgrade would activate the new plan
-- but keep the old (monthly) cycle and a 30-day period.

ALTER TABLE subscriptions
    ADD COLUMN IF NOT EXISTS upgrade_pending_billing_cycle VARCHAR(20) DEFAULT NULL;

-- V21: Harden refresh tokens
-- Store only a SHA-256 hash of the token, group rotated tokens in a family so
-- reuse can be detected, and keep an audit timestamp for revocation.

ALTER TABLE refresh_tokens RENAME COLUMN token TO token_hash;

ALTER INDEX IF EXISTS idx_refresh_tokens_token
    RENAME TO idx_refresh_tokens_token_hash;

ALTER TABLE refresh_tokens
    ADD COLUMN IF NOT EXISTS family_id VARCHAR(64);

ALTER TABLE refresh_tokens
    ADD COLUMN IF NOT EXISTS revoked_at TIMESTAMPTZ;

-- Existing rows predate families. They cannot be validated anymore because the
-- stored value is a raw UUID rather than a hash, so give them a stable family
-- and let normal expiry/revocation retire them.
UPDATE refresh_tokens
   SET family_id = token_hash
 WHERE family_id IS NULL;

ALTER TABLE refresh_tokens
    ALTER COLUMN family_id SET NOT NULL;

CREATE INDEX IF NOT EXISTS idx_refresh_tokens_family_id
    ON refresh_tokens (family_id);

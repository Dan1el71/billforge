-- V6: platform admins table.
--
-- SECURITY NOTE: this migration intentionally seeds NO super admin.
-- A hard-coded default credential (admin@platform.com / Admin@1234) is a
-- backdoor in every deployment. The first platform admin is created by
-- SuperAdminBootstrap from SUPERADMIN_EMAIL / SUPERADMIN_PASSWORD and is
-- forced to change that password on first login.
CREATE TABLE IF NOT EXISTS public.platform_admins (
    id          BIGSERIAL PRIMARY KEY,
    email       VARCHAR(120) NOT NULL UNIQUE,
    password    VARCHAR(255) NOT NULL,
    name        VARCHAR(120) NOT NULL,
    role        VARCHAR(50)  NOT NULL DEFAULT 'SUPER_ADMIN',
    active      BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

-- V9: remove the historical default super admin and add the forced
-- password-change flag used by the environment-driven bootstrap.
--
-- Existing installations that already applied the old V6 may still contain the
-- publicly known credential. Deleting that exact account is safe: it must never
-- be used again. Operators create a real admin via SUPERADMIN_EMAIL /
-- SUPERADMIN_PASSWORD.
ALTER TABLE public.platform_admins
    ADD COLUMN IF NOT EXISTS must_change_password BOOLEAN NOT NULL DEFAULT FALSE;

DELETE FROM public.platform_admins
WHERE email = 'admin@platform.com';

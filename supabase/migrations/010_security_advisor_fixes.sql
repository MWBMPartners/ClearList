-- =============================================================================
-- 010 — Security-advisor fixes + display-name RPC
-- =============================================================================
--
-- Driven by `supabase get_advisors --type security` run on 2026-06-11:
--
--   1. clearlist_stamp_modified (added in 009) had a role-mutable search_path.
--   2. Several SECURITY DEFINER functions were executable by `anon` via
--      /rest/v1/rpc/* (Supabase default privileges grant EXECUTE broadly):
--        • handle_new_user        → trigger-only; never client-callable
--        • check_scan_rate_limit  → edge-function-only (service_role)
--        • accept_invite / preview_invite → require a signed-in user anyway
--        • is_list_owner / is_list_member / has_list_role → RLS policy
--          helpers; `authenticated` keeps EXECUTE because policy evaluation
--          runs as the querying role. (The remaining "authenticated can
--          execute" advisor notices on accept_invite/preview_invite/helpers
--          are BY DESIGN — they are the sharing API surface.)
--   3. pg_trgm lived in the `public` schema → moved to `extensions`
--      (relocatable; existing GIN indexes bind by OID and are unaffected).
--
-- Also adds `set_display_name(p_name)` — atomically updates the user's
-- profile display name AND their `list_shares.display_name` rows (members
-- cannot UPDATE their own list_shares row directly: the owner-only update
-- policy guards `role`, so this goes through a SECURITY DEFINER RPC).
--
-- NOT fixable in SQL (flagged for the dashboard):
--   • auth_leaked_password_protection — enable under
--     Authentication → Settings → Password protection (HaveIBeenPwned check).
-- =============================================================================


-- ---------------------------------------------------------------------------
-- 1. Pin search_path on the 009 trigger function
-- ---------------------------------------------------------------------------

ALTER FUNCTION public.clearlist_stamp_modified() SET search_path = public, pg_temp;


-- ---------------------------------------------------------------------------
-- 2. Tighten EXECUTE grants on SECURITY DEFINER functions
-- ---------------------------------------------------------------------------

-- Trigger-only: fires from the auth.users insert trigger, never via the API.
REVOKE EXECUTE ON FUNCTION public.handle_new_user() FROM PUBLIC, anon, authenticated;

-- Edge-function-only rate limiter.
REVOKE EXECUTE ON FUNCTION public.check_scan_rate_limit(uuid, text, integer) FROM PUBLIC, anon, authenticated;
GRANT  EXECUTE ON FUNCTION public.check_scan_rate_limit(uuid, text, integer) TO service_role;

-- Sharing RPCs: signed-in users only. (accept_invite already requires
-- auth.uid() internally; this removes the anonymous attack surface entirely.
-- preview_invite can be re-granted to anon if a pre-sign-in join preview
-- screen ever ships.)
REVOKE EXECUTE ON FUNCTION public.accept_invite(text)  FROM anon;
REVOKE EXECUTE ON FUNCTION public.preview_invite(text) FROM anon;

-- RLS helpers: evaluated as the querying role inside policies, so
-- `authenticated` must keep EXECUTE. anon has no policy on any list table
-- and loses access.
REVOKE EXECUTE ON FUNCTION public.is_list_owner(uuid, uuid)        FROM anon;
REVOKE EXECUTE ON FUNCTION public.is_list_member(uuid, uuid)       FROM anon;
REVOKE EXECUTE ON FUNCTION public.has_list_role(uuid, uuid, text[]) FROM anon;


-- ---------------------------------------------------------------------------
-- 3. Move pg_trgm out of the public schema
-- ---------------------------------------------------------------------------

CREATE SCHEMA IF NOT EXISTS extensions;
ALTER EXTENSION pg_trgm SET SCHEMA extensions;


-- ---------------------------------------------------------------------------
-- 4. set_display_name — profile + membership rows in one atomic call
-- ---------------------------------------------------------------------------

CREATE OR REPLACE FUNCTION public.set_display_name(p_name text)
RETURNS void
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_uid  uuid := auth.uid();
  v_name text := NULLIF(trim(p_name), '');
BEGIN
  IF v_uid IS NULL THEN
    RAISE EXCEPTION 'NOT_AUTHENTICATED';
  END IF;
  IF v_name IS NULL OR length(v_name) > 60 THEN
    RAISE EXCEPTION 'INVALID_NAME';
  END IF;

  UPDATE clearlist_profiles SET display_name = v_name WHERE id = v_uid;
  UPDATE list_shares        SET display_name = v_name WHERE user_id = v_uid;
END;
$$;

REVOKE EXECUTE ON FUNCTION public.set_display_name(text) FROM anon;

-- =============================================================================
-- Store invite tokens as hashes only; atomic receipt-scan quota
-- =============================================================================
--
-- 1. share_invites.token held the raw join secret, readable by the owner via
--    RLS and by anyone with a database dump. Joining already looks up
--    token_hash, so the raw value is now discarded on write. The creating
--    device keeps the link in its Keychain to show it again.
--
-- 2. parse-receipt counted today's scans and inserted the usage row only
--    after the Anthropic call, so parallel requests could all pass the check.
--    reserve_receipt_scan takes a per-user lock, counts, and records the scan
--    in one transaction and returns the count; the function then fills in the
--    outcome. It replaces reserve_scan_slot, which nothing calls.
-- =============================================================================

-- ── 1. Hash-only invite tokens ──────────────────────────────────────────────

ALTER TABLE public.share_invites ALTER COLUMN token DROP NOT NULL;

CREATE OR REPLACE FUNCTION public.share_invites_before_write()
RETURNS trigger
LANGUAGE plpgsql
SET search_path = public, pg_temp
AS $$
BEGIN
  IF NEW.max_uses IS NULL OR NEW.max_uses < 1 THEN
    NEW.max_uses := 1;
  END IF;
  IF NEW.use_count IS NULL OR NEW.use_count < 0 THEN
    NEW.use_count := 0;
  END IF;

  IF NEW.token IS NOT NULL AND length(trim(NEW.token)) > 0 THEN
    NEW.token_hash := encode(extensions.digest(trim(NEW.token), 'sha256'), 'hex');
  ELSIF TG_OP = 'INSERT' THEN
    RAISE EXCEPTION 'Invite token is required';
  END IF;

  NEW.token := NULL;
  RETURN NEW;
END;
$$;

REVOKE ALL ON FUNCTION public.share_invites_before_write() FROM PUBLIC, anon, authenticated;

UPDATE public.share_invites SET token = NULL WHERE token IS NOT NULL;

-- ── 2. Atomic receipt-scan quota ────────────────────────────────────────────

CREATE OR REPLACE FUNCTION public.reserve_receipt_scan(p_user uuid, p_limit integer)
RETURNS json
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_used integer;
  v_id   uuid;
BEGIN
  PERFORM pg_advisory_xact_lock(hashtextextended('receipt-scan:' || p_user::text, 0));

  SELECT count(*)::integer INTO v_used
  FROM clearlist_api_usage
  WHERE user_id  = p_user
    AND endpoint = 'parse-receipt'
    AND success
    AND called_at >= now() - interval '24 hours';

  IF v_used >= p_limit THEN
    RETURN json_build_object('allowed', false, 'used', v_used);
  END IF;

  INSERT INTO clearlist_api_usage (user_id, endpoint, success, error_code)
  VALUES (p_user, 'parse-receipt', true, 'PENDING')
  RETURNING id INTO v_id;

  RETURN json_build_object('allowed', true, 'used', v_used + 1, 'reservation_id', v_id);
END;
$$;

REVOKE ALL ON FUNCTION public.reserve_receipt_scan(uuid, integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.reserve_receipt_scan(uuid, integer) TO service_role;

-- The function updates its reservation with the outcome.
DROP POLICY IF EXISTS "api_usage: service_role update" ON public.clearlist_api_usage;
CREATE POLICY "api_usage: service_role update" ON public.clearlist_api_usage
  FOR UPDATE TO service_role
  USING (true) WITH CHECK (true);

DROP FUNCTION IF EXISTS public.reserve_scan_slot(uuid, integer);

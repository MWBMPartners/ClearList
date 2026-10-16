-- Receipt-scan allowance (owner decision, 16 October 2026).
--
-- Every account gets 30 AI receipt scans per calendar month (UTC; the
-- allowance resets at 00:00 UTC on the 1st). Only successful scans count: a
-- failed, refused or invalid parse gives its slot back. At most 20 failed (or
-- in-flight) attempts per account per rolling 24 hours, because each one still
-- costs tokens. Past the allowance the app reads receipts on the device.
--
-- Non-destructive: new functions only. reserve_receipt_scan_attempt is kept
-- for parse-receipt versions deployed before this one; it takes the same
-- per-user lock, so the two cannot race. Nothing in this checkout calls it.

-- ── Allowance snapshot (internal) ───────────────────────────────────────────

-- A reservation still PENDING after 15 minutes belongs to a parse-receipt run
-- that died (its wall-clock limit and provider timeout are far shorter): it
-- no longer counts against the month. Called only from the SECURITY DEFINER
-- functions below (no client EXECUTE).
CREATE FUNCTION public.clearlist_scan_usage(p_user uuid)
RETURNS TABLE (free_per_month integer, free_remaining integer, scans_used integer,
  recent_failures integer, resets_at text)
LANGUAGE sql STABLE SET search_path = '' AS $$
  WITH b AS (
    SELECT 30 AS free_per_month,
      date_trunc('month', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC' AS month_start,
      (date_trunc('month', now() AT TIME ZONE 'UTC') + interval '1 month') AT TIME ZONE 'UTC' AS next_month
  ), u AS (
    SELECT a.called_at, a.success, COALESCE(a.error_code, '') = 'PENDING' AS pending
    FROM public.clearlist_api_usage a
    WHERE a.user_id = p_user AND a.endpoint = 'parse-receipt'
  ), c AS (
    SELECT
      count(*) FILTER (WHERE u.called_at >= b.month_start AND u.success
        AND NOT (u.pending AND u.called_at < now() - interval '15 minutes'))::integer AS scans_used,
      count(*) FILTER (WHERE u.called_at >= now() - interval '24 hours' AND (NOT u.success OR u.pending))::integer AS recent_failures
    FROM b LEFT JOIN u ON true
  )
  SELECT b.free_per_month, greatest(0, b.free_per_month - c.scans_used), c.scans_used, c.recent_failures,
    to_char(b.next_month AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"')
  FROM b, c;
$$;
REVOKE ALL ON FUNCTION public.clearlist_scan_usage(uuid) FROM PUBLIC, anon, authenticated, service_role;

-- ── Reservation (service role: parse-receipt) ───────────────────────────────

CREATE FUNCTION public.clearlist_reserve_receipt_scan(p_user uuid)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_usage record;
  v_id uuid;
BEGIN
  IF p_user IS NULL THEN
    RAISE EXCEPTION 'Invalid scan reservation' USING ERRCODE = '22023';
  END IF;
  IF NOT public.clearlist_user_active(p_user) THEN
    RETURN json_build_object('allowed', false, 'reason', 'account_unavailable');
  END IF;
  -- Same per-user lock as reserve_receipt_scan_attempt: concurrent requests
  -- (from either function version) cannot both take the last scan.
  PERFORM pg_advisory_xact_lock(hashtextextended('receipt-scan:' || p_user::text, 0));

  SELECT * INTO v_usage FROM public.clearlist_scan_usage(p_user);
  IF v_usage.recent_failures >= 20 OR v_usage.free_remaining = 0 THEN
    RETURN json_build_object('allowed', false,
      'reason', CASE WHEN v_usage.recent_failures >= 20 THEN 'attempts' ELSE 'scan_limit' END,
      'reservation_id', NULL, 'free_remaining', v_usage.free_remaining,
      'free_per_month', v_usage.free_per_month, 'used', v_usage.scans_used, 'resets_at', v_usage.resets_at);
  END IF;

  INSERT INTO public.clearlist_api_usage (user_id, endpoint, success, error_code)
  VALUES (p_user, 'parse-receipt', true, 'PENDING') RETURNING id INTO v_id;
  RETURN json_build_object('allowed', true, 'reason', NULL, 'reservation_id', v_id,
    'free_remaining', v_usage.free_remaining - 1, 'free_per_month', v_usage.free_per_month,
    'used', v_usage.scans_used + 1, 'resets_at', v_usage.resets_at);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_reserve_receipt_scan(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_reserve_receipt_scan(uuid) TO service_role;

-- Records the outcome of a PENDING reservation exactly once (true when it
-- did). A failure frees the slot, since only successful scans count; a
-- repeated or late call changes nothing.
CREATE FUNCTION public.clearlist_finish_receipt_scan(p_reservation uuid, p_user uuid, p_success boolean,
  p_error_code text DEFAULT NULL, p_model text DEFAULT NULL, p_input_tokens integer DEFAULT NULL,
  p_output_tokens integer DEFAULT NULL, p_latency_ms integer DEFAULT NULL)
RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF p_reservation IS NULL OR p_user IS NULL OR p_success IS NULL THEN
    RAISE EXCEPTION 'Invalid scan outcome' USING ERRCODE = '22023';
  END IF;
  UPDATE public.clearlist_api_usage SET
    success = p_success,
    error_code = CASE WHEN p_success THEN NULL ELSE left(COALESCE(NULLIF(p_error_code, ''), 'FAILED'), 40) END,
    model = left(p_model, 100),
    input_tokens = greatest(p_input_tokens, 0),
    output_tokens = greatest(p_output_tokens, 0),
    latency_ms = greatest(p_latency_ms, 0)
  WHERE id = p_reservation AND user_id = p_user AND endpoint = 'parse-receipt' AND error_code = 'PENDING';
  RETURN FOUND;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_finish_receipt_scan(uuid, uuid, boolean, text, text, integer, integer, integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_finish_receipt_scan(uuid, uuid, boolean, text, text, integer, integer, integer) TO service_role;

-- ── Balance (authenticated: the signed-in user only) ────────────────────────

CREATE FUNCTION public.clearlist_scan_balance()
RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_usage record;
BEGIN
  IF v_uid IS NULL THEN
    RAISE EXCEPTION 'NOT_AUTHENTICATED' USING ERRCODE = '42501';
  END IF;
  IF NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501';
  END IF;
  SELECT * INTO v_usage FROM public.clearlist_scan_usage(v_uid);
  RETURN json_build_object(
    'freeScansRemaining', v_usage.free_remaining,
    'freeScansPerMonth', v_usage.free_per_month,
    'resetsAt', v_usage.resets_at);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_scan_balance() FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_scan_balance() TO authenticated;

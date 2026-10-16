-- Receipt-scan billing (owner decision, 16 October 2026).
--
-- Every account gets 30 free AI receipt scans per calendar month (UTC; the
-- allowance resets at 00:00 UTC on the 1st). Beyond that a scan spends one
-- purchased scan credit. Credits never expire, belong to the account, and are
-- granted only by the redeem-scan-pack Edge function after the App Store Server
-- API confirms a consumable purchase made with appAccountToken = the user id,
-- once per transaction. A failed, refused or invalid parse gives back whatever
-- it reserved (free slot or credit). At most 20 failed (or in-flight) attempts
-- per account per rolling 24 hours, because each one still costs tokens.
--
-- Non-destructive: three new tables, one nullable column, new functions.
-- reserve_receipt_scan_attempt is kept for parse-receipt versions deployed
-- before this one; it takes the same per-user lock, so the two cannot race.
-- Nothing in this checkout calls it any more.

-- ── Tables ──────────────────────────────────────────────────────────────────

-- Credits per App Store product: the server, not the app, decides what a
-- purchase is worth. `active` records whether the product is offered for sale;
-- an already-paid transaction for a retired product is still honored.
CREATE TABLE public.clearlist_scan_products (
  product_id text PRIMARY KEY CHECK (product_id ~ '^[A-Za-z0-9._-]{1,100}$'),
  credits integer NOT NULL CHECK (credits > 0 AND credits <= 10000),
  active boolean NOT NULL DEFAULT true
);
INSERT INTO public.clearlist_scan_products (product_id, credits) VALUES
  ('com.mwbm.Clearlist.scans10', 10),
  ('com.mwbm.Clearlist.scans50', 50)
ON CONFLICT (product_id) DO NOTHING;

CREATE TABLE public.clearlist_scan_credits (
  user_id uuid PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
  balance integer NOT NULL DEFAULT 0 CHECK (balance >= 0),
  updated_at timestamptz NOT NULL DEFAULT now()
);

-- One row per redeemed App Store transaction (the primary key makes a second
-- grant impossible). Deleting the account keeps the row without its owner, so
-- the transaction can never be redeemed again.
CREATE TABLE public.clearlist_scan_redemptions (
  transaction_id text PRIMARY KEY CHECK (transaction_id ~ '^[0-9]{1,32}$'),
  user_id uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  product_id text NOT NULL REFERENCES public.clearlist_scan_products(product_id),
  credits integer NOT NULL CHECK (credits > 0),
  environment text NOT NULL CHECK (environment IN ('Production', 'Sandbox')),
  redeemed_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX clearlist_scan_redemptions_user ON public.clearlist_scan_redemptions (user_id);

-- No client reads or writes: balances reach the app through
-- clearlist_scan_balance(), grants only through the service role.
DO $$ DECLARE tab text; BEGIN
  FOREACH tab IN ARRAY ARRAY['clearlist_scan_products', 'clearlist_scan_credits', 'clearlist_scan_redemptions'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', tab);
    EXECUTE format('REVOKE ALL ON TABLE public.%I FROM PUBLIC, anon, authenticated', tab);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO service_role', tab);
    -- Same restrictive guard as every other public table (20260926182918).
    EXECUTE format('CREATE POLICY "clearlist: active account" ON public.%I AS RESTRICTIVE FOR ALL TO authenticated USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()))', tab);
  END LOOP;
END $$;

-- Which allowance a reservation used. NULL on rows written before this
-- migration (and by reserve_receipt_scan_attempt), which count as free scans.
ALTER TABLE public.clearlist_api_usage
  ADD COLUMN scan_source text CHECK (scan_source IN ('free', 'credit'));

-- ── Allowance snapshot (internal) ───────────────────────────────────────────

-- A reservation still PENDING after 15 minutes belongs to a parse-receipt run
-- that died (its wall-clock limit and provider timeout are far shorter). It is
-- treated as failed: its free slot is free again and its credit is owed back.
-- Called only from the SECURITY DEFINER functions below (no client EXECUTE).
CREATE FUNCTION public.clearlist_scan_usage(p_user uuid)
RETURNS TABLE (free_per_month integer, free_remaining integer, scans_used integer,
  recent_failures integer, stale_credit_holds integer, resets_at text)
LANGUAGE sql STABLE SET search_path = '' AS $$
  WITH b AS (
    SELECT 30 AS free_per_month,
      date_trunc('month', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC' AS month_start,
      (date_trunc('month', now() AT TIME ZONE 'UTC') + interval '1 month') AT TIME ZONE 'UTC' AS next_month,
      now() - interval '15 minutes' AS stale_before
  ), u AS (
    SELECT a.called_at, a.success, a.scan_source,
      COALESCE(a.error_code, '') = 'PENDING' AS pending,
      COALESCE(a.error_code, '') = 'PENDING' AND a.called_at < b.stale_before AS stale
    FROM public.clearlist_api_usage a, b
    WHERE a.user_id = p_user AND a.endpoint = 'parse-receipt'
  ), c AS (
    SELECT
      count(*) FILTER (WHERE u.called_at >= b.month_start AND u.success AND NOT u.stale
        AND COALESCE(u.scan_source, 'free') = 'free')::integer AS free_used,
      count(*) FILTER (WHERE u.called_at >= b.month_start AND u.success AND NOT u.stale)::integer AS scans_used,
      count(*) FILTER (WHERE u.called_at >= now() - interval '24 hours' AND (NOT u.success OR u.pending))::integer AS recent_failures,
      count(*) FILTER (WHERE u.stale AND u.scan_source = 'credit')::integer AS stale_credit_holds
    FROM b LEFT JOIN u ON true
  )
  SELECT b.free_per_month, greatest(0, b.free_per_month - c.free_used), c.scans_used,
    c.recent_failures, c.stale_credit_holds,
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
  v_reclaimed integer;
  v_credits integer;
  v_source text;
  v_id uuid;
BEGIN
  IF p_user IS NULL THEN
    RAISE EXCEPTION 'Invalid scan reservation' USING ERRCODE = '22023';
  END IF;
  IF NOT public.clearlist_user_active(p_user) THEN
    RETURN json_build_object('allowed', false, 'reason', 'account_unavailable');
  END IF;
  -- Same per-user lock as reserve_receipt_scan_attempt: concurrent requests
  -- (from either function version) cannot both pass the count or spend the
  -- same credit.
  PERFORM pg_advisory_xact_lock(hashtextextended('receipt-scan:' || p_user::text, 0));

  -- Give back what died with an abandoned run (see clearlist_scan_usage).
  WITH stale AS (
    UPDATE public.clearlist_api_usage SET success = false, error_code = 'STALE'
    WHERE user_id = p_user AND endpoint = 'parse-receipt' AND error_code = 'PENDING'
      AND called_at < now() - interval '15 minutes'
    RETURNING scan_source
  ) SELECT count(*) FILTER (WHERE scan_source = 'credit') INTO v_reclaimed FROM stale;
  IF v_reclaimed > 0 THEN
    UPDATE public.clearlist_scan_credits SET balance = balance + v_reclaimed, updated_at = now()
    WHERE user_id = p_user;
  END IF;

  SELECT * INTO v_usage FROM public.clearlist_scan_usage(p_user);
  SELECT balance INTO v_credits FROM public.clearlist_scan_credits WHERE user_id = p_user FOR UPDATE;
  v_credits := COALESCE(v_credits, 0);

  IF v_usage.recent_failures >= 20 THEN
    v_source := NULL;
  ELSIF v_usage.free_remaining > 0 THEN
    v_source := 'free';
  ELSIF v_credits > 0 THEN
    UPDATE public.clearlist_scan_credits SET balance = balance - 1, updated_at = now()
    WHERE user_id = p_user RETURNING balance INTO v_credits;
    v_source := 'credit';
  END IF;

  IF v_source IS NULL THEN
    RETURN json_build_object('allowed', false,
      'reason', CASE WHEN v_usage.recent_failures >= 20 THEN 'attempts' ELSE 'scan_limit' END,
      'reservation_id', NULL, 'source', NULL, 'free_remaining', v_usage.free_remaining,
      'free_per_month', v_usage.free_per_month, 'credits', v_credits, 'used', v_usage.scans_used,
      'resets_at', v_usage.resets_at);
  END IF;

  INSERT INTO public.clearlist_api_usage (user_id, endpoint, success, error_code, scan_source)
  VALUES (p_user, 'parse-receipt', true, 'PENDING', v_source) RETURNING id INTO v_id;
  RETURN json_build_object('allowed', true, 'reason', NULL, 'reservation_id', v_id, 'source', v_source,
    'free_remaining', v_usage.free_remaining - CASE WHEN v_source = 'free' THEN 1 ELSE 0 END,
    'free_per_month', v_usage.free_per_month, 'credits', v_credits, 'used', v_usage.scans_used + 1,
    'resets_at', v_usage.resets_at);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_reserve_receipt_scan(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_reserve_receipt_scan(uuid) TO service_role;

-- Records the outcome of a PENDING reservation exactly once. A failure frees
-- the free slot (only successful scans count) or puts the credit back; a
-- repeated or late call changes nothing and refunds nothing.
CREATE FUNCTION public.clearlist_finish_receipt_scan(p_reservation uuid, p_user uuid, p_success boolean,
  p_error_code text DEFAULT NULL, p_model text DEFAULT NULL, p_input_tokens integer DEFAULT NULL,
  p_output_tokens integer DEFAULT NULL, p_latency_ms integer DEFAULT NULL)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_source text;
BEGIN
  IF p_reservation IS NULL OR p_user IS NULL OR p_success IS NULL THEN
    RAISE EXCEPTION 'Invalid scan outcome' USING ERRCODE = '22023';
  END IF;
  SELECT scan_source INTO v_source FROM public.clearlist_api_usage
  WHERE id = p_reservation AND user_id = p_user AND endpoint = 'parse-receipt' AND error_code = 'PENDING'
  FOR UPDATE;
  IF NOT FOUND THEN
    RETURN json_build_object('finalized', false, 'refunded', NULL);
  END IF;
  UPDATE public.clearlist_api_usage SET
    success = p_success,
    error_code = CASE WHEN p_success THEN NULL ELSE left(COALESCE(NULLIF(p_error_code, ''), 'FAILED'), 40) END,
    model = left(p_model, 100),
    input_tokens = greatest(p_input_tokens, 0),
    output_tokens = greatest(p_output_tokens, 0),
    latency_ms = greatest(p_latency_ms, 0)
  WHERE id = p_reservation;
  IF p_success THEN
    RETURN json_build_object('finalized', true, 'refunded', NULL);
  END IF;
  IF v_source = 'credit' THEN
    UPDATE public.clearlist_scan_credits SET balance = balance + 1, updated_at = now() WHERE user_id = p_user;
  END IF;
  RETURN json_build_object('finalized', true, 'refunded', COALESCE(v_source, 'free'));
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
  v_credits integer;
BEGIN
  IF v_uid IS NULL THEN
    RAISE EXCEPTION 'NOT_AUTHENTICATED' USING ERRCODE = '42501';
  END IF;
  IF NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501';
  END IF;
  SELECT * INTO v_usage FROM public.clearlist_scan_usage(v_uid);
  SELECT balance INTO v_credits FROM public.clearlist_scan_credits WHERE user_id = v_uid;
  RETURN json_build_object(
    'freeScansRemaining', v_usage.free_remaining,
    'freeScansPerMonth', v_usage.free_per_month,
    -- A credit held by an abandoned run is returned on the next reservation.
    'scanCredits', COALESCE(v_credits, 0) + v_usage.stale_credit_holds,
    'resetsAt', v_usage.resets_at);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_scan_balance() FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_scan_balance() TO authenticated;

-- ── Grant (service role: redeem-scan-pack, after App Store verification) ────

-- Idempotent on the transaction id. The caller has already checked the
-- signed transaction (bundle, type, revocation, appAccountToken == p_user);
-- this validates the product against the catalog and records the grant.
CREATE FUNCTION public.clearlist_grant_scan_credits(p_user uuid, p_transaction_id text,
  p_product_id text, p_environment text)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_credits integer;
  v_owner uuid;
  v_balance integer;
  v_recorded text;
BEGIN
  IF p_user IS NULL OR p_transaction_id IS NULL OR p_transaction_id !~ '^[0-9]{1,32}$'
    OR p_environment IS NULL OR p_environment NOT IN ('Production', 'Sandbox') THEN
    RAISE EXCEPTION 'Invalid scan credit grant' USING ERRCODE = '22023';
  END IF;
  IF NOT public.clearlist_user_active(p_user) THEN
    RETURN json_build_object('ok', false, 'error', 'account_unavailable');
  END IF;
  SELECT credits INTO v_credits FROM public.clearlist_scan_products WHERE product_id = p_product_id;
  IF NOT FOUND THEN
    RETURN json_build_object('ok', false, 'error', 'unknown_product');
  END IF;

  -- A concurrent redemption of the same transaction waits on the primary key
  -- and then takes the already-redeemed branch.
  INSERT INTO public.clearlist_scan_redemptions (transaction_id, user_id, product_id, credits, environment)
  VALUES (p_transaction_id, p_user, p_product_id, v_credits, p_environment)
  ON CONFLICT (transaction_id) DO NOTHING
  RETURNING transaction_id INTO v_recorded;

  IF v_recorded IS NULL THEN
    SELECT user_id INTO v_owner FROM public.clearlist_scan_redemptions WHERE transaction_id = p_transaction_id;
    IF v_owner IS DISTINCT FROM p_user THEN
      RETURN json_build_object('ok', false, 'error', 'other_account');
    END IF;
    SELECT balance INTO v_balance FROM public.clearlist_scan_credits WHERE user_id = p_user;
    RETURN json_build_object('ok', true, 'credits_added', 0, 'balance', COALESCE(v_balance, 0),
      'already_redeemed', true);
  END IF;

  INSERT INTO public.clearlist_scan_credits (user_id, balance) VALUES (p_user, v_credits)
  ON CONFLICT (user_id) DO UPDATE
    SET balance = public.clearlist_scan_credits.balance + EXCLUDED.balance, updated_at = now()
  RETURNING balance INTO v_balance;
  RETURN json_build_object('ok', true, 'credits_added', v_credits, 'balance', v_balance,
    'already_redeemed', false);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_grant_scan_credits(uuid, text, text, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_grant_scan_credits(uuid, text, text, text) TO service_role;

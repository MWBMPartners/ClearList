-- The AI ledger for more than the inbox (docs/clearlist-v2/ARCHITECTURE.md A7, SECURITY_PRIVACY.md; plan step P3-3).
--
-- NOT APPLIED to any database. A merged migration is never edited; a fix goes in a later one.
-- Needs 20261218100100_inbox_queue_ledger (the ledger) and 20261220100000_live_activities (the account export).
--
-- The ledger bounded one feature, the inbox. This lets a second one, 'assistant' (Ask ClearList), reserve, call and
-- settle through the same functions, under the same worst-case holds, breaker and global caps, plus its own limits:
-- tasks and money a month per person, money a day in all, tasks at once, tasks a minute and calls per task.
--
-- Nothing new can spend anything when this is applied. The assistant needs all of: the flag 'purpose:assistant' (absent,
-- so off; inbox_set_flag creates it), the person's own consent (clearlist_ai_set_consent), and limits above 0 in
-- clearlist_ai_feature_limits (all 0 here). The owner sets the limits.
--
-- The inbox is as it was: no tier, cap, price or allowance moves. Its month counts only its own tasks, as it does today
-- when no other feature has any. The two features do share the product-wide daily and monthly caps and the breaker, so one
-- that spends leaves less for the other: that is what the caps are for.

-- ── The ledger's rows name their feature ────────────────────────────────────

ALTER TABLE public.clearlist_ai_tasks DROP CONSTRAINT clearlist_ai_tasks_feature_values;
ALTER TABLE public.clearlist_ai_tasks ADD CONSTRAINT clearlist_ai_tasks_feature_values CHECK (feature IN ('inbox', 'assistant'));
-- inbox_submit_core counts a person's 'failed' and 'dead' tasks of the day against their captures: those two reasons
-- stay the inbox's own, so a failed question never blocks a capture.
ALTER TABLE public.clearlist_ai_tasks ADD CONSTRAINT clearlist_ai_tasks_inbox_reasons
  CHECK (feature = 'inbox' OR release_reason IS NULL OR release_reason NOT IN ('failed', 'dead'));

-- Kept on the call too: a call outlives its task when the account is deleted.
ALTER TABLE public.clearlist_ai_spend ADD COLUMN feature text NOT NULL DEFAULT 'inbox'
  CONSTRAINT clearlist_ai_spend_feature_values CHECK (feature IN ('inbox', 'assistant'));

-- ── A feature's limits (operator) ───────────────────────────────────────────

-- What one person may use of a feature, and the most it may spend in a UTC day for everyone. Every limit starts at 0,
-- which refuses. The worst month (every task at its ceiling) fits under the person's monthly cap. consent_version is the
-- wording a person must have agreed to: raising it asks everyone again. Changed by the operator with SQL.
CREATE TABLE public.clearlist_ai_feature_limits (
  feature text PRIMARY KEY CONSTRAINT clearlist_ai_feature_limits_feature_values CHECK (feature IN ('assistant')),
  monthly_tasks integer NOT NULL DEFAULT 0 CONSTRAINT clearlist_ai_feature_limits_monthly_tasks_range CHECK (monthly_tasks BETWEEN 0 AND 10000),
  task_ceiling_pence numeric(8, 4) NOT NULL DEFAULT 0 CONSTRAINT clearlist_ai_feature_limits_task_ceiling_range CHECK (task_ceiling_pence BETWEEN 0 AND 100),
  monthly_spend_cap_pence numeric(10, 4) NOT NULL DEFAULT 0 CONSTRAINT clearlist_ai_feature_limits_spend_cap_range CHECK (monthly_spend_cap_pence BETWEEN 0 AND 100000),
  daily_cap_pence integer NOT NULL DEFAULT 0 CONSTRAINT clearlist_ai_feature_limits_daily_cap_range CHECK (daily_cap_pence >= 0),
  max_concurrent integer NOT NULL DEFAULT 0 CONSTRAINT clearlist_ai_feature_limits_max_concurrent_range CHECK (max_concurrent BETWEEN 0 AND 20),
  tasks_per_minute integer NOT NULL DEFAULT 0 CONSTRAINT clearlist_ai_feature_limits_tasks_per_minute_range CHECK (tasks_per_minute BETWEEN 0 AND 100),
  calls_per_task integer NOT NULL DEFAULT 0 CONSTRAINT clearlist_ai_feature_limits_calls_per_task_range CHECK (calls_per_task BETWEEN 0 AND 10),
  consent_version integer NOT NULL DEFAULT 1 CONSTRAINT clearlist_ai_feature_limits_consent_version_range CHECK (consent_version >= 1),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT clearlist_ai_feature_limits_worst_case CHECK (monthly_tasks * task_ceiling_pence <= monthly_spend_cap_pence)
);
INSERT INTO public.clearlist_ai_feature_limits (feature) VALUES ('assistant');
CREATE TRIGGER clearlist_ai_feature_limits_updated_at BEFORE UPDATE ON public.clearlist_ai_feature_limits
  FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

-- ── Consent, per feature ────────────────────────────────────────────────────

-- A person's agreement to one feature's use of the AI provider, for the wording of that version. Agreeing to the inbox's
-- never counts here. It goes with the account.
CREATE TABLE public.clearlist_ai_consents (
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  feature text NOT NULL CONSTRAINT clearlist_ai_consents_feature_values CHECK (feature IN ('assistant')),
  version integer NOT NULL CONSTRAINT clearlist_ai_consents_version_range CHECK (version >= 1),
  granted_at timestamptz NOT NULL DEFAULT now(),
  revoked_at timestamptz,
  PRIMARY KEY (user_id, feature)
);

-- ── Row-level security and grants ───────────────────────────────────────────

-- As 20261218100100: take back Supabase's default grants, then the service role only. No client reads or writes either.
DO $$ DECLARE tab text; BEGIN
  FOREACH tab IN ARRAY ARRAY['clearlist_ai_feature_limits', 'clearlist_ai_consents'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', tab);
    EXECUTE format('REVOKE ALL ON TABLE public.%I FROM PUBLIC, anon, authenticated, service_role', tab);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO service_role', tab);
    EXECUTE format('CREATE POLICY "clearlist: active account" ON public.%I AS RESTRICTIVE FOR ALL TO authenticated '
      'USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()))', tab);
  END LOOP;
END $$;

-- ── Functions ───────────────────────────────────────────────────────────────

-- Records p_user's agreement to feature p_feature at p_version, or takes it back (p_version null). Only the version now in
-- force can be agreed to. Returns {feature, version, consented}. For the function that asks, with the verified user.
CREATE FUNCTION public.clearlist_ai_set_consent(p_user uuid, p_feature text, p_version integer)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_version integer;
BEGIN
  SELECT l.consent_version INTO v_version FROM public.clearlist_ai_feature_limits l WHERE l.feature = p_feature;
  IF p_user IS NULL OR v_version IS NULL OR p_version <> v_version THEN
    RAISE EXCEPTION 'Invalid AI consent' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF NOT public.clearlist_user_active(p_user) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_version IS NULL THEN
    UPDATE public.clearlist_ai_consents c SET revoked_at = now() WHERE c.user_id = p_user AND c.feature = p_feature AND c.revoked_at IS NULL;
  ELSE
    INSERT INTO public.clearlist_ai_consents AS c (user_id, feature, version) VALUES (p_user, p_feature, p_version)
    ON CONFLICT (user_id, feature) DO UPDATE SET version = excluded.version, granted_at = now(), revoked_at = NULL
      WHERE c.version <> excluded.version OR c.revoked_at IS NOT NULL;
  END IF;
  RETURN jsonb_build_object('feature', p_feature, 'version', v_version, 'consented', p_version IS NOT NULL);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_ai_set_consent(uuid, text, integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_ai_set_consent(uuid, text, integer) TO service_role;

-- Whether p_user's agreement to p_feature is live, at the version now in force. Internal.
CREATE FUNCTION public.clearlist_ai_feature_consent_ok(p_user uuid, p_feature text)
RETURNS boolean
LANGUAGE sql STABLE SET search_path = '' AS $$
  SELECT EXISTS (
    SELECT 1 FROM public.clearlist_ai_consents c JOIN public.clearlist_ai_feature_limits l ON l.feature = c.feature AND l.consent_version = c.version
    WHERE c.user_id = p_user AND c.feature = p_feature AND c.revoked_at IS NULL);
$$;

-- How long a feature's task may stay open. A server that stops part way leaves one: after this it takes no more calls and
-- the person's next reservation releases it. What its calls may have cost stays held.
CREATE FUNCTION public.clearlist_ai_feature_lease()
RETURNS interval
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$ SELECT interval '10 minutes' $$;

-- clearlist_ai_reserve for a feature other than the inbox: one instant task for unit p_unit_ref of p_user. Internal.
-- Returns what clearlist_ai_reserve does, plus 'state' for a unit found again ('reserved': it is running; 'settled': it was
-- answered; neither may call a model again) and 'retry_after_s' for a passing refusal. Reasons, in the order checked:
-- 'purpose_disabled' (the flag 'purpose:<feature>'), 'consent_required', 'breaker_open', 'quota_exhausted' (no task left
-- this month), 'spend_cap' (no room for a whole task under the month's money), 'busy' (tasks at once), 'rate_limited'
-- (tasks in the last minute, failed ones included).
CREATE FUNCTION public.clearlist_ai_reserve_feature(p_user uuid, p_feature text, p_unit_ref text, p_lane text)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SET search_path = '' AS $$
DECLARE
  v_task public.clearlist_ai_tasks%ROWTYPE;
  v_limits public.clearlist_ai_feature_limits%ROWTYPE;
  v_month date := date_trunc('month', now() AT TIME ZONE 'UTC')::date;
  v_ceiling bigint;
  v_reason text;
  v_retry integer;
  u record;
BEGIN
  SELECT * INTO v_limits FROM public.clearlist_ai_feature_limits l WHERE l.feature = p_feature;
  IF p_user IS NULL OR v_limits.feature IS NULL OR p_unit_ref IS NULL OR p_unit_ref !~ '^[A-Za-z0-9._:-]{1,100}$' OR p_lane IS DISTINCT FROM 'instant' THEN
    RAISE EXCEPTION 'Invalid AI task reservation' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF NOT public.clearlist_user_active(p_user) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  -- The inbox's lock: one account's reservations run one at a time, so two at once can't both take the last place.
  PERFORM pg_advisory_xact_lock(hashtextextended('clearlist-ai-tasks:' || p_user::text, 0));
  UPDATE public.clearlist_ai_tasks t SET state = 'released', release_reason = 'orphaned', ended_at = now()
  WHERE t.user_id = p_user AND t.feature = p_feature AND t.state = 'reserved' AND t.reserved_at < now() - public.clearlist_ai_feature_lease();
  SELECT * INTO v_task FROM public.clearlist_ai_tasks t WHERE t.feature = p_feature AND t.unit_ref = p_unit_ref FOR UPDATE;
  IF v_task.id IS NOT NULL AND v_task.user_id <> p_user THEN
    RAISE EXCEPTION 'Invalid AI task reservation' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF v_task.id IS NOT NULL AND v_task.state <> 'released' THEN
    RETURN jsonb_build_object('reserved', true, 'existing', true, 'task_id', v_task.id, 'lane', v_task.lane, 'fallback', false,
      'tier', v_task.tier, 'reason', NULL, 'state', v_task.state);
  END IF;

  v_ceiling := public.clearlist_ai_pence_micro_usd(v_limits.task_ceiling_pence);
  SELECT count(*) FILTER (WHERE t.state <> 'released' AND t.period_month = v_month) AS used,
    count(*) FILTER (WHERE t.state = 'reserved') AS running,
    count(*) FILTER (WHERE t.reserved_at > now() - interval '1 minute') AS recent,
    COALESCE(sum(CASE WHEN t.state = 'reserved' THEN greatest(t.ceiling_micro_usd, t.cost_micro_usd) ELSE t.cost_micro_usd END)
      FILTER (WHERE t.period_month = v_month), 0)::bigint AS committed
  INTO u FROM public.clearlist_ai_tasks t WHERE t.user_id = p_user AND t.feature = p_feature AND t.period_month >= v_month - interval '1 month';
  IF NOT public.inbox_flag_on('purpose:' || p_feature, p_user) THEN
    v_reason := 'purpose_disabled';
  ELSIF NOT public.clearlist_ai_feature_consent_ok(p_user, p_feature) THEN
    v_reason := 'consent_required';
  ELSIF (SELECT o.breaker_open FROM public.clearlist_inbox_ops o WHERE o.id) IS NOT FALSE THEN
    v_reason := 'breaker_open';
  ELSIF u.used >= v_limits.monthly_tasks THEN
    v_reason := 'quota_exhausted';
  ELSIF v_ceiling <= 0 OR u.committed + v_ceiling > public.clearlist_ai_pence_micro_usd(v_limits.monthly_spend_cap_pence) THEN
    v_reason := 'spend_cap';
  ELSIF u.running >= v_limits.max_concurrent THEN
    v_reason := 'busy';
    v_retry := 5;
  ELSIF u.recent >= v_limits.tasks_per_minute THEN
    v_reason := 'rate_limited';
    v_retry := 60;
  END IF;
  IF v_reason IS NOT NULL THEN
    RETURN jsonb_build_object('reserved', false, 'existing', false, 'task_id', NULL, 'lane', NULL, 'reason', v_reason,
      'resets_at', public.clearlist_utc_z((v_month + interval '1 month') AT TIME ZONE 'UTC'), 'retry_after_s', v_retry);
  END IF;

  IF v_task.id IS NOT NULL THEN
    UPDATE public.clearlist_ai_tasks t SET state = 'reserved', tier = public.clearlist_plan_tier(p_user), period_month = v_month,
      ceiling_micro_usd = v_ceiling, release_reason = NULL, reserved_at = now(), ended_at = NULL
    WHERE t.id = v_task.id RETURNING * INTO v_task;
  ELSE
    INSERT INTO public.clearlist_ai_tasks (user_id, feature, unit_ref, tier, lane, period_month, ceiling_micro_usd)
    VALUES (p_user, p_feature, p_unit_ref, public.clearlist_plan_tier(p_user), 'instant', v_month, v_ceiling)
    RETURNING * INTO v_task;
  END IF;
  RETURN jsonb_build_object('reserved', true, 'existing', false, 'task_id', v_task.id, 'lane', v_task.lane, 'fallback', false,
    'tier', v_task.tier, 'reason', NULL, 'state', v_task.state);
END;
$$;

-- Why feature task p_task may not start a call of p_mode costing at most p_max_cost_micro_usd, or null: the checks of
-- clearlist_ai_call_begin that are a feature's own, made again before every call, so a switch turned off, a consent taken
-- back or a stopped server's old task ends it. The breaker, the task's ceiling and the global caps follow there. Internal:
-- the caller holds the spend lock.
CREATE FUNCTION public.clearlist_ai_feature_refusal(p_task public.clearlist_ai_tasks, p_mode text, p_max_cost_micro_usd bigint)
RETURNS text
LANGUAGE plpgsql STABLE SET search_path = '' AS $$
DECLARE
  v_limits public.clearlist_ai_feature_limits%ROWTYPE;
BEGIN
  SELECT * INTO v_limits FROM public.clearlist_ai_feature_limits l WHERE l.feature = p_task.feature;
  IF v_limits.feature IS NULL OR p_mode <> 'standard' OR NOT public.inbox_flag_on('purpose:' || p_task.feature, p_task.user_id) THEN
    RETURN 'purpose_disabled';
  ELSIF p_task.reserved_at < now() - public.clearlist_ai_feature_lease() THEN
    RETURN 'task_not_reserved';
  ELSIF NOT public.clearlist_ai_feature_consent_ok(p_task.user_id, p_task.feature) THEN
    RETURN 'consent_required';
  ELSIF (SELECT count(*) FROM public.clearlist_ai_spend s WHERE s.task_id = p_task.id) >= v_limits.calls_per_task THEN
    RETURN 'call_limit';
  ELSIF (SELECT COALESCE(sum(CASE WHEN s.state = 'pending' THEN greatest(s.max_cost_micro_usd, s.cost_micro_usd) ELSE s.cost_micro_usd END), 0)
         FROM public.clearlist_ai_spend s WHERE s.feature = p_task.feature AND s.at >= date_trunc('day', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC')
        + p_max_cost_micro_usd > public.clearlist_ai_pence_micro_usd(v_limits.daily_cap_pence) THEN
    RETURN 'feature_daily_cap';
  END IF;
  RETURN NULL;
END;
$$;

DO $$ DECLARE fn text; BEGIN
  FOREACH fn IN ARRAY ARRAY['clearlist_ai_feature_consent_ok(uuid, text)', 'clearlist_ai_feature_lease()',
    'clearlist_ai_reserve_feature(uuid, text, text, text)', 'clearlist_ai_feature_refusal(public.clearlist_ai_tasks, text, bigint)'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%s FROM PUBLIC, anon, authenticated, service_role', fn);
  END LOOP;
END $$;

-- ── The ledger's own functions, replaced ────────────────────────────────────

-- 20261218100100's, unchanged but for counting the inbox's own tasks only (until now there were no others).
CREATE OR REPLACE FUNCTION public.clearlist_ai_usage(p_user uuid)
RETURNS TABLE (tier text, period_month date, resets_at timestamptz, monthly_tasks integer, instant_tasks integer, overnight_tasks integer,
  used integer, instant_used integer, overnight_used integer, committed_micro_usd bigint,
  instant_ceiling_micro_usd bigint, overnight_ceiling_micro_usd bigint, spend_cap_micro_usd bigint)
LANGUAGE sql STABLE SET search_path = '' AS $$
  WITH m AS (
    SELECT date_trunc('month', now() AT TIME ZONE 'UTC')::date AS month
  ), t AS (
    SELECT pt.* FROM public.clearlist_plan_tiers pt WHERE pt.tier = public.clearlist_plan_tier(p_user)
  ), k AS (
    SELECT count(*) FILTER (WHERE a.state <> 'released')::integer AS used,
      count(*) FILTER (WHERE a.state <> 'released' AND a.lane = 'instant')::integer AS instant_used,
      count(*) FILTER (WHERE a.state <> 'released' AND a.lane = 'overnight')::integer AS overnight_used,
      COALESCE(sum(CASE WHEN a.state = 'reserved' THEN greatest(a.ceiling_micro_usd, a.cost_micro_usd) ELSE a.cost_micro_usd END), 0)::bigint AS committed
    FROM m LEFT JOIN public.clearlist_ai_tasks a ON a.user_id = p_user AND a.period_month = m.month AND a.feature = 'inbox'
  )
  SELECT t.tier, m.month, (m.month + interval '1 month') AT TIME ZONE 'UTC', t.monthly_tasks, t.instant_tasks, t.overnight_tasks,
    k.used, k.instant_used, k.overnight_used, k.committed,
    public.clearlist_ai_pence_micro_usd(t.task_ceiling_pence), public.clearlist_ai_pence_micro_usd(t.overnight_ceiling_pence),
    public.clearlist_ai_pence_micro_usd(t.monthly_spend_cap_pence)
  FROM m, t, k;
$$;

-- 20261218100100's, unchanged for the inbox: a known other feature goes to clearlist_ai_reserve_feature first. An unknown
-- one is still 22023 invalid_request.
CREATE OR REPLACE FUNCTION public.clearlist_ai_reserve(p_user uuid, p_feature text, p_unit_ref text, p_lane text DEFAULT 'instant')
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_task public.clearlist_ai_tasks%ROWTYPE;
  u record;
  v_lane text;
  v_chosen text;
  v_ceiling bigint;
  v_any_left boolean := false;
  v_order text[] := CASE p_lane WHEN 'overnight' THEN ARRAY['overnight', 'instant'] ELSE ARRAY['instant', 'overnight'] END;
BEGIN
  IF p_feature = 'assistant' THEN
    RETURN public.clearlist_ai_reserve_feature(p_user, p_feature, p_unit_ref, p_lane);
  END IF;
  IF p_user IS NULL OR p_feature IS DISTINCT FROM 'inbox' OR p_unit_ref IS NULL OR p_unit_ref !~ '^[A-Za-z0-9._:-]{1,100}$'
     OR p_lane IS NULL OR p_lane NOT IN ('instant', 'overnight') THEN
    RAISE EXCEPTION 'Invalid AI task reservation' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF NOT public.clearlist_user_active(p_user) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended('clearlist-ai-tasks:' || p_user::text, 0));
  SELECT * INTO v_task FROM public.clearlist_ai_tasks t WHERE t.feature = p_feature AND t.unit_ref = p_unit_ref FOR UPDATE;
  IF v_task.id IS NOT NULL AND v_task.user_id <> p_user THEN
    RAISE EXCEPTION 'Invalid AI task reservation' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF v_task.id IS NOT NULL AND v_task.state <> 'released' THEN
    RETURN jsonb_build_object('reserved', true, 'existing', true, 'task_id', v_task.id, 'lane', v_task.lane, 'fallback', false,
      'tier', v_task.tier, 'reason', NULL);
  END IF;

  SELECT * INTO u FROM public.clearlist_ai_usage(p_user);
  FOREACH v_lane IN ARRAY v_order LOOP
    IF u.used < u.monthly_tasks
       AND (CASE v_lane WHEN 'instant' THEN u.instant_used < u.instant_tasks ELSE u.overnight_used < u.overnight_tasks END) THEN
      v_any_left := true;
      v_ceiling := CASE v_lane WHEN 'instant' THEN u.instant_ceiling_micro_usd ELSE u.overnight_ceiling_micro_usd END;
      IF u.committed_micro_usd + v_ceiling <= u.spend_cap_micro_usd THEN
        v_chosen := v_lane;
        EXIT;
      END IF;
    END IF;
  END LOOP;
  IF v_chosen IS NULL THEN
    RETURN jsonb_build_object('reserved', false, 'existing', false, 'task_id', NULL, 'lane', NULL,
      'reason', CASE WHEN v_any_left THEN 'spend_cap' ELSE 'quota_exhausted' END, 'resets_at', public.clearlist_utc_z(u.resets_at));
  END IF;

  IF v_task.id IS NOT NULL THEN
    UPDATE public.clearlist_ai_tasks t SET state = 'reserved', tier = u.tier, lane = v_chosen, period_month = u.period_month,
      ceiling_micro_usd = v_ceiling, release_reason = NULL, reserved_at = now(), ended_at = NULL
    WHERE t.id = v_task.id;
  ELSE
    INSERT INTO public.clearlist_ai_tasks (user_id, feature, unit_ref, tier, lane, period_month, ceiling_micro_usd)
    VALUES (p_user, p_feature, p_unit_ref, u.tier, v_chosen, u.period_month, v_ceiling)
    RETURNING * INTO v_task;
  END IF;
  RETURN jsonb_build_object('reserved', true, 'existing', false, 'task_id', v_task.id, 'lane', v_chosen, 'fallback', v_chosen <> p_lane,
    'tier', u.tier, 'reason', NULL);
END;
$$;

-- 20261218100100's, unchanged for the inbox. Another feature's task passes clearlist_ai_feature_refusal where the inbox's
-- flag and consent are checked ('purpose_disabled', 'task_not_reserved', 'consent_required', 'call_limit',
-- 'feature_daily_cap'), then the same breaker, ceiling and global caps. The call's row names the feature.
CREATE OR REPLACE FUNCTION public.clearlist_ai_call_begin(p_task uuid, p_model text, p_mode text, p_max_cost_micro_usd bigint)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_task public.clearlist_ai_tasks%ROWTYPE;
  v_ops public.clearlist_inbox_ops%ROWTYPE;
  v_reason text;
  v_spend bigint;
BEGIN
  IF p_task IS NULL OR p_model IS NULL OR p_model !~ '^[a-z0-9][a-z0-9.-]{0,63}$' OR p_mode IS NULL OR p_mode NOT IN ('standard', 'batch')
     OR p_max_cost_micro_usd IS NULL OR p_max_cost_micro_usd NOT BETWEEN 1 AND 10000000 THEN
    RAISE EXCEPTION 'Invalid AI call' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended('clearlist-ai-spend', 0));
  SELECT * INTO v_task FROM public.clearlist_ai_tasks t WHERE t.id = p_task FOR UPDATE;
  SELECT * INTO v_ops FROM public.clearlist_inbox_ops o WHERE o.id;
  IF v_task.id IS NULL OR v_task.state <> 'reserved' THEN
    v_reason := 'task_not_reserved';
  ELSIF NOT public.clearlist_user_active(v_task.user_id) THEN
    v_reason := 'account_unavailable';
  ELSIF v_task.feature = 'inbox' AND NOT public.inbox_flag_on('ai', v_task.user_id) THEN
    v_reason := 'ai_disabled';
  ELSIF v_task.feature = 'inbox' AND NOT public.inbox_consent_ok(v_task.user_id) THEN
    v_reason := 'consent_required';
  ELSIF v_task.feature <> 'inbox' THEN
    v_reason := public.clearlist_ai_feature_refusal(v_task, p_mode, p_max_cost_micro_usd);
  END IF;
  IF v_reason IS NOT NULL THEN
    NULL;
  ELSIF v_ops.breaker_open THEN
    v_reason := 'breaker_open';
  ELSIF v_task.cost_micro_usd + p_max_cost_micro_usd > v_task.ceiling_micro_usd THEN
    v_reason := 'task_ceiling';
  ELSIF public.clearlist_ai_spent_since(date_trunc('day', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC') + p_max_cost_micro_usd
        > public.clearlist_ai_pence_micro_usd(v_ops.global_daily_cap_pence) THEN
    v_reason := 'global_daily_cap';
  ELSIF public.clearlist_ai_spent_since(date_trunc('month', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC') + p_max_cost_micro_usd
        > public.clearlist_ai_pence_micro_usd(v_ops.global_monthly_cap_pence) THEN
    v_reason := 'global_monthly_cap';
  END IF;
  IF v_reason IS NOT NULL THEN
    RETURN jsonb_build_object('allowed', false, 'spend_id', NULL, 'reason', v_reason,
      'remaining_micro_usd', CASE WHEN v_task.state = 'reserved' THEN greatest(v_task.ceiling_micro_usd - v_task.cost_micro_usd, 0) ELSE 0 END);
  END IF;
  INSERT INTO public.clearlist_ai_spend (user_id, task_id, feature, model, mode, max_cost_micro_usd)
  VALUES (v_task.user_id, v_task.id, v_task.feature, p_model, p_mode, p_max_cost_micro_usd) RETURNING id INTO v_spend;
  UPDATE public.clearlist_ai_tasks t SET cost_micro_usd = t.cost_micro_usd + p_max_cost_micro_usd WHERE t.id = v_task.id;
  RETURN jsonb_build_object('allowed', true, 'spend_id', v_spend, 'reason', NULL,
    'remaining_micro_usd', v_task.ceiling_micro_usd - v_task.cost_micro_usd - p_max_cost_micro_usd);
END;
$$;

-- ── The account export ──────────────────────────────────────────────────────

-- One more section, ai_consents. The function is edited where it stands rather than written out again, so a change another
-- migration made to it is kept. A missing anchor stops the migration.
DO $$
DECLARE
  v_def text := pg_get_functiondef('public.clearlist_account_export(text, integer)'::regprocedure);
  v_anchor text := $a$    ['ai_spend', 'public.clearlist_ai_spend x', 'x.id::text', 'to_jsonb(x)', 'x.user_id = $1'],$a$;
BEGIN
  IF (length(v_def) - length(replace(v_def, v_anchor, ''))) <> length(v_anchor) THEN
    RAISE EXCEPTION 'clearlist_account_export has changed: add the ai_consents section by hand';
  END IF;
  EXECUTE replace(v_def, v_anchor, v_anchor || E'\n' || $a$    ['ai_consents', 'public.clearlist_ai_consents x', 'x.feature', 'to_jsonb(x)', 'x.user_id = $1'],$a$);
END $$;

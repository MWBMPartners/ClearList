-- Smart Inbox, Part 1: the job queue, the AI task ledger, plan tiers and
-- tester grants, the money caps and the submit core (docs/universal-inbox/
-- PLAN.md §0 decisions 1, 2, 3, 8 and 9, §2, §3 and §5; batch S1-02).
--
-- NOT APPLIED to any database. Until the inbox ships, a fix goes in a later
-- migration (PLAN.md §10); this file is never edited once merged.
-- Needs 20261218100000_inbox_core.
--
-- What it adds:
-- - the queue (decision 1): inbox_jobs, leased with FOR UPDATE SKIP LOCKED
--   under a fencing token, with attempts, backoff and a dead state, and
--   inbox_batches for the overnight lane; claim, complete, fail, defer and
--   the sweep, which pg_cron runs every minute;
-- - the worker kicks (decision 2): scheduled only where pg_net exists, and
--   then only doing anything once the operator has put the worker's URL and
--   secret in Vault (BLOCKERS.md B6 item 4);
-- - the plan tiers (Free 4 tasks; Pro 40, 10 instant and 30 overnight) and
--   clearlist_plan_grants, the service-only tester grants (decision 9:
--   clearlist_profiles.tier, which users can write, is never read);
-- - the task ledger shared by every inbox channel (decision 8):
--   clearlist_ai_tasks (one row per unit of work: reserved, then settled or
--   released) and clearlist_ai_spend (one row per model call);
-- - reserve, settle and release, with the lane fallback, the per-task money
--   ceilings, the per-user monthly spend cap, and the global caps and
--   circuit breaker checked before every model call;
-- - inbox_submit_core, the trusted entry every channel reaches: idempotency,
--   hash dedupe, reservation and enqueue in one transaction;
-- - clearlist_ai_balance(), the signed-in user's meters: inbox tasks next to
--   the receipt scans and trip-ai generations, which it only reads.
--
-- Money (PLAN.md §5). Prices are in USD and the ledger counts micro-USD; the
-- caps are in pence, converted at clearlist_inbox_ops.usd_per_gbp (rounded
-- down, so a cap never grows in the conversion). A task reserves its lane's
-- ceiling (2.5p instant, 1.25p overnight, which is the same token budget at
-- the Batches API's half price). Before each model call the worker asks
-- clearlist_ai_call_begin with the call's most it can cost; the call is
-- refused unless it fits the task's ceiling, less what the task has already
-- spent (retries and escalations included), and the global daily and monthly
-- caps, and while the breaker is closed. A reservation needs the user's month
-- to have room for the lane's whole ceiling: every settled or released task
-- at what it spent, every open one at its ceiling. So what a user's calls
-- spend in a month can't pass their tier's cap, failed calls included. Pro's
-- worst month is 10 x 2.5p + 30 x 1.25p = 62.5p of tasks, under its 70p cap
-- (the rest is the allowance for failed calls); Free's is 4 x 2.5p = 10p
-- under 12p. A CHECK keeps every tier's worst month under its cap.
--
-- Holds. An import whose owner has no task left this month, or no money left
-- for one, is created as quota_held with last_error 'quota_exhausted' or
-- 'spend_cap' and retain_until = now() + quota_hold_days (D8, 45 days). It
-- has no task and no job. The sweep gives each owner's held imports, oldest
-- first, any task that frees up (the month resets, a reservation is
-- released, a grant starts), and ends holds past retain_until as failed
-- ('hold_expired').
--
-- Access (PLAN.md §2): RLS is on everywhere, with the restrictive "active
-- account" policy. Clients read the tiers, their own grants and their own
-- tasks, nothing else, and write nothing. Every function here is a SECURITY
-- DEFINER with an empty search_path, executable by service_role alone, except
-- clearlist_ai_balance (authenticated) and the internal helpers (nobody).
-- Refusals raise with HINT = the error code, as in 20261218100000.
--
-- Step A. Non-destructive: new tables, functions, indexes and cron jobs.
-- No existing row, policy, grant or function changes.

-- ── Indexes for the submit core and the sweep ──────────────────────────────

-- The per-account item limits (items an hour and a day).
CREATE INDEX inbox_imports_owner_created ON public.inbox_imports (owner_id, created_at);
-- Held imports, for the sweep.
CREATE INDEX inbox_imports_held ON public.inbox_imports (owner_id, created_at) WHERE status = 'quota_held';

-- ── Plan tiers ──────────────────────────────────────────────────────────────

-- What each tier may use a UTC calendar month. monthly_tasks caps the total;
-- instant_tasks and overnight_tasks cap each lane. task_ceiling_pence is the
-- most one instant task may cost (standard rates); overnight_ceiling_pence
-- the most one overnight task may (Batches API rates). The monthly spend cap
-- bounds everything the user's calls cost, failed ones included. Changed by
-- the operator with SQL, within the worst-case CHECK.
CREATE TABLE public.clearlist_plan_tiers (
  tier text PRIMARY KEY CONSTRAINT clearlist_plan_tiers_tier_format CHECK (tier ~ '^[a-z][a-z0-9_]{0,19}$'),
  monthly_tasks integer NOT NULL CONSTRAINT clearlist_plan_tiers_monthly_tasks_range CHECK (monthly_tasks BETWEEN 0 AND 10000),
  instant_tasks integer NOT NULL CONSTRAINT clearlist_plan_tiers_instant_tasks_range CHECK (instant_tasks BETWEEN 0 AND 10000),
  overnight_tasks integer NOT NULL CONSTRAINT clearlist_plan_tiers_overnight_tasks_range CHECK (overnight_tasks BETWEEN 0 AND 10000),
  task_ceiling_pence numeric(8, 4) NOT NULL CONSTRAINT clearlist_plan_tiers_task_ceiling_range CHECK (task_ceiling_pence > 0 AND task_ceiling_pence <= 100),
  overnight_ceiling_pence numeric(8, 4) NOT NULL CONSTRAINT clearlist_plan_tiers_overnight_ceiling_range
    CHECK (overnight_ceiling_pence > 0 AND overnight_ceiling_pence <= task_ceiling_pence),
  monthly_spend_cap_pence numeric(10, 4) NOT NULL CONSTRAINT clearlist_plan_tiers_spend_cap_range CHECK (monthly_spend_cap_pence BETWEEN 0 AND 100000),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT clearlist_plan_tiers_lanes CHECK (instant_tasks <= monthly_tasks AND overnight_tasks <= monthly_tasks),
  -- The worst month (every task at its lane's ceiling, as many as the lanes allow in the dearer instant lane)
  -- fits under the spend cap, so the cap is only ever reached through failed calls.
  CONSTRAINT clearlist_plan_tiers_worst_case CHECK (
    instant_tasks * task_ceiling_pence + least(overnight_tasks, monthly_tasks - instant_tasks) * overnight_ceiling_pence
      <= monthly_spend_cap_pence)
);
INSERT INTO public.clearlist_plan_tiers (tier, monthly_tasks, instant_tasks, overnight_tasks, task_ceiling_pence, overnight_ceiling_pence,
  monthly_spend_cap_pence)
VALUES ('free', 4, 4, 4, 2.5, 1.25, 12), ('pro', 40, 10, 30, 2.5, 1.25, 70);
CREATE TRIGGER clearlist_plan_tiers_updated_at BEFORE UPDATE ON public.clearlist_plan_tiers
  FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

-- ── Plan grants ─────────────────────────────────────────────────────────────

-- A tier given to one account by the operator (testers now; a store
-- entitlement may write here later). Live while starts_at <= now() <
-- expires_at (or no expiry) and not revoked; the best live grant wins, and an
-- account without one is Free. reason is a short code ('tester'); granted_by
-- names the operator. Service-only writes: the owner may only read theirs.
CREATE TABLE public.clearlist_plan_grants (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  tier text NOT NULL REFERENCES public.clearlist_plan_tiers(tier) CONSTRAINT clearlist_plan_grants_not_free CHECK (tier <> 'free'),
  reason text NOT NULL CONSTRAINT clearlist_plan_grants_reason_code CHECK (reason ~ '^[a-z][a-z0-9_]{0,39}$'),
  granted_by text NOT NULL CONSTRAINT clearlist_plan_grants_granted_by_text
    CHECK (char_length(granted_by) BETWEEN 1 AND 100 AND granted_by !~ '[\u0001-\u001f\u007f-\u009f]'),
  starts_at timestamptz NOT NULL DEFAULT now() CONSTRAINT clearlist_plan_grants_starts_at_finite CHECK (isfinite(starts_at)),
  expires_at timestamptz,
  revoked_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT clearlist_plan_grants_window CHECK (expires_at IS NULL OR expires_at > starts_at)
);
CREATE INDEX clearlist_plan_grants_user ON public.clearlist_plan_grants (user_id);

-- ── The task ledger ─────────────────────────────────────────────────────────

-- One unit of AI work: for the inbox, one import (unit_ref is its id), so a
-- replay or a retry finds the same row and never charges twice. reserved
-- holds the lane's ceiling against the user's month; settled charges a task
-- (an AI-processed result); released gives it back (no AI was needed, a
-- duplicate, a failure, dead-lettered), though what its calls cost still
-- counts against the month's money. period_month is the UTC month it counts
-- in. cost_micro_usd is what its calls cost (a call still running at its
-- maximum); ceiling_micro_usd the most they may.
CREATE TABLE public.clearlist_ai_tasks (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  feature text NOT NULL CONSTRAINT clearlist_ai_tasks_feature_values CHECK (feature IN ('inbox')),
  unit_ref text NOT NULL CONSTRAINT clearlist_ai_tasks_unit_ref_format CHECK (unit_ref ~ '^[A-Za-z0-9._:-]{1,100}$'),
  tier text NOT NULL CONSTRAINT clearlist_ai_tasks_tier_format CHECK (tier ~ '^[a-z][a-z0-9_]{0,19}$'),
  lane text NOT NULL CONSTRAINT clearlist_ai_tasks_lane_values CHECK (lane IN ('instant', 'overnight')),
  state text NOT NULL DEFAULT 'reserved' CONSTRAINT clearlist_ai_tasks_state_values CHECK (state IN ('reserved', 'settled', 'released')),
  period_month date NOT NULL CONSTRAINT clearlist_ai_tasks_period_month_first CHECK (extract(day FROM period_month) = 1),
  ceiling_micro_usd bigint NOT NULL CONSTRAINT clearlist_ai_tasks_ceiling_range CHECK (ceiling_micro_usd > 0),
  cost_micro_usd bigint NOT NULL DEFAULT 0 CONSTRAINT clearlist_ai_tasks_cost_range CHECK (cost_micro_usd >= 0),
  release_reason text CONSTRAINT clearlist_ai_tasks_release_reason_code CHECK (release_reason ~ '^[a-z][a-z0-9_]{0,39}$'),
  reserved_at timestamptz NOT NULL DEFAULT now(),
  ended_at timestamptz,
  CONSTRAINT clearlist_ai_tasks_unit UNIQUE (feature, unit_ref),
  CONSTRAINT clearlist_ai_tasks_ended CHECK ((state = 'reserved') = (ended_at IS NULL)),
  CONSTRAINT clearlist_ai_tasks_released CHECK ((state = 'released') = (release_reason IS NOT NULL))
);
CREATE INDEX clearlist_ai_tasks_user_month ON public.clearlist_ai_tasks (user_id, period_month);
CREATE INDEX clearlist_ai_tasks_reserved ON public.clearlist_ai_tasks (reserved_at) WHERE state = 'reserved';

-- One model call of a task: pending while it runs (its maximum is held
-- against the task and the global caps), done with what it cost. The account
-- is anonymised rather than deleted with it (no content is kept here), so an
-- account deleted mid-month still counts against the global caps.
CREATE TABLE public.clearlist_ai_spend (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  user_id uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  task_id uuid REFERENCES public.clearlist_ai_tasks(id) ON DELETE SET NULL,
  model text NOT NULL CONSTRAINT clearlist_ai_spend_model_format CHECK (model ~ '^[a-z0-9][a-z0-9.-]{0,63}$'),
  mode text NOT NULL CONSTRAINT clearlist_ai_spend_mode_values CHECK (mode IN ('standard', 'batch')),
  state text NOT NULL DEFAULT 'pending' CONSTRAINT clearlist_ai_spend_state_values CHECK (state IN ('pending', 'done')),
  max_cost_micro_usd bigint NOT NULL CONSTRAINT clearlist_ai_spend_max_cost_range CHECK (max_cost_micro_usd > 0),
  tokens_in integer NOT NULL DEFAULT 0 CONSTRAINT clearlist_ai_spend_tokens_in_range CHECK (tokens_in >= 0),
  tokens_out integer NOT NULL DEFAULT 0 CONSTRAINT clearlist_ai_spend_tokens_out_range CHECK (tokens_out >= 0),
  cache_read_tokens integer NOT NULL DEFAULT 0 CONSTRAINT clearlist_ai_spend_cache_read_range CHECK (cache_read_tokens >= 0),
  cache_write_tokens integer NOT NULL DEFAULT 0 CONSTRAINT clearlist_ai_spend_cache_write_range CHECK (cache_write_tokens >= 0),
  cost_micro_usd bigint NOT NULL DEFAULT 0 CONSTRAINT clearlist_ai_spend_cost_range CHECK (cost_micro_usd >= 0),
  at timestamptz NOT NULL DEFAULT now(),
  ended_at timestamptz,
  CONSTRAINT clearlist_ai_spend_ended CHECK ((state = 'done') = (ended_at IS NOT NULL))
);
CREATE INDEX clearlist_ai_spend_at ON public.clearlist_ai_spend (at);
CREATE INDEX clearlist_ai_spend_task ON public.clearlist_ai_spend (task_id) WHERE task_id IS NOT NULL;
CREATE INDEX clearlist_ai_spend_user ON public.clearlist_ai_spend (user_id) WHERE user_id IS NOT NULL;

-- ── The queue ───────────────────────────────────────────────────────────────

-- One unit of worker processing for an import (stage 'process': the whole
-- pipeline of PLAN.md §1). pending until run_after, then leased to one worker
-- until leased_until under lease_token, the fencing token every complete,
-- fail and defer must present; done, or dead after max_attempts. attempts
-- counts claims, so a worker that dies mid-job uses one too. A job goes with
-- its import (and so with its owner's account).
CREATE TABLE public.inbox_jobs (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  import_id uuid NOT NULL REFERENCES public.inbox_imports(id) ON DELETE CASCADE,
  task_id uuid REFERENCES public.clearlist_ai_tasks(id) ON DELETE SET NULL,
  stage text NOT NULL DEFAULT 'process' CONSTRAINT inbox_jobs_stage_values CHECK (stage IN ('process')),
  lane text NOT NULL CONSTRAINT inbox_jobs_lane_values CHECK (lane IN ('instant', 'overnight')),
  state text NOT NULL DEFAULT 'pending' CONSTRAINT inbox_jobs_state_values CHECK (state IN ('pending', 'leased', 'done', 'dead')),
  attempts integer NOT NULL DEFAULT 0 CONSTRAINT inbox_jobs_attempts_range CHECK (attempts BETWEEN 0 AND 100),
  max_attempts integer NOT NULL DEFAULT 5 CONSTRAINT inbox_jobs_max_attempts_range CHECK (max_attempts BETWEEN 1 AND 20),
  run_after timestamptz NOT NULL DEFAULT now(),
  lease_token uuid,
  leased_until timestamptz,
  last_error text CONSTRAINT inbox_jobs_last_error_code CHECK (last_error ~ '^[a-z][a-z0-9_.:-]{0,79}$'),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT inbox_jobs_lease CHECK ((state = 'leased') = (lease_token IS NOT NULL)
                                     AND (state = 'leased') = (leased_until IS NOT NULL))
);
-- At most one live job per import and stage, so nothing is processed twice at once.
CREATE UNIQUE INDEX inbox_jobs_live ON public.inbox_jobs (import_id, stage) WHERE state IN ('pending', 'leased');
CREATE INDEX inbox_jobs_import ON public.inbox_jobs (import_id);
CREATE INDEX inbox_jobs_ready ON public.inbox_jobs (lane, run_after) WHERE state = 'pending';
CREATE INDEX inbox_jobs_leases ON public.inbox_jobs (leased_until) WHERE state = 'leased';
CREATE INDEX inbox_jobs_task ON public.inbox_jobs (task_id) WHERE task_id IS NOT NULL;
CREATE TRIGGER inbox_jobs_updated_at BEFORE UPDATE ON public.inbox_jobs
  FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

-- One Message Batches request of the overnight lane (PLAN.md §3): preparing
-- until the provider answers with its id, submitted, then ended once its
-- results are read (by custom_id = job id, never by position), or failed.
CREATE TABLE public.inbox_batches (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  provider_batch_id text CONSTRAINT inbox_batches_provider_batch_id_format CHECK (provider_batch_id ~ '^[A-Za-z0-9_-]{1,200}$'),
  state text NOT NULL DEFAULT 'preparing' CONSTRAINT inbox_batches_state_values CHECK (state IN ('preparing', 'submitted', 'ended', 'failed')),
  job_ids uuid[] NOT NULL DEFAULT '{}' CONSTRAINT inbox_batches_job_ids_size CHECK (cardinality(job_ids) <= 100000),
  submitted_at timestamptz,
  ended_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT inbox_batches_provider_batch_id UNIQUE (provider_batch_id),
  CONSTRAINT inbox_batches_submitted CHECK (state NOT IN ('submitted', 'ended') OR (provider_batch_id IS NOT NULL AND submitted_at IS NOT NULL)),
  CONSTRAINT inbox_batches_ended CHECK ((state IN ('ended', 'failed')) = (ended_at IS NOT NULL))
);
CREATE INDEX inbox_batches_open ON public.inbox_batches (state) WHERE state IN ('preparing', 'submitted');
CREATE TRIGGER inbox_batches_updated_at BEFORE UPDATE ON public.inbox_batches
  FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

-- ── Row-level security and grants ───────────────────────────────────────────

-- As 20261218100000: take back Supabase's default grants, then grant exactly
-- PLAN.md §2. Clients read the tiers, their own grants and their own tasks.
DO $$ DECLARE tab text; BEGIN
  FOREACH tab IN ARRAY ARRAY['clearlist_plan_tiers', 'clearlist_plan_grants', 'clearlist_ai_tasks', 'clearlist_ai_spend',
    'inbox_jobs', 'inbox_batches'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', tab);
    EXECUTE format('REVOKE ALL ON TABLE public.%I FROM PUBLIC, anon, authenticated, service_role', tab);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO service_role', tab);
    EXECUTE format('CREATE POLICY "clearlist: active account" ON public.%I AS RESTRICTIVE FOR ALL TO authenticated '
      'USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()))', tab);
  END LOOP;
  FOREACH tab IN ARRAY ARRAY['clearlist_plan_grants', 'clearlist_ai_tasks'] LOOP
    EXECUTE format('CREATE POLICY "%s: owner read" ON public.%I FOR SELECT TO authenticated USING (user_id = (SELECT auth.uid()))', tab, tab);
  END LOOP;
  FOREACH tab IN ARRAY ARRAY['clearlist_plan_tiers', 'clearlist_plan_grants', 'clearlist_ai_tasks'] LOOP
    EXECUTE format('GRANT SELECT ON TABLE public.%I TO authenticated', tab);
  END LOOP;
END $$;
CREATE POLICY "clearlist_plan_tiers: read" ON public.clearlist_plan_tiers FOR SELECT TO authenticated USING (true);
REVOKE ALL ON SEQUENCE public.clearlist_ai_spend_id_seq FROM PUBLIC, anon, authenticated;
GRANT USAGE, SELECT ON SEQUENCE public.clearlist_ai_spend_id_seq TO service_role;

-- ── Internal helpers (no client or service EXECUTE) ─────────────────────────

-- p_pence at the operator's rate, in micro-USD, rounded down.
CREATE FUNCTION public.clearlist_ai_pence_micro_usd(p_pence numeric)
RETURNS bigint
LANGUAGE sql STABLE SET search_path = '' AS $$
  SELECT floor(p_pence * o.usd_per_gbp * 10000)::bigint FROM public.clearlist_inbox_ops o WHERE o.id;
$$;

-- What each AI call costs at most (the pending ones) or cost (the rest),
-- summed over calls started from p_since: the global caps' measure.
CREATE FUNCTION public.clearlist_ai_spent_since(p_since timestamptz)
RETURNS bigint
LANGUAGE sql STABLE SET search_path = '' AS $$
  SELECT COALESCE(sum(CASE WHEN s.state = 'pending' THEN greatest(s.max_cost_micro_usd, s.cost_micro_usd) ELSE s.cost_micro_usd END), 0)::bigint
  FROM public.clearlist_ai_spend s WHERE s.at >= p_since;
$$;

-- The wait after a failed attempt, p_attempts being the job's attempts so
-- far (at least 1): min(30 s x 2^attempts, 1 h) (PLAN.md §3), so 60 s, 120 s,
-- 240 s, 480 s, plus up to 10% jitter.
CREATE FUNCTION public.clearlist_inbox_backoff(p_attempts integer)
RETURNS interval
LANGUAGE sql VOLATILE SET search_path = '' AS $$
  SELECT make_interval(secs => b * (1 + random() * 0.1))
  FROM (SELECT least(30 * power(2, least(greatest(p_attempts, 1), 20)), 3600)::double precision AS b) x;
$$;

DO $$ DECLARE fn text; BEGIN
  FOREACH fn IN ARRAY ARRAY['clearlist_ai_pence_micro_usd(numeric)', 'clearlist_ai_spent_since(timestamptz)',
    'clearlist_inbox_backoff(integer)'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%s FROM PUBLIC, anon, authenticated, service_role', fn);
  END LOOP;
END $$;

-- ── Tiers (service role) ────────────────────────────────────────────────────

-- p_user's tier: their best live grant's (by monthly tasks), else 'free'.
-- clearlist_profiles.tier is never read (decision 9).
CREATE FUNCTION public.clearlist_plan_tier(p_user uuid)
RETURNS text
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT COALESCE((
    SELECT g.tier FROM public.clearlist_plan_grants g JOIN public.clearlist_plan_tiers t ON t.tier = g.tier
    WHERE g.user_id = p_user AND g.revoked_at IS NULL AND g.starts_at <= now() AND (g.expires_at IS NULL OR g.expires_at > now())
    ORDER BY t.monthly_tasks DESC, g.tier LIMIT 1), 'free');
$$;
REVOKE ALL ON FUNCTION public.clearlist_plan_tier(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_plan_tier(uuid) TO service_role;

-- p_user's month so far against their tier: tasks used (reserved or
-- settled) in all and per lane, the money committed (open tasks at their
-- ceiling, the rest at what they cost), and the tier's limits in micro-USD.
-- Internal: reserve and the balance read it.
CREATE FUNCTION public.clearlist_ai_usage(p_user uuid)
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
    FROM m LEFT JOIN public.clearlist_ai_tasks a ON a.user_id = p_user AND a.period_month = m.month
  )
  SELECT t.tier, m.month, (m.month + interval '1 month') AT TIME ZONE 'UTC', t.monthly_tasks, t.instant_tasks, t.overnight_tasks,
    k.used, k.instant_used, k.overnight_used, k.committed,
    public.clearlist_ai_pence_micro_usd(t.task_ceiling_pence), public.clearlist_ai_pence_micro_usd(t.overnight_ceiling_pence),
    public.clearlist_ai_pence_micro_usd(t.monthly_spend_cap_pence)
  FROM m, t, k;
$$;
REVOKE ALL ON FUNCTION public.clearlist_ai_usage(uuid) FROM PUBLIC, anon, authenticated, service_role;

-- ── The ledger (service role) ───────────────────────────────────────────────
--
-- Refusals raise with HINT = the error code: 'invalid_request' (22023),
-- 'account_unavailable' (42501), 'not_found' (P0002).

-- Reserves one task of p_feature for unit p_unit_ref (an inbox import's id)
-- of p_user, preferring lane p_lane. Returns
--   {reserved: true, existing, task_id, lane, fallback, tier, reason: null}
-- or {reserved: false, existing: false, task_id: null, lane: null, reason:
-- 'quota_exhausted' | 'spend_cap', resets_at}.
-- The unit's open or settled task is returned as it is (existing: true): a
-- replay never charges twice. A released one is reserved again in place (an
-- operator's requeue). Otherwise the first lane, p_lane then the other, with
-- a task left in the month and in the lane, and room under the month's spend
-- cap for the lane's whole ceiling, gets a new task; with none, the reason is
-- spend_cap if some lane had a task left, else quota_exhausted. One account's
-- reservations run one at a time (the same lock as inbox_submit_core).
CREATE FUNCTION public.clearlist_ai_reserve(p_user uuid, p_feature text, p_unit_ref text, p_lane text DEFAULT 'instant')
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
REVOKE ALL ON FUNCTION public.clearlist_ai_reserve(uuid, text, text, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_ai_reserve(uuid, text, text, text) TO service_role;

-- Charges task p_task: reserved becomes settled. Returns {task_id, state,
-- changed}; a settled or released task is left as it is (changed: false), so
-- a repeated or late call charges nothing more and a released task is never
-- charged.
CREATE FUNCTION public.clearlist_ai_settle(p_task uuid)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_state text;
BEGIN
  IF p_task IS NULL THEN
    RAISE EXCEPTION 'Invalid AI task' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  UPDATE public.clearlist_ai_tasks t SET state = 'settled', ended_at = now() WHERE t.id = p_task AND t.state = 'reserved';
  IF FOUND THEN
    RETURN jsonb_build_object('task_id', p_task, 'state', 'settled', 'changed', true);
  END IF;
  SELECT t.state INTO v_state FROM public.clearlist_ai_tasks t WHERE t.id = p_task;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'AI task not found' USING ERRCODE = 'P0002', HINT = 'not_found';
  END IF;
  RETURN jsonb_build_object('task_id', p_task, 'state', v_state, 'changed', false);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_ai_settle(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_ai_settle(uuid) TO service_role;

-- Gives task p_task back: reserved becomes released for reason p_reason (a
-- short code: 'not_charged', 'failed', 'dead', 'orphaned'). The task no
-- longer counts against the month's tasks; what its calls cost still counts
-- against the month's money. Returns {task_id, state, changed}; a settled or
-- released task is left as it is.
CREATE FUNCTION public.clearlist_ai_release(p_task uuid, p_reason text DEFAULT 'failed')
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_state text;
BEGIN
  IF p_task IS NULL OR p_reason IS NULL OR p_reason !~ '^[a-z][a-z0-9_]{0,39}$' THEN
    RAISE EXCEPTION 'Invalid AI task' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  UPDATE public.clearlist_ai_tasks t SET state = 'released', release_reason = p_reason, ended_at = now()
  WHERE t.id = p_task AND t.state = 'reserved';
  IF FOUND THEN
    RETURN jsonb_build_object('task_id', p_task, 'state', 'released', 'changed', true);
  END IF;
  SELECT t.state INTO v_state FROM public.clearlist_ai_tasks t WHERE t.id = p_task;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'AI task not found' USING ERRCODE = 'P0002', HINT = 'not_found';
  END IF;
  RETURN jsonb_build_object('task_id', p_task, 'state', v_state, 'changed', false);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_ai_release(uuid, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_ai_release(uuid, text) TO service_role;

-- Before every model call: may a call of model p_model in mode p_mode
-- ('standard' or 'batch') costing at most p_max_cost_micro_usd start for task
-- p_task? Returns {allowed: true, spend_id, reason: null,
-- remaining_micro_usd} and holds the maximum against the task and the global
-- caps until clearlist_ai_call_end, or {allowed: false, spend_id: null,
-- reason, remaining_micro_usd}. Reasons, in the order checked:
-- 'task_not_reserved', 'account_unavailable', 'ai_disabled' (the 'ai' flag),
-- 'consent_required', 'breaker_open', 'task_ceiling' (the task's ceiling less
-- what it has spent can't take the call: send less, or go to review with no
-- charge), 'global_daily_cap', 'global_monthly_cap' (product-wide spend from
-- 00:00 UTC and from the 1st; the caps start at 0, so nothing is allowed
-- until the owner sets them). remaining_micro_usd is what the task may still
-- spend. Every call queues on one lock, so concurrent calls can't pass a cap
-- together.
CREATE FUNCTION public.clearlist_ai_call_begin(p_task uuid, p_model text, p_mode text, p_max_cost_micro_usd bigint)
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
  INSERT INTO public.clearlist_ai_spend (user_id, task_id, model, mode, max_cost_micro_usd)
  VALUES (v_task.user_id, v_task.id, p_model, p_mode, p_max_cost_micro_usd) RETURNING id INTO v_spend;
  UPDATE public.clearlist_ai_tasks t SET cost_micro_usd = t.cost_micro_usd + p_max_cost_micro_usd WHERE t.id = v_task.id;
  RETURN jsonb_build_object('allowed', true, 'spend_id', v_spend, 'reason', NULL,
    'remaining_micro_usd', v_task.ceiling_micro_usd - v_task.cost_micro_usd - p_max_cost_micro_usd);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_ai_call_begin(uuid, text, text, bigint) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_ai_call_begin(uuid, text, text, bigint) TO service_role;

-- After the call clearlist_ai_call_begin allowed (spend p_spend): what it
-- used and cost. p_cost_micro_usd null means unknown (a timeout: the provider
-- may still bill it), which keeps the maximum. The task's cost moves from the
-- maximum to the cost. Returns {spend_id, cost_micro_usd, changed}; a call
-- already ended is left as it is.
CREATE FUNCTION public.clearlist_ai_call_end(p_spend bigint, p_tokens_in integer, p_tokens_out integer,
  p_cache_read_tokens integer DEFAULT 0, p_cache_write_tokens integer DEFAULT 0, p_cost_micro_usd bigint DEFAULT NULL)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_row public.clearlist_ai_spend%ROWTYPE;
BEGIN
  IF p_spend IS NULL OR COALESCE(p_tokens_in, 0) < 0 OR COALESCE(p_tokens_out, 0) < 0 OR COALESCE(p_cache_read_tokens, 0) < 0
     OR COALESCE(p_cache_write_tokens, 0) < 0 OR p_cost_micro_usd < 0 OR p_cost_micro_usd > 10000000 THEN
    RAISE EXCEPTION 'Invalid AI call outcome' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  UPDATE public.clearlist_ai_spend s SET state = 'done', tokens_in = COALESCE(p_tokens_in, 0), tokens_out = COALESCE(p_tokens_out, 0),
    cache_read_tokens = COALESCE(p_cache_read_tokens, 0), cache_write_tokens = COALESCE(p_cache_write_tokens, 0),
    cost_micro_usd = COALESCE(p_cost_micro_usd, s.max_cost_micro_usd), ended_at = now()
  WHERE s.id = p_spend AND s.state = 'pending'
  RETURNING * INTO v_row;
  IF v_row.id IS NULL THEN
    SELECT * INTO v_row FROM public.clearlist_ai_spend s WHERE s.id = p_spend;
    IF NOT FOUND THEN
      RAISE EXCEPTION 'AI call not found' USING ERRCODE = 'P0002', HINT = 'not_found';
    END IF;
    RETURN jsonb_build_object('spend_id', p_spend, 'cost_micro_usd', v_row.cost_micro_usd, 'changed', false);
  END IF;
  UPDATE public.clearlist_ai_tasks t SET cost_micro_usd = greatest(t.cost_micro_usd - v_row.max_cost_micro_usd + v_row.cost_micro_usd, 0)
  WHERE t.id = v_row.task_id;
  RETURN jsonb_build_object('spend_id', p_spend, 'cost_micro_usd', v_row.cost_micro_usd, 'changed', true);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_ai_call_end(bigint, integer, integer, integer, integer, bigint) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_ai_call_end(bigint, integer, integer, integer, integer, bigint) TO service_role;

-- ── The queue (service role) ────────────────────────────────────────────────
--
-- Refusals raise with HINT = the error code: 'invalid_request' (22023),
-- 'stale_lease' (P0001: the job isn't leased under that token any more, so a
-- late worker can't overwrite a job someone else reclaimed).

-- Job p_job, locked, if it is leased under p_token; else 'stale_lease'. A
-- lease that ran out but that nobody reclaimed is still the holder's.
CREATE FUNCTION public.clearlist_inbox_leased(p_job uuid, p_token uuid)
RETURNS public.inbox_jobs
LANGUAGE plpgsql VOLATILE SET search_path = '' AS $$
DECLARE
  v_job public.inbox_jobs%ROWTYPE;
BEGIN
  SELECT * INTO v_job FROM public.inbox_jobs j WHERE j.id = p_job FOR UPDATE;
  IF v_job.id IS NULL OR v_job.state <> 'leased' OR v_job.lease_token IS DISTINCT FROM p_token THEN
    RAISE EXCEPTION 'Stale inbox job lease' USING ERRCODE = 'P0001', HINT = 'stale_lease';
  END IF;
  RETURN v_job;
END;
$$;

-- Dead-letters job p_job: dead, its task released ('dead'), its import
-- failed with p_error, and an event.
CREATE FUNCTION public.clearlist_inbox_bury(p_job uuid, p_error text)
RETURNS void
LANGUAGE plpgsql VOLATILE SET search_path = '' AS $$
DECLARE
  v_job public.inbox_jobs%ROWTYPE;
  v_owner uuid;
BEGIN
  UPDATE public.inbox_jobs j SET state = 'dead', lease_token = NULL, leased_until = NULL, last_error = p_error
  WHERE j.id = p_job RETURNING * INTO v_job;
  IF v_job.task_id IS NOT NULL THEN
    PERFORM public.clearlist_ai_release(v_job.task_id, 'dead');
  END IF;
  UPDATE public.inbox_imports i SET status = 'failed', last_error = p_error WHERE i.id = v_job.import_id RETURNING i.owner_id INTO v_owner;
  PERFORM public.inbox_record_event(v_owner, v_job.import_id, 'system', 'job.dead',
    jsonb_build_object('job_id', p_job, 'attempts', v_job.attempts, 'error', p_error));
END;
$$;

REVOKE ALL ON FUNCTION public.clearlist_inbox_leased(uuid, uuid), public.clearlist_inbox_bury(uuid, text)
  FROM PUBLIC, anon, authenticated, service_role;

-- Leases up to p_limit (1-100) ready jobs of lane p_lane for p_lease_s
-- seconds (10 s to 48 h: 180 for the instant worker, 26 h for the nightly
-- batch), oldest first, skipping rows another claim holds (FOR UPDATE SKIP
-- LOCKED), so concurrent workers never get the same job. Each claim uses an
-- attempt and gets a new fencing token. Jobs of accounts whose deletion has
-- started are left alone. Their imports move from queued to processing.
CREATE FUNCTION public.inbox_claim_jobs(p_lane text, p_limit integer DEFAULT 5, p_lease_s integer DEFAULT 180)
RETURNS TABLE (job_id uuid, lease_token uuid, import_id uuid, owner_id uuid, task_id uuid, lane text, stage text, attempts integer,
  leased_until timestamptz)
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
#variable_conflict use_column
BEGIN
  IF p_lane IS NULL OR p_lane NOT IN ('instant', 'overnight') OR p_limit IS NULL OR p_limit NOT BETWEEN 1 AND 100
     OR p_lease_s IS NULL OR p_lease_s NOT BETWEEN 10 AND 172800 THEN
    RAISE EXCEPTION 'Invalid inbox claim' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  RETURN QUERY
  WITH picked AS (
    SELECT j.id FROM public.inbox_jobs j JOIN public.inbox_imports i ON i.id = j.import_id
    WHERE j.state = 'pending' AND j.lane = p_lane AND j.run_after <= now() AND public.clearlist_user_active(i.owner_id)
    ORDER BY j.run_after, j.created_at, j.id
    LIMIT p_limit
    FOR UPDATE OF j SKIP LOCKED
  ), claimed AS (
    UPDATE public.inbox_jobs j SET state = 'leased', lease_token = gen_random_uuid(),
      leased_until = now() + make_interval(secs => p_lease_s), attempts = j.attempts + 1
    FROM picked p WHERE j.id = p.id
    RETURNING j.id, j.lease_token, j.import_id, j.task_id, j.lane, j.stage, j.attempts, j.leased_until, j.run_after, j.created_at
  ), started AS (
    UPDATE public.inbox_imports i SET status = 'processing' FROM claimed c WHERE i.id = c.import_id AND i.status = 'queued'
    RETURNING i.id
  )
  SELECT c.id, c.lease_token, c.import_id, i.owner_id, c.task_id, c.lane, c.stage, c.attempts, c.leased_until
  FROM claimed c JOIN public.inbox_imports i ON i.id = c.import_id
  ORDER BY c.run_after, c.created_at, c.id;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_claim_jobs(text, integer, integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_claim_jobs(text, integer, integer) TO service_role;

-- Finishes leased job p_job (fencing token p_token) in one transaction: the
-- job is done, its import moves to p_status ('needs_review', 'ready',
-- 'duplicate', 'failed' or 'consent_held'; last_error p_error, 'failed' by
-- default for a failure), and its task is settled when p_charge (an
-- AI-processed result: needs_review or ready only) and the task made at
-- least one model call (clearlist_ai_call_begin), or released otherwise
-- ('failed' for a failure, else 'not_charged': deterministic, duplicate, no
-- consent, or sent to review with no charge). So work that made no model
-- call is never charged, whatever the worker asks. Returns {job_id,
-- import_id, status, task_state}.
CREATE FUNCTION public.inbox_complete_job(p_job uuid, p_token uuid, p_status text, p_charge boolean DEFAULT false, p_error text DEFAULT NULL)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_job public.inbox_jobs%ROWTYPE;
  v_task jsonb;
  v_owner uuid;
  v_error text;
BEGIN
  IF p_job IS NULL OR p_token IS NULL OR p_charge IS NULL OR p_status IS NULL
     OR p_status NOT IN ('needs_review', 'ready', 'duplicate', 'failed', 'consent_held')
     OR (p_charge AND p_status NOT IN ('needs_review', 'ready'))
     OR p_error !~ '^[a-z][a-z0-9_.:-]{0,79}$' THEN
    RAISE EXCEPTION 'Invalid inbox job outcome' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_job := public.clearlist_inbox_leased(p_job, p_token);
  v_error := CASE WHEN p_status = 'failed' THEN COALESCE(p_error, 'failed') ELSE p_error END;
  UPDATE public.inbox_jobs j SET state = 'done', lease_token = NULL, leased_until = NULL, last_error = NULL WHERE j.id = p_job;
  IF v_job.task_id IS NOT NULL THEN
    v_task := CASE WHEN p_charge AND EXISTS (SELECT 1 FROM public.clearlist_ai_spend s WHERE s.task_id = v_job.task_id)
                     THEN public.clearlist_ai_settle(v_job.task_id)
                   ELSE public.clearlist_ai_release(v_job.task_id, CASE WHEN p_status = 'failed' THEN 'failed' ELSE 'not_charged' END) END;
  END IF;
  UPDATE public.inbox_imports i SET status = p_status, last_error = v_error WHERE i.id = v_job.import_id RETURNING i.owner_id INTO v_owner;
  PERFORM public.inbox_record_event(v_owner, v_job.import_id, 'system', 'job.completed',
    jsonb_build_object('job_id', p_job, 'status', p_status, 'charged', COALESCE(v_task ->> 'state' = 'settled', false)));
  RETURN jsonb_build_object('job_id', p_job, 'import_id', v_job.import_id, 'status', p_status, 'task_state', v_task ->> 'state');
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_complete_job(uuid, uuid, text, boolean, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_complete_job(uuid, uuid, text, boolean, text) TO service_role;

-- A failed attempt of leased job p_job (fencing token p_token), with short
-- error code p_error. Retryable and below max_attempts: pending again after
-- the backoff (60 s, doubling, at most 1 h, plus jitter; at least
-- p_retry_after_s, at most a day, when the provider said when), its import
-- back to queued. Otherwise dead-lettered: dead, the task released, the
-- import failed, an event. Returns {job_id, state, attempts, run_after}.
CREATE FUNCTION public.inbox_fail_job(p_job uuid, p_token uuid, p_error text, p_retryable boolean DEFAULT true,
  p_retry_after_s integer DEFAULT NULL)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_job public.inbox_jobs%ROWTYPE;
  v_delay interval;
  v_owner uuid;
BEGIN
  IF p_job IS NULL OR p_token IS NULL OR p_error IS NULL OR p_error !~ '^[a-z][a-z0-9_.:-]{0,79}$' OR p_retryable IS NULL
     OR p_retry_after_s < 0 THEN
    RAISE EXCEPTION 'Invalid inbox job failure' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_job := public.clearlist_inbox_leased(p_job, p_token);
  IF NOT p_retryable OR v_job.attempts >= v_job.max_attempts THEN
    PERFORM public.clearlist_inbox_bury(p_job, p_error);
    RETURN jsonb_build_object('job_id', p_job, 'state', 'dead', 'attempts', v_job.attempts, 'run_after', NULL);
  END IF;
  v_delay := greatest(public.clearlist_inbox_backoff(v_job.attempts), make_interval(secs => least(COALESCE(p_retry_after_s, 0), 86400)));
  UPDATE public.inbox_jobs j SET state = 'pending', lease_token = NULL, leased_until = NULL, run_after = now() + v_delay, last_error = p_error
  WHERE j.id = p_job RETURNING * INTO v_job;
  UPDATE public.inbox_imports i SET status = 'queued' WHERE i.id = v_job.import_id AND i.status = 'processing';
  SELECT i.owner_id INTO v_owner FROM public.inbox_imports i WHERE i.id = v_job.import_id;
  PERFORM public.inbox_record_event(v_owner, v_job.import_id, 'system', 'job.retry',
    jsonb_build_object('job_id', p_job, 'attempts', v_job.attempts, 'error', p_error));
  RETURN jsonb_build_object('job_id', p_job, 'state', 'pending', 'attempts', v_job.attempts, 'run_after', v_job.run_after);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_fail_job(uuid, uuid, text, boolean, integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_fail_job(uuid, uuid, text, boolean, integer) TO service_role;

-- Puts leased job p_job (fencing token p_token) back without using an
-- attempt, for p_delay_s seconds (1 s to a day), when the job couldn't run
-- for a reason outside it: AI paused (the breaker, a global cap, the 'ai'
-- flag) or the provider down. p_reason is a short code. Its import goes back
-- to queued. Returns {job_id, state, attempts, run_after}.
CREATE FUNCTION public.inbox_defer_job(p_job uuid, p_token uuid, p_reason text, p_delay_s integer DEFAULT 300)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_job public.inbox_jobs%ROWTYPE;
BEGIN
  IF p_job IS NULL OR p_token IS NULL OR p_reason IS NULL OR p_reason !~ '^[a-z][a-z0-9_.:-]{0,79}$'
     OR p_delay_s IS NULL OR p_delay_s NOT BETWEEN 1 AND 86400 THEN
    RAISE EXCEPTION 'Invalid inbox job deferral' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  PERFORM public.clearlist_inbox_leased(p_job, p_token);
  UPDATE public.inbox_jobs j SET state = 'pending', lease_token = NULL, leased_until = NULL, attempts = greatest(j.attempts - 1, 0),
    run_after = now() + make_interval(secs => p_delay_s), last_error = p_reason
  WHERE j.id = p_job RETURNING * INTO v_job;
  UPDATE public.inbox_imports i SET status = 'queued' WHERE i.id = v_job.import_id AND i.status = 'processing';
  RETURN jsonb_build_object('job_id', p_job, 'state', 'pending', 'attempts', v_job.attempts, 'run_after', v_job.run_after);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_defer_job(uuid, uuid, text, integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_defer_job(uuid, uuid, text, integer) TO service_role;

-- Gives p_owner's held imports, oldest first, any task their month now has
-- room for (each queued with a job in the lane reserve chose); stops at the
-- first that still doesn't fit. Internal: the sweep calls it. The number
-- resumed.
CREATE FUNCTION public.clearlist_inbox_resume_holds(p_owner uuid)
RETURNS integer
LANGUAGE plpgsql VOLATILE SET search_path = '' AS $$
DECLARE
  v_lane text := COALESCE((SELECT s.default_lane FROM public.inbox_settings s WHERE s.owner_id = p_owner), 'instant');
  v_import record;
  v_res jsonb;
  v_n integer := 0;
BEGIN
  FOR v_import IN SELECT i.id, i.channel, i.kind FROM public.inbox_imports i
                  WHERE i.owner_id = p_owner AND i.status = 'quota_held' ORDER BY i.created_at, i.id LOOP
    v_res := public.clearlist_ai_reserve(p_owner, 'inbox', v_import.id::text, v_lane);
    EXIT WHEN NOT (v_res ->> 'reserved')::boolean;
    UPDATE public.inbox_imports i SET status = 'queued', lane = v_res ->> 'lane', last_error = NULL, retain_until = NULL WHERE i.id = v_import.id;
    INSERT INTO public.inbox_jobs (import_id, task_id, lane, created_at)
    VALUES (v_import.id, (v_res ->> 'task_id')::uuid, v_res ->> 'lane', clock_timestamp());
    PERFORM public.inbox_record_event(p_owner, v_import.id, 'system', 'import.resumed',
      jsonb_build_object('lane', v_res ->> 'lane', 'fallback', (v_res ->> 'fallback')::boolean));
    v_n := v_n + 1;
  END LOOP;
  RETURN v_n;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_inbox_resume_holds(uuid) FROM PUBLIC, anon, authenticated, service_role;

-- The queue's housekeeping, run by pg_cron every minute (and callable by the
-- worker). In order:
-- 1. expired leases: a job whose worker went quiet is pending again at once
--    (its lease was its backoff), or dead-lettered if it has used its
--    attempts ('lease_expired');
-- 2. orphaned reservations: a task reserved more than 30 minutes ago with no
--    pending or leased job is released ('orphaned');
-- 3. holds past retain_until end as failed ('hold_expired');
-- 4. every active account's held imports get any task its month now has
--    room for (the month reset, a released task, a new grant).
-- Each step takes at most 1,000 rows (holds: the 200 accounts with the
-- oldest holds) a run, skipping rows a worker holds. Returns {requeued,
-- dead, released, expired, resumed}.
CREATE FUNCTION public.inbox_sweep()
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_job record;
  v_task record;
  v_import record;
  v_owner uuid;
  v_requeued integer := 0;
  v_dead integer := 0;
  v_released integer := 0;
  v_expired integer := 0;
  v_resumed integer := 0;
BEGIN
  FOR v_job IN SELECT j.id, j.import_id, j.attempts, j.max_attempts FROM public.inbox_jobs j
               WHERE j.state = 'leased' AND j.leased_until < now() ORDER BY j.leased_until LIMIT 1000 FOR UPDATE SKIP LOCKED LOOP
    IF v_job.attempts >= v_job.max_attempts THEN
      PERFORM public.clearlist_inbox_bury(v_job.id, 'lease_expired');
      v_dead := v_dead + 1;
    ELSE
      UPDATE public.inbox_jobs j SET state = 'pending', lease_token = NULL, leased_until = NULL, run_after = now(), last_error = 'lease_expired'
      WHERE j.id = v_job.id;
      UPDATE public.inbox_imports i SET status = 'queued' WHERE i.id = v_job.import_id AND i.status = 'processing';
      v_requeued := v_requeued + 1;
    END IF;
  END LOOP;

  FOR v_task IN SELECT t.id FROM public.clearlist_ai_tasks t
                WHERE t.state = 'reserved' AND t.feature = 'inbox' AND t.reserved_at < now() - interval '30 minutes'
                  AND NOT EXISTS (SELECT 1 FROM public.inbox_jobs j WHERE j.task_id = t.id AND j.state IN ('pending', 'leased'))
                ORDER BY t.reserved_at LIMIT 1000 FOR UPDATE SKIP LOCKED LOOP
    PERFORM public.clearlist_ai_release(v_task.id, 'orphaned');
    v_released := v_released + 1;
  END LOOP;

  FOR v_import IN SELECT i.id, i.owner_id FROM public.inbox_imports i
                  WHERE i.status = 'quota_held' AND i.retain_until < now() ORDER BY i.retain_until LIMIT 1000 FOR UPDATE SKIP LOCKED LOOP
    UPDATE public.inbox_imports i SET status = 'failed', last_error = 'hold_expired' WHERE i.id = v_import.id;
    PERFORM public.inbox_record_event(v_import.owner_id, v_import.id, 'system', 'import.hold_expired', '{}'::jsonb);
    v_expired := v_expired + 1;
  END LOOP;

  FOR v_owner IN SELECT h.owner_id FROM (SELECT i.owner_id, min(i.created_at) AS oldest FROM public.inbox_imports i
                                         WHERE i.status = 'quota_held' GROUP BY i.owner_id) h
                 WHERE public.clearlist_user_active(h.owner_id) ORDER BY h.oldest, h.owner_id LIMIT 200 LOOP
    v_resumed := v_resumed + public.clearlist_inbox_resume_holds(v_owner);
  END LOOP;

  RETURN jsonb_build_object('requeued', v_requeued, 'dead', v_dead, 'released', v_released, 'expired', v_expired, 'resumed', v_resumed);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_sweep() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_sweep() TO service_role;

-- ── The submit core (service role: inbox-ingest and trusted adapters) ──────

-- The one entry every channel reaches (CONTRACT §9), after the caller has
-- authenticated p_owner (the owner comes only from the credential), checked
-- the envelope with validateEnvelope and the files' magic bytes. p_envelope
-- is the v1 envelope; p_attachments holds one object per file item, what the
-- server learned from its bytes: {item_id, sniffed_mime, byte_size, sha256}.
-- p_capture_key is the capture key used, if any. One transaction:
-- 1. idempotency on (owner, capture_id, item_id): an item already received
--    with the same content (the file's sha256, or the text's or URL's) is a
--    replay and changes nothing; with other content the whole request is
--    refused ('idempotency_conflict');
-- 2. for new items only: the 'ingest' and 'channel:<channel>' flags, and the
--    account limits (items an hour and a day, failed AI tasks a day);
-- 3. per new item, in order: hash dedupe first (an import of the same
--    content, not itself a duplicate, failed, dismissed or undone, makes this
--    one 'duplicate', with no task, job or stored copy); then a task is
--    reserved in the owner's default lane (falling back to the other) and the
--    import queued with a job, or held (quota_held, last_error
--    'quota_exhausted' or 'spend_cap', kept quota_hold_days).
-- Returns
--   {v: 1, capture_id, imports: [{item_id, import_id, status}],
--    replay, kick, uploads: [{item_id, import_id, attachment_id, object_path}]}.
-- v, capture_id and imports are CONTRACT §7's success body as it stands
-- (one entry per envelope item, in envelope order; a replay's entry has the
-- import's current status), so the caller can answer with them unchanged.
-- replay: every item was a replay (answer 200, else 202). kick: an import of
-- this capture waits on the instant lane (worth a worker kick). uploads: the
-- file items whose original the caller stores next, at object_path in
-- inbox-private; a replay's is listed again (its object may already be
-- there), a duplicate's never (it keeps no copy). The envelope is checked
-- again as strictly as validateEnvelope checks the fields kept here: an
-- unknown field (an owner field among them) is refused. Refusals raise with
-- HINT = the contract's error code: invalid_envelope, unsupported_version,
-- too_large, unsupported_type (22023); unauthenticated (an account whose
-- deletion has started), not_enabled, channel_disabled (42501);
-- idempotency_conflict, rate_limited (P0001, DETAIL = {"retry_after":
-- seconds}). A refusal writes nothing.
CREATE FUNCTION public.inbox_submit_core(p_owner uuid, p_channel text, p_envelope jsonb, p_attachments jsonb DEFAULT '[]'::jsonb,
  p_capture_key uuid DEFAULT NULL)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  c_uuid CONSTANT text := '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$';
  c_mimes CONSTANT text[] := ARRAY['application/pdf', 'image/jpeg', 'image/png', 'image/heic', 'image/heif', 'text/plain'];
  v_ops public.clearlist_inbox_ops%ROWTYPE;
  v_items jsonb;
  v_atts jsonb := COALESCE(p_attachments, '[]'::jsonb);
  v_item jsonb;
  v_att jsonb;
  v_capture uuid;
  v_device uuid;
  v_captured timestamptz;
  v_item_ids uuid[] := '{}';
  v_hashes text[] := '{}';
  v_replays uuid[] := '{}';
  v_kind text;
  v_text text;
  v_declared text;
  v_hash text;
  v_existing public.inbox_imports%ROWTYPE;
  v_new integer := 0;
  v_n integer;
  v_at timestamptz;
  v_lane text;
  v_source jsonb;
  v_key text;
  v_val jsonb;
  v_dup uuid;
  v_import public.inbox_imports%ROWTYPE;
  v_attachment public.inbox_attachments%ROWTYPE;
  v_res jsonb;
  v_out jsonb := '[]'::jsonb;
  v_uploads jsonb := '[]'::jsonb;
  v_kick boolean := false;
  i integer;
BEGIN
  -- The envelope, checked again for what this function relies on.
  IF p_owner IS NULL OR p_envelope IS NULL OR jsonb_typeof(p_envelope) <> 'object' OR jsonb_typeof(v_atts) <> 'array' THEN
    RAISE EXCEPTION 'Invalid inbox envelope' USING ERRCODE = '22023', HINT = 'invalid_envelope';
  END IF;
  IF jsonb_typeof(p_envelope -> 'v') IS DISTINCT FROM 'number' OR (p_envelope ->> 'v') !~ '^-?[0-9]+$' THEN
    RAISE EXCEPTION 'Invalid inbox envelope' USING ERRCODE = '22023', HINT = 'invalid_envelope';
  ELSIF (p_envelope ->> 'v') <> '1' THEN
    RAISE EXCEPTION 'Unsupported inbox contract version' USING ERRCODE = '22023', HINT = 'unsupported_version';
  END IF;
  IF p_channel = 'email' THEN
    RAISE EXCEPTION 'Inbox channel disabled' USING ERRCODE = '42501', HINT = 'channel_disabled';
  END IF;
  -- v1 refuses unknown fields (CONTRACT §1), so no owner, lane, status or policy rides in.
  IF EXISTS (SELECT 1 FROM jsonb_object_keys(p_envelope) k
             WHERE k NOT IN ('v', 'capture_id', 'channel', 'device_id', 'captured_at', 'time_zone', 'locale', 'source', 'items'))
     OR (jsonb_typeof(p_envelope -> 'source') = 'object'
         AND EXISTS (SELECT 1 FROM jsonb_object_keys(p_envelope -> 'source') k WHERE k NOT IN ('title', 'url'))) THEN
    RAISE EXCEPTION 'Invalid inbox envelope' USING ERRCODE = '22023', HINT = 'invalid_envelope';
  END IF;
  IF p_channel IS NULL OR p_channel NOT IN ('ios_share', 'ios_app', 'ios_shortcut', 'ios_safari', 'android_share', 'android_app', 'test_synthetic')
     OR p_envelope ->> 'channel' IS DISTINCT FROM p_channel
     OR jsonb_typeof(p_envelope -> 'capture_id') IS DISTINCT FROM 'string' OR (p_envelope ->> 'capture_id') !~ c_uuid
     OR (p_envelope ? 'device_id' AND (jsonb_typeof(p_envelope -> 'device_id') <> 'string' OR (p_envelope ->> 'device_id') !~ c_uuid))
     OR (p_envelope ? 'captured_at' AND (jsonb_typeof(p_envelope -> 'captured_at') <> 'string'
         OR (p_envelope ->> 'captured_at') !~ '^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,9})?(Z|[+-]\d{2}:\d{2})$'))
     OR (p_envelope ? 'source' AND jsonb_typeof(p_envelope -> 'source') <> 'object')
     OR jsonb_typeof(p_envelope -> 'items') IS DISTINCT FROM 'array' OR jsonb_array_length(p_envelope -> 'items') = 0 THEN
    RAISE EXCEPTION 'Invalid inbox envelope' USING ERRCODE = '22023', HINT = 'invalid_envelope';
  END IF;
  IF octet_length((p_envelope -> 'source')::text) > 4096 THEN
    RAISE EXCEPTION 'Inbox source too large' USING ERRCODE = '22023', HINT = 'too_large';
  END IF;
  v_items := p_envelope -> 'items';
  IF jsonb_array_length(v_items) > 10 THEN
    RAISE EXCEPTION 'Too many inbox items' USING ERRCODE = '22023', HINT = 'too_large';
  END IF;
  v_capture := (p_envelope ->> 'capture_id')::uuid;
  v_device := (p_envelope ->> 'device_id')::uuid;
  BEGIN
    v_captured := (p_envelope ->> 'captured_at')::timestamptz;
  EXCEPTION WHEN others THEN
    RAISE EXCEPTION 'Invalid inbox envelope' USING ERRCODE = '22023', HINT = 'invalid_envelope';
  END;
  IF NOT isfinite(v_captured) THEN
    RAISE EXCEPTION 'Invalid inbox envelope' USING ERRCODE = '22023', HINT = 'invalid_envelope';
  END IF;
  -- Every attachment belongs to one file item, and every file item has one. (A check below that meets a missing
  -- field is null, so each is written as NOT COALESCE(<valid>, false).)
  IF EXISTS (SELECT 1 FROM jsonb_array_elements(v_atts) a
             WHERE NOT COALESCE(jsonb_typeof(a) = 'object' AND jsonb_typeof(a -> 'item_id') = 'string' AND (a ->> 'item_id') ~ c_uuid
                                AND EXISTS (SELECT 1 FROM jsonb_array_elements(v_items) it
                                            WHERE jsonb_typeof(it) = 'object' AND it ->> 'kind' = 'file'
                                              AND lower(it ->> 'item_id') = lower(a ->> 'item_id')), false))
     OR (SELECT count(DISTINCT lower(a ->> 'item_id')) FROM jsonb_array_elements(v_atts) a) <> jsonb_array_length(v_atts) THEN
    RAISE EXCEPTION 'Invalid inbox envelope' USING ERRCODE = '22023', HINT = 'invalid_envelope';
  END IF;

  -- The account, then one submission (and reservation) at a time per account.
  IF NOT public.clearlist_user_active(p_owner) THEN
    RAISE EXCEPTION 'Unauthenticated' USING ERRCODE = '42501', HINT = 'unauthenticated';
  END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended('clearlist-ai-tasks:' || p_owner::text, 0));
  SELECT * INTO v_ops FROM public.clearlist_inbox_ops o WHERE o.id;

  -- Pass 1: every item checked, hashed and matched against what was already received.
  FOR i IN 0 .. jsonb_array_length(v_items) - 1 LOOP
    v_item := v_items -> i;
    IF NOT COALESCE(jsonb_typeof(v_item) = 'object' AND jsonb_typeof(v_item -> 'item_id') = 'string' AND (v_item ->> 'item_id') ~ c_uuid
                    AND jsonb_typeof(v_item -> 'kind') = 'string' AND (v_item ->> 'kind') IN ('file', 'url', 'text'), false)
       OR (v_item ->> 'item_id')::uuid = ANY (v_item_ids)
       OR EXISTS (SELECT 1 FROM jsonb_object_keys(v_item) k WHERE k NOT IN (
            SELECT unnest(CASE v_item ->> 'kind' WHEN 'text' THEN ARRAY['item_id', 'kind', 'text']
                                                 WHEN 'url' THEN ARRAY['item_id', 'kind', 'url', 'title']
                                                 ELSE ARRAY['item_id', 'kind', 'part', 'name', 'declared_mime', 'byte_size', 'sha256', 'pages', 'text'] END))) THEN
      RAISE EXCEPTION 'Invalid inbox envelope' USING ERRCODE = '22023', HINT = 'invalid_envelope';
    END IF;
    v_item_ids := v_item_ids || (v_item ->> 'item_id')::uuid;
    v_kind := v_item ->> 'kind';
    IF v_kind = 'text' THEN
      IF NOT COALESCE(jsonb_typeof(v_item -> 'text') = 'string' AND btrim(v_item ->> 'text', E' \t\r\n') <> '', false) THEN
        RAISE EXCEPTION 'Invalid inbox envelope' USING ERRCODE = '22023', HINT = 'invalid_envelope';
      ELSIF char_length(v_item ->> 'text') > 100000 THEN
        RAISE EXCEPTION 'Inbox text too large' USING ERRCODE = '22023', HINT = 'too_large';
      END IF;
      v_hash := encode(extensions.digest(convert_to(v_item ->> 'text', 'UTF8'), 'sha256'), 'hex');
    ELSIF v_kind = 'url' THEN
      IF NOT COALESCE(jsonb_typeof(v_item -> 'url') = 'string' AND char_length(v_item ->> 'url') <= 2048 AND (v_item ->> 'url') ~* '^https?://'
                      AND (v_item ->> 'url') !~ '[\u0001- \u007f-\u009f]', false)
         OR (v_item ? 'title' AND jsonb_typeof(v_item -> 'title') <> 'string') THEN
        RAISE EXCEPTION 'Invalid inbox envelope' USING ERRCODE = '22023', HINT = 'invalid_envelope';
      END IF;
      v_hash := encode(extensions.digest(convert_to(v_item ->> 'url', 'UTF8'), 'sha256'), 'hex');
    ELSE
      -- What the caller learned from the bytes decides: their SHA-256 (the content hash), size and sniffed type.
      -- pages is kept up to the 10,000 an attachment records; an empty sidecar is no sidecar.
      SELECT a INTO v_att FROM jsonb_array_elements(v_atts) a WHERE lower(a ->> 'item_id') = lower(v_item ->> 'item_id');
      v_declared := lower(btrim(split_part(v_item ->> 'declared_mime', ';', 1)));
      IF NOT COALESCE(v_att IS NOT NULL AND jsonb_typeof(v_item -> 'declared_mime') = 'string'
                      AND jsonb_typeof(v_att -> 'sha256') = 'string' AND (v_att ->> 'sha256') ~ '^[0-9a-f]{64}$'
                      AND jsonb_typeof(v_att -> 'byte_size') = 'number' AND (v_att ->> 'byte_size') ~ '^[0-9]{1,12}$'
                      AND (v_att ->> 'byte_size')::bigint >= 1 AND jsonb_typeof(v_att -> 'sniffed_mime') = 'string', false)
         OR (v_item ? 'pages' AND NOT COALESCE(jsonb_typeof(v_item -> 'pages') = 'number' AND (v_item ->> 'pages') ~ '^[0-9]{1,9}$'
                                                AND (v_item ->> 'pages')::integer >= 1, false))
         OR (v_item ? 'text' AND jsonb_typeof(v_item -> 'text') <> 'string') THEN
        RAISE EXCEPTION 'Invalid inbox envelope' USING ERRCODE = '22023', HINT = 'invalid_envelope';
      END IF;
      IF (v_att ->> 'byte_size')::bigint > 10000000 OR char_length(v_item ->> 'text') > 50000 THEN
        RAISE EXCEPTION 'Inbox file too large' USING ERRCODE = '22023', HINT = 'too_large';
      END IF;
      IF NOT COALESCE(v_declared = ANY (c_mimes) AND (v_att ->> 'sniffed_mime') = ANY (c_mimes)
                      AND (v_att ->> 'sniffed_mime' = v_declared
                           OR (v_att ->> 'sniffed_mime' IN ('image/heic', 'image/heif') AND v_declared IN ('image/heic', 'image/heif'))), false) THEN
        RAISE EXCEPTION 'Unsupported inbox file type' USING ERRCODE = '22023', HINT = 'unsupported_type';
      END IF;
      v_hash := v_att ->> 'sha256';
    END IF;
    v_hashes := v_hashes || v_hash;

    SELECT * INTO v_existing FROM public.inbox_imports im
    WHERE im.owner_id = p_owner AND im.capture_id = v_capture AND im.item_id = (v_item ->> 'item_id')::uuid;
    IF v_existing.id IS NOT NULL AND v_existing.content_hash <> v_hash THEN
      RAISE EXCEPTION 'Inbox item already received with other content' USING ERRCODE = 'P0001', HINT = 'idempotency_conflict';
    END IF;
    v_replays := v_replays || v_existing.id;
    IF v_existing.id IS NULL THEN
      v_new := v_new + 1;
    END IF;
  END LOOP;

  IF v_new > 0 THEN
    -- The switches, then the account's limits (CONTRACT §5), for new items only.
    IF NOT public.inbox_flag_on('ingest', p_owner) THEN
      RAISE EXCEPTION 'Smart Inbox not enabled' USING ERRCODE = '42501', HINT = 'not_enabled';
    END IF;
    IF NOT public.inbox_flag_on('channel:' || p_channel, p_owner) THEN
      RAISE EXCEPTION 'Inbox channel disabled' USING ERRCODE = '42501', HINT = 'channel_disabled';
    END IF;
    SELECT count(*) INTO v_n FROM public.inbox_imports im WHERE im.owner_id = p_owner AND im.created_at > now() - interval '1 hour';
    IF v_n + v_new > v_ops.items_per_hour THEN
      SELECT im.created_at INTO v_at FROM public.inbox_imports im WHERE im.owner_id = p_owner AND im.created_at > now() - interval '1 hour'
      ORDER BY im.created_at OFFSET greatest(v_n + v_new - v_ops.items_per_hour - 1, 0) LIMIT 1;
      RAISE EXCEPTION 'Too many inbox items this hour' USING ERRCODE = 'P0001', HINT = 'rate_limited',
        DETAIL = json_build_object('retry_after', greatest(1, ceil(extract(epoch FROM COALESCE(v_at, now()) + interval '1 hour' - now())))::integer)::text;
    END IF;
    SELECT count(*) INTO v_n FROM public.inbox_imports im WHERE im.owner_id = p_owner AND im.created_at > now() - interval '24 hours';
    IF v_n + v_new > v_ops.items_per_day THEN
      SELECT im.created_at INTO v_at FROM public.inbox_imports im WHERE im.owner_id = p_owner AND im.created_at > now() - interval '24 hours'
      ORDER BY im.created_at OFFSET greatest(v_n + v_new - v_ops.items_per_day - 1, 0) LIMIT 1;
      RAISE EXCEPTION 'Too many inbox items today' USING ERRCODE = 'P0001', HINT = 'rate_limited',
        DETAIL = json_build_object('retry_after', greatest(1, ceil(extract(epoch FROM COALESCE(v_at, now()) + interval '24 hours' - now())))::integer)::text;
    END IF;
    -- Failed AI tasks: ones that paid for a model call and failed or were dead-lettered.
    SELECT count(*) INTO v_n FROM public.clearlist_ai_tasks t
    WHERE t.user_id = p_owner AND t.state = 'released' AND t.release_reason IN ('failed', 'dead') AND t.cost_micro_usd > 0
      AND t.ended_at > now() - interval '24 hours';
    IF v_n >= v_ops.failed_tasks_per_day THEN
      SELECT t.ended_at INTO v_at FROM public.clearlist_ai_tasks t
      WHERE t.user_id = p_owner AND t.state = 'released' AND t.release_reason IN ('failed', 'dead') AND t.cost_micro_usd > 0
        AND t.ended_at > now() - interval '24 hours'
      ORDER BY t.ended_at OFFSET greatest(v_n - v_ops.failed_tasks_per_day, 0) LIMIT 1;
      RAISE EXCEPTION 'Too many failed inbox tasks today' USING ERRCODE = 'P0001', HINT = 'rate_limited',
        DETAIL = json_build_object('retry_after', greatest(1, ceil(extract(epoch FROM COALESCE(v_at, now()) + interval '24 hours' - now())))::integer)::text;
    END IF;
    v_lane := COALESCE((SELECT s.default_lane FROM public.inbox_settings s WHERE s.owner_id = p_owner), 'instant');
  END IF;

  -- Pass 2: the new items, in order; the replays as they are.
  FOR i IN 0 .. jsonb_array_length(v_items) - 1 LOOP
    v_item := v_items -> i;
    IF v_replays[i + 1] IS NOT NULL THEN
      SELECT * INTO v_import FROM public.inbox_imports im WHERE im.id = v_replays[i + 1];
      v_out := v_out || jsonb_build_array(jsonb_build_object('item_id', v_import.item_id, 'import_id', v_import.id, 'status', v_import.status));
      v_kick := v_kick OR (v_import.status = 'queued' AND v_import.lane = 'instant');
      FOR v_attachment IN SELECT * FROM public.inbox_attachments a WHERE a.import_id = v_import.id AND a.deleted_at IS NULL
                          ORDER BY a.created_at, a.id LOOP
        v_uploads := v_uploads || jsonb_build_array(jsonb_build_object('item_id', v_import.item_id, 'import_id', v_import.id,
          'attachment_id', v_attachment.id, 'object_path', v_attachment.object_path));
      END LOOP;
      CONTINUE;
    END IF;
    v_kind := v_item ->> 'kind';
    v_hash := v_hashes[i + 1];

    -- Dedupe before anything is reserved: no task, job or stored copy for a duplicate.
    SELECT im.id INTO v_dup FROM public.inbox_imports im
    WHERE im.owner_id = p_owner AND im.content_hash = v_hash AND im.status NOT IN ('duplicate', 'failed', 'dismissed', 'undone')
    ORDER BY im.created_at, im.id LIMIT 1;

    -- What the import keeps of the capture's metadata, each field only while the whole stays within 4 KiB.
    v_source := '{}'::jsonb;
    FOREACH v_key IN ARRAY ARRAY['time_zone', 'locale', 'name', 'title', 'source_title', 'source_url'] LOOP
      v_val := CASE v_key WHEN 'time_zone' THEN p_envelope -> 'time_zone' WHEN 'locale' THEN p_envelope -> 'locale'
                          WHEN 'name' THEN v_item -> 'name' WHEN 'title' THEN v_item -> 'title'
                          WHEN 'source_title' THEN p_envelope -> 'source' -> 'title' ELSE p_envelope -> 'source' -> 'url' END;
      IF jsonb_typeof(v_val) = 'string' AND octet_length((v_source || jsonb_build_object(v_key, v_val))::text) <= 4096 THEN
        v_source := v_source || jsonb_build_object(v_key, v_val);
      END IF;
    END LOOP;

    -- created_at is the clock's, not the transaction's, so a capture's items keep their envelope order in the
    -- queue and among holds.
    INSERT INTO public.inbox_imports (owner_id, capture_id, item_id, channel, contract_version, kind, status, lane, content_hash,
      duplicate_of, source, text_body, url, device_id, capture_key_id, captured_at, created_at)
    VALUES (p_owner, v_capture, (v_item ->> 'item_id')::uuid, p_channel, 1, v_kind, CASE WHEN v_dup IS NULL THEN 'received' ELSE 'duplicate' END,
      v_lane, v_hash, v_dup, v_source, CASE WHEN v_kind = 'text' THEN v_item ->> 'text' END, CASE WHEN v_kind = 'url' THEN v_item ->> 'url' END,
      v_device, p_capture_key, v_captured, clock_timestamp())
    RETURNING * INTO v_import;

    IF v_kind = 'file' AND v_dup IS NULL THEN
      SELECT a INTO v_att FROM jsonb_array_elements(v_atts) a WHERE lower(a ->> 'item_id') = lower(v_item ->> 'item_id');
      INSERT INTO public.inbox_attachments (import_id, owner_id, sniffed_mime, declared_mime, byte_size, sha256, page_count, sidecar_text)
      VALUES (v_import.id, p_owner, v_att ->> 'sniffed_mime', lower(btrim(split_part(v_item ->> 'declared_mime', ';', 1))),
        (v_att ->> 'byte_size')::integer, v_hash, least((v_item ->> 'pages')::integer, 10000), NULLIF(v_item ->> 'text', ''))
      RETURNING * INTO v_attachment;
      v_uploads := v_uploads || jsonb_build_array(jsonb_build_object('item_id', v_import.item_id, 'import_id', v_import.id,
        'attachment_id', v_attachment.id, 'object_path', v_attachment.object_path));
    END IF;

    IF v_dup IS NOT NULL THEN
      PERFORM public.inbox_record_event(p_owner, v_import.id, 'system', 'import.duplicate',
        jsonb_build_object('channel', p_channel, 'kind', v_kind, 'duplicate_of', v_dup));
    ELSE
      v_res := public.clearlist_ai_reserve(p_owner, 'inbox', v_import.id::text, v_lane);
      IF (v_res ->> 'reserved')::boolean THEN
        UPDATE public.inbox_imports im SET status = 'queued', lane = v_res ->> 'lane' WHERE im.id = v_import.id RETURNING * INTO v_import;
        INSERT INTO public.inbox_jobs (import_id, task_id, lane, created_at)
        VALUES (v_import.id, (v_res ->> 'task_id')::uuid, v_res ->> 'lane', clock_timestamp());
        PERFORM public.inbox_record_event(p_owner, v_import.id, 'system', 'import.queued',
          jsonb_build_object('channel', p_channel, 'kind', v_kind, 'lane', v_res ->> 'lane', 'fallback', (v_res ->> 'fallback')::boolean));
      ELSE
        UPDATE public.inbox_imports im SET status = 'quota_held', last_error = v_res ->> 'reason',
          retain_until = now() + make_interval(days => v_ops.quota_hold_days)
        WHERE im.id = v_import.id RETURNING * INTO v_import;
        PERFORM public.inbox_record_event(p_owner, v_import.id, 'system', 'import.held',
          jsonb_build_object('channel', p_channel, 'kind', v_kind, 'reason', v_res ->> 'reason'));
      END IF;
    END IF;
    v_out := v_out || jsonb_build_array(jsonb_build_object('item_id', v_import.item_id, 'import_id', v_import.id, 'status', v_import.status));
    v_kick := v_kick OR (v_import.status = 'queued' AND v_import.lane = 'instant');
  END LOOP;

  RETURN jsonb_build_object('v', 1, 'capture_id', v_capture, 'imports', v_out, 'replay', v_new = 0, 'kick', v_kick, 'uploads', v_uploads);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_submit_core(uuid, text, jsonb, jsonb, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_submit_core(uuid, text, jsonb, jsonb, uuid) TO service_role;

-- ── The balance (authenticated clients) ─────────────────────────────────────

-- The caller's AI meters, read only (D1: separate meters; nothing here
-- changes a receipt or trip-ai charge):
--   inbox: {tier, tasksPerMonth, tasksUsed, tasksRemaining,
--     instant: {limit, used, remaining}, overnight: {limit, used, remaining},
--     held (imports on hold), spendCapReached (no lane's ceiling fits the
--     month's money any more), resetsAt};
--   receiptScans: exactly clearlist_scan_balance()'s object;
--   tripAi: {generationsPerMonth, generationsUsed, generationsPerDay,
--     generationsToday, resetsAt}, counted as clearlist_trip_ai_begin counts
--     (20 a UTC month and 5 a rolling day, its constants).
-- 'account_unavailable' (42501) without a session or once deletion started.
CREATE FUNCTION public.clearlist_ai_balance()
RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  u record;
  s record;
  v_month timestamptz := date_trunc('month', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC';
  v_left integer;
  v_trip_month integer;
  v_trip_day integer;
  v_held integer;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  SELECT * INTO u FROM public.clearlist_ai_usage(v_uid);
  SELECT * INTO s FROM public.clearlist_scan_usage(v_uid);
  v_left := greatest(u.monthly_tasks - u.used, 0);
  SELECT count(*) FILTER (WHERE a.called_at >= v_month), count(*) FILTER (WHERE a.called_at > now() - interval '24 hours')
  INTO v_trip_month, v_trip_day
  FROM public.clearlist_api_usage a
  WHERE a.user_id = v_uid AND a.endpoint = 'trip-ai-generation' AND a.called_at >= least(v_month, now() - interval '24 hours')
    AND a.success AND NOT (COALESCE(a.error_code, '') = 'PENDING' AND a.called_at < now() - interval '15 minutes');
  SELECT count(*) INTO v_held FROM public.inbox_imports i WHERE i.owner_id = v_uid AND i.status = 'quota_held';
  RETURN json_build_object(
    'inbox', json_build_object(
      'tier', u.tier,
      'tasksPerMonth', u.monthly_tasks,
      'tasksUsed', u.used,
      'tasksRemaining', v_left,
      'instant', json_build_object('limit', u.instant_tasks, 'used', u.instant_used,
        'remaining', least(greatest(u.instant_tasks - u.instant_used, 0), v_left)),
      'overnight', json_build_object('limit', u.overnight_tasks, 'used', u.overnight_used,
        'remaining', least(greatest(u.overnight_tasks - u.overnight_used, 0), v_left)),
      'held', v_held,
      'spendCapReached', u.committed_micro_usd + least(u.instant_ceiling_micro_usd, u.overnight_ceiling_micro_usd) > u.spend_cap_micro_usd,
      'resetsAt', public.clearlist_utc_z(u.resets_at)),
    'receiptScans', json_build_object('freeScansRemaining', s.free_remaining, 'freeScansPerMonth', s.free_per_month, 'resetsAt', s.resets_at),
    'tripAi', json_build_object('generationsPerMonth', 20, 'generationsUsed', v_trip_month, 'generationsPerDay', 5,
      'generationsToday', v_trip_day, 'resetsAt', public.clearlist_utc_z(v_month + interval '1 month')));
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_ai_balance() FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_ai_balance() TO authenticated;

-- ── The schedules (pg_cron, and pg_net where it exists) ─────────────────────

-- One POST to the inbox-worker function with body {"mode": p_mode}
-- ('instant', 'batch-submit' or 'batch-poll'), when there is something for
-- it to do. A no-op (null) unless pg_net is installed and the operator has
-- put the function's URL and a worker secret in Vault as
-- 'inbox_worker_url' and 'inbox_worker_secret' (BLOCKERS.md B6 item 4); the
-- secret goes as a bearer token. The request id otherwise. Internal: the
-- cron jobs below run it as their owner.
CREATE FUNCTION public.clearlist_inbox_kick(p_mode text)
RETURNS bigint
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_url text;
  v_secret text;
  v_request bigint;
BEGIN
  IF p_mode IS NULL OR p_mode NOT IN ('instant', 'batch-submit', 'batch-poll') THEN
    RAISE EXCEPTION 'Invalid worker kick' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF to_regprocedure('net.http_post(text,jsonb,jsonb,jsonb,integer)') IS NULL OR to_regclass('vault.decrypted_secrets') IS NULL THEN
    RETURN NULL;
  END IF;
  IF NOT (CASE p_mode
           WHEN 'instant' THEN EXISTS (SELECT 1 FROM public.inbox_jobs j WHERE j.state = 'pending' AND j.lane = 'instant' AND j.run_after <= now())
           WHEN 'batch-submit' THEN EXISTS (SELECT 1 FROM public.inbox_jobs j WHERE j.state = 'pending' AND j.lane = 'overnight' AND j.run_after <= now())
           ELSE EXISTS (SELECT 1 FROM public.inbox_batches b WHERE b.state = 'submitted') END) THEN
    RETURN NULL;
  END IF;
  EXECUTE 'SELECT decrypted_secret FROM vault.decrypted_secrets WHERE name = $1 LIMIT 1' INTO v_url USING 'inbox_worker_url';
  EXECUTE 'SELECT decrypted_secret FROM vault.decrypted_secrets WHERE name = $1 LIMIT 1' INTO v_secret USING 'inbox_worker_secret';
  IF v_url IS NULL OR v_url !~ '^https?://' OR v_secret IS NULL OR v_secret = '' THEN
    RETURN NULL;
  END IF;
  EXECUTE 'SELECT net.http_post(url => $1, body => $2, params => $3, headers => $4, timeout_milliseconds => 5000)' INTO v_request
    USING v_url, jsonb_build_object('mode', p_mode), '{}'::jsonb,
      jsonb_build_object('Content-Type', 'application/json', 'Authorization', 'Bearer ' || v_secret);
  RETURN v_request;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_inbox_kick(text) FROM PUBLIC, anon, authenticated, service_role;

-- (Re)schedules the inbox's cron jobs, where pg_cron exists (the live project
-- has it since 20261128180000; elsewhere nothing happens):
--   inbox-sweep, every minute: inbox_sweep();
-- and only where pg_net exists too (the owner enables it at deploy, B6):
--   inbox-worker-instant, every minute: kick 'instant';
--   inbox-worker-batch-submit, 01:00 UTC: kick 'batch-submit';
--   inbox-worker-batch-poll, every 15 minutes: kick 'batch-poll'.
-- Idempotent. Returns the names of the jobs it scheduled. Internal: the
-- operator runs it again after enabling pg_net.
CREATE FUNCTION public.clearlist_inbox_schedule()
RETURNS text[]
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_job record;
  v_done text[] := '{}';
BEGIN
  IF to_regprocedure('cron.schedule(text,text,text)') IS NULL THEN
    RETURN v_done;
  END IF;
  FOR v_job IN SELECT * FROM (VALUES
      ('inbox-sweep', '* * * * *', 'SELECT public.inbox_sweep()', false),
      ('inbox-worker-instant', '* * * * *', 'SELECT public.clearlist_inbox_kick(''instant'')', true),
      ('inbox-worker-batch-submit', '0 1 * * *', 'SELECT public.clearlist_inbox_kick(''batch-submit'')', true),
      ('inbox-worker-batch-poll', '*/15 * * * *', 'SELECT public.clearlist_inbox_kick(''batch-poll'')', true)) AS j(name, schedule, command, needs_net)
  LOOP
    CONTINUE WHEN v_job.needs_net AND to_regprocedure('net.http_post(text,jsonb,jsonb,jsonb,integer)') IS NULL;
    EXECUTE 'SELECT cron.unschedule(j.jobid) FROM cron.job j WHERE j.jobname = $1' USING v_job.name;
    EXECUTE 'SELECT cron.schedule($1, $2, $3)' USING v_job.name, v_job.schedule, v_job.command;
    v_done := v_done || v_job.name::text;
  END LOOP;
  RETURN v_done;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_inbox_schedule() FROM PUBLIC, anon, authenticated, service_role;

SELECT public.clearlist_inbox_schedule();

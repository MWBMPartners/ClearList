-- Smart Inbox: task-based lanes (docs/universal-inbox/CONTRACT.md §13 "Lanes by task", PLAN.md §5; batch SL-1).
--
-- NOT APPLIED to any database. A merged migration is never edited; a fix goes in a later one.
-- Needs 20261218120000_inbox_s1_fixes (inbox_reserve_for_job, clearlist_inbox_resume_holds) and
-- 20261218150100_gdpr_inbox_minimise (clearlist_inbox_event_detail).
--
-- The owner, 20 December 2026: "10 instant 30 overnight, but not first 10. It should depend on the task." A Pro month is
-- 10 instant tasks and 30 overnight ones (clearlist_plan_tiers; the worst-case CHECK keeps that split under the spend
-- cap). Until now a task was reserved in the job's lane, which is the person's default_lane ('instant' unless they chose
-- 'overnight'), so in effect the month's first 10 AI imports were instant, whatever they were. Now the worker asks for
-- the lane the import's task prefers, from the free rules it reads before any model request (lane.ts): a change to a
-- booking, a booking or a quick note prefers instant; a receipt, a recipe, an invoice, a link or a scan prefers
-- overnight. A job still starts on the instant lane (inbox_submit_core is unchanged), so the free deterministic route
-- runs within a minute for everything and a deterministic item never uses a task.
--
-- What it changes:
-- - The switch: a new inbox flag, 'lanes:task' ('off', 'beta' or 'on', like every inbox flag; inbox_set_flag), seeded
--   'off'. While it is off for an account, everything below behaves exactly as before (the job's lane, the setting's lane
--   at a resume); on, the lanes follow the task. Re-running the file never changes the operator's setting. Turn it on
--   with the worker deploy (ROLLOUT "Smart Inbox task-based lanes"); off again is the kill switch, no deploy needed.
-- - inbox_reserve_for_job takes a third argument, p_prefer text DEFAULT NULL: 'instant', 'overnight' or null (anything
--   else is 22023 invalid_request, whatever the flag). With the flag on, the task is reserved preferring
--   COALESCE(p_prefer, the job's lane), but overnight whenever the person's default_lane is 'overnight' (their own
--   cost-saving choice; read at the moment of reservation, so a setting changed after the capture counts). With it off,
--   the job's lane, as before. Everything else is unchanged: the lease check, the capture key's daily cap,
--   clearlist_ai_reserve's per-user lock, month, lane and money checks and its fallback to the other lane when the
--   preferred one is full, the hold, and the answer's shape. A task reserved in
--   another lane than the job's moves the job there exactly as a fallback always has (pending at once, no attempt used,
--   the lease cleared, the task on the job, last_error 'lane_moved'), so tonight's batch-submit claims a job moved to
--   the overnight lane like any other.
--   The two-argument function is dropped and the three-argument one created in the same file (the CLI applies a file in
--   one transaction). Today's worker calls it over PostgREST with two named arguments, {p_job, p_token}: that call now
--   resolves to the new function with p_prefer null, which reserves in the job's lane, as before.
-- - The task.reserved event carries prefer (the lane asked for), and its fallback is measured against it (with no
--   preference and an instant setting that is the job's lane, as before). clearlist_inbox_event_detail keeps the key.
-- - A held import keeps the lane it asked for: inbox_reserve_for_job's refusal sets inbox_imports.lane to it (the apps
--   decode the field but show nothing from it), and with the flag on clearlist_inbox_resume_holds reserves each held
--   import in its own lane (still overnight first when the setting is overnight) instead of everyone in the setting's
--   lane. Without this, a month's reset would hand the instant tasks to the oldest held imports again, receipts included.
--   No new column: with the flag off, or today's worker, the lane kept is the job's, and the resume uses the setting's.
--
-- Access: unchanged. inbox_reserve_for_job is SECURITY DEFINER with an empty search_path, EXECUTE to service_role
-- alone; clearlist_inbox_resume_holds is the sweep's internal helper (EXECUTE to nobody); clearlist_inbox_event_detail
-- keeps its grant (service_role, which the trigger doesn't need).
--
-- Step A. Non-destructive and re-runnable: one flag row added (ON CONFLICT DO NOTHING), one function dropped and recreated
-- under its new signature (DROP ... IF EXISTS, CREATE OR REPLACE), two replaced in place with the same signatures. No
-- table, column, policy or trigger changes. Deploy order: this file first, then inbox-worker (whose instant pass names
-- p_prefer), then the flag; see supabase/ROLLOUT.md "Smart Inbox task-based lanes".

-- ── The switch ─────────────────────────────────────────────────────────────

-- Lanes by task, per account through inbox_flag_on: 'off' (as before), 'beta' (the beta users) or 'on'.
INSERT INTO public.clearlist_inbox_flags (key) VALUES ('lanes:task') ON CONFLICT (key) DO NOTHING;

-- ── The reservation asks for a lane ────────────────────────────────────────

-- 20261218120000's reservation of leased job p_job's AI task (fencing token p_token) just before its first model
-- request. With the owner's 'lanes:task' flag on, it prefers lane p_prefer (null: the job's lane), or overnight whatever
-- is asked when the owner's default_lane is 'overnight'; with it off, the job's lane, as before. Answers as before:
-- - {reserved: true, existing, task_id, lane, moved: false}: call the model;
-- - {reserved: true, existing, task_id, lane, moved: true}: the task is in the other lane (the preference, or a full
--   lane's fallback); the job is moved there (pending at once, no attempt used, the task on it) and this worker stops;
-- - {reserved: false, deferred: true, reason: 'key_daily_cap', run_after}: the capture key has started its day's
--   tasks; the job waits for the next UTC day, no attempt used, no task;
-- - {reserved: false, deferred: false, reason: 'quota_exhausted' | 'spend_cap', resets_at}: no task left this month,
--   or no money for one; the job is done and the import quota_held in the lane it asked for, and the sweep resumes it
--   there when a task frees up.
-- 'invalid_request' (22023) for a missing job or token or a lane that isn't 'instant' or 'overnight'; 'stale_lease'
-- (P0001) when the job isn't leased under p_token.
DROP FUNCTION IF EXISTS public.inbox_reserve_for_job(uuid, uuid);
CREATE OR REPLACE FUNCTION public.inbox_reserve_for_job(p_job uuid, p_token uuid, p_prefer text DEFAULT NULL)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_job public.inbox_jobs%ROWTYPE;
  v_imp public.inbox_imports%ROWTYPE;
  v_task public.clearlist_ai_tasks%ROWTYPE;
  v_res jsonb;
  v_want text;
  v_lane text;
  v_until timestamptz;
BEGIN
  IF p_job IS NULL OR p_token IS NULL OR (p_prefer IS NOT NULL AND p_prefer NOT IN ('instant', 'overnight')) THEN
    RAISE EXCEPTION 'Invalid inbox reservation' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_job := public.clearlist_inbox_leased(p_job, p_token);
  SELECT * INTO v_imp FROM public.inbox_imports i WHERE i.id = v_job.import_id FOR UPDATE;
  SELECT * INTO v_task FROM public.clearlist_ai_tasks t WHERE t.feature = 'inbox' AND t.unit_ref = v_imp.id::text;
  IF (v_task.id IS NULL OR v_task.state = 'released') AND public.clearlist_inbox_key_capped(v_imp.capture_key_id) THEN
    v_until := (date_trunc('day', now() AT TIME ZONE 'UTC') + interval '1 day') AT TIME ZONE 'UTC';
    UPDATE public.inbox_jobs j SET state = 'pending', lease_token = NULL, leased_until = NULL, attempts = greatest(j.attempts - 1, 0),
      run_after = v_until, last_error = 'key_daily_cap'
    WHERE j.id = p_job;
    UPDATE public.inbox_imports i SET status = 'queued' WHERE i.id = v_imp.id AND i.status = 'processing';
    PERFORM public.inbox_record_event(v_imp.owner_id, v_imp.id, 'system', 'import.key_capped', jsonb_build_object('key_id', v_imp.capture_key_id));
    RETURN jsonb_build_object('reserved', false, 'deferred', true, 'existing', false, 'task_id', NULL, 'lane', v_job.lane, 'moved', false,
      'reason', 'key_daily_cap', 'run_after', public.clearlist_utc_z(v_until));
  END IF;

  -- The lane asked for. Lanes by task: the person's overnight choice first, then the import's preference, then the job's
  -- lane. Switched off: the job's lane, as before.
  v_want := CASE WHEN NOT public.inbox_flag_on('lanes:task', v_imp.owner_id) THEN v_job.lane
                 WHEN (SELECT s.default_lane FROM public.inbox_settings s WHERE s.owner_id = v_imp.owner_id) = 'overnight' THEN 'overnight'
                 ELSE COALESCE(p_prefer, v_job.lane) END;
  v_res := public.clearlist_ai_reserve(v_imp.owner_id, 'inbox', v_imp.id::text, v_want);
  IF NOT (v_res ->> 'reserved')::boolean THEN
    UPDATE public.inbox_jobs j SET state = 'done', lease_token = NULL, leased_until = NULL, last_error = v_res ->> 'reason' WHERE j.id = p_job;
    UPDATE public.inbox_imports i SET status = 'quota_held', lane = v_want, last_error = v_res ->> 'reason', retain_until = NULL WHERE i.id = v_imp.id;
    PERFORM public.inbox_record_event(v_imp.owner_id, v_imp.id, 'system', 'import.held',
      jsonb_build_object('channel', v_imp.channel, 'kind', v_imp.kind, 'reason', v_res ->> 'reason'));
    RETURN jsonb_build_object('reserved', false, 'deferred', false, 'existing', false, 'task_id', NULL, 'lane', NULL, 'moved', false,
      'reason', v_res ->> 'reason', 'resets_at', v_res -> 'resets_at');
  END IF;

  v_lane := v_res ->> 'lane';
  UPDATE public.inbox_jobs j SET task_id = (v_res ->> 'task_id')::uuid WHERE j.id = p_job;
  IF NOT (v_res ->> 'existing')::boolean THEN
    PERFORM public.inbox_record_event(v_imp.owner_id, v_imp.id, 'system', 'task.reserved',
      jsonb_build_object('lane', v_lane, 'fallback', v_lane <> v_want, 'prefer', v_want));
  END IF;
  IF v_lane <> v_job.lane THEN
    UPDATE public.inbox_jobs j SET lane = v_lane, state = 'pending', lease_token = NULL, leased_until = NULL,
      attempts = greatest(j.attempts - 1, 0), run_after = now(), last_error = 'lane_moved'
    WHERE j.id = p_job;
    UPDATE public.inbox_imports i SET lane = v_lane, status = CASE WHEN i.status = 'processing' THEN 'queued' ELSE i.status END
    WHERE i.id = v_imp.id;
  END IF;
  RETURN jsonb_build_object('reserved', true, 'deferred', false, 'existing', (v_res ->> 'existing')::boolean, 'task_id', v_res ->> 'task_id',
    'lane', v_lane, 'moved', v_lane <> v_job.lane, 'reason', NULL);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_reserve_for_job(uuid, uuid, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_reserve_for_job(uuid, uuid, text) TO service_role;

-- ── Held imports resume in the lane they asked for ──────────────────────────

-- 20261218120000's resume of p_owner's quota holds, oldest first, with one change: with the owner's 'lanes:task' flag on,
-- each held import is reserved in its own lane (inbox_imports.lane: the lane its reservation asked for), still overnight
-- first when the owner's default_lane is 'overnight', instead of every one in the setting's lane (as before, and as it
-- still is with the flag off). A refusal still ends the run: the reservation falls back to the other lane, so a held
-- import that finds no task in either means none can (the capture key's cap aside, which skips only that import).
CREATE OR REPLACE FUNCTION public.clearlist_inbox_resume_holds(p_owner uuid)
RETURNS integer
LANGUAGE plpgsql VOLATILE SET search_path = '' AS $$
DECLARE
  v_overnight boolean := (SELECT s.default_lane FROM public.inbox_settings s WHERE s.owner_id = p_owner) IS NOT DISTINCT FROM 'overnight';
  v_by_task boolean := public.inbox_flag_on('lanes:task', p_owner);
  v_import record;
  v_res jsonb;
  v_n integer := 0;
BEGIN
  FOR v_import IN SELECT i.id, i.channel, i.kind, i.capture_key_id, i.lane FROM public.inbox_imports i
                  WHERE i.owner_id = p_owner AND i.status = 'quota_held' ORDER BY i.created_at, i.id LOOP
    CONTINUE WHEN public.clearlist_inbox_key_capped(v_import.capture_key_id);
    v_res := public.clearlist_ai_reserve(p_owner, 'inbox', v_import.id::text,
      CASE WHEN v_overnight THEN 'overnight' WHEN v_by_task THEN v_import.lane ELSE 'instant' END);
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

-- ── Events keep the preferred lane ─────────────────────────────────────────

-- 20261218150100's event detail, with one key added to what the writers use: 'prefer' (task.reserved: the lane the
-- reservation asked for, a code). Everything else is unchanged.
CREATE OR REPLACE FUNCTION public.clearlist_inbox_event_detail(p jsonb) RETURNS jsonb
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT COALESCE(jsonb_object_agg(e.key, c.v), '{}'::jsonb)
  FROM jsonb_each(CASE WHEN jsonb_typeof(p) = 'object' THEN p ELSE '{}'::jsonb END) e
  CROSS JOIN LATERAL (SELECT public.clearlist_inbox_codes(e.value) AS v) c
  WHERE c.v IS NOT NULL AND jsonb_typeof(c.v) <> 'object'
    AND e.key = ANY (ARRAY[
      'action', 'action_id', 'actions', 'attachment_id', 'attempts', 'channel', 'charged', 'device', 'domain',
      'duplicate_of', 'entity', 'error', 'evidence', 'fallback', 'from', 'hold', 'job_id', 'key_id', 'keys', 'kind',
      'lane', 'model_calls', 'outcome', 'platform', 'possible_amendment', 'prefer', 'reason', 'reasons', 'reconcile', 'records',
      'retention_days', 'reused', 'route', 'rule_id', 'rules', 'status', 'typed_drafts', 'undo_id', 'version']);
$$;
REVOKE ALL ON FUNCTION public.clearlist_inbox_event_detail(jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_inbox_event_detail(jsonb) TO service_role;

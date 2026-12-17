-- Smart Inbox, Part 1: the slice review's follow-ups (docs/universal-inbox/
-- SECURITY_REVIEW_S1.md, batch S1-15): lazy task reservation, the consent
-- resume, bounded worker passes and the review's SQL findings.
--
-- NOT APPLIED to any database. Until the inbox ships, a fix goes in a later
-- migration (PLAN.md §10); this file is never edited once merged.
-- Needs 20261218100000_inbox_core to 20261218110300_inbox_domains (the
-- retention pass and purge queue are 20261218110200_inbox_ops's).
--
-- What it changes:
-- - Lazy reservation (the review's "Gap 2"). inbox_submit_core queues every
--   new, non-duplicate import with a job and NO task, in the lane the user
--   chose: a capture is never quota_held at submit. The worker runs the
--   deterministic route first and calls inbox_reserve_for_job only just
--   before its first model request, so a JSON-LD recipe, a plain link or a
--   deterministic booking never uses a task. The reservation keeps every
--   rule clearlist_ai_reserve had (the per-user lock, the month's tasks and
--   money, the lane fallback, one task per import so a replay or a rerun
--   never charges twice); a refusal ends the job with the import quota_held,
--   and the sweep resumes it as before. clearlist_ai_call_begin still
--   refuses a call without a reserved task.
-- - The consent resume (the review's "Gap 1"): inbox_resume_consent_held,
--   a client RPC that queues the caller's consent_held imports again once
--   they have consented.
-- - Retention of imports that end without an action (S1-M5):
--   inbox_dismiss_import (client) and a trigger that gives every held,
--   failed or duplicate import a retain_until (the device shows it). The
--   purge itself is 20261218110200_inbox_ops's (S2-12).
-- - Bounded worker passes (S1-M2): inbox_worker_pass_begin/_end take a pass
--   lease per mode (2 instant, 1 batch-submit, 1 batch-poll at a time) with
--   a minimum gap between starts, from clearlist_inbox_guards; the sweep is
--   single-flight (S1-L10) and never waits on a user's submit.
-- - S1-L2: the API kick's throttle is in the database (inbox_kick_allowed);
--   a replay no longer asks for a kick.
-- - S1-L11: inbox_complete_job derives the import's status from its live
--   actions, so a device decision made between the worker's write and its
--   completion is kept.
-- - S1-L12: inbox_import_original, the caller's original or nothing.
-- - S1-L15: a capture key unused for 90 days stops working, and one key can
--   start at most 20 AI tasks a UTC day (the rest wait for the next day).
-- - After S2-12: the instant kick also runs for a non-empty storage purge
--   queue (the worker drains it), and the retention pass also blanks the
--   body (text, URL, source names and links) of an import past its owner's
--   retention_days, as it deletes originals.
--
-- Access: every function is SECURITY DEFINER with an empty search_path,
-- EXECUTE to exactly one role (service_role, or authenticated for the two
-- client RPCs); the trigger function and the internal helper to nobody. The
-- two new tables are service-only, with RLS on and the restrictive "active
-- account" policy. Refusals raise with HINT = the error code.
--
-- Step A. Non-destructive: two new tables, one nullable column and one
-- trigger on inbox_imports, its two kind CHECKs replaced by wider ones (every
-- row passes both), new functions, and these functions replaced in place
-- (CREATE OR REPLACE, same signatures): inbox_submit_core, inbox_sweep,
-- clearlist_inbox_resume_holds, inbox_complete_job, inbox_worker_load,
-- inbox_resolve_capture_key, clearlist_inbox_kick and
-- clearlist_inbox_retention_purge.

-- ── The guards' limits (operator, service role only) ───────────────────────

-- One row (id is always true), changed by the operator with SQL:
-- - instant_passes, batch_passes: worker passes of one mode that may run at
--   once (batch-submit and batch-poll each have their own);
-- - instant_gap_ms, batch_submit_gap_s, batch_poll_gap_s: the least time
--   between two starts of a mode (pg_cron starts instant every minute,
--   batch-submit daily and batch-poll every 15 minutes);
-- - pass_lease_s: how long a pass holds its slot if it never ends (the Edge
--   wall clock is 150 s);
-- - kick_interval_s: one manual kick per user this often (inbox-api);
-- - key_daily_tasks: the AI tasks one capture key's imports may start in a
--   UTC day; key_idle_days: a key unused this long stops working.
CREATE TABLE public.clearlist_inbox_guards (
  id boolean PRIMARY KEY DEFAULT true CONSTRAINT clearlist_inbox_guards_one_row CHECK (id),
  instant_passes integer NOT NULL DEFAULT 2 CONSTRAINT clearlist_inbox_guards_instant_passes_range CHECK (instant_passes BETWEEN 0 AND 20),
  batch_passes integer NOT NULL DEFAULT 1 CONSTRAINT clearlist_inbox_guards_batch_passes_range CHECK (batch_passes BETWEEN 0 AND 5),
  instant_gap_ms integer NOT NULL DEFAULT 1000 CONSTRAINT clearlist_inbox_guards_instant_gap_range CHECK (instant_gap_ms BETWEEN 0 AND 3600000),
  batch_submit_gap_s integer NOT NULL DEFAULT 3600 CONSTRAINT clearlist_inbox_guards_batch_submit_gap_range CHECK (batch_submit_gap_s BETWEEN 0 AND 86400),
  batch_poll_gap_s integer NOT NULL DEFAULT 60 CONSTRAINT clearlist_inbox_guards_batch_poll_gap_range CHECK (batch_poll_gap_s BETWEEN 0 AND 86400),
  pass_lease_s integer NOT NULL DEFAULT 170 CONSTRAINT clearlist_inbox_guards_pass_lease_range CHECK (pass_lease_s BETWEEN 30 AND 3600),
  kick_interval_s integer NOT NULL DEFAULT 10 CONSTRAINT clearlist_inbox_guards_kick_interval_range CHECK (kick_interval_s BETWEEN 0 AND 3600),
  key_daily_tasks integer NOT NULL DEFAULT 20 CONSTRAINT clearlist_inbox_guards_key_daily_tasks_range CHECK (key_daily_tasks BETWEEN 1 AND 10000),
  key_idle_days integer NOT NULL DEFAULT 90 CONSTRAINT clearlist_inbox_guards_key_idle_days_range CHECK (key_idle_days BETWEEN 1 AND 365),
  updated_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO public.clearlist_inbox_guards DEFAULT VALUES;
CREATE TRIGGER clearlist_inbox_guards_updated_at BEFORE UPDATE ON public.clearlist_inbox_guards
  FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

-- ── Worker passes (S1-M2) ───────────────────────────────────────────────────

-- One started worker pass: live while ended_at is null and leased_until is
-- ahead (a pass that dies without ending frees its slot when the lease runs
-- out). Rows older than a day are deleted by the next start of their mode.
-- No user data.
CREATE TABLE public.inbox_worker_passes (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  mode text NOT NULL CONSTRAINT inbox_worker_passes_mode_values CHECK (mode IN ('instant', 'batch-submit', 'batch-poll')),
  token uuid NOT NULL DEFAULT gen_random_uuid() CONSTRAINT inbox_worker_passes_token UNIQUE,
  started_at timestamptz NOT NULL DEFAULT now(),
  leased_until timestamptz NOT NULL,
  ended_at timestamptz
);
CREATE INDEX inbox_worker_passes_mode ON public.inbox_worker_passes (mode, started_at);

-- As every inbox table: RLS on, Supabase's default grants taken back, the
-- service role's DML only, and the restrictive "active account" policy.
DO $$ DECLARE tab text; BEGIN
  FOREACH tab IN ARRAY ARRAY['clearlist_inbox_guards', 'inbox_worker_passes'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', tab);
    EXECUTE format('REVOKE ALL ON TABLE public.%I FROM PUBLIC, anon, authenticated, service_role', tab);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO service_role', tab);
    EXECUTE format('CREATE POLICY "clearlist: active account" ON public.%I AS RESTRICTIVE FOR ALL TO authenticated '
      'USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()))', tab);
  END LOOP;
END $$;
REVOKE ALL ON SEQUENCE public.inbox_worker_passes_id_seq FROM PUBLIC, anon, authenticated;
GRANT USAGE, SELECT ON SEQUENCE public.inbox_worker_passes_id_seq TO service_role;

-- Starts a pass of mode p_mode ('instant', 'batch-submit' or 'batch-poll')
-- when one may start: {started: true, token, reason: null}, or {started:
-- false, token: null, reason: 'busy' (the mode's passes are all running) or
-- 'rate' (the last start was too recent), retry_after_ms}. The worker answers
-- a refused start with 202 and runs nothing, so a leaked worker secret starts
-- at most these many passes, at most this often. Starts of one mode run one
-- at a time.
CREATE FUNCTION public.inbox_worker_pass_begin(p_mode text)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  g public.clearlist_inbox_guards%ROWTYPE;
  v_max integer;
  v_gap interval;
  v_live integer;
  v_last timestamptz;
  v_token uuid;
BEGIN
  IF p_mode IS NULL OR p_mode NOT IN ('instant', 'batch-submit', 'batch-poll') THEN
    RAISE EXCEPTION 'Invalid worker pass' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended('inbox-worker-pass:' || p_mode, 0));
  SELECT * INTO g FROM public.clearlist_inbox_guards x WHERE x.id;
  v_max := CASE p_mode WHEN 'instant' THEN g.instant_passes ELSE g.batch_passes END;
  v_gap := CASE p_mode WHEN 'instant' THEN make_interval(secs => g.instant_gap_ms / 1000.0)
                       WHEN 'batch-submit' THEN make_interval(secs => g.batch_submit_gap_s)
                       ELSE make_interval(secs => g.batch_poll_gap_s) END;
  DELETE FROM public.inbox_worker_passes p WHERE p.mode = p_mode AND p.started_at < now() - interval '1 day';
  SELECT count(*) FILTER (WHERE p.ended_at IS NULL AND p.leased_until > now()), max(p.started_at)
  INTO v_live, v_last FROM public.inbox_worker_passes p WHERE p.mode = p_mode;
  IF v_live >= v_max THEN
    RETURN jsonb_build_object('started', false, 'token', NULL, 'reason', 'busy', 'retry_after_ms', NULL);
  END IF;
  IF v_last IS NOT NULL AND v_last + v_gap > now() THEN
    RETURN jsonb_build_object('started', false, 'token', NULL, 'reason', 'rate',
      'retry_after_ms', ceil(extract(epoch FROM v_last + v_gap - now()) * 1000)::bigint);
  END IF;
  INSERT INTO public.inbox_worker_passes (mode, leased_until) VALUES (p_mode, now() + make_interval(secs => g.pass_lease_s))
  RETURNING token INTO v_token;
  RETURN jsonb_build_object('started', true, 'token', v_token, 'reason', NULL, 'retry_after_ms', NULL);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_worker_pass_begin(text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_worker_pass_begin(text) TO service_role;

-- Ends pass p_token of mode p_mode, freeing its slot; whether it was live.
CREATE FUNCTION public.inbox_worker_pass_end(p_mode text, p_token uuid)
RETURNS boolean
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF p_mode IS NULL OR p_token IS NULL THEN
    RAISE EXCEPTION 'Invalid worker pass' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  UPDATE public.inbox_worker_passes p SET ended_at = now() WHERE p.mode = p_mode AND p.token = p_token AND p.ended_at IS NULL;
  RETURN FOUND;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_worker_pass_end(text, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_worker_pass_end(text, uuid) TO service_role;

-- ── Retention of imports that end without an action (S1-M5) ─────────────────

-- Every import that stops without an action the person can resolve gets a
-- deadline, so nothing is kept indefinitely:
-- - a hold (quota_held, consent_held) waits quota_hold_days (D8) unless the
--   writer set its own; then the sweep (a quota hold) or 20261218110200's
--   retention pass (either) ends it as failed ('hold_expired');
-- - failed and duplicate imports are kept the owner's retention_days (0, 30
--   or 90; 30 without a settings row), counted from when they got there;
-- - an import that leaves those statuses (resumed, requeued, dismissed)
--   loses the deadline unless the same write sets one. A dismissed import's
--   retention counts from resolved_at, as for any resolved import.
-- S2-12's purge deletes what is past its deadline.
CREATE FUNCTION public.inbox_import_retention()
RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  IF TG_OP = 'UPDATE' AND NEW.status IS NOT DISTINCT FROM OLD.status THEN
    RETURN NEW;
  END IF;
  IF NEW.status IN ('quota_held', 'consent_held') THEN
    IF NEW.retain_until IS NULL OR (TG_OP = 'UPDATE' AND NEW.retain_until IS NOT DISTINCT FROM OLD.retain_until) THEN
      NEW.retain_until := now() + make_interval(days => COALESCE((SELECT o.quota_hold_days FROM public.clearlist_inbox_ops o WHERE o.id), 45));
    END IF;
  ELSIF NEW.status IN ('failed', 'duplicate') THEN
    NEW.retain_until := now() + make_interval(days => COALESCE(
      (SELECT s.retention_days FROM public.inbox_settings s WHERE s.owner_id = NEW.owner_id), 30));
  ELSIF TG_OP = 'UPDATE' AND OLD.status IN ('quota_held', 'consent_held', 'failed', 'duplicate')
        AND NEW.retain_until IS NOT DISTINCT FROM OLD.retain_until THEN
    NEW.retain_until := NULL;
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_import_retention() FROM PUBLIC, anon, authenticated, service_role;
CREATE TRIGGER inbox_imports_retention BEFORE INSERT OR UPDATE OF status ON public.inbox_imports
  FOR EACH ROW EXECUTE FUNCTION public.inbox_import_retention();

-- The caller dismisses import p_import, which ended without an action they
-- could dismiss: consent_held, quota_held, failed or duplicate. It becomes
-- dismissed with resolved_at now (its retention counts from there), and is
-- no longer unresolved. Answers {import, unresolved} (the import as
-- inbox_state shows it). Dismissing it again answers the same. Refusals:
-- 'account_unavailable' (42501), 'invalid_request' (22023), 'not_found'
-- (P0002: no such import of the caller's; another account's is the same),
-- 'invalid_state' (P0001, DETAIL {"state"}: another status, a job still
-- running, or a live action: dismiss or undo the action instead).
CREATE FUNCTION public.inbox_dismiss_import(p_import uuid)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_imp public.inbox_imports%ROWTYPE;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_import IS NULL THEN
    RAISE EXCEPTION 'Invalid inbox import' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT * INTO v_imp FROM public.inbox_imports i WHERE i.id = p_import AND i.owner_id = v_uid FOR UPDATE;
  IF v_imp.id IS NULL THEN
    RAISE EXCEPTION 'Inbox import not found' USING ERRCODE = 'P0002', HINT = 'not_found';
  END IF;
  IF v_imp.status <> 'dismissed' THEN
    IF v_imp.status NOT IN ('consent_held', 'quota_held', 'failed', 'duplicate')
       OR EXISTS (SELECT 1 FROM public.inbox_jobs j WHERE j.import_id = v_imp.id AND j.state IN ('pending', 'leased'))
       OR EXISTS (SELECT 1 FROM public.inbox_actions a WHERE a.import_id = v_imp.id AND a.state IN ('proposed', 'approved', 'applying', 'applied')) THEN
      RAISE EXCEPTION 'This import can''t be dismissed' USING ERRCODE = 'P0001', HINT = 'invalid_state',
        DETAIL = json_build_object('state', v_imp.status)::text;
    END IF;
    UPDATE public.inbox_imports i SET status = 'dismissed', resolved_at = now() WHERE i.id = v_imp.id;
    PERFORM public.inbox_record_event(v_uid, v_imp.id, 'user', 'import.dismissed', jsonb_build_object('from', v_imp.status));
  END IF;
  RETURN json_build_object('import', public.inbox_import_json(v_imp.id), 'unresolved', public.inbox_unresolved(v_uid));
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_dismiss_import(uuid) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_dismiss_import(uuid) TO authenticated;

-- ── The consent resume (the review's Gap 1) ─────────────────────────────────

-- The caller, having consented, sends their consent_held imports back to
-- the queue, oldest first, each in the lane it was captured in, with a job
-- and no task: the worker reserves one only if the item needs the model, so
-- a held deterministic item still costs nothing and one past the month is
-- held as quota_held (the task, released when the hold began, is reserved
-- again in place: never a second charge). The app calls it only when the
-- person chooses to organise the held items, so consenting alone reads
-- nothing that was shared before. Only the caller's own imports; calling it
-- again finds none and changes nothing. Answers {resumed, unresolved}.
-- Refusals: 'account_unavailable' (42501), 'consent_required' (P0001: no
-- consent under the current policy version).
CREATE FUNCTION public.inbox_resume_consent_held()
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_import record;
  v_n integer := 0;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF NOT public.inbox_consent_ok(v_uid) THEN
    RAISE EXCEPTION 'Consent is needed first' USING ERRCODE = 'P0001', HINT = 'consent_required';
  END IF;
  -- The submit core's per-account lock: a resume and a capture of one account run one at a time.
  PERFORM pg_advisory_xact_lock(hashtextextended('clearlist-ai-tasks:' || v_uid::text, 0));
  FOR v_import IN SELECT i.id, i.lane FROM public.inbox_imports i WHERE i.owner_id = v_uid AND i.status = 'consent_held'
                  ORDER BY i.created_at, i.id FOR UPDATE LOOP
    CONTINUE WHEN EXISTS (SELECT 1 FROM public.inbox_jobs j WHERE j.import_id = v_import.id AND j.state IN ('pending', 'leased'));
    UPDATE public.inbox_imports i SET status = 'queued', last_error = NULL, retain_until = NULL WHERE i.id = v_import.id;
    INSERT INTO public.inbox_jobs (import_id, lane, created_at) VALUES (v_import.id, v_import.lane, clock_timestamp());
    PERFORM public.inbox_record_event(v_uid, v_import.id, 'user', 'import.resumed', jsonb_build_object('lane', v_import.lane, 'from', 'consent_held'));
    v_n := v_n + 1;
  END LOOP;
  RETURN json_build_object('resumed', v_n, 'unresolved', public.inbox_unresolved(v_uid));
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_resume_consent_held() FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_resume_consent_held() TO authenticated;

-- ── Lazy reservation (the review's Gap 2) ───────────────────────────────────

-- Whether capture key p_key has started its day's AI tasks (S1-L15): the
-- tasks of its imports reserved since 00:00 UTC, released ones included
-- (their calls were paid for). False without a key. Internal.
CREATE FUNCTION public.clearlist_inbox_key_capped(p_key uuid)
RETURNS boolean
LANGUAGE sql STABLE SET search_path = '' AS $$
  SELECT p_key IS NOT NULL AND (
    SELECT count(*) FROM public.inbox_imports i
    JOIN public.clearlist_ai_tasks t ON t.feature = 'inbox' AND t.unit_ref = i.id::text
    WHERE i.capture_key_id = p_key AND t.reserved_at >= date_trunc('day', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC'
  ) >= (SELECT g.key_daily_tasks FROM public.clearlist_inbox_guards g WHERE g.id);
$$;
REVOKE ALL ON FUNCTION public.clearlist_inbox_key_capped(uuid) FROM PUBLIC, anon, authenticated, service_role;

-- Reserves the AI task of leased job p_job (fencing token p_token) just
-- before its first model request: the worker calls it only once the
-- deterministic route has not settled the item. Under the account's lock
-- (clearlist_ai_reserve's, the submit core's), with the same caps and the
-- same lane fallback; the unit is the import, so a rerun, a replay or a
-- resume finds the same task and never charges twice. Answers one of:
-- - {reserved: true, existing, task_id, lane, moved: false}: call the model;
-- - {reserved: true, existing, task_id, lane, moved: true}: the reservation
--   fell back to the other lane; the job is moved there (pending at once,
--   no attempt used, the task on it) and this worker stops;
-- - {reserved: false, deferred: true, reason: 'key_daily_cap', run_after}:
--   the capture key that sent it has started its day's tasks; the job waits
--   for the next UTC day, no attempt used, no task;
-- - {reserved: false, deferred: false, reason: 'quota_exhausted' |
--   'spend_cap', resets_at}: no task left this month, or no money for one;
--   the job is done and the import quota_held (last_error the reason), and
--   the sweep resumes it when a task frees up.
-- 'stale_lease' (P0001) when the job isn't leased under p_token.
CREATE FUNCTION public.inbox_reserve_for_job(p_job uuid, p_token uuid)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_job public.inbox_jobs%ROWTYPE;
  v_imp public.inbox_imports%ROWTYPE;
  v_task public.clearlist_ai_tasks%ROWTYPE;
  v_res jsonb;
  v_lane text;
  v_until timestamptz;
BEGIN
  IF p_job IS NULL OR p_token IS NULL THEN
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

  v_res := public.clearlist_ai_reserve(v_imp.owner_id, 'inbox', v_imp.id::text, v_job.lane);
  IF NOT (v_res ->> 'reserved')::boolean THEN
    UPDATE public.inbox_jobs j SET state = 'done', lease_token = NULL, leased_until = NULL, last_error = v_res ->> 'reason' WHERE j.id = p_job;
    UPDATE public.inbox_imports i SET status = 'quota_held', last_error = v_res ->> 'reason', retain_until = NULL WHERE i.id = v_imp.id;
    PERFORM public.inbox_record_event(v_imp.owner_id, v_imp.id, 'system', 'import.held',
      jsonb_build_object('channel', v_imp.channel, 'kind', v_imp.kind, 'reason', v_res ->> 'reason'));
    RETURN jsonb_build_object('reserved', false, 'deferred', false, 'existing', false, 'task_id', NULL, 'lane', NULL, 'moved', false,
      'reason', v_res ->> 'reason', 'resets_at', v_res -> 'resets_at');
  END IF;

  v_lane := v_res ->> 'lane';
  UPDATE public.inbox_jobs j SET task_id = (v_res ->> 'task_id')::uuid WHERE j.id = p_job;
  IF NOT (v_res ->> 'existing')::boolean THEN
    PERFORM public.inbox_record_event(v_imp.owner_id, v_imp.id, 'system', 'task.reserved',
      jsonb_build_object('lane', v_lane, 'fallback', v_lane <> v_job.lane));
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
REVOKE ALL ON FUNCTION public.inbox_reserve_for_job(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_reserve_for_job(uuid, uuid) TO service_role;

-- 20261218100100's resume of p_owner's quota holds, unchanged but for one
-- rule: an import whose capture key has started its day's tasks waits
-- (S1-L15), so a held import never passes the key's cap.
CREATE OR REPLACE FUNCTION public.clearlist_inbox_resume_holds(p_owner uuid)
RETURNS integer
LANGUAGE plpgsql VOLATILE SET search_path = '' AS $$
DECLARE
  v_lane text := COALESCE((SELECT s.default_lane FROM public.inbox_settings s WHERE s.owner_id = p_owner), 'instant');
  v_import record;
  v_res jsonb;
  v_n integer := 0;
BEGIN
  FOR v_import IN SELECT i.id, i.channel, i.kind, i.capture_key_id FROM public.inbox_imports i
                  WHERE i.owner_id = p_owner AND i.status = 'quota_held' ORDER BY i.created_at, i.id LOOP
    CONTINUE WHEN public.clearlist_inbox_key_capped(v_import.capture_key_id);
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

-- 20261218100100's sweep, with two changes:
-- - single-flight (S1-M2, S1-L10): a sweep that finds another running
--   answers {..., skipped: true} at once, so two sweeps never take the same
--   owners' locks in opposite orders;
-- - an owner whose submit is running is skipped this run (pg_try), so the
--   sweep never waits on a user.
-- (A consent hold ends in 20261218110200's retention pass, not here.)
CREATE OR REPLACE FUNCTION public.inbox_sweep()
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
  IF NOT pg_try_advisory_xact_lock(hashtextextended('inbox-sweep', 0)) THEN
    RETURN jsonb_build_object('requeued', 0, 'dead', 0, 'released', 0, 'expired', 0, 'resumed', 0, 'skipped', true);
  END IF;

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
    CONTINUE WHEN NOT pg_try_advisory_xact_lock(hashtextextended('clearlist-ai-tasks:' || v_owner::text, 0));
    v_resumed := v_resumed + public.clearlist_inbox_resume_holds(v_owner);
  END LOOP;

  RETURN jsonb_build_object('requeued', v_requeued, 'dead', v_dead, 'released', v_released, 'expired', v_expired, 'resumed', v_resumed);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_sweep() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_sweep() TO service_role;

-- 20261218100100's completion, with one change (S1-L11): the status the
-- worker asks for is where the import starts, and an import with live
-- actions then follows them (inbox_refresh_import's rule). A device that
-- decided or acknowledged between inbox_worker_write and this call was not
-- counted then (the import was still processing); it is now, so a
-- dismissal or an apply is never overwritten. The answer and the event carry
-- the status the import ends in.
CREATE OR REPLACE FUNCTION public.inbox_complete_job(p_job uuid, p_token uuid, p_status text, p_charge boolean DEFAULT false, p_error text DEFAULT NULL)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_job public.inbox_jobs%ROWTYPE;
  v_task jsonb;
  v_owner uuid;
  v_error text;
  v_status text := p_status;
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
  IF p_status IN ('needs_review', 'ready') THEN
    v_status := public.inbox_refresh_import(v_job.import_id);
  END IF;
  PERFORM public.inbox_record_event(v_owner, v_job.import_id, 'system', 'job.completed',
    jsonb_build_object('job_id', p_job, 'status', v_status, 'charged', COALESCE(v_task ->> 'state' = 'settled', false)));
  RETURN jsonb_build_object('job_id', p_job, 'import_id', v_job.import_id, 'status', v_status, 'task_state', v_task ->> 'state');
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_complete_job(uuid, uuid, text, boolean, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_complete_job(uuid, uuid, text, boolean, text) TO service_role;

-- 20261218100300's load, with one key added: ceiling_pence, the owner's
-- tier's task ceiling, which the router plans with before a task exists
-- (the task's own ceiling is still what clearlist_ai_call_begin enforces).
CREATE OR REPLACE FUNCTION public.inbox_worker_load(p_job uuid, p_token uuid)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_job public.inbox_jobs%ROWTYPE;
  v_imp public.inbox_imports%ROWTYPE;
  v_att public.inbox_attachments%ROWTYPE;
  v_task public.clearlist_ai_tasks%ROWTYPE;
  v_ops public.clearlist_inbox_ops%ROWTYPE;
  v_set public.inbox_settings%ROWTYPE;
  v_ext public.inbox_extractions%ROWTYPE;
  v_ceiling numeric;
  v_flags jsonb;
  v_actions jsonb := '[]'::jsonb;
  v_related jsonb;
  v_trips jsonb;
BEGIN
  IF p_job IS NULL OR p_token IS NULL THEN
    RAISE EXCEPTION 'Invalid inbox worker call' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_job := public.clearlist_inbox_leased(p_job, p_token);
  SELECT * INTO v_imp FROM public.inbox_imports i WHERE i.id = v_job.import_id;
  SELECT * INTO v_att FROM public.inbox_attachments a
  WHERE a.import_id = v_imp.id AND a.deleted_at IS NULL ORDER BY a.created_at, a.id LIMIT 1;
  SELECT * INTO v_task FROM public.clearlist_ai_tasks t WHERE t.id = v_job.task_id;
  SELECT * INTO v_ops FROM public.clearlist_inbox_ops o WHERE o.id;
  SELECT * INTO v_set FROM public.inbox_settings s WHERE s.owner_id = v_imp.owner_id;
  SELECT t.task_ceiling_pence INTO v_ceiling FROM public.clearlist_plan_tiers t WHERE t.tier = COALESCE(v_task.tier, public.clearlist_plan_tier(v_imp.owner_id));
  SELECT COALESCE(jsonb_object_agg(f.key, public.inbox_flag_on(f.key, v_imp.owner_id)), '{}'::jsonb) INTO v_flags FROM public.clearlist_inbox_flags f;

  SELECT * INTO v_ext FROM public.inbox_extractions x
  WHERE x.import_id = v_imp.id AND x.validation ->> 'job_id' = p_job::text ORDER BY x.version DESC LIMIT 1;
  IF v_ext.id IS NOT NULL THEN
    SELECT COALESCE(jsonb_agg(jsonb_build_object('ordinal', a.ordinal, 'kind', a.kind, 'state', a.state, 'payload', a.payload) ORDER BY a.ordinal), '[]'::jsonb)
    INTO v_actions FROM public.inbox_actions a WHERE a.import_id = v_imp.id AND a.extraction_version = v_ext.version;
  END IF;

  SELECT COALESCE(jsonb_agg(jsonb_build_object('id', r.id, 'status', r.status, 'content_hash', r.content_hash, 'url', r.url,
      'created_at', r.created_at, 'domain', r.domain, 'draft', r.draft, 'evidence', r.evidence, 'trip_id', r.trip_id)
    ORDER BY r.created_at DESC, r.id DESC), '[]'::jsonb) INTO v_related
  FROM (
    SELECT i.id, i.status, i.content_hash, i.url, i.created_at, e.domain, e.draft, e.evidence,
      (SELECT a.payload #>> '{new_ids,trip}' FROM public.inbox_actions a
        WHERE a.import_id = i.id AND a.extraction_version = e.version AND a.state <> 'superseded' ORDER BY a.ordinal LIMIT 1) AS trip_id
    FROM public.inbox_imports i
    LEFT JOIN LATERAL (SELECT x.* FROM public.inbox_extractions x WHERE x.import_id = i.id ORDER BY x.version DESC LIMIT 1) e ON true
    WHERE i.owner_id = v_imp.owner_id AND i.id <> v_imp.id AND (i.created_at, i.id) < (v_imp.created_at, v_imp.id)
    ORDER BY i.created_at DESC, i.id DESC LIMIT 200
  ) r;

  SELECT COALESCE(jsonb_agg(jsonb_build_object('id', t.id, 'name', t.name,
      'stops', (SELECT COALESCE(jsonb_agg(s.name), '[]'::jsonb) FROM (SELECT l.name FROM public.grocery_lists l
                WHERE l.parent_list_id = t.id AND l.deleted_at IS NULL ORDER BY l.name LIMIT 20) s),
      'plans', (SELECT COALESCE(jsonb_agg(p.name), '[]'::jsonb) FROM (SELECT li.name FROM public.list_items li
                JOIN public.grocery_lists l ON l.id = li.list_id
                WHERE li.deleted_at IS NULL AND l.deleted_at IS NULL
                  AND (l.id = t.id OR l.parent_list_id = t.id OR l.parent_list_id IN (SELECT c.id FROM public.grocery_lists c WHERE c.parent_list_id = t.id))
                ORDER BY li.created_at, li.id LIMIT 100) p))
    ORDER BY t.name, t.id), '[]'::jsonb) INTO v_trips
  FROM (SELECT g.id, g.name FROM public.grocery_lists g
        JOIN public.list_shares me ON me.list_id = g.id AND me.user_id = v_imp.owner_id
        WHERE g.layout = 'itinerary' AND g.parent_list_id IS NULL AND g.deleted_at IS NULL
          AND EXISTS (SELECT 1 FROM public.list_shares o WHERE o.list_id = g.id AND o.user_id <> v_imp.owner_id)
        ORDER BY g.name, g.id LIMIT 20) t;

  RETURN jsonb_build_object(
    'job', jsonb_build_object('id', v_job.id, 'attempts', v_job.attempts, 'lane', v_job.lane, 'carry', v_job.carry),
    'import', jsonb_build_object('id', v_imp.id, 'owner_id', v_imp.owner_id, 'kind', v_imp.kind, 'channel', v_imp.channel,
      'status', v_imp.status, 'lane', v_imp.lane, 'content_hash', v_imp.content_hash, 'text_body', v_imp.text_body, 'url', v_imp.url,
      'source', v_imp.source, 'captured_at', v_imp.captured_at, 'created_at', v_imp.created_at),
    'attachment', CASE WHEN v_att.id IS NULL THEN NULL ELSE jsonb_build_object('id', v_att.id, 'object_path', v_att.object_path,
      'sniffed_mime', v_att.sniffed_mime, 'declared_mime', v_att.declared_mime, 'byte_size', v_att.byte_size,
      'page_count', v_att.page_count, 'sidecar_text', v_att.sidecar_text) END,
    'consent', public.inbox_consent_ok(v_imp.owner_id),
    'settings', jsonb_build_object('smart_filing', COALESCE(v_set.smart_filing, false), 'auto_file', COALESCE(v_set.auto_file, false)),
    'flags', v_flags,
    'ops', jsonb_build_object('breaker_open', v_ops.breaker_open, 'model_classify', v_ops.model_classify,
      'model_extract', v_ops.model_extract, 'model_escalate', v_ops.model_escalate, 'usd_per_gbp', v_ops.usd_per_gbp),
    'ceiling_pence', v_ceiling,
    'task', CASE WHEN v_task.id IS NULL THEN NULL ELSE jsonb_build_object('id', v_task.id, 'state', v_task.state, 'lane', v_task.lane,
      'ceiling_micro_usd', v_task.ceiling_micro_usd, 'cost_micro_usd', v_task.cost_micro_usd, 'ceiling_pence', v_ceiling) END,
    'extraction', CASE WHEN v_ext.id IS NULL THEN NULL ELSE jsonb_build_object('version', v_ext.version, 'kind', v_ext.kind,
      'model', v_ext.model, 'prompt_version', v_ext.prompt_version, 'schema_version', v_ext.schema_version, 'domain', v_ext.domain,
      'draft', v_ext.draft, 'evidence', v_ext.evidence, 'validation', v_ext.validation) END,
    'actions', v_actions,
    'related', v_related,
    'shared_trips', v_trips);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_worker_load(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_worker_load(uuid, uuid) TO service_role;

-- 20261218100100's submit core, with two changes:
-- - lazy reservation: a new, non-duplicate import is queued with a job and
--   no task, in the account's default lane, whatever is left of the month
--   (the worker reserves a task only if the item needs the model); so no
--   capture is quota_held here, and the event import.queued has no fallback;
-- - the kick (S1-L2): kick is true only when this request queued a new
--   import on the instant lane, never for a replay. Each uploads entry says
--   whether storing its original lets an import waiting on the instant lane
--   run (kick), so the caller asks for a pass only when it stored a missing
--   original.
-- Everything else (the checks, idempotency, dedupe, the limits and the
-- answer) is unchanged.
CREATE OR REPLACE FUNCTION public.inbox_submit_core(p_owner uuid, p_channel text, p_envelope jsonb, p_attachments jsonb DEFAULT '[]'::jsonb,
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
      FOR v_attachment IN SELECT * FROM public.inbox_attachments a WHERE a.import_id = v_import.id AND a.deleted_at IS NULL
                          ORDER BY a.created_at, a.id LOOP
        v_uploads := v_uploads || jsonb_build_array(jsonb_build_object('item_id', v_import.item_id, 'import_id', v_import.id,
          'attachment_id', v_attachment.id, 'object_path', v_attachment.object_path,
          'kick', v_import.status = 'queued' AND v_import.lane = 'instant'));
      END LOOP;
      CONTINUE;
    END IF;
    v_kind := v_item ->> 'kind';
    v_hash := v_hashes[i + 1];

    -- Dedupe first: no job or stored copy for a duplicate.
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
        'attachment_id', v_attachment.id, 'object_path', v_attachment.object_path, 'kick', v_lane = 'instant'));
    END IF;

    IF v_dup IS NOT NULL THEN
      PERFORM public.inbox_record_event(p_owner, v_import.id, 'system', 'import.duplicate',
        jsonb_build_object('channel', p_channel, 'kind', v_kind, 'duplicate_of', v_dup));
    ELSE
      -- Queued with a job and no task: the worker reserves one only if the item needs the model.
      UPDATE public.inbox_imports im SET status = 'queued' WHERE im.id = v_import.id RETURNING * INTO v_import;
      INSERT INTO public.inbox_jobs (import_id, lane, created_at) VALUES (v_import.id, v_lane, clock_timestamp());
      PERFORM public.inbox_record_event(p_owner, v_import.id, 'system', 'import.queued',
        jsonb_build_object('channel', p_channel, 'kind', v_kind, 'lane', v_lane));
      v_kick := v_kick OR v_lane = 'instant';
    END IF;
    v_out := v_out || jsonb_build_array(jsonb_build_object('item_id', v_import.item_id, 'import_id', v_import.id, 'status', v_import.status));
  END LOOP;

  RETURN jsonb_build_object('v', 1, 'capture_id', v_capture, 'imports', v_out, 'replay', v_new = 0, 'kick', v_kick, 'uploads', v_uploads);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_submit_core(uuid, text, jsonb, jsonb, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_submit_core(uuid, text, jsonb, jsonb, uuid) TO service_role;

-- ── The API's reads and throttle (S1-L12, S1-L2) ────────────────────────────

-- The retained original of p_owner's import p_import, as inbox_state shows
-- it ({attachment_id, mime, byte_size, page_count}), or null when the import
-- isn't p_owner's, has no original, or the original was purged. inbox-api
-- refuses before it touches Storage when it is null.
CREATE FUNCTION public.inbox_import_original(p_owner uuid, p_import uuid)
RETURNS jsonb
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT jsonb_build_object('attachment_id', a.id, 'mime', a.sniffed_mime, 'byte_size', a.byte_size, 'page_count', a.page_count)
  FROM public.inbox_imports i
  JOIN public.inbox_attachments a ON a.import_id = i.id AND a.owner_id = i.owner_id
  WHERE p_owner IS NOT NULL AND i.id = p_import AND i.owner_id = p_owner AND a.deleted_at IS NULL AND public.clearlist_user_active(p_owner)
  ORDER BY a.created_at, a.id LIMIT 1;
$$;
REVOKE ALL ON FUNCTION public.inbox_import_original(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_import_original(uuid, uuid) TO service_role;

-- Whether p_owner may kick the worker now (inbox-api {"op":"kick"}): once
-- per kick_interval_s for each user, whichever isolate answers, so the
-- throttle no longer resets with an isolate or for every user at once.
-- {allowed: true, retry_after: 0} records the kick (the event
-- worker.kicked); otherwise {allowed: false, retry_after: seconds}.
CREATE FUNCTION public.inbox_kick_allowed(p_owner uuid)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_interval interval;
  v_last timestamptz;
BEGIN
  IF p_owner IS NULL THEN
    RAISE EXCEPTION 'Invalid kick' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF NOT public.clearlist_user_active(p_owner) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended('inbox-kick:' || p_owner::text, 0));
  SELECT make_interval(secs => g.kick_interval_s) INTO v_interval FROM public.clearlist_inbox_guards g WHERE g.id;
  SELECT max(e.created_at) INTO v_last FROM public.inbox_events e
  WHERE e.owner_id = p_owner AND e.event = 'worker.kicked' AND e.created_at > now() - v_interval;
  IF v_last IS NOT NULL THEN
    RETURN jsonb_build_object('allowed', false, 'retry_after', greatest(1, ceil(extract(epoch FROM v_last + v_interval - now())))::integer);
  END IF;
  PERFORM public.inbox_record_event(p_owner, NULL, 'user', 'worker.kicked', '{}'::jsonb);
  RETURN jsonb_build_object('allowed', true, 'retry_after', 0);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_kick_allowed(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_kick_allowed(uuid) TO service_role;

-- ── Capture keys (S1-L15) ───────────────────────────────────────────────────

-- 20261218100000's resolve, with one rule added: a key unused for
-- key_idle_days (90 by default; counted from its last use, or from when it
-- was made) is refused like an expired one. The app registers a new key on
-- its next open after a 401, so only an abandoned key stops for good.
CREATE OR REPLACE FUNCTION public.inbox_resolve_capture_key(p_token text)
RETURNS TABLE (owner_id uuid, key_id uuid, platform text, device_id uuid)
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_token text := lower(p_token);
  v_key public.inbox_capture_keys%ROWTYPE;
BEGIN
  IF v_token IS NULL OR v_token !~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\.[0-9a-f]{64}$' THEN
    RETURN;
  END IF;
  SELECT * INTO v_key FROM public.inbox_capture_keys k WHERE k.id = split_part(v_token, '.', 1)::uuid;
  IF NOT FOUND OR v_key.revoked_at IS NOT NULL OR v_key.expires_at <= now()
     OR COALESCE(v_key.last_used_at, v_key.created_at)
        <= now() - make_interval(days => COALESCE((SELECT g.key_idle_days FROM public.clearlist_inbox_guards g WHERE g.id), 90))
     OR v_key.key_hash <> encode(extensions.digest(split_part(v_token, '.', 2), 'sha256'), 'hex')
     OR NOT public.clearlist_user_active(v_key.owner_id) THEN
    RETURN;
  END IF;
  UPDATE public.inbox_capture_keys k SET last_used_at = now()
  WHERE k.id = v_key.id AND (k.last_used_at IS NULL OR k.last_used_at < now() - interval '1 minute');
  owner_id := v_key.owner_id;
  key_id := v_key.id;
  platform := v_key.platform;
  device_id := v_key.device_id;
  RETURN NEXT;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_resolve_capture_key(text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_resolve_capture_key(text) TO service_role;

-- ── Retention's storage half and text retention (S1-15, after S2-12) ───────

-- The instant kick also runs when the retention purge queue
-- (20261218110200's inbox_storage_purge) has objects to remove: each
-- instant pass drains it through the Storage API after its jobs
-- (inbox-worker, drainStoragePurge), so retention removes the bytes even
-- when no capture is waiting. Otherwise 20261218100100's body.
CREATE OR REPLACE FUNCTION public.clearlist_inbox_kick(p_mode text)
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
                            OR EXISTS (SELECT 1 FROM public.inbox_storage_purge q WHERE q.claimed_at IS NULL OR q.claimed_at < now() - interval '10 minutes')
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

-- When the retention pass blanked an import's body (S1-15): text and URL
-- imports follow the owner's retention_days as originals do. A blanked
-- import keeps its row (status, hash, ledger, history) without its text,
-- URL or source names and links; the two kind checks allow it from then on.
ALTER TABLE public.inbox_imports ADD COLUMN body_purged_at timestamptz;
ALTER TABLE public.inbox_imports DROP CONSTRAINT inbox_imports_text_kind,
  ADD CONSTRAINT inbox_imports_text_kind CHECK (kind <> 'text' OR text_body IS NOT NULL OR body_purged_at IS NOT NULL);
ALTER TABLE public.inbox_imports DROP CONSTRAINT inbox_imports_url_kind,
  ADD CONSTRAINT inbox_imports_url_kind CHECK (kind <> 'url' OR url IS NOT NULL OR body_purged_at IS NOT NULL);

-- 20261218110200's retention pass, with one step added after the originals
-- (2b, bodies): an ended import past its owner's retention_days (the same
-- clock as its originals) loses its text body, its URL, and the file name,
-- title and links in its source; body_purged_at is stamped and an event
-- body.deleted {retention_days} written. It answers one more key, bodies.
-- Before this, a text or URL import's body stayed until the account went.
CREATE OR REPLACE FUNCTION public.clearlist_inbox_retention_purge(p_now timestamptz)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SET search_path = '' AS $$
DECLARE
  v_hold_days integer := (SELECT o.quota_hold_days FROM public.clearlist_inbox_ops o WHERE o.id);
  v_row record;
  v_holds integer := 0;
  v_originals integer := 0;
  v_bodies integer := 0;
  v_orphans integer := 0;
  v_events integer := 0;
  v_notes integer := 0;
  v_jobs integer := 0;
  v_batches integer := 0;
  v_log integer := 0;
BEGIN
  IF p_now IS NULL OR NOT isfinite(p_now) THEN
    RAISE EXCEPTION 'Invalid retention pass' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;

  FOR v_row IN SELECT i.id, i.owner_id, i.status FROM public.inbox_imports i
               WHERE (i.status = 'quota_held' AND i.retain_until < p_now)
                  OR (i.status = 'consent_held' AND i.updated_at < p_now - make_interval(days => v_hold_days))
               ORDER BY i.created_at, i.id LIMIT 1000 FOR UPDATE SKIP LOCKED LOOP
    UPDATE public.inbox_imports i SET status = 'failed', last_error = 'hold_expired' WHERE i.id = v_row.id;
    PERFORM public.inbox_record_event(v_row.owner_id, v_row.id, 'system', 'import.hold_expired',
      jsonb_build_object('hold', CASE v_row.status WHEN 'quota_held' THEN 'quota' ELSE 'consent' END));
    v_holds := v_holds + 1;
  END LOOP;

  FOR v_row IN SELECT a.id, a.import_id, a.owner_id, a.object_path, r.days
               FROM public.inbox_attachments a
               JOIN public.inbox_imports i ON i.id = a.import_id AND i.owner_id = a.owner_id
               LEFT JOIN public.inbox_settings s ON s.owner_id = a.owner_id
               CROSS JOIN LATERAL (SELECT COALESCE(s.retention_days, 30) AS days) r
               WHERE a.deleted_at IS NULL AND i.status IN ('filed', 'dismissed', 'undone', 'duplicate', 'failed')
                 AND COALESCE(CASE WHEN i.status IN ('filed', 'dismissed', 'undone') THEN i.resolved_at END, i.updated_at)
                     <= p_now - make_interval(days => r.days)
               ORDER BY a.created_at, a.id LIMIT 1000 FOR UPDATE OF a, i SKIP LOCKED LOOP
    UPDATE public.inbox_attachments a SET deleted_at = now(), sidecar_text = NULL WHERE a.id = v_row.id;
    INSERT INTO public.inbox_storage_purge (object_path, owner_id, attachment_id, reason)
    VALUES (v_row.object_path, v_row.owner_id, v_row.id, 'retention') ON CONFLICT (object_path) DO NOTHING;
    PERFORM public.inbox_record_event(v_row.owner_id, v_row.import_id, 'system', 'original.deleted',
      jsonb_build_object('attachment_id', v_row.id, 'retention_days', v_row.days));
    v_originals := v_originals + 1;
  END LOOP;

  -- 2b (S1-15). Bodies: the same rule for what the import itself keeps of the capture. Its text, its URL and the
  -- names and links in its source go (time_zone and locale stay); the row stays, minimal, for the history and the ledger.
  FOR v_row IN SELECT i.id, i.owner_id, r.days
               FROM public.inbox_imports i
               LEFT JOIN public.inbox_settings s ON s.owner_id = i.owner_id
               CROSS JOIN LATERAL (SELECT COALESCE(s.retention_days, 30) AS days) r
               WHERE i.body_purged_at IS NULL AND i.status IN ('filed', 'dismissed', 'undone', 'duplicate', 'failed')
                 AND COALESCE(CASE WHEN i.status IN ('filed', 'dismissed', 'undone') THEN i.resolved_at END, i.updated_at)
                     <= p_now - make_interval(days => r.days)
               ORDER BY i.created_at, i.id LIMIT 1000 FOR UPDATE OF i SKIP LOCKED LOOP
    UPDATE public.inbox_imports i SET text_body = NULL, url = NULL, body_purged_at = now(),
      source = i.source - ARRAY['name', 'title', 'source_title', 'source_url']
    WHERE i.id = v_row.id;
    PERFORM public.inbox_record_event(v_row.owner_id, v_row.id, 'system', 'body.deleted', jsonb_build_object('retention_days', v_row.days));
    v_bodies := v_bodies + 1;
  END LOOP;

  WITH found AS (
    SELECT o.name, u.id AS owner_id FROM storage.objects o
    JOIN auth.users u ON u.id = CASE WHEN split_part(o.name, '/', 1) ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
                                     THEN split_part(o.name, '/', 1)::uuid END
    WHERE o.bucket_id = 'inbox-private' AND char_length(o.name) BETWEEN 38 AND 1024 AND o.name !~ '[\u0001-\u001f\u007f]'
      AND NOT EXISTS (SELECT 1 FROM public.inbox_attachments a WHERE a.object_path = o.name AND a.deleted_at IS NULL)
      AND NOT EXISTS (SELECT 1 FROM public.inbox_storage_purge q WHERE q.object_path = o.name)
    ORDER BY o.name LIMIT 1000
  ), queued AS (
    INSERT INTO public.inbox_storage_purge (object_path, owner_id, reason) SELECT f.name, f.owner_id, 'orphan' FROM found f
    ON CONFLICT (object_path) DO NOTHING RETURNING 1
  )
  SELECT count(*) INTO v_orphans FROM queued;

  DELETE FROM public.inbox_events e WHERE e.id IN (
    SELECT x.id FROM public.inbox_events x WHERE x.created_at < p_now - interval '365 days' ORDER BY x.created_at, x.id LIMIT 10000);
  GET DIAGNOSTICS v_events = ROW_COUNT;
  DELETE FROM public.inbox_notifications n WHERE n.id IN (
    SELECT x.id FROM public.inbox_notifications x WHERE x.created_at < p_now - interval '90 days' ORDER BY x.created_at, x.id LIMIT 10000);
  GET DIAGNOSTICS v_notes = ROW_COUNT;
  DELETE FROM public.inbox_jobs j WHERE j.id IN (
    SELECT x.id FROM public.inbox_jobs x
    WHERE (x.state = 'done' AND x.updated_at < p_now - interval '30 days') OR (x.state = 'dead' AND x.updated_at < p_now - interval '90 days')
    ORDER BY x.updated_at, x.id LIMIT 10000);
  GET DIAGNOSTICS v_jobs = ROW_COUNT;
  DELETE FROM public.inbox_batches b WHERE b.id IN (
    SELECT x.id FROM public.inbox_batches x WHERE x.state IN ('ended', 'failed') AND x.ended_at < p_now - interval '30 days'
    ORDER BY x.ended_at, x.id LIMIT 10000);
  GET DIAGNOSTICS v_batches = ROW_COUNT;
  DELETE FROM public.clearlist_inbox_ops_log l WHERE l.id IN (
    SELECT x.id FROM public.clearlist_inbox_ops_log x WHERE x.at < p_now - interval '400 days' ORDER BY x.at, x.id LIMIT 10000);
  GET DIAGNOSTICS v_log = ROW_COUNT;

  RETURN jsonb_build_object('holds_expired', v_holds, 'originals', v_originals, 'bodies', v_bodies, 'orphans', v_orphans, 'events', v_events,
    'notifications', v_notes, 'jobs', v_jobs, 'batches', v_batches, 'ops_log', v_log);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_inbox_retention_purge(timestamptz) FROM PUBLIC, anon, authenticated, service_role;

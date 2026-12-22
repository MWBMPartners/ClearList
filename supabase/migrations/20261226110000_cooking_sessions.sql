-- Cooking together (ClearList V2 phase 6; docs/clearlist-v2/ARCHITECTURE.md A6; contract android/docs/API_CONTRACT.md
-- §15.6). NOT APPLIED to any database. Needs 20261223100000_projects.
--
-- A cooking session is an append-only log of taps on a shared project, not a list: see A6 for why. It holds the plan
-- everyone's phone schedules from (CookPlan's input: dishes, steps and the serving time), who is cooking, and the
-- events (started, paused, resumed, finished, reopened). No state is stored: every phone replays the events, so two
-- cooks finishing one step, a repeat and a late delivery all come to the same answer everywhere.
--
-- - Time is the server's. A phone says how many seconds ago a tap was, never what its clock says, and which events it
--   had seen. The server stamps the tap: never in the future of the send, never before the session, and always after
--   the events on that step its sender had seen or sent. A timer is worked out from those stamps and rings on the
--   phone, app open or not.
-- - Order is seq, given under the project's row lock, so a reader's cursor misses nothing.
-- - Owners and editors start, tap and end; viewers watch; someone removed is refused at the next call, whatever they
--   had queued. What they tapped before stays.
-- - One live session per project. It ends when someone who can edit ends it, or by itself 12 hours after the serving
--   time. It is deleted a day after that, with its project, or with the account of whoever started it.
-- - Clients can't read the tables. Nothing is published: a change touches the project's row, as a link does.
-- - The plan is checked against a list of allowed keys, so a recipe's dietary notes can't travel in one.
--
-- Released apps see none of this. Personal projects cook on the device, with the same rules and no server.
--
-- Step A. Non-destructive and re-runnable: three tables, three RPCs, two internal functions, one hourly job, and the
-- export edited where it stands.

CREATE TABLE IF NOT EXISTS public.cooking_sessions (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id uuid NOT NULL REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  -- The plan is this person's to give (it can hold their private recipe's steps), so it goes with their account.
  started_by uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  plan text NOT NULL CONSTRAINT cooking_sessions_plan_size CHECK (octet_length(plan) BETWEEN 2 AND 300000),
  created_at timestamptz NOT NULL DEFAULT now(),
  expires_at timestamptz NOT NULL,
  ended_at timestamptz,
  CONSTRAINT cooking_sessions_expiry_range CHECK (expires_at > created_at AND expires_at <= created_at + interval '8 days')
);
CREATE UNIQUE INDEX IF NOT EXISTS cooking_sessions_live ON public.cooking_sessions (project_id) WHERE ended_at IS NULL;
CREATE INDEX IF NOT EXISTS cooking_sessions_project ON public.cooking_sessions (project_id);
CREATE INDEX IF NOT EXISTS cooking_sessions_started_by ON public.cooking_sessions (started_by, created_at);

-- Who cooks, in the plan's order. A deleted account leaves its place empty, so the others' suggested steps don't move.
CREATE TABLE IF NOT EXISTS public.cooking_cooks (
  session_id uuid NOT NULL REFERENCES public.cooking_sessions(id) ON DELETE CASCADE,
  position smallint NOT NULL CONSTRAINT cooking_cooks_position_range CHECK (position BETWEEN 0 AND 19),
  user_id uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  PRIMARY KEY (session_id, position)
);
CREATE INDEX IF NOT EXISTS cooking_cooks_user ON public.cooking_cooks (user_id) WHERE user_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS public.cooking_events (
  session_id uuid NOT NULL REFERENCES public.cooking_sessions(id) ON DELETE CASCADE,
  seq integer NOT NULL CONSTRAINT cooking_events_seq_range CHECK (seq BETWEEN 1 AND 2000),
  -- Made by the phone at the tap: a retry is the same event.
  id uuid NOT NULL,
  kind text NOT NULL CONSTRAINT cooking_events_kind_check CHECK (kind IN ('started', 'paused', 'resumed', 'finished', 'reopened')),
  step text NOT NULL CONSTRAINT cooking_events_step_length CHECK (char_length(step) BETWEEN 1 AND 120),
  at bigint NOT NULL, -- seconds since 1970, the server's clock
  by_user uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (session_id, seq),
  CONSTRAINT cooking_events_once UNIQUE (session_id, id)
);
CREATE INDEX IF NOT EXISTS cooking_events_by ON public.cooking_events (by_user) WHERE by_user IS NOT NULL;

DO $$
DECLARE
  t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['cooking_sessions', 'cooking_cooks', 'cooking_events'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('REVOKE ALL ON TABLE public.%I FROM PUBLIC, anon, authenticated, service_role', t);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO service_role', t);
    EXECUTE format('DROP POLICY IF EXISTS "clearlist: active account" ON public.%I', t);
    EXECUTE format('CREATE POLICY "clearlist: active account" ON public.%I AS RESTRICTIVE FOR ALL TO authenticated '
      'USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()))', t);
  END LOOP;
END $$;

-- ── RPCs ────────────────────────────────────────────────────────────────────

-- Common refusals: 42501 account_unavailable (no session, or an account being deleted); 22023 invalid_request;
-- 42501 forbidden (not on the live project, or no such project: one answer); 42501 read_only (a viewer, for a write).
-- No message holds any of the plan's text. A write locks the project's row first, then reads the role again.

-- What a phone gets of session p_session after event p_after: {"sessionId", "projectId", "now", "startedAt",
-- "expiresAt", "endedAt", "plan", "cooks": [{"id", "onProject"}], "events": [{"seq", "id", "kind", "step", "at",
-- "by"}]}. Times are whole seconds since 1970. plan is null unless p_after is 0. A cook's id, or an event's by, is null
-- once the account is gone. No such session: sessionId null, and now. Internal.
CREATE OR REPLACE FUNCTION public.clearlist_cook_state(p_project uuid, p_session uuid, p_after integer) RETURNS jsonb
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT COALESCE((
    SELECT jsonb_build_object('sessionId', s.id, 'projectId', p_project, 'now', floor(extract(epoch FROM now()))::bigint,
      'startedAt', floor(extract(epoch FROM s.created_at))::bigint, 'expiresAt', floor(extract(epoch FROM s.expires_at))::bigint,
      'endedAt', floor(extract(epoch FROM COALESCE(s.ended_at, CASE WHEN s.expires_at <= now() THEN s.expires_at END)))::bigint,
      'plan', CASE WHEN p_after = 0 THEN s.plan END,
      'cooks', (SELECT jsonb_agg(jsonb_build_object('id', c.user_id,
                  'onProject', public.clearlist_list_role(p_project, c.user_id) IS NOT NULL) ORDER BY c.position)
                FROM public.cooking_cooks c WHERE c.session_id = s.id),
      'events', COALESCE((SELECT jsonb_agg(jsonb_build_object('seq', e.seq, 'id', e.id, 'kind', e.kind, 'step', e.step,
                  'at', e.at, 'by', e.by_user) ORDER BY e.seq)
                FROM public.cooking_events e WHERE e.session_id = s.id AND e.seq > p_after), '[]'::jsonb))
    FROM public.cooking_sessions s WHERE s.id = p_session AND s.project_id = p_project),
    jsonb_build_object('sessionId', NULL, 'projectId', p_project, 'now', floor(extract(epoch FROM now()))::bigint));
$$;
REVOKE ALL ON FUNCTION public.clearlist_cook_state(uuid, uuid, integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_cook_state(uuid, uuid, integer) TO service_role;

-- Starts cooking on p_project, or joins the session already live there (both people who tap Start get the same one).
-- p_plan is {"version": 1, "serveAt", "equipment": {name: count}, "dishes": [{"key", "title", "servings", "ingredients"}],
-- "steps": [{"id", "dish", "text", "minutes", "handsOn", "after", "equipment"}]}, and no other key anywhere: what every
-- member of the project will read. p_cooks: who cooks, in order; each can edit the project. Returns clearlist_cook_state
-- from the start, with "started" (false: joined, and the plan sent wasn't used). Further refusals: 23514 not_a_project;
-- 23514 not_a_cook; 23514 too_many (20 starts a day).
CREATE OR REPLACE FUNCTION public.clearlist_cook_start(p_project uuid, p_plan text, p_cooks uuid[]) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_now bigint := floor(extract(epoch FROM now()))::bigint;
  v_plan jsonb;
  v_serve numeric;
  v_ok boolean := false;
  v_layout text;
  v_role text;
  v_id uuid;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_project IS NULL OR p_plan IS NULL OR octet_length(p_plan) > 300000 OR COALESCE(array_ndims(p_cooks), 0) <> 1
     OR cardinality(p_cooks) > 20 OR array_position(p_cooks, NULL) IS NOT NULL
     OR (SELECT count(DISTINCT c) FROM unnest(p_cooks) c) <> cardinality(p_cooks) THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  BEGIN
    v_plan := p_plan::jsonb;
    v_serve := (v_plan->>'serveAt')::numeric;
    v_ok := COALESCE(jsonb_typeof(v_plan) = 'object' AND v_plan->'version' = '1'::jsonb
      AND v_plan - ARRAY['version', 'serveAt', 'equipment', 'dishes', 'steps'] = '{}'::jsonb
      AND jsonb_typeof(v_plan->'serveAt') = 'number' AND v_serve = trunc(v_serve) AND v_serve BETWEEN v_now - 86400 AND v_now + 604800
      AND jsonb_typeof(v_plan->'equipment') = 'object' AND jsonb_typeof(v_plan->'dishes') = 'array' AND jsonb_typeof(v_plan->'steps') = 'array'
      AND jsonb_array_length(v_plan->'dishes') BETWEEN 1 AND 20 AND jsonb_array_length(v_plan->'steps') BETWEEN 1 AND 200
      AND NOT EXISTS (SELECT 1 FROM jsonb_each(v_plan->'equipment') q
        WHERE char_length(q.key) NOT BETWEEN 1 AND 40 OR jsonb_typeof(q.value) <> 'number' OR (q.value #>> '{}')::numeric NOT BETWEEN 0 AND 100)
      AND NOT EXISTS (SELECT 1 FROM jsonb_array_elements(v_plan->'dishes') d
        WHERE NOT COALESCE(jsonb_typeof(d) = 'object' AND d - ARRAY['key', 'title', 'servings', 'ingredients'] = '{}'::jsonb
          AND jsonb_typeof(d->'key') = 'string' AND char_length(d->>'key') BETWEEN 1 AND 40
          AND jsonb_typeof(d->'title') = 'string' AND char_length(d->>'title') <= 300
          AND (d->'servings' IS NULL OR (jsonb_typeof(d->'servings') = 'number' AND (d->>'servings')::numeric BETWEEN 1 AND 100000))
          AND jsonb_typeof(d->'ingredients') = 'array' AND jsonb_array_length(d->'ingredients') <= 500
          AND NOT EXISTS (SELECT 1 FROM jsonb_array_elements(d->'ingredients') i WHERE jsonb_typeof(i) <> 'string'), false))
      AND NOT EXISTS (SELECT 1 FROM jsonb_array_elements(v_plan->'steps') s
        WHERE NOT COALESCE(jsonb_typeof(s) = 'object' AND s - ARRAY['id', 'dish', 'text', 'minutes', 'handsOn', 'after', 'equipment'] = '{}'::jsonb
          AND jsonb_typeof(s->'id') = 'string' AND char_length(s->>'id') BETWEEN 1 AND 120
          AND jsonb_typeof(s->'dish') = 'string' AND jsonb_typeof(s->'text') = 'string' AND jsonb_typeof(s->'handsOn') = 'boolean'
          AND jsonb_typeof(s->'minutes') = 'number' AND (s->>'minutes')::numeric BETWEEN 1 AND 10080
          AND jsonb_typeof(s->'after') = 'array' AND jsonb_typeof(s->'equipment') = 'array'
          AND NOT EXISTS (SELECT 1 FROM jsonb_array_elements((s->'after') || (s->'equipment')) x WHERE jsonb_typeof(x) <> 'string'), false))
      AND (SELECT count(DISTINCT s->>'id') FROM jsonb_array_elements(v_plan->'steps') s) = jsonb_array_length(v_plan->'steps'), false);
  EXCEPTION WHEN data_exception OR program_limit_exceeded THEN
    v_ok := false;
  END;
  IF NOT v_ok THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;

  IF public.clearlist_list_role(p_project, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  SELECT l.layout INTO v_layout FROM public.grocery_lists l WHERE l.id = p_project AND l.deleted_at IS NULL FOR NO KEY UPDATE;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  v_role := public.clearlist_list_role(p_project, v_uid);
  IF v_role IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  IF v_role NOT IN ('owner', 'editor') THEN
    RAISE EXCEPTION 'You can only view this list' USING ERRCODE = '42501', HINT = 'read_only';
  END IF;
  IF v_layout IS DISTINCT FROM 'project' THEN
    RAISE EXCEPTION 'clearlist_cook: not a project' USING ERRCODE = '23514', HINT = 'not_a_project';
  END IF;

  UPDATE public.cooking_sessions s SET ended_at = s.expires_at
  WHERE s.project_id = p_project AND s.ended_at IS NULL AND s.expires_at <= now();
  SELECT s.id INTO v_id FROM public.cooking_sessions s WHERE s.project_id = p_project AND s.ended_at IS NULL;
  IF FOUND THEN
    RETURN (public.clearlist_cook_state(p_project, v_id, 0) || jsonb_build_object('started', false))::json;
  END IF;
  IF EXISTS (SELECT 1 FROM unnest(p_cooks) c
             WHERE COALESCE(public.clearlist_list_role(p_project, c), '') NOT IN ('owner', 'editor') OR NOT public.clearlist_user_active(c)) THEN
    RAISE EXCEPTION 'clearlist_cook: a cook can edit the project' USING ERRCODE = '23514', HINT = 'not_a_cook';
  END IF;
  -- One person's starts on several projects queue here.
  PERFORM pg_advisory_xact_lock(hashtextextended('cook-start:' || v_uid::text, 0));
  IF (SELECT count(*) FROM public.cooking_sessions s WHERE s.started_by = v_uid AND s.created_at > now() - interval '24 hours') >= 20 THEN
    RAISE EXCEPTION 'clearlist_cook: at most 20 sessions a day' USING ERRCODE = '23514', HINT = 'too_many';
  END IF;
  INSERT INTO public.cooking_sessions (project_id, started_by, plan, expires_at)
  VALUES (p_project, v_uid, p_plan, to_timestamp(greatest(v_serve, v_now)::double precision) + interval '12 hours') RETURNING id INTO v_id;
  INSERT INTO public.cooking_cooks (session_id, position, user_id)
  SELECT v_id, c.ordinality - 1, c.cook FROM unnest(p_cooks) WITH ORDINALITY c(cook, ordinality);
  UPDATE public.grocery_lists l SET updated_at = now(), last_modified_by = v_uid WHERE l.id = p_project;
  RETURN (public.clearlist_cook_state(p_project, v_id, 0) || jsonb_build_object('started', true))::json;
END;
$$;

-- Sends this phone's taps, in the order they were made, and answers what it hasn't seen: clearlist_cook_state after
-- p_after, the last seq it holds. p_session null: the project's live session, to join (no taps then). p_events is at most
-- 100 of {"id", "kind", "step", "ago", "seen"}: ago is how many whole seconds before this call the tap was, from a clock
-- that a change of the phone's time doesn't move; seen is the last seq the phone held at the tap (absent: p_after).
-- A tap already stored is skipped. After the end none is stored: endedAt (or a null sessionId, once deleted) says so, and
-- the phone drops them. Further refusals, none storing anything: 42501 rate_limited (200 taps a minute); 23514 too_many
-- (2,000 taps a session).
CREATE OR REPLACE FUNCTION public.clearlist_cook_sync(p_project uuid, p_session uuid DEFAULT NULL, p_after integer DEFAULT 0, p_events jsonb DEFAULT '[]'::jsonb) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_now bigint := floor(extract(epoch FROM now()))::bigint;
  v_role text;
  v_start bigint;
  v_seq integer;
  v_new integer;
  v_at bigint;
  v_before bigint;
  e record;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_project IS NULL OR p_after IS NULL OR p_after < 0 OR p_events IS NULL OR jsonb_typeof(p_events) <> 'array' THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF jsonb_array_length(p_events) > 100 OR (p_session IS NULL AND jsonb_array_length(p_events) > 0)
     OR EXISTS (SELECT 1 FROM jsonb_array_elements(p_events) x WHERE NOT COALESCE(jsonb_typeof(x) = 'object'
       AND x->>'id' ~* '^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$'
       AND x->>'kind' IN ('started', 'paused', 'resumed', 'finished', 'reopened')
       AND jsonb_typeof(x->'step') = 'string' AND char_length(x->>'step') BETWEEN 1 AND 120
       AND jsonb_typeof(x->'ago') = 'number' AND COALESCE(jsonb_typeof(x->'seen'), 'number') = 'number', false)) THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_role := public.clearlist_list_role(p_project, v_uid);
  IF v_role IS NULL OR NOT EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = p_project AND l.deleted_at IS NULL) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  IF p_session IS NULL THEN
    RETURN public.clearlist_cook_state(p_project, (SELECT s.id FROM public.cooking_sessions s
      WHERE s.project_id = p_project AND s.ended_at IS NULL AND s.expires_at > now()), p_after)::json;
  END IF;

  IF jsonb_array_length(p_events) > 0 THEN
    PERFORM 1 FROM public.grocery_lists l WHERE l.id = p_project AND l.deleted_at IS NULL FOR NO KEY UPDATE;
    v_role := CASE WHEN FOUND THEN public.clearlist_list_role(p_project, v_uid) END;
    IF v_role IS NULL THEN
      RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
    END IF;
    IF v_role NOT IN ('owner', 'editor') THEN
      RAISE EXCEPTION 'You can only view this list' USING ERRCODE = '42501', HINT = 'read_only';
    END IF;
    SELECT floor(extract(epoch FROM s.created_at))::bigint INTO v_start FROM public.cooking_sessions s
    WHERE s.id = p_session AND s.project_id = p_project AND s.ended_at IS NULL AND s.expires_at > now();
    IF FOUND THEN
      SELECT count(DISTINCT lower(x->>'id')) INTO v_new FROM jsonb_array_elements(p_events) x
      WHERE NOT EXISTS (SELECT 1 FROM public.cooking_events o WHERE o.session_id = p_session AND o.id = (x->>'id')::uuid);
      SELECT COALESCE(max(o.seq), 0) INTO v_seq FROM public.cooking_events o WHERE o.session_id = p_session;
      IF v_seq + v_new > 2000 THEN
        RAISE EXCEPTION 'clearlist_cook: a session holds at most 2000 taps' USING ERRCODE = '23514', HINT = 'too_many';
      END IF;
      IF v_new > 0 AND v_new + (SELECT count(*) FROM public.cooking_events o WHERE o.session_id = p_session AND o.by_user = v_uid
                                AND o.created_at > now() - interval '1 minute') > 200 THEN
        RAISE EXCEPTION 'rate_limited' USING ERRCODE = '42501', HINT = 'rate_limited';
      END IF;
      FOR e IN SELECT (x.value->>'id')::uuid AS id, x.value->>'kind' AS kind, x.value->>'step' AS step,
                 least(greatest((x.value->>'ago')::numeric, 0), 1000000)::bigint AS ago,
                 least(greatest(COALESCE((x.value->>'seen')::numeric, p_after), 0), 1000000) AS seen
               FROM jsonb_array_elements(p_events) WITH ORDINALITY x ORDER BY x.ordinality LOOP
        CONTINUE WHEN EXISTS (SELECT 1 FROM public.cooking_events o WHERE o.session_id = p_session AND o.id = e.id);
        SELECT max(o.at) INTO v_before FROM public.cooking_events o
        WHERE o.session_id = p_session AND o.step = e.step AND (o.seq <= e.seen OR o.by_user = v_uid);
        v_at := greatest(v_now - e.ago, v_start, v_before + 1);
        v_seq := v_seq + 1;
        INSERT INTO public.cooking_events (session_id, seq, id, kind, step, at, by_user)
        VALUES (p_session, v_seq, e.id, e.kind, e.step, v_at, v_uid);
      END LOOP;
      IF v_new > 0 THEN
        UPDATE public.grocery_lists l SET updated_at = now(), last_modified_by = v_uid WHERE l.id = p_project;
      END IF;
    END IF;
  END IF;
  RETURN public.clearlist_cook_state(p_project, p_session, p_after)::json;
END;
$$;

-- Ends the session for everyone. Any owner or editor. Returns {"sessionId", "ended"}: ended is false when it was over
-- already, or isn't there.
CREATE OR REPLACE FUNCTION public.clearlist_cook_end(p_project uuid, p_session uuid) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_role text;
  v_ended boolean;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_project IS NULL OR p_session IS NULL THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF public.clearlist_list_role(p_project, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  PERFORM 1 FROM public.grocery_lists l WHERE l.id = p_project AND l.deleted_at IS NULL FOR NO KEY UPDATE;
  v_role := CASE WHEN FOUND THEN public.clearlist_list_role(p_project, v_uid) END;
  IF v_role IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  IF v_role NOT IN ('owner', 'editor') THEN
    RAISE EXCEPTION 'You can only view this list' USING ERRCODE = '42501', HINT = 'read_only';
  END IF;
  UPDATE public.cooking_sessions s SET ended_at = now()
  WHERE s.id = p_session AND s.project_id = p_project AND s.ended_at IS NULL AND s.expires_at > now();
  v_ended := FOUND;
  IF v_ended THEN
    UPDATE public.grocery_lists l SET updated_at = now(), last_modified_by = v_uid WHERE l.id = p_project;
  END IF;
  RETURN json_build_object('sessionId', p_session, 'ended', v_ended);
END;
$$;

REVOKE ALL ON FUNCTION public.clearlist_cook_start(uuid, text, uuid[]) FROM PUBLIC, anon, service_role;
REVOKE ALL ON FUNCTION public.clearlist_cook_sync(uuid, uuid, integer, jsonb) FROM PUBLIC, anon, service_role;
REVOKE ALL ON FUNCTION public.clearlist_cook_end(uuid, uuid) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_cook_start(uuid, text, uuid[]) TO authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_cook_sync(uuid, uuid, integer, jsonb) TO authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_cook_end(uuid, uuid) TO authenticated;

-- ── Deleting ────────────────────────────────────────────────────────────────

-- Sessions over for a day (ended, or run out), and those of a project deleted for as long. Returns how many. Hourly.
CREATE OR REPLACE FUNCTION public.clearlist_purge_cooking() RETURNS integer
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_n integer;
BEGIN
  DELETE FROM public.cooking_sessions s
  WHERE least(s.ended_at, s.expires_at) < now() - interval '1 day'
     OR EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = s.project_id AND l.deleted_at < now() - interval '1 day');
  GET DIAGNOSTICS v_n = ROW_COUNT;
  RETURN v_n;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_purge_cooking() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_purge_cooking() TO service_role;
DO $do$
BEGIN
  IF EXISTS (SELECT 1 FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
             WHERE n.nspname = 'cron' AND p.proname = 'schedule') THEN
    PERFORM cron.unschedule(j.jobid) FROM cron.job j WHERE j.jobname = 'purge-cooking';
    PERFORM cron.schedule('purge-cooking', '47 * * * *', 'SELECT public.clearlist_purge_cooking()');
  END IF;
END
$do$;

-- ── The account export ──────────────────────────────────────────────────────

-- Three more sections after recipe_documents or project_links: the sessions the caller started, their places as a cook,
-- and their own taps. Account deletion needs no step here (the foreign keys above).
DO $$
DECLARE
  v_def text := pg_get_functiondef('public.clearlist_account_export(text, integer)'::regprocedure);
  v_anchor text := $a$     'x.created_by = $1 OR x.project_id IN (SELECT l.id FROM public.grocery_lists l WHERE l.user_id = $1)']$a$;
BEGIN
  IF v_def LIKE '%public.cooking_sessions x%' THEN
    RETURN;
  END IF;
  IF (length(v_def) - length(replace(v_def, v_anchor, ''))) <> length(v_anchor) THEN
    RAISE EXCEPTION 'clearlist_account_export has changed: add the cooking sections by hand';
  END IF;
  EXECUTE replace(v_def, v_anchor, v_anchor || $a$,
    ['cooking_sessions', 'public.cooking_sessions x', 'x.id::text', 'to_jsonb(x)', 'x.started_by = $1'],
    ['cooking_cooks', 'public.cooking_cooks x', 'x.session_id::text || ''|'' || x.position::text', 'to_jsonb(x)', 'x.user_id = $1'],
    ['cooking_events', 'public.cooking_events x', 'x.session_id::text || ''|'' || x.seq::text', 'to_jsonb(x)', 'x.by_user = $1']$a$);
END $$;

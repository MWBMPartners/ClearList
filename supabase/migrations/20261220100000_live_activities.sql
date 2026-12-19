-- Live Activity storage for remote progress updates (docs/widgets/DESIGN.md §7.1, P3-S1; contract
-- android/docs/API_CONTRACT.md §2.9, §3.4a, §3.12 kind "progress", §12).
--
-- NOT APPLIED to any database. The owner applies it, with list-notify deployed straight after
-- (supabase/ROLLOUT.md, "Live Activities and join codes"). It needs 20261219100000 and 20261219100100 first.
--
-- While someone shops a shared list, their iPhone's shopping Live Activity (or Android's ongoing shopping
-- notice) registers here: which device, which lists, and (iPhone) the activity's own APNs push token. When
-- another member ticks on one of those lists, their app calls list-notify with kind "progress", and the server
-- sends every registered activity of the list's other members the counts only: {checkedCount, totalItems}.
-- Names, notes and list names never leave the database on this path (an APNs Live Activity update is decoded
-- by the system, so it can't be sealed: DESIGN W27, docs/gdpr/PUSH_E2E.md §3.10).
--
-- A row lives at most 12 hours (CHECK) and goes with:
-- - its device row: sign-out (clearlist_unregister_push_device), a dead device token
--   (clearlist_forget_push_devices), the 20-device cap and account deletion all cascade;
-- - the account (auth.users cascades through user_id as well);
-- - the activity's end (clearlist_end_live_activity) or a dead activity token (clearlist_forget_live_activities);
-- - its expiry (lazily: the next registration by the same person, and every progress preparation).
-- Tokens are never returned to a client, never exported and never logged.
--
-- Step A. Non-destructive and re-runnable: one new server-only table, a wider kind CHECK on
-- clearlist_list_notifications that every existing row meets, four new functions, and clearlist_account_export
-- replaced in place (same signature, security and grant; one new key in its account block). Today's apps never
-- call any of it, and no existing row changes.

-- ── The table ───────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS public.clearlist_live_activities (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  device_token text NOT NULL REFERENCES public.clearlist_push_devices(token) ON DELETE CASCADE ON UPDATE CASCADE,
  -- The activity's APNs push token (iPhone). NULL for FCM rows: Android's notice is reached through its device.
  activity_token text UNIQUE CONSTRAINT clearlist_live_activities_activity_token_check CHECK (activity_token ~ '^[0-9a-f]{64,200}$'),
  kind text NOT NULL CONSTRAINT clearlist_live_activities_kind_check CHECK (kind = 'shopping'),
  list_ids uuid[] NOT NULL CONSTRAINT clearlist_live_activities_list_ids_check
    CHECK (cardinality(list_ids) BETWEEN 1 AND 20 AND array_ndims(list_ids) = 1 AND array_position(list_ids, NULL) IS NULL),
  created_at timestamptz NOT NULL DEFAULT now(),
  expires_at timestamptz NOT NULL CONSTRAINT clearlist_live_activities_expiry_check CHECK (expires_at <= created_at + interval '12 hours'),
  UNIQUE (device_token, kind)
);
-- Targets of a list (p_list = ANY(list_ids)), a person's rows (the cap and the export), and the expiry sweep.
-- (device_token, kind) is the unique key's index; the device cascade uses it too.
CREATE INDEX IF NOT EXISTS clearlist_live_activities_lists ON public.clearlist_live_activities USING gin (list_ids);
CREATE INDEX IF NOT EXISTS clearlist_live_activities_user ON public.clearlist_live_activities (user_id);
CREATE INDEX IF NOT EXISTS clearlist_live_activities_expiry ON public.clearlist_live_activities (expires_at);

-- As clearlist_push_devices (20261018120000): RLS on, no client privilege, plain DML for the service role, and the
-- restrictive active-account policy. No client reads it; it is reached only through the functions below. It is in
-- no realtime publication.
ALTER TABLE public.clearlist_live_activities ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.clearlist_live_activities FROM PUBLIC, anon, authenticated;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.clearlist_live_activities TO service_role;
DROP POLICY IF EXISTS "clearlist: active account" ON public.clearlist_live_activities;
CREATE POLICY "clearlist: active account" ON public.clearlist_live_activities AS RESTRICTIVE FOR ALL TO authenticated
  USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()));

-- list-notify's kind "progress" keeps its 5-second gap in clearlist_list_notifications, as every kind does.
-- (Re-running 20261219100100 after rows of kind progress exist would fail its own CHECK: run this file after it.)
ALTER TABLE public.clearlist_list_notifications DROP CONSTRAINT IF EXISTS clearlist_list_notifications_kind_check;
ALTER TABLE public.clearlist_list_notifications ADD CONSTRAINT clearlist_list_notifications_kind_check
  CHECK (kind IN ('collected', 'given', 'shopping', 'noted', 'bill', 'pending', 'reviewed', 'progress'));

-- ── Registration (authenticated: the caller's own) ──────────────────────────

-- Registers (or refreshes) the caller's shopping activity on one of their devices: the iPhone sends its APNs device
-- token and the activity's push token on every token update; Android sends its FCM token and no activity token.
-- p_lists are the shared lists the activity shows (1 to 20; duplicates are folded). Every call restarts the 12 hours.
-- Errors: 42501 NOT_AUTHENTICATED (no session, or an account being deleted); 22023 'Invalid live activity' (the kind,
-- the lists, or an activity token that doesn't suit the device's platform); 22023 'Unknown push device' (not the
-- caller's registered device: register it first); 42501 'forbidden' (a list the caller isn't on, or a deleted one).
CREATE OR REPLACE FUNCTION public.clearlist_register_live_activity(p_device_token text, p_kind text, p_lists uuid[],
  p_activity_token text DEFAULT NULL)
RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_device record;
  v_activity text;
  v_lists uuid[];
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'NOT_AUTHENTICATED' USING ERRCODE = '42501';
  END IF;
  IF p_kind IS DISTINCT FROM 'shopping' OR p_lists IS NULL THEN
    RAISE EXCEPTION 'Invalid live activity' USING ERRCODE = '22023';
  END IF;
  -- One dimension first: array_position refuses a multidimensional array.
  IF COALESCE(array_ndims(p_lists), 0) <> 1 OR cardinality(p_lists) NOT BETWEEN 1 AND 20 THEN
    RAISE EXCEPTION 'Invalid live activity' USING ERRCODE = '22023';
  END IF;
  IF array_position(p_lists, NULL) IS NOT NULL THEN
    RAISE EXCEPTION 'Invalid live activity' USING ERRCODE = '22023';
  END IF;

  -- The caller's own device: an APNs token in any case, an FCM token exactly (as clearlist_unregister_push_device).
  SELECT d.token, d.platform INTO v_device FROM public.clearlist_push_devices d
  WHERE d.user_id = v_uid AND p_device_token IS NOT NULL
    AND ((d.platform = 'apns' AND d.token = lower(p_device_token)) OR (d.platform = 'fcm' AND d.token = p_device_token));
  IF NOT FOUND THEN
    RAISE EXCEPTION 'Unknown push device' USING ERRCODE = '22023';
  END IF;
  IF v_device.platform = 'apns' THEN
    v_activity := lower(p_activity_token);
    IF v_activity IS NULL OR v_activity !~ '^[0-9a-f]{64,200}$' THEN
      RAISE EXCEPTION 'Invalid live activity' USING ERRCODE = '22023';
    END IF;
  ELSIF p_activity_token IS NOT NULL THEN
    RAISE EXCEPTION 'Invalid live activity' USING ERRCODE = '22023';
  END IF;

  SELECT array_agg(DISTINCT x ORDER BY x) INTO v_lists FROM unnest(p_lists) AS x;
  IF EXISTS (SELECT 1 FROM unnest(v_lists) AS x
             WHERE NOT EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = x AND l.deleted_at IS NULL)
                OR public.clearlist_list_role(x, v_uid) IS NULL) THEN
    RAISE EXCEPTION 'forbidden' USING ERRCODE = '42501';
  END IF;

  -- An activity token belongs to one activity: a row elsewhere that still holds it (the device moved account, or
  -- the activity was re-registered under another kind) goes.
  DELETE FROM public.clearlist_live_activities a
  WHERE a.activity_token = v_activity AND NOT (a.device_token = v_device.token AND a.kind = p_kind);
  INSERT INTO public.clearlist_live_activities AS a (user_id, device_token, activity_token, kind, list_ids, created_at, expires_at)
  VALUES (v_uid, v_device.token, v_activity, p_kind, v_lists, now(), now() + interval '12 hours')
  ON CONFLICT (device_token, kind) DO UPDATE
    SET user_id = EXCLUDED.user_id, activity_token = EXCLUDED.activity_token, list_ids = EXCLUDED.list_ids,
        created_at = EXCLUDED.created_at, expires_at = EXCLUDED.expires_at;

  -- The caller's expired rows go, and beyond 5 rows the oldest.
  DELETE FROM public.clearlist_live_activities a WHERE a.user_id = v_uid AND a.expires_at < now();
  DELETE FROM public.clearlist_live_activities a WHERE a.id IN (
    SELECT x.id FROM public.clearlist_live_activities x WHERE x.user_id = v_uid
    ORDER BY x.created_at DESC, x.id OFFSET 5);
END;
$$;

-- The activity or notice ended, or the person is signing out: their row for that device and kind goes. A no-op when
-- there is none (idempotent), and never touches anyone else's row.
CREATE OR REPLACE FUNCTION public.clearlist_end_live_activity(p_device_token text, p_kind text)
RETURNS void
LANGUAGE sql SECURITY DEFINER SET search_path = '' AS $$
  DELETE FROM public.clearlist_live_activities a
  USING public.clearlist_push_devices d
  WHERE a.user_id = (SELECT auth.uid()) AND a.kind = p_kind AND d.token = a.device_token
    AND ((d.platform = 'apns' AND d.token = lower(p_device_token)) OR (d.platform = 'fcm' AND d.token = p_device_token));
$$;

REVOKE ALL ON FUNCTION public.clearlist_register_live_activity(text, text, uuid[], text) FROM PUBLIC, anon, service_role;
REVOKE ALL ON FUNCTION public.clearlist_end_live_activity(text, text) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_register_live_activity(text, text, uuid[], text) TO authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_end_live_activity(text, text) TO authenticated;

-- ── list-notify's kind "progress" (service role) ────────────────────────────

-- Who hears that p_actor changed p_list, and the counts each of them is shown. The actor must be an owner or editor
-- of the live list, on an active account: else {"status":"forbidden"}. One preparation per (list, actor) every
-- 5 seconds: else {"status":"wait","retry_after":s}; a preparation records its time whether or not anyone hears it.
-- Expired rows are swept. The targets are the other people's live activities that show p_list, while they still
-- have a role on it and an active account, on a device that is still theirs. Each target's counts cover the
-- activity's lists that are live and that its holder still reaches: the live items that aren't crossed out, and how
-- many of them are ticked (a pending tick isn't: it is stored unticked). This is Shopping Mode's own count.
-- {"status":"nothing"} when there is no target, else
-- {"status":"send","targets":[{"platform":"apns","environment","token":<activity token>,"device":<device token>,
--   "checked":n,"total":n}, {"platform":"fcm","environment","token":null,"device":<fcm token>,"lists":[<id>…],
--   "checked":n,"total":n}]}. No name, list name or amount is in it.
CREATE OR REPLACE FUNCTION public.clearlist_prepare_live_update(p_list uuid, p_actor uuid)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_gap interval := interval '5 seconds';
  v_last timestamptz;
  v_targets json;
BEGIN
  IF p_list IS NULL OR p_actor IS NULL THEN
    RAISE EXCEPTION 'Invalid live update' USING ERRCODE = '22023';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = p_list AND l.deleted_at IS NULL)
     OR NOT public.clearlist_user_active(p_actor)
     OR COALESCE(public.clearlist_list_role(p_list, p_actor), '') NOT IN ('owner', 'editor') THEN
    RETURN json_build_object('status', 'forbidden');
  END IF;

  PERFORM pg_advisory_xact_lock(hashtextextended('list-notify:' || p_list || ':' || p_actor || ':progress', 0));
  SELECT n.sent_at INTO v_last FROM public.clearlist_list_notifications n
  WHERE n.list_id = p_list AND n.actor_id = p_actor AND n.kind = 'progress';
  IF v_last > now() - v_gap THEN
    RETURN json_build_object('status', 'wait',
      'retry_after', greatest(1, ceil(extract(epoch FROM v_last + v_gap - now())))::int);
  END IF;
  INSERT INTO public.clearlist_list_notifications (list_id, actor_id, kind) VALUES (p_list, p_actor, 'progress')
  ON CONFLICT (list_id, actor_id, kind) DO UPDATE SET sent_at = now();

  -- The sweep never waits: rows another transaction holds are left for the next one (and skipped below).
  DELETE FROM public.clearlist_live_activities a WHERE a.id IN (
    SELECT x.id FROM public.clearlist_live_activities x WHERE x.expires_at < now() LIMIT 1000 FOR UPDATE SKIP LOCKED);

  WITH targets AS (
    SELECT a.id, a.user_id, a.list_ids, a.activity_token, d.token AS device, d.platform, d.environment
    FROM public.clearlist_live_activities a
    -- The device must still be the activity holder's: a phone signed into another account hears nothing of theirs.
    JOIN public.clearlist_push_devices d ON d.token = a.device_token AND d.user_id = a.user_id
    WHERE p_list = ANY(a.list_ids) AND a.user_id <> p_actor AND a.expires_at >= now()
      AND public.clearlist_list_role(p_list, a.user_id) IS NOT NULL
      AND public.clearlist_user_active(a.user_id)
  )
  SELECT json_agg(jsonb_build_object('platform', t.platform, 'environment', t.environment,
      'token', CASE WHEN t.platform = 'apns' THEN t.activity_token END, 'device', t.device,
      'checked', c.checked, 'total', c.total)
      || CASE WHEN t.platform = 'fcm' THEN jsonb_build_object('lists', to_jsonb(r.ids)) ELSE '{}'::jsonb END
    ORDER BY t.device)
  INTO v_targets
  FROM targets t
  CROSS JOIN LATERAL (
    SELECT COALESCE(array_agg(l.id ORDER BY l.id), '{}'::uuid[]) AS ids FROM public.grocery_lists l
    WHERE l.id = ANY(t.list_ids) AND l.deleted_at IS NULL AND public.clearlist_list_role(l.id, t.user_id) IS NOT NULL
  ) r
  CROSS JOIN LATERAL (
    SELECT count(*)::int AS total, (count(*) FILTER (WHERE li.is_checked))::int AS checked
    FROM public.list_items li
    WHERE li.list_id = ANY(r.ids) AND li.deleted_at IS NULL AND li.crossed_out_at IS NULL
  ) c;

  IF v_targets IS NULL THEN
    RETURN json_build_object('status', 'nothing');
  END IF;
  RETURN json_build_object('status', 'send', 'targets', v_targets);
END;
$$;

-- APNs said these activity tokens are gone (410, or 400 BadDeviceToken / ExpiredToken): their rows go.
CREATE OR REPLACE FUNCTION public.clearlist_forget_live_activities(p_tokens text[])
RETURNS void
LANGUAGE sql SECURITY DEFINER SET search_path = '' AS $$
  DELETE FROM public.clearlist_live_activities WHERE activity_token = ANY(p_tokens);
$$;

REVOKE ALL ON FUNCTION public.clearlist_prepare_live_update(uuid, uuid) FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION public.clearlist_forget_live_activities(text[]) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_prepare_live_update(uuid, uuid) TO service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_forget_live_activities(text[]) TO service_role;

-- ── The account export ──────────────────────────────────────────────────────

-- As in 20261219100100, plus one key in the account block: live_activities, the caller's rows without either token
-- ({id, user_id, kind, list_ids, created_at, expires_at}), oldest first. Sections are unchanged, so a cursor stays valid.
CREATE OR REPLACE FUNCTION public.clearlist_account_export(p_cursor text DEFAULT NULL, p_limit integer DEFAULT 500)
RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  -- name, FROM clause (alias x), key expression (text, unique per caller), row expression (jsonb),
  -- predicate. $1 is the caller in both. Constants: nothing from the request reaches the SQL text.
  v_sections text[][] := ARRAY[
    ['lists', 'public.grocery_lists x', 'x.id::text', 'to_jsonb(x) - ARRAY[''last_modified_by'']', 'x.user_id = $1'],
    ['memberships', 'public.list_shares x', 'x.id::text',
     'to_jsonb(x) || jsonb_build_object(''list_name'', (SELECT l.name FROM public.grocery_lists l WHERE l.id = x.list_id))', 'x.user_id = $1'],
    ['items', 'public.list_items x', 'x.id::text', 'to_jsonb(x) - ARRAY[''last_modified_by'']',
     'x.user_id = $1 OR ((x.assignee_id = $1 OR x.last_modified_by = $1) AND public.clearlist_list_role(x.list_id, $1) IS NOT NULL) '
       || 'OR ((x.removed_by = $1 OR x.checked_by_id = $1 OR x.tick_pending_by = $1) AND public.clearlist_list_role(x.list_id, $1) IS NOT NULL)'],
    ['activity', 'public.list_activity x', 'x.id::text', 'to_jsonb(x)',
     'x.user_id = $1 OR (public.clearlist_list_role(x.list_id, $1) IS NOT NULL AND trim(x.target_name) IN ('
       || 'SELECT trim(p.display_name) FROM public.clearlist_profiles p WHERE p.id = $1 '
       || 'UNION SELECT trim(s.display_name) FROM public.list_shares s WHERE s.user_id = $1))'],
    ['plan_votes', 'public.plan_votes x', 'x.id::text', 'to_jsonb(x)', 'x.user_id = $1'],
    ['rsvps', 'public.list_rsvps x', 'x.list_id::text', 'to_jsonb(x)', 'x.user_id = $1'],
    ['trip_admins', 'public.trip_admins x', 'x.trip_id::text || ''|'' || x.user_id::text', 'to_jsonb(x)', 'x.user_id = $1 OR x.granted_by = $1'],
    ['invites', 'public.share_invites x', 'x.id::text',
     '(to_jsonb(x) - ARRAY[''token'', ''token_hash'']) - CASE WHEN x.used_by = $1 THEN '''' ELSE ''used_by'' END',
     'x.invited_by = $1 OR x.used_by = $1'],
    ['bills', 'public.bills x', 'x.id::text', 'to_jsonb(x) - ARRAY[''last_modified_by'']', 'x.created_by = $1'],
    ['bill_lines', 'public.bill_lines x', 'x.id::text', 'to_jsonb(x) - ARRAY[''last_modified_by'']',
     'x.bill_id IN (SELECT b.id FROM public.bills b WHERE b.created_by = $1)'],
    ['bill_participants', 'public.bill_participants x', 'x.id::text', 'to_jsonb(x) - ARRAY[''last_modified_by'']',
     'x.user_id = $1 OR x.bill_id IN (SELECT b.id FROM public.bills b WHERE b.created_by = $1)'],
    ['bill_claims', 'public.bill_claims x', 'x.line_id::text || ''|'' || x.participant_id::text', 'to_jsonb(x) - ARRAY[''last_modified_by'']',
     'x.participant_id IN (SELECT p.id FROM public.bill_participants p WHERE p.user_id = $1) '
       || 'OR x.bill_id IN (SELECT b.id FROM public.bills b WHERE b.created_by = $1)'],
    ['settlements', 'public.bill_settlements x', 'x.id::text', 'to_jsonb(x) - ARRAY[''last_modified_by'']',
     '$1 IN (x.from_user_id, x.to_user_id, x.created_by, x.confirmed_by)'],
    ['recurring_bills', 'public.bill_recurrences x', 'x.id::text', 'to_jsonb(x) - ARRAY[''last_modified_by'']',
     'x.created_by = $1 OR x.payer_user_id = $1 OR x.shares @> jsonb_build_array(jsonb_build_object(''user_id'', $1))'],
    ['recipes', 'public.recipes x', 'x.id::text', 'to_jsonb(x)', 'x.author_id = $1'],
    ['recipe_ingredients', 'public.recipe_ingredients x', 'x.id::text', 'to_jsonb(x)',
     'x.recipe_id IN (SELECT r.id FROM public.recipes r WHERE r.author_id = $1)'],
    ['recipe_imports', 'public.recipe_imports x', 'x.id::text', 'to_jsonb(x)', 'x.user_id = $1'],
    ['trip_ai_runs', 'public.trip_ai_runs x', 'x.id::text', 'to_jsonb(x) - ARRAY[''snapshot_hash'']', 'x.user_id = $1'],
    ['trip_ai_suggestions', 'public.trip_ai_suggestions x', 'x.id::text', 'to_jsonb(x)',
     'x.owner_user_id = $1 OR x.decided_by = $1 OR x.run_id IN (SELECT r.id FROM public.trip_ai_runs r WHERE r.user_id = $1)'],
    ['trip_ai_votes', 'public.trip_ai_votes x', 'x.suggestion_id::text', 'to_jsonb(x)', 'x.user_id = $1'],
    ['trip_ai_consents', 'public.trip_ai_consents x', 'x.trip_id::text || ''|'' || x.mode', 'to_jsonb(x)', 'x.user_id = $1'],
    ['api_usage', 'public.clearlist_api_usage x', 'x.id::text', 'to_jsonb(x)', 'x.user_id = $1'],
    ['ai_tasks', 'public.clearlist_ai_tasks x', 'x.id::text', 'to_jsonb(x)', 'x.user_id = $1'],
    ['ai_spend', 'public.clearlist_ai_spend x', 'x.id::text', 'to_jsonb(x)', 'x.user_id = $1'],
    ['list_notifications', 'public.clearlist_list_notifications x', 'x.list_id::text || ''|'' || x.kind', 'to_jsonb(x)', 'x.actor_id = $1'],
    ['tick_reviews', 'public.clearlist_tick_reviews x', 'x.id::text', 'to_jsonb(x)', 'x.ticker_id = $1 OR x.reviewer_id = $1']];
  v_count integer := array_length(v_sections, 1);
  v_start integer := 1;
  v_after text := '';
  v_left integer;
  v_rows jsonb;
  v_n integer;
  v_last text;
  v_out jsonb := '{}'::jsonb;
  v_cursor text;
  v_more boolean := false;
  v_account jsonb;
  m text[];
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_limit IS NULL OR p_limit NOT BETWEEN 1 AND 1000 OR char_length(p_cursor) > 300 THEN
    RAISE EXCEPTION 'Invalid account export request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF p_cursor IS NOT NULL THEN
    m := regexp_match(p_cursor, '^([0-9]{1,3}):([A-Za-z0-9_|.:-]{0,200})$');
    IF m IS NULL OR m[1]::integer NOT BETWEEN 1 AND v_count THEN
      RAISE EXCEPTION 'Invalid account export request' USING ERRCODE = '22023', HINT = 'invalid_request';
    END IF;
    v_start := m[1]::integer;
    v_after := m[2];
  END IF;

  -- Fill the page section by section, from the cursor on.
  v_left := p_limit;
  FOR i IN v_start .. v_count LOOP
    IF v_left = 0 THEN
      v_cursor := i || ':';
      v_more := true;
      EXIT;
    END IF;
    EXECUTE format('SELECT COALESCE(jsonb_agg(r.j ORDER BY r.k), ''[]''::jsonb), count(*)::integer, max(r.k) '
                   'FROM (SELECT %s AS k, %s AS j FROM %s WHERE (%s) AND %s > $2 ORDER BY 1 LIMIT $3) r',
                   v_sections[i][3], v_sections[i][4], v_sections[i][2], v_sections[i][5], v_sections[i][3])
      INTO v_rows, v_n, v_last USING v_uid, CASE WHEN i = v_start THEN v_after ELSE '' END, v_left;
    IF v_n > 0 THEN
      v_out := v_out || jsonb_build_object(v_sections[i][1], v_rows);
    END IF;
    IF v_n = v_left THEN
      v_left := 0;
      EXECUTE format('SELECT EXISTS (SELECT 1 FROM %s WHERE (%s) AND %s > $2)', v_sections[i][2], v_sections[i][5], v_sections[i][3])
        INTO v_more USING v_uid, v_last;
      IF v_more THEN
        v_cursor := i || ':' || v_last;
        EXIT;
      END IF;
    ELSE
      v_left := v_left - v_n;
    END IF;
  END LOOP;

  IF p_cursor IS NULL THEN
    v_account := jsonb_build_object(
      'profile', (SELECT to_jsonb(p) FROM public.clearlist_profiles p WHERE p.id = v_uid),
      'auth', (SELECT jsonb_strip_nulls(jsonb_build_object('id', a.j -> 'id', 'email', a.j -> 'email', 'phone', a.j -> 'phone',
                 'created_at', a.j -> 'created_at', 'last_sign_in_at', a.j -> 'last_sign_in_at',
                 'email_confirmed_at', a.j -> 'email_confirmed_at', 'providers', a.j #> '{raw_app_meta_data,providers}'))
               FROM (SELECT to_jsonb(u) AS j FROM auth.users u WHERE u.id = v_uid) a),
      'notification_prefs', (SELECT to_jsonb(n) FROM public.clearlist_notification_prefs n WHERE n.user_id = v_uid),
      'push_devices', (SELECT COALESCE(jsonb_agg(to_jsonb(d) - 'token' ORDER BY d.updated_at, d.platform), '[]'::jsonb)
                       FROM public.clearlist_push_devices d WHERE d.user_id = v_uid),
      'live_activities', (SELECT COALESCE(jsonb_agg(to_jsonb(a) - 'device_token' - 'activity_token' ORDER BY a.created_at, a.id), '[]'::jsonb)
                          FROM public.clearlist_live_activities a WHERE a.user_id = v_uid),
      'plan_grants', (SELECT COALESCE(jsonb_agg(to_jsonb(g) ORDER BY g.created_at, g.id), '[]'::jsonb)
                      FROM public.clearlist_plan_grants g WHERE g.user_id = v_uid),
      'betas', jsonb_build_object(
        'smart_inbox', (SELECT to_jsonb(b) FROM public.clearlist_inbox_beta_users b WHERE b.user_id = v_uid),
        'trip_ai', (SELECT to_jsonb(b) FROM public.clearlist_trip_ai_beta_users b WHERE b.user_id = v_uid)),
      'storage_objects', (SELECT COALESCE(jsonb_agg(jsonb_strip_nulls(jsonb_build_object('id', s.j -> 'id', 'bucket_id', s.j -> 'bucket_id', 'name', s.j -> 'name',
                            'created_at', s.j -> 'created_at', 'size', s.j #> '{metadata,size}', 'mimetype', s.j #> '{metadata,mimetype}'))
                            ORDER BY s.j ->> 'bucket_id', s.j ->> 'name'), '[]'::jsonb)
                          FROM (SELECT to_jsonb(o) AS j FROM storage.objects o
                                WHERE o.bucket_id <> 'inbox-private'
                                  AND (o.owner_id = v_uid::text OR o.owner = v_uid OR starts_with(o.name, v_uid::text || '/'))
                                ORDER BY o.bucket_id, o.name LIMIT 1000) s),
      'inbox', jsonb_build_object(
        'rpc', 'inbox_export', 'api', jsonb_build_object('function', 'inbox-api', 'op', 'export'),
        'imports', (SELECT count(*) FROM public.inbox_imports i WHERE i.owner_id = v_uid)));
  END IF;

  RETURN json_build_object('v', 1, 'generated_at', now(), 'user_id', v_uid, 'cursor', v_cursor, 'more', v_more,
    'account', v_account, 'sections', v_out);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_account_export(text, integer) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_account_export(text, integer) TO authenticated;

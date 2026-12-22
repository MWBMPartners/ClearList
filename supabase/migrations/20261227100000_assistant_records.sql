-- Ask ClearList's records and approved changes (docs/clearlist-v2/ARCHITECTURE.md A7, SECURITY_PRIVACY.md; plan step P5-1).
--
-- NOT APPLIED to any database. A merged migration is never edited; a fix goes in a later one.
-- Needs 20261224100000_ai_gateway_ledger. No table, no column and nothing to export or delete: a question, its answer and
-- its approval are never stored.
--
-- Two of these are the service role's, for the `assistant` Edge function: whether to show Ask at all, and the names to
-- placeholder. The other three run as the signed-in person (SECURITY INVOKER, from their own session): row-level security
-- and the List Rules triggers decide what they may read and change, exactly as when the app writes the row itself. So none
-- of the three lets anyone do what they couldn't already do from the app, whoever calls it.

-- ── For the function (service role) ─────────────────────────────────────────

-- Whether feature p_feature is there for p_user, and their consent: {available, consent, consent_version, rate_limited}.
-- Only yes or no: which switch or limit is the reason, how much is left and what anyone else has used are never said.
-- rate_limited is for the function, to refuse before it reads anything: clearlist_ai_reserve still decides.
CREATE FUNCTION public.clearlist_ai_feature_status(p_user uuid, p_feature text)
RETURNS jsonb
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT jsonb_build_object(
    'available', public.clearlist_user_active(p_user) AND public.inbox_flag_on('purpose:' || l.feature, p_user)
      AND l.monthly_tasks > 0 AND l.task_ceiling_pence > 0 AND l.monthly_spend_cap_pence > 0 AND l.daily_cap_pence > 0
      AND l.max_concurrent > 0 AND l.tasks_per_minute > 0 AND l.calls_per_task > 0,
    'consent', public.clearlist_ai_feature_consent_ok(p_user, l.feature),
    'consent_version', l.consent_version,
    'rate_limited', (SELECT count(*) FROM public.clearlist_ai_tasks t WHERE t.user_id = p_user AND t.feature = l.feature
      AND t.reserved_at > now() - interval '1 minute') >= l.tasks_per_minute)
  FROM public.clearlist_ai_feature_limits l WHERE l.feature = p_feature;
$$;
REVOKE ALL ON FUNCTION public.clearlist_ai_feature_status(uuid, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_ai_feature_status(uuid, text) TO service_role;

-- The names of p_user and of everyone on a list or group p_user is on, to placeholder before a question is sent.
CREATE FUNCTION public.clearlist_assistant_names(p_user uuid)
RETURNS text[]
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  WITH mine AS (
    SELECT s.list_id FROM public.list_shares s WHERE s.user_id = p_user
  ), people AS (
    SELECT s.user_id, s.display_name FROM public.grocery_lists l
    JOIN public.list_shares s ON s.list_id IN (COALESCE(l.root_list_id, l.id), l.group_id)
    WHERE l.user_id = p_user OR l.id IN (SELECT list_id FROM mine) OR l.group_id IN (SELECT list_id FROM mine)
    UNION SELECT p_user, NULL
  ), names AS (
    SELECT trim(display_name) AS name FROM people
    UNION SELECT trim(p.display_name) FROM people JOIN public.clearlist_profiles p ON p.id = people.user_id
  )
  SELECT COALESCE(array_agg(name ORDER BY name), '{}') FROM names
  WHERE char_length(name) BETWEEN 2 AND 200 AND lower(name) NOT IN ('owner', 'collaborator', 'someone', 'member');
$$;
REVOKE ALL ON FUNCTION public.clearlist_assistant_names(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_assistant_names(uuid) TO service_role;

-- ── For the signed-in person ────────────────────────────────────────────────

-- A time as a revision: to the microsecond, so two edits in one second differ.
CREATE FUNCTION public.clearlist_assistant_revision(p timestamptz)
RETURNS text
LANGUAGE sql IMMUTABLE STRICT SET search_path = '' AS $$ SELECT to_char(p AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"') $$;

-- An item's name as the app writes it on a line it sends (iOS and Android `AskContext`): square brackets, which mark the
-- details, become round ones; white space is single; at most 120 characters.
CREATE FUNCTION public.clearlist_assistant_name(p text)
RETURNS text
LANGUAGE sql IMMUTABLE STRICT SET search_path = '' AS $$
  SELECT btrim(left(btrim(regexp_replace(translate(p, '[]', '()'), '[ \t\n\r\f\v]+', ' ', 'g')), 120)) $$;

-- The zone a list's days are read in: its own place's, else the nearest list above it with one, else the person's
-- (iOS `TripTree.zone`). A stored zone this server doesn't know is passed over; an unknown p_zone is 22023.
CREATE FUNCTION public.clearlist_assistant_zone(p_list uuid, p_zone text)
RETURNS text
LANGUAGE plpgsql STABLE SET search_path = '' AS $$
DECLARE
  v_next uuid := p_list;
  v_zone text;
BEGIN
  FOR i IN 1..3 LOOP
    SELECT l.place_tz, l.parent_list_id INTO v_zone, v_next FROM public.grocery_lists l WHERE l.id = v_next;
    IF v_zone IS NOT NULL THEN
      BEGIN
        PERFORM now() AT TIME ZONE v_zone;
        RETURN v_zone;
      EXCEPTION WHEN invalid_parameter_value THEN NULL;
      END;
    END IF;
    EXIT WHEN v_next IS NULL;
  END LOOP;
  PERFORM now() AT TIME ZONE p_zone;
  RETURN p_zone;
END;
$$;

-- The records p_records ([{type, id, names}], at most 30) as the caller may see them now, in the same order: null for one
-- they can't, whether it is someone else's, deleted or never existed. `personal` is the caller's own list that nobody else
-- can reach (a backup of what is on their phone); `picked` whether the list it is on is among p_picked, the lists the
-- person chose for this question. A list's items are only those named in `names` (as clearlist_assistant_name writes them).
CREATE FUNCTION public.clearlist_assistant_look_up(p_records jsonb, p_picked uuid[], p_zone text)
RETURNS jsonb
LANGUAGE plpgsql STABLE SET search_path = '' AS $$
DECLARE
  r jsonb;
  l record;
  v_item public.list_items%ROWTYPE;
  v_type text;
  v_id uuid;
  v_name text;
  v_zone text;
  v_picked boolean;
  v_found jsonb;
  v_items jsonb;
  v_out jsonb := '[]';
BEGIN
  IF NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_records IS NULL OR jsonb_typeof(p_records) <> 'array' OR jsonb_array_length(p_records) > 30 OR p_picked IS NULL OR cardinality(p_picked) > 30 THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  FOR r IN SELECT x FROM jsonb_array_elements(p_records) WITH ORDINALITY AS e(x, n) ORDER BY n LOOP
    v_type := r ->> 'type'; v_id := (r ->> 'id')::uuid; v_found := NULL; v_item := NULL;
    IF v_type = 'person' THEN
      SELECT min(s.display_name), COALESCE(bool_or(EXISTS (SELECT 1 FROM public.grocery_lists g
          WHERE g.id = ANY (p_picked) AND s.list_id IN (COALESCE(g.root_list_id, g.id), g.group_id))), false)
      INTO v_name, v_picked FROM public.list_shares s WHERE s.user_id = v_id HAVING count(*) > 0;
      IF FOUND THEN
        v_found := jsonb_build_object('title', COALESCE(NULLIF(trim(v_name), ''), 'Member'), 'revision', 'member', 'personal', false, 'picked', v_picked, 'items', '[]'::jsonb);
      END IF;
      v_out := v_out || jsonb_build_array(v_found);
      CONTINUE;
    END IF;
    IF v_type = 'item' THEN
      SELECT * INTO v_item FROM public.list_items i WHERE i.id = v_id AND i.deleted_at IS NULL AND i.purged_at IS NULL;
    END IF;
    SELECT g.*, public.clearlist_list_personal(g.id) AS personal INTO l FROM public.grocery_lists g
    WHERE g.id = CASE WHEN v_type = 'item' THEN v_item.list_id ELSE v_id END AND g.deleted_at IS NULL AND public.clearlist_tree_role(g.id) IS NOT NULL
      AND (v_type = 'item' OR v_type = CASE g.layout WHEN 'itinerary' THEN 'trip' WHEN 'group' THEN 'group' WHEN 'project' THEN 'project' ELSE 'list' END);
    IF l.id IS NOT NULL THEN
      v_zone := public.clearlist_assistant_zone(l.id, p_zone);
      SELECT COALESCE(jsonb_agg(jsonb_build_object('name', public.clearlist_assistant_name(i.name), 'done', i.is_checked,
          'due', (i.due_at AT TIME ZONE p_zone)::date, 'for', i.assignee_name, 'day', i.day_date, 'time', to_char(i.start_at AT TIME ZONE v_zone, 'HH24:MI'),
          'note', i.notes, 'price', i.price, 'cost_minor', i.cost_minor, 'currency', i.currency, 'ref', i.booking_ref, 'at', i.place_address)
        ORDER BY i.sort_order, i.created_at, i.id), '[]') INTO v_items
      FROM (SELECT x.* FROM public.list_items x WHERE x.list_id = l.id AND x.deleted_at IS NULL AND x.purged_at IS NULL
          AND (x.id = v_item.id OR (v_type <> 'item' AND public.clearlist_assistant_name(x.name) IN (SELECT jsonb_array_elements_text(r -> 'names'))))
        ORDER BY x.sort_order, x.created_at, x.id LIMIT 200) i;
      v_found := jsonb_build_object('title', CASE WHEN v_type = 'item' THEN v_item.name ELSE l.name END,
        'revision', CASE WHEN v_type = 'item' THEN v_item.version::text ELSE public.clearlist_assistant_revision(l.updated_at) END,
        'personal', l.personal, 'picked', l.id = ANY (p_picked) OR l.root_list_id = ANY (p_picked) IS TRUE,
        'starts', (l.event_at AT TIME ZONE v_zone)::date, 'ends', (COALESCE(l.event_end_at, l.event_at) AT TIME ZONE v_zone)::date, 'place', l.event_place, 'items', v_items);
    END IF;
    v_out := v_out || jsonb_build_array(v_found);
  END LOOP;
  RETURN v_out;
END;
$$;

-- Carries out one approved change on a shared list, as the caller, or says why not. It reads the target again in the same
-- transaction and changes it only at p_revision, the one the person was shown. {state, undo}: `undo` is what
-- clearlist_assistant_undo needs, or null. States:
--   done        carried out (now, or by an earlier try with the same p_key whose answer was lost)
--   pending     a tick that waits for an admin
--   already     it was so already
--   changed     the target isn't at p_revision any more
--   not_found   not there for the caller: not theirs, deleted, or never existed; or the assignee isn't on the list
--   read_only   the caller may only view it
--   refused     the list's rules don't allow it
--   dates       the new day would end the trip before it starts, or make it longer than a year
--   needs_app   a trip with stops, or a day being dropped that has plans on it: the person decides those in Trip Details
-- p_params is the proposal's: {items}, {state}, {assignee} (a user id) or {field, value}. p_key is 64 hex characters.
CREATE FUNCTION public.clearlist_assistant_apply(p_action text, p_target uuid, p_revision text, p_params jsonb, p_key text, p_zone text)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  i public.list_items%ROWTYPE;
  n public.list_items%ROWTYPE;
  l public.grocery_lists%ROWTYPE;
  v_role text;
  v_me text;
  v_ids uuid[];
  v_live integer;
  v_done boolean;
  v_person uuid;
  v_zone text;
  v_field text;
  v_value text;
  v_day date;
  v_start date;
  v_end date;
  v_first date;
  v_last date;
  v_undo jsonb;
BEGIN
  IF NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_action IS NULL OR p_action NOT IN ('item.add', 'item.mark', 'assignment.propose', 'trip.change') OR p_target IS NULL OR p_revision IS NULL
     OR p_params IS NULL OR p_key IS NULL OR p_key !~ '^[0-9a-f]{64}$' THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF p_action IN ('item.mark', 'assignment.propose') THEN
    SELECT * INTO i FROM public.list_items x WHERE x.id = p_target AND x.deleted_at IS NULL AND x.purged_at IS NULL;
  END IF;
  SELECT * INTO l FROM public.grocery_lists g WHERE g.id = COALESCE(i.list_id, p_target) AND g.deleted_at IS NULL;
  v_role := public.clearlist_tree_role(l.id);
  IF v_role IS NULL OR (p_action IN ('item.mark', 'assignment.propose') AND i.id IS NULL) OR (p_action = 'trip.change' AND l.layout IS DISTINCT FROM 'itinerary') THEN
    RETURN jsonb_build_object('state', 'not_found', 'undo', NULL);
  ELSIF v_role NOT IN ('owner', 'editor') THEN
    RETURN jsonb_build_object('state', 'read_only', 'undo', NULL);
  END IF;
  SELECT COALESCE(NULLIF(trim(p.display_name), ''), 'Someone') INTO v_me FROM public.clearlist_profiles p WHERE p.id = v_uid;

  IF p_action = 'item.add' THEN
    -- Each item's id comes from the key, so the same approval sent twice, or twice at once, adds its items once.
    SELECT array_agg(md5(p_key || ':' || e.n)::uuid ORDER BY e.n) INTO v_ids FROM jsonb_array_elements_text(p_params -> 'items') WITH ORDINALITY AS e(name, n);
    IF v_ids IS NULL OR cardinality(v_ids) > 50 THEN
      RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
    END IF;
    v_undo := jsonb_build_object('ids', to_jsonb(v_ids));
    IF EXISTS (SELECT 1 FROM public.list_items x WHERE x.id = ANY (v_ids) AND x.deleted_at IS NULL) THEN
      RETURN jsonb_build_object('state', 'done', 'undo', v_undo);
    ELSIF EXISTS (SELECT 1 FROM public.list_items x WHERE x.id = ANY (v_ids)) THEN
      -- Added by this approval and taken off again since: an old approval doesn't bring them back.
      RETURN jsonb_build_object('state', 'changed', 'undo', NULL);
    ELSIF public.clearlist_assistant_revision(l.updated_at) <> p_revision THEN
      RETURN jsonb_build_object('state', 'changed', 'undo', NULL);
    END IF;
    BEGIN
      INSERT INTO public.list_items (id, list_id, user_id, name, sort_order)
      SELECT v_ids[e.n], l.id, v_uid, e.name, e.n + COALESCE((SELECT max(x.sort_order) FROM public.list_items x WHERE x.list_id = l.id AND x.deleted_at IS NULL), -1)
      FROM jsonb_array_elements_text(p_params -> 'items') WITH ORDINALITY AS e(name, n)
      ON CONFLICT (id) DO NOTHING;
      GET DIAGNOSTICS v_live = ROW_COUNT;
      IF v_live = 0 THEN
        RETURN jsonb_build_object('state', 'done', 'undo', v_undo);
      END IF;
      -- Where members may not add, the rules file the row away instead of refusing it. Here that is a refusal, and leaves nothing.
      IF EXISTS (SELECT 1 FROM public.list_items x WHERE x.id = ANY (v_ids) AND x.deleted_at IS NOT NULL) THEN
        RAISE EXCEPTION 'refused' USING ERRCODE = 'CLA01';
      END IF;
      INSERT INTO public.list_activity (list_id, user_id, user_name, action, item_name)
      SELECT l.id, v_uid, COALESCE(v_me, 'Someone'), 'added', e.name FROM jsonb_array_elements_text(p_params -> 'items') WITH ORDINALITY AS e(name, n) ORDER BY e.n;
    EXCEPTION WHEN SQLSTATE 'CLA01' THEN
      RETURN jsonb_build_object('state', 'refused', 'undo', NULL);
    END;
    RETURN jsonb_build_object('state', 'done', 'undo', v_undo);
  END IF;

  IF p_action = 'item.mark' THEN
    IF p_params ->> 'state' IS NULL OR p_params ->> 'state' NOT IN ('done', 'not_done') THEN
      RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
    END IF;
    v_done := p_params ->> 'state' = 'done';
    IF i.is_checked = v_done THEN
      -- One edit on from what was shown, and the caller's own: an earlier try of this approval did it.
      IF i.version::text = p_revision OR i.version::text <> (p_revision::bigint + 1)::text OR i.last_modified_by IS DISTINCT FROM v_uid THEN
        RETURN jsonb_build_object('state', 'already', 'undo', NULL);
      END IF;
      RETURN jsonb_build_object('state', 'done', 'undo', jsonb_build_object('version', i.version, 'done', NOT v_done));
    ELSIF v_done AND i.tick_pending_by IS NOT NULL THEN
      RETURN jsonb_build_object('state', 'pending', 'undo', NULL);
    ELSIF i.version::text <> p_revision THEN
      RETURN jsonb_build_object('state', 'changed', 'undo', NULL);
    END IF;
    BEGIN
      UPDATE public.list_items x SET is_checked = v_done, checked_at = CASE WHEN v_done THEN now() END, checked_by = CASE WHEN v_done THEN COALESCE(v_me, 'Someone') END
      WHERE x.id = i.id AND x.version = i.version AND x.deleted_at IS NULL RETURNING * INTO n;
      IF n.id IS NULL THEN
        RETURN jsonb_build_object('state', 'changed', 'undo', NULL);
      ELSIF n.is_checked = v_done THEN
        INSERT INTO public.list_activity (list_id, user_id, user_name, action, item_name, item_emoji)
        VALUES (l.id, v_uid, COALESCE(v_me, 'Someone'), CASE WHEN v_done THEN 'checked' ELSE 'unchecked' END, n.name, n.emoji);
        RETURN jsonb_build_object('state', 'done', 'undo', jsonb_build_object('version', n.version, 'done', NOT v_done));
      ELSIF n.tick_pending_by IS NOT NULL THEN
        RETURN jsonb_build_object('state', 'pending', 'undo', NULL);
      END IF;
      RAISE EXCEPTION 'refused' USING ERRCODE = 'CLA01';
    EXCEPTION WHEN SQLSTATE 'CLA01' THEN
      RETURN jsonb_build_object('state', 'refused', 'undo', NULL);
    END;
  END IF;

  IF p_action = 'assignment.propose' THEN
    v_person := (p_params ->> 'assignee')::uuid;
    IF NOT EXISTS (SELECT 1 FROM public.list_shares s WHERE s.user_id = v_person AND s.list_id IN (COALESCE(l.root_list_id, l.id), l.group_id)) THEN
      RETURN jsonb_build_object('state', 'not_found', 'undo', NULL);
    ELSIF i.assignee_id = v_person THEN
      RETURN jsonb_build_object('state', CASE WHEN i.version::text <> p_revision AND i.last_modified_by = v_uid THEN 'done' ELSE 'already' END, 'undo', NULL);
    ELSIF i.version::text <> p_revision THEN
      RETURN jsonb_build_object('state', 'changed', 'undo', NULL);
    END IF;
    UPDATE public.list_items x SET assignee_id = v_person, assignee_name = NULL WHERE x.id = i.id AND x.version = i.version AND x.deleted_at IS NULL RETURNING * INTO n;
    IF n.id IS NULL THEN
      RETURN jsonb_build_object('state', 'changed', 'undo', NULL);
    END IF;
    INSERT INTO public.list_activity (list_id, user_id, user_name, action, item_name, item_emoji, target_name)
    VALUES (l.id, v_uid, COALESCE(v_me, 'Someone'), CASE WHEN v_person = v_uid THEN 'claimed' ELSE 'assigned' END, n.name, n.emoji, n.assignee_name);
    RETURN jsonb_build_object('state', 'done', 'undo', jsonb_build_object('version', n.version, 'assignee_id', i.assignee_id, 'assignee_name', i.assignee_name));
  END IF;

  -- trip.change. A place needs a map search and a trip has no note, so those two are the app's (the function never sends them here).
  v_field := p_params ->> 'field'; v_value := p_params ->> 'value';
  IF v_field IS NULL OR v_field NOT IN ('title', 'start_day', 'end_day') OR v_value IS NULL OR trim(v_value) = '' OR char_length(v_value) > 500 THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_zone := public.clearlist_assistant_zone(l.id, p_zone);
  v_first := (l.event_at AT TIME ZONE v_zone)::date;
  v_last := (COALESCE(l.event_end_at, l.event_at) AT TIME ZONE v_zone)::date;
  IF v_field <> 'title' THEN
    v_day := v_value::date;
  END IF;
  IF (CASE v_field WHEN 'title' THEN l.name = v_value WHEN 'start_day' THEN v_first = v_day ELSE v_last = v_day END) THEN
    RETURN jsonb_build_object('state', CASE WHEN public.clearlist_assistant_revision(l.updated_at) <> p_revision AND l.last_modified_by = v_uid THEN 'done' ELSE 'already' END, 'undo', NULL);
  ELSIF public.clearlist_assistant_revision(l.updated_at) <> p_revision THEN
    RETURN jsonb_build_object('state', 'changed', 'undo', NULL);
  END IF;
  IF v_field <> 'title' THEN
    -- A trip of one day has no end; moving its start moves the day.
    v_start := CASE WHEN v_field = 'start_day' THEN v_day ELSE v_first END;
    v_end := CASE WHEN v_field = 'end_day' THEN v_day WHEN l.event_end_at IS NULL THEN v_day ELSE v_last END;
    IF v_start IS NULL OR v_end < v_start OR v_end - v_start > 365 THEN
      RETURN jsonb_build_object('state', 'dates', 'undo', NULL);
    ELSIF EXISTS (SELECT 1 FROM public.grocery_lists c WHERE c.parent_list_id = l.id AND c.deleted_at IS NULL)
       OR EXISTS (SELECT 1 FROM public.list_items x WHERE x.list_id = l.id AND x.deleted_at IS NULL AND x.day_date BETWEEN v_first AND v_last AND x.day_date NOT BETWEEN v_start AND v_end) THEN
      RETURN jsonb_build_object('state', 'needs_app', 'undo', NULL);
    END IF;
  END IF;
  v_undo := jsonb_build_object('field', v_field, 'name', l.name, 'event_at', l.event_at, 'event_end_at', l.event_end_at);
  UPDATE public.grocery_lists g SET name = CASE WHEN v_field = 'title' THEN v_value ELSE g.name END,
    event_at = CASE WHEN v_field = 'title' THEN g.event_at ELSE (v_start + time '12:00') AT TIME ZONE v_zone END,
    event_end_at = CASE WHEN v_field = 'title' THEN g.event_end_at WHEN v_end > v_start THEN (v_end + time '12:00') AT TIME ZONE v_zone END
  WHERE g.id = l.id AND g.updated_at = l.updated_at AND g.deleted_at IS NULL RETURNING * INTO l;
  IF l.id IS NULL THEN
    RETURN jsonb_build_object('state', 'changed', 'undo', NULL);
  END IF;
  RETURN jsonb_build_object('state', 'done', 'undo', v_undo || jsonb_build_object('revision', public.clearlist_assistant_revision(l.updated_at)));
END;
$$;

-- Puts back what clearlist_assistant_apply did, as the caller: p_undo is what it returned. Only what nobody has touched
-- since goes back; nothing newer is ever overwritten. {state, kept}: 'undone' (now, or by an earlier try), 'partly' (`kept`
-- added items stay, changed since or not the caller's to remove), 'changed', 'refused' (the list's rules) or 'not_found'.
CREATE FUNCTION public.clearlist_assistant_undo(p_action text, p_target uuid, p_undo jsonb)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  i public.list_items%ROWTYPE;
  n public.list_items%ROWTYPE;
  l public.grocery_lists%ROWTYPE;
  v_ids uuid[];
  v_tried integer;
  v_gone integer;
  v_done boolean := (p_undo ->> 'done')::boolean;
  v_before uuid := (p_undo ->> 'assignee_id')::uuid;
  v_me text;
BEGIN
  IF NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_action IS NULL OR p_action NOT IN ('item.add', 'item.mark', 'assignment.propose', 'trip.change') OR p_target IS NULL OR p_undo IS NULL THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF p_action IN ('item.mark', 'assignment.propose') THEN
    SELECT * INTO i FROM public.list_items x WHERE x.id = p_target AND x.deleted_at IS NULL AND x.purged_at IS NULL;
  END IF;
  SELECT * INTO l FROM public.grocery_lists g WHERE g.id = COALESCE(i.list_id, p_target) AND g.deleted_at IS NULL;
  IF COALESCE(public.clearlist_tree_role(l.id), 'viewer') NOT IN ('owner', 'editor') THEN
    RETURN jsonb_build_object('state', 'not_found', 'kept', 0);
  END IF;
  SELECT COALESCE(NULLIF(trim(p.display_name), ''), 'Someone') INTO v_me FROM public.clearlist_profiles p WHERE p.id = v_uid;

  IF p_action = 'item.add' THEN
    SELECT array_agg(e::uuid) INTO v_ids FROM jsonb_array_elements_text(p_undo -> 'ids') AS e;
    -- An item this approval added is at version 1 until somebody changes it.
    WITH gone AS (
      UPDATE public.list_items x SET deleted_at = now() WHERE x.id = ANY (v_ids) AND x.list_id = l.id AND x.user_id = v_uid AND x.deleted_at IS NULL AND x.version = 1
      RETURNING x.name, x.deleted_at
    ), said AS (
      INSERT INTO public.list_activity (list_id, user_id, user_name, action, item_name)
      SELECT l.id, v_uid, COALESCE(v_me, 'Someone'), 'deleted', g.name FROM gone g WHERE g.deleted_at IS NOT NULL
    )
    SELECT count(*) INTO v_tried FROM gone;
    SELECT count(*) INTO v_gone FROM public.list_items x WHERE x.id = ANY (v_ids) AND x.deleted_at IS NOT NULL;
    RETURN jsonb_build_object('kept', cardinality(v_ids) - v_gone, 'state', CASE WHEN v_gone = cardinality(v_ids) THEN 'undone' WHEN v_gone > 0 THEN 'partly'
      WHEN v_tried > 0 THEN 'refused' ELSE 'changed' END);
  END IF;

  IF p_action = 'item.mark' THEN
    IF i.is_checked = v_done THEN
      RETURN jsonb_build_object('state', 'undone', 'kept', 0);
    END IF;
    BEGIN
      UPDATE public.list_items x SET is_checked = v_done, checked_at = CASE WHEN v_done THEN now() END, checked_by = CASE WHEN v_done THEN COALESCE(v_me, 'Someone') END
      WHERE x.id = i.id AND x.version = (p_undo ->> 'version')::integer AND x.deleted_at IS NULL RETURNING * INTO n;
      IF n.id IS NULL THEN
        RETURN jsonb_build_object('state', 'changed', 'kept', 0);
      ELSIF n.is_checked <> v_done THEN
        RAISE EXCEPTION 'refused' USING ERRCODE = 'CLA01';
      END IF;
    EXCEPTION WHEN SQLSTATE 'CLA01' THEN
      RETURN jsonb_build_object('state', 'refused', 'kept', 0);
    END;
    INSERT INTO public.list_activity (list_id, user_id, user_name, action, item_name, item_emoji)
    VALUES (l.id, v_uid, COALESCE(v_me, 'Someone'), CASE WHEN v_done THEN 'checked' ELSE 'unchecked' END, n.name, n.emoji);
    RETURN jsonb_build_object('state', 'undone', 'kept', 0);
  END IF;

  IF p_action = 'assignment.propose' THEN
    -- Someone who has left since isn't put back.
    UPDATE public.list_items x SET assignee_id = v_before,
      assignee_name = CASE WHEN v_before IS NULL OR EXISTS (SELECT 1 FROM public.list_shares s WHERE s.user_id = v_before AND s.list_id IN (COALESCE(l.root_list_id, l.id), l.group_id))
        THEN p_undo ->> 'assignee_name' END
    WHERE x.id = i.id AND x.version = (p_undo ->> 'version')::integer AND x.deleted_at IS NULL RETURNING * INTO n;
    IF n.id IS NULL THEN
      RETURN jsonb_build_object('kept', 0, 'state', CASE WHEN i.assignee_id IS NOT DISTINCT FROM v_before
        AND i.version = (p_undo ->> 'version')::integer + 1 THEN 'undone' ELSE 'changed' END);
    END IF;
    INSERT INTO public.list_activity (list_id, user_id, user_name, action, item_name, item_emoji, target_name)
    VALUES (l.id, v_uid, COALESCE(v_me, 'Someone'), CASE WHEN n.assignee_name IS NULL THEN 'unassigned' WHEN n.assignee_id = v_uid THEN 'claimed' ELSE 'assigned' END, n.name, n.emoji, n.assignee_name);
    RETURN jsonb_build_object('state', 'undone', 'kept', 0);
  END IF;

  IF (CASE WHEN p_undo ->> 'field' = 'title' THEN l.name = p_undo ->> 'name'
     ELSE l.event_at IS NOT DISTINCT FROM (p_undo ->> 'event_at')::timestamptz AND l.event_end_at IS NOT DISTINCT FROM (p_undo ->> 'event_end_at')::timestamptz END) THEN
    RETURN jsonb_build_object('state', 'undone', 'kept', 0);
  END IF;
  UPDATE public.grocery_lists g SET name = CASE WHEN p_undo ->> 'field' = 'title' THEN p_undo ->> 'name' ELSE g.name END,
    event_at = CASE WHEN p_undo ->> 'field' = 'title' THEN g.event_at ELSE (p_undo ->> 'event_at')::timestamptz END,
    event_end_at = CASE WHEN p_undo ->> 'field' = 'title' THEN g.event_end_at ELSE (p_undo ->> 'event_end_at')::timestamptz END
  WHERE g.id = l.id AND public.clearlist_assistant_revision(g.updated_at) = p_undo ->> 'revision' AND g.deleted_at IS NULL;
  RETURN jsonb_build_object('state', CASE WHEN FOUND THEN 'undone' ELSE 'changed' END, 'kept', 0);
END;
$$;

DO $$ DECLARE fn text; BEGIN
  FOREACH fn IN ARRAY ARRAY['clearlist_assistant_revision(timestamptz)', 'clearlist_assistant_name(text)', 'clearlist_assistant_zone(uuid, text)',
    'clearlist_assistant_look_up(jsonb, uuid[], text)', 'clearlist_assistant_apply(text, uuid, text, jsonb, text, text)', 'clearlist_assistant_undo(text, uuid, jsonb)'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%s FROM PUBLIC, anon, authenticated, service_role', fn);
    EXECUTE format('GRANT EXECUTE ON FUNCTION public.%s TO authenticated', fn);
  END LOOP;
END $$;

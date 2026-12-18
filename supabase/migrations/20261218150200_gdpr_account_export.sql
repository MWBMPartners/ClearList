-- GDPR sweep S-01 (docs/gdpr/BASELINE_DB.md DB-07): an account-wide export, for the rights of access and
-- portability (UK GDPR articles 15 and 20). Until now only the Smart Inbox could be exported
-- (inbox_export, CONTRACT section 16.5).
--
-- clearlist_account_export(p_cursor text = null, p_limit int = 500) (authenticated) answers one page of
-- everything the server holds about the caller outside the inbox, and points at the inbox export for the
-- rest. Wire contract: android/docs/API_CONTRACT.md "Account export". The apps wire it up later.
--
-- A page is {v: 1, generated_at, user_id, cursor, more, account, sections}:
-- - account (first page only, else null): {profile, auth, notification_prefs, push_devices, plan_grants,
--   betas, storage_objects, inbox}. auth is a fixed set of fields (id, e-mail, phone, dates, providers),
--   never a credential; push_devices never carry the token (nor the sealed-push key, which lives in
--   another table); storage_objects lists the objects under the caller's id outside inbox-private (names
--   and sizes); inbox says how to get the inbox export and how many imports it holds.
-- - sections: {name: [row, ...]} for the sections that have rows on this page, in a fixed order, each in
--   key order. Pass cursor back while more is true. A page holds at most p_limit section rows in all, and
--   may be empty.
--
-- What is the caller's: what they own or wrote, and their own side of shared things.
--   lists           grocery_lists they own (trips, stops and sub-stops included)
--   memberships     their list_shares rows, with the list's name (they see it in the app)
--   items           list_items whose user_id is theirs (what they added, and what was handed to them), and
--                   items on lists they are still on that they last changed or are assigned
--   activity        the feed rows they wrote, and those on lists they are still on that name them
--   plan_votes, rsvps
--   trip_admins     grants they hold or made
--   invites         invites they made or used; never the token or its hash; used_by only when it is them
--   bills           the bills they created; bill_lines and bill_participants of those bills and their own
--                   participant rows elsewhere; bill_claims of either
--   settlements     those they paid, received, recorded or confirmed
--   recurring_bills those they created, pay or share
--   recipes, recipe_ingredients (of their recipes), recipe_imports (theirs)
--   trip_ai_runs (without snapshot_hash), trip_ai_suggestions (of their runs, their private ones, those
--                   they decided), trip_ai_votes, trip_ai_consents
--   api_usage, ai_tasks, ai_spend (the ledgers' rows about them), list_notifications (their send times)
-- Left out everywhere: last_modified_by (sync bookkeeping that names other members), secrets, token
-- hashes and keyed hashes. Other people's rows are not exported, and their names and ids appear only
-- where the caller already sees them in the app (who ticked the caller's item, a settlement's other side).
--
-- Refusals: 42501 account_unavailable without a session or once deletion has started; 22023
-- invalid_request for a bad cursor or limit. Read-only.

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
     'x.user_id = $1 OR ((x.assignee_id = $1 OR x.last_modified_by = $1) AND public.clearlist_list_role(x.list_id, $1) IS NOT NULL)'],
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
    ['list_notifications', 'public.clearlist_list_notifications x', 'x.list_id::text || ''|'' || x.kind', 'to_jsonb(x)', 'x.actor_id = $1']];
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

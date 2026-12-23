-- Lists the AI may see (docs/clearlist-v2/AI_LISTS.md, A13; contract: android/docs/API_CONTRACT.md §20). When the person turns
-- it on, a capture's one general reading gets a short menu of their lists (name, kind, a few general words) and says which one
-- fits. The server keeps two things for each person: the menu their phone sends, and which lists they locked or unlocked.
--
-- NOT APPLIED to any database. A merged migration is never edited; a fix goes in a later one.
-- Needs 20270107100000_list_about, 20261227100000_assistant_records and 20270101100000_universal_items.
--
-- Additive: two tables, one column, one flag and new functions; four functions are edited or replaced where they stand. Nothing
-- new is sent when this is applied: a menu needs the flags 'purpose:lists' and 'lists_menu' (both off) and an agreement to
-- version 2 of the notice, which nobody has given. The lists feature's notice becomes version 2; an agreement to version 1 still
-- counts for what it was given for.
--
-- Both tables go with the account and are in its export. The menu is also deleted when the agreement is withdrawn, 90 days after
-- it was last sent, and with "Delete Smart Inbox Data". The locks stay: they only ever keep something back.

-- 'lists_menu': whether a general reading may be made with the menu. With 'purpose:lists' off it does nothing.
INSERT INTO public.clearlist_inbox_flags (key) VALUES ('lists_menu') ON CONFLICT (key) DO NOTHING;

-- ── An agreement that still counts ──────────────────────────────────────────

-- The oldest version of the notice whose agreements still count; null: only consent_version's, as before. To ask everyone again,
-- raise consent_version and set this to null.
ALTER TABLE public.clearlist_ai_feature_limits
  ADD COLUMN oldest_consent_version integer
    CONSTRAINT clearlist_ai_feature_limits_oldest_consent_range CHECK (oldest_consent_version >= 1 AND oldest_consent_version <= consent_version);
UPDATE public.clearlist_ai_feature_limits SET consent_version = 2, oldest_consent_version = 1 WHERE feature = 'lists';

-- As 20261224100000, with the oldest version. Nothing changes for a feature without one.
CREATE OR REPLACE FUNCTION public.clearlist_ai_feature_consent_ok(p_user uuid, p_feature text)
RETURNS boolean
LANGUAGE sql STABLE SET search_path = '' AS $$
  SELECT EXISTS (
    SELECT 1 FROM public.clearlist_ai_consents c JOIN public.clearlist_ai_feature_limits l ON l.feature = c.feature
      AND c.version BETWEEN COALESCE(l.oldest_consent_version, l.consent_version) AND l.consent_version
    WHERE c.user_id = p_user AND c.feature = p_feature AND c.revoked_at IS NULL);
$$;

-- ── What is kept ────────────────────────────────────────────────────────────

-- What the person said of a list's lock. No row: they said nothing, and a shared list or one that looks sensitive is locked.
CREATE TABLE public.clearlist_ai_list_locks (
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  -- No foreign key: a lock may be set before the list has reached the server.
  list_id uuid NOT NULL,
  state text NOT NULL CONSTRAINT clearlist_ai_list_locks_state_values CHECK (state IN ('private', 'open')),
  updated_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, list_id)
);

-- The menu as the person's phone last sent it, already without what may not be on it. `position` is its order.
CREATE TABLE public.clearlist_ai_list_menu (
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  list_id uuid NOT NULL,
  position smallint NOT NULL CONSTRAINT clearlist_ai_list_menu_position_range CHECK (position BETWEEN 1 AND 60),
  name text NOT NULL CONSTRAINT clearlist_ai_list_menu_name_size CHECK (char_length(name) BETWEEN 1 AND 120),
  kind text NOT NULL CONSTRAINT clearlist_ai_list_menu_kind_values CHECK (kind IN ('grocery', 'todo', 'packing', 'gift', 'general')),
  words text[] NOT NULL DEFAULT '{}' CONSTRAINT clearlist_ai_list_menu_words_size
    CHECK (cardinality(words) <= 6 AND char_length(array_to_string(words, '', '')) <= 240),
  shared boolean NOT NULL,
  sensitive boolean NOT NULL,
  sent_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, list_id)
);
CREATE INDEX clearlist_ai_list_menu_sent ON public.clearlist_ai_list_menu (sent_at);

-- As 20261224100000: take back Supabase's default grants, then the service role only. No client reads or writes either.
DO $$ DECLARE tab text; BEGIN
  FOREACH tab IN ARRAY ARRAY['clearlist_ai_list_locks', 'clearlist_ai_list_menu'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', tab);
    EXECUTE format('REVOKE ALL ON TABLE public.%I FROM PUBLIC, anon, authenticated, service_role', tab);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO service_role', tab);
    EXECUTE format('CREATE POLICY "clearlist: active account" ON public.%I AS RESTRICTIVE FOR ALL TO authenticated '
      'USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()))', tab);
  END LOOP;
END $$;

-- ── The agreement and the menu ──────────────────────────────────────────────

-- The menu goes with the agreement to version 2, however that ends.
CREATE FUNCTION public.clearlist_ai_list_menu_withdrawn()
RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  DELETE FROM public.clearlist_ai_list_menu m WHERE m.user_id = OLD.user_id;
  RETURN NULL;
END;
$$;
CREATE TRIGGER clearlist_ai_consents_menu_withdrawn AFTER UPDATE ON public.clearlist_ai_consents
  FOR EACH ROW WHEN (OLD.feature = 'lists' AND (NEW.revoked_at IS NOT NULL OR NEW.version < 2)) EXECUTE FUNCTION public.clearlist_ai_list_menu_withdrawn();
CREATE TRIGGER clearlist_ai_consents_menu_deleted AFTER DELETE ON public.clearlist_ai_consents
  FOR EACH ROW WHEN (OLD.feature = 'lists') EXECUTE FUNCTION public.clearlist_ai_list_menu_withdrawn();

-- The version p_user's live agreement is to, or null. Internal.
CREATE FUNCTION public.clearlist_ai_lists_agreed(p_user uuid)
RETURNS integer
LANGUAGE sql STABLE SET search_path = '' AS $$
  SELECT c.version FROM public.clearlist_ai_consents c
  WHERE c.user_id = p_user AND c.feature = 'lists' AND c.revoked_at IS NULL AND public.clearlist_ai_feature_consent_ok(p_user, 'lists');
$$;

-- Who can reach p_list, for p_user: 'own' (nobody else), 'shared', or null when it isn't a live list of theirs. As
-- clearlist_lists_to_read and clearlist_list_personal say it, for any user. Internal.
CREATE FUNCTION public.clearlist_ai_list_reach(p_user uuid, p_list uuid)
RETURNS text
LANGUAGE sql STABLE SET search_path = '' AS $$
  SELECT CASE WHEN l.user_id = p_user AND NOT EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id IN (COALESCE(l.root_list_id, l.id), l.group_id))
    THEN 'own' ELSE 'shared' END
  FROM public.grocery_lists l
  WHERE l.id = p_list AND l.deleted_at IS NULL AND NOT (l.is_archived AND l.user_id = p_user) AND public.clearlist_list_role(l.id, p_user) IS NOT NULL;
$$;

-- Why a list may not be on p_user's menu, or null when it may: 'not_found', 'empty', 'private', 'shared' or 'sensitive'. The one
-- place this is decided: when a menu is sent, and again at every reading. Internal.
CREATE FUNCTION public.clearlist_ai_list_held(p_user uuid, p_list uuid, p_name text, p_shared boolean, p_sensitive boolean)
RETURNS text
LANGUAGE sql STABLE SET search_path = '' AS $$
  SELECT CASE
    WHEN r.reach IS NULL THEN 'not_found'
    WHEN COALESCE(p_name, '') = '' THEN 'empty'
    WHEN r.state = 'private' THEN 'private'
    WHEN r.state = 'open' THEN NULL
    WHEN p_shared IS NOT FALSE OR r.reach <> 'own' THEN 'shared'
    WHEN p_sensitive IS NOT FALSE THEN 'sensitive' END
  FROM (SELECT public.clearlist_ai_list_reach(p_user, p_list) AS reach,
    (SELECT k.state FROM public.clearlist_ai_list_locks k WHERE k.user_id = p_user AND k.list_id = p_list) AS state) r;
$$;

-- What the phone needs beside clearlist_ai_feature_status: {agreed, menu, private: [{id, state}]}. menu: the two flags.
CREATE FUNCTION public.clearlist_ai_lists_state(p_user uuid)
RETURNS jsonb
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT jsonb_build_object('agreed', public.clearlist_ai_lists_agreed(p_user),
    'menu', public.inbox_flag_on('purpose:lists', p_user) AND public.inbox_flag_on('lists_menu', p_user),
    'private', (SELECT COALESCE(jsonb_agg(jsonb_build_object('id', k.list_id, 'state', k.state) ORDER BY k.list_id), '[]')
      FROM public.clearlist_ai_list_locks k WHERE k.user_id = p_user));
$$;

-- Sets the locks p_set ([{id, state: private | open | auto}], at most 200, each id once) and answers all of p_user's as
-- clearlist_ai_lists_state does. A list that isn't open any more leaves the menu in the same step. At most 2,000 are kept: over
-- that nothing changes ('too_large'). It needs no agreement and no flag: a lock is never refused for want of either.
CREATE FUNCTION public.clearlist_ai_set_list_locks(p_user uuid, p_set jsonb)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF p_user IS NULL OR p_set IS NULL OR jsonb_typeof(p_set) <> 'array' OR jsonb_array_length(p_set) > 200
     OR EXISTS (SELECT 1 FROM jsonb_array_elements(p_set) e WHERE (e ->> 'state') IS NULL OR (e ->> 'state') NOT IN ('private', 'open', 'auto')) THEN
    RAISE EXCEPTION 'Invalid list locks' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF NOT public.clearlist_user_active(p_user) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  -- One change of a person's locks or menu at a time, so a menu being sent can't put back a list being locked.
  PERFORM pg_advisory_xact_lock(hashtextextended('clearlist-ai-lists:' || p_user::text, 0));
  DELETE FROM public.clearlist_ai_list_locks k USING jsonb_array_elements(p_set) e
  WHERE k.user_id = p_user AND k.list_id = (e ->> 'id')::uuid AND e ->> 'state' = 'auto';
  INSERT INTO public.clearlist_ai_list_locks AS k (user_id, list_id, state)
  SELECT p_user, (e ->> 'id')::uuid, e ->> 'state' FROM jsonb_array_elements(p_set) e WHERE e ->> 'state' <> 'auto'
  ON CONFLICT (user_id, list_id) DO UPDATE SET state = excluded.state, updated_at = now() WHERE k.state <> excluded.state;
  IF (SELECT count(*) FROM public.clearlist_ai_list_locks k WHERE k.user_id = p_user) > 2000 THEN
    RAISE EXCEPTION 'Too many list locks' USING ERRCODE = '54000', HINT = 'too_large';
  END IF;
  DELETE FROM public.clearlist_ai_list_menu m USING jsonb_array_elements(p_set) e
  WHERE m.user_id = p_user AND m.list_id = (e ->> 'id')::uuid AND e ->> 'state' <> 'open';
  RETURN public.clearlist_ai_lists_state(p_user) -> 'private';
END;
$$;

-- Replaces p_user's menu with p_lists ([{id, name, kind, words, shared, sensitive}], at most 60, each id once, in order;
-- `sensitive` is the function's own check) and answers {kept, left_out: [{id, why}]}; {retry_after} when 60 were sent within the
-- hour. Refused without the flags ('ask_unavailable') or a live agreement to version 2 ('consent_required'). An empty menu only
-- deletes, and is never refused for those.
CREATE FUNCTION public.clearlist_ai_set_list_menu(p_user uuid, p_lists jsonb)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_out jsonb;
  v_sent integer;
  v_first timestamptz;
BEGIN
  IF p_user IS NULL OR p_lists IS NULL OR jsonb_typeof(p_lists) <> 'array' OR jsonb_array_length(p_lists) > 60 THEN
    RAISE EXCEPTION 'Invalid list menu' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF NOT public.clearlist_user_active(p_user) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended('clearlist-ai-lists:' || p_user::text, 0));
  IF jsonb_array_length(p_lists) = 0 THEN
    DELETE FROM public.clearlist_ai_list_menu m WHERE m.user_id = p_user;
    RETURN jsonb_build_object('kept', 0, 'left_out', '[]'::jsonb);
  END IF;
  IF NOT (public.clearlist_ai_lists_state(p_user) ->> 'menu')::boolean THEN
    RAISE EXCEPTION 'The list menu is off' USING ERRCODE = '42501', HINT = 'ask_unavailable';
  END IF;
  -- Held until this commits, so an agreement withdrawn meanwhile deletes what is written here.
  PERFORM 1 FROM public.clearlist_ai_consents c WHERE c.user_id = p_user AND c.feature = 'lists' FOR SHARE;
  IF public.clearlist_ai_lists_agreed(p_user) IS NULL OR public.clearlist_ai_lists_agreed(p_user) < 2 THEN
    RAISE EXCEPTION 'Consent is needed first' USING ERRCODE = '42501', HINT = 'consent_required';
  END IF;
  SELECT count(*), min(a.called_at) INTO v_sent, v_first FROM public.clearlist_api_usage a
  WHERE a.user_id = p_user AND a.endpoint = 'lists-menu' AND a.called_at > now() - interval '1 hour';
  IF v_sent >= 60 THEN
    RETURN jsonb_build_object('retry_after', greatest(1, ceil(extract(epoch FROM v_first + interval '1 hour' - now())))::int);
  END IF;
  INSERT INTO public.clearlist_api_usage (user_id, endpoint, success) VALUES (p_user, 'lists-menu', true);

  DELETE FROM public.clearlist_ai_list_menu m WHERE m.user_id = p_user;
  WITH asked AS (
    SELECT (e.v ->> 'id')::uuid AS id, e.v, e.n, public.clearlist_ai_list_held(p_user, (e.v ->> 'id')::uuid, e.v ->> 'name', (e.v ->> 'shared')::boolean, (e.v ->> 'sensitive')::boolean) AS why
    FROM jsonb_array_elements(p_lists) WITH ORDINALITY AS e(v, n)
  ), kept AS (
    INSERT INTO public.clearlist_ai_list_menu (user_id, list_id, position, name, kind, words, shared, sensitive)
    SELECT p_user, a.id, a.n, a.v ->> 'name', a.v ->> 'kind', ARRAY(SELECT jsonb_array_elements_text(a.v -> 'words')), (a.v ->> 'shared')::boolean, (a.v ->> 'sensitive')::boolean
    FROM asked a WHERE a.why IS NULL RETURNING 1
  )
  SELECT jsonb_build_object('kept', (SELECT count(*) FROM kept),
    'left_out', COALESCE((SELECT jsonb_agg(jsonb_build_object('id', a.id, 'why', a.why) ORDER BY a.n) FROM asked a WHERE a.why IS NOT NULL), '[]'::jsonb)) INTO v_out;
  RETURN v_out;
END;
$$;

-- For the worker, just before a reading: the menu of the owner of leased job p_job, [{id, name, kind, words}] in order, or null
-- when there is none to use. The flags, the agreement, each lock, and who can reach each list are looked at now.
CREATE FUNCTION public.inbox_worker_list_menu(p_job uuid, p_token uuid)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_job public.inbox_jobs%ROWTYPE;
  v_owner uuid;
BEGIN
  v_job := public.clearlist_inbox_leased(p_job, p_token);
  SELECT i.owner_id INTO v_owner FROM public.inbox_imports i WHERE i.id = v_job.import_id;
  IF NOT public.clearlist_user_active(v_owner) OR NOT (public.clearlist_ai_lists_state(v_owner) ->> 'menu')::boolean
     OR COALESCE(public.clearlist_ai_lists_agreed(v_owner), 0) < 2 THEN
    RETURN NULL;
  END IF;
  RETURN (SELECT jsonb_agg(jsonb_build_object('id', m.list_id, 'name', m.name, 'kind', m.kind, 'words', to_jsonb(m.words)) ORDER BY m.position, m.list_id)
    FROM public.clearlist_ai_list_menu m
    WHERE m.user_id = v_owner AND m.sent_at > now() - interval '90 days'
      AND public.clearlist_ai_list_held(v_owner, m.list_id, m.name, m.shared, m.sensitive) IS NULL);
END;
$$;

-- Deletes every menu not sent for 90 days. Returns how many rows went.
CREATE FUNCTION public.clearlist_ai_list_menu_purge()
RETURNS integer
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_n integer;
BEGIN
  DELETE FROM public.clearlist_ai_list_menu m WHERE m.sent_at <= now() - interval '90 days';
  GET DIAGNOSTICS v_n = ROW_COUNT;
  RETURN v_n;
END;
$$;
DO $$ BEGIN
  IF to_regprocedure('cron.schedule(text,text,text)') IS NOT NULL THEN
    EXECUTE 'SELECT cron.schedule($1, $2, $3)' USING 'clearlist-ai-list-menu-purge', '29 3 * * *', 'SELECT public.clearlist_ai_list_menu_purge()';
  END IF;
END $$;

DO $$ DECLARE fn text; BEGIN
  FOREACH fn IN ARRAY ARRAY['clearlist_ai_list_menu_withdrawn()', 'clearlist_ai_lists_agreed(uuid)', 'clearlist_ai_list_reach(uuid, uuid)',
    'clearlist_ai_list_held(uuid, uuid, text, boolean, boolean)', 'clearlist_ai_lists_state(uuid)', 'clearlist_ai_set_list_locks(uuid, jsonb)',
    'clearlist_ai_set_list_menu(uuid, jsonb)', 'inbox_worker_list_menu(uuid, uuid)', 'clearlist_ai_list_menu_purge()'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%s FROM PUBLIC, anon, authenticated, service_role', fn);
  END LOOP;
  FOREACH fn IN ARRAY ARRAY['clearlist_ai_lists_state(uuid)', 'clearlist_ai_set_list_locks(uuid, jsonb)', 'clearlist_ai_set_list_menu(uuid, jsonb)',
    'inbox_worker_list_menu(uuid, uuid)', 'clearlist_ai_list_menu_purge()'] LOOP
    EXECUTE format('GRANT EXECUTE ON FUNCTION public.%s TO service_role', fn);
  END LOOP;
END $$;

-- ── "Delete Smart Inbox Data" and the account export ────────────────────────

-- Edited where they stand, so a change another migration made to them is kept. A missing anchor stops the migration.
DO $$
DECLARE
  v_def text := pg_get_functiondef('public.inbox_delete_my_data()'::regprocedure);
  v_anchor text := $a$  DELETE FROM public.inbox_notifications WHERE owner_id = v_uid;$a$;
BEGIN
  IF (length(v_def) - length(replace(v_def, v_anchor, ''))) <> length(v_anchor) THEN
    RAISE EXCEPTION 'inbox_delete_my_data has changed: add the list menu by hand';
  END IF;
  EXECUTE replace(v_def, v_anchor, $a$  DELETE FROM public.clearlist_ai_list_menu WHERE user_id = v_uid;$a$ || E'\n' || v_anchor);
  v_def := pg_get_functiondef('public.clearlist_account_export(text, integer)'::regprocedure);
  v_anchor := $a$    ['ai_consents', 'public.clearlist_ai_consents x', 'x.feature', 'to_jsonb(x)', 'x.user_id = $1'],$a$;
  IF (length(v_def) - length(replace(v_def, v_anchor, ''))) <> length(v_anchor) THEN
    RAISE EXCEPTION 'clearlist_account_export has changed: add the list sections by hand';
  END IF;
  EXECUTE replace(v_def, v_anchor, v_anchor || E'\n'
    || $a$    ['ai_list_locks', 'public.clearlist_ai_list_locks x', 'x.list_id::text', 'to_jsonb(x)', 'x.user_id = $1'],$a$ || E'\n'
    || $a$    ['ai_list_menu', 'public.clearlist_ai_list_menu x', 'x.list_id::text', 'to_jsonb(x)', 'x.user_id = $1'],$a$);
END $$;

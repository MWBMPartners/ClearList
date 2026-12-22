-- Any kind of capture, and details on any item (ClearList V2, UNI-01 to UNI-04; docs/clearlist-v2/ARCHITECTURE.md A12;
-- contract android/docs/API_CONTRACT.md §19).
--
-- NOT APPLIED to any database. Needs every migration up to 20261231100000_inbox_reviewed. Everything the server does with it
-- waits behind the flag 'universal', seeded off. It must be live before an app build that sends list_items.facts,
-- grocery_lists.purpose or a capture's origin (PGRST204 or invalid_envelope otherwise).
--
-- What it adds:
-- - list_items.facts: the details of an item of any kind, one versioned value (§19.1). The server never reads inside it.
--   Rows here are ones other people or a backup can hold, so what must stay on the phone is refused, not trusted to be left
--   out: where a photo was taken, and which capture it came from. So is what would stop another member's phone reading its
--   whole list: values nested over 16 deep, and numbers of over 40 digits (an iPhone fails the reply on 512 and on 1e400).
-- - grocery_lists.purpose: what a list is for, if the person writes it.
-- - inbox_understandings: what the general reading said about a capture. Service role only; its owner reads it through
--   inbox_state_v2. It goes with the import and the account, is emptied when the capture's text is, and is in the export.
-- - item.save: a proposal to keep one thing as an ordinary item, always reviewed. It may go to a list, group, project or trip,
--   or to 'keep': the person's private "Kept for later", which the device makes.
-- - item.set_details: a proposal to add details to one item that exists, part by part, always reviewed. Each part carries the
--   value it would replace, so nothing goes silently and Undo can put it back.
-- - inbox_origins: the list or item a capture was started from, as the device said it. Evidence for a suggestion: it
--   gives access to nothing and is never sent to a model. Who may change an item is worked out from the item.
--
-- Released apps read inbox_state and would show a row for a proposal they can't file, so it never lists either. What it
-- lists of the import is what it lists today for an item nobody could name. inbox_state_v2 pages over everything, so the two
-- share one body under two names.
--
-- Step A. Non-destructive: one flag, two nullable columns, two tables, seven new functions, four constraints widened, and
-- twelve functions edited in place (same signatures, security and grants). Each edit stops the migration if the text it looks
-- for is gone. No existing row changes.

INSERT INTO public.clearlist_inbox_flags (key) VALUES ('universal') ON CONFLICT (key) DO NOTHING;

-- ── Details on an item, and what a list is for ──────────────────────────────

ALTER TABLE public.list_items
  ADD COLUMN IF NOT EXISTS facts jsonb
    CONSTRAINT list_items_facts_shape CHECK (facts IS NULL OR COALESCE(
      jsonb_typeof(facts) = 'object' AND jsonb_typeof(facts -> 'v') = 'number' AND (facts ->> 'v') ~ '^[1-9][0-9]{0,2}$'
      AND octet_length(facts::text) <= 16384 AND NOT facts ? 'source'
      AND NOT jsonb_path_exists(facts, 'strict $.**{17 to last}')
      -- What is left without the strings; jsonb writes every number out in full.
      AND regexp_replace(facts::text, '"([^"\\]|\\.)*"', '', 'g') !~ '[0-9.]{41}'
      AND NOT jsonb_path_exists(facts, '$.places[*] ? (@.role == "taken")'), false));

ALTER TABLE public.grocery_lists
  ADD COLUMN IF NOT EXISTS purpose text
    CONSTRAINT grocery_lists_purpose_size CHECK (char_length(purpose) BETWEEN 1 AND 280);

-- ── The list or item a capture was started from ─────────────────────────────

-- Its own table: a released app reads inbox_imports whole, and gets no new column.
CREATE TABLE public.inbox_origins (
  import_id uuid PRIMARY KEY,
  owner_id uuid NOT NULL,
  kind text NOT NULL CONSTRAINT inbox_origins_kind_values CHECK (kind IN ('list', 'group', 'project', 'trip', 'item')),
  -- As the device said it. No foreign key: it may be on that device only.
  target_id uuid NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT inbox_origins_import FOREIGN KEY (import_id, owner_id) REFERENCES public.inbox_imports (id, owner_id) ON DELETE CASCADE
);
CREATE INDEX inbox_origins_owner ON public.inbox_origins (owner_id);

-- ── What the general reading said ───────────────────────────────────────────

-- understanding: {helper, subjects: [{title, facts, missing, contradictions, actions}]} (API_CONTRACT §19.4), checked in code
-- before it gets here. The hash and the versions say when it can stand for a new reading of the same thing.
CREATE TABLE public.inbox_understandings (
  import_id uuid PRIMARY KEY,
  owner_id uuid NOT NULL,
  content_hash text NOT NULL CONSTRAINT inbox_understandings_hash_format CHECK (content_hash ~ '^[0-9a-f]{64}$'),
  model text NOT NULL CONSTRAINT inbox_understandings_model_format CHECK (model ~ '^[A-Za-z0-9._-]{1,80}$'),
  prompt_version text NOT NULL CONSTRAINT inbox_understandings_prompt_format CHECK (prompt_version ~ '^[A-Za-z0-9._-]{1,40}$'),
  schema_version text NOT NULL CONSTRAINT inbox_understandings_schema_format CHECK (schema_version ~ '^[A-Za-z0-9._-]{1,40}$'),
  policy_version text NOT NULL CONSTRAINT inbox_understandings_policy_format CHECK (policy_version ~ '^[A-Za-z0-9._-]{1,40}$'),
  understanding jsonb NOT NULL DEFAULT '{}'::jsonb CONSTRAINT inbox_understandings_shape
    CHECK (jsonb_typeof(understanding) = 'object' AND octet_length(understanding::text) <= 98304),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT inbox_understandings_import FOREIGN KEY (import_id, owner_id)
    REFERENCES public.inbox_imports (id, owner_id) ON DELETE CASCADE
);
CREATE INDEX inbox_understandings_owner_hash ON public.inbox_understandings (owner_id, content_hash);

-- As 20261225100000: take back Supabase's default grants, then the service role only. Clients go through inbox_state_v2.
DO $$ DECLARE tab text; BEGIN
  FOREACH tab IN ARRAY ARRAY['inbox_origins', 'inbox_understandings'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', tab);
    EXECUTE format('REVOKE ALL ON TABLE public.%I FROM PUBLIC, anon, authenticated, service_role', tab);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO service_role', tab);
    EXECUTE format('CREATE POLICY "clearlist: active account" ON public.%I AS RESTRICTIVE FOR ALL TO authenticated '
      'USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()))', tab);
  END LOOP;
END $$;
CREATE TRIGGER inbox_understandings_updated_at BEFORE UPDATE ON public.inbox_understandings
  FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

-- When an import's body goes (20261218150100), so does what was read from it, and the words of the proposals the person turned
-- down: one capture can hold several things, so declining one doesn't hide the import. What was applied keeps its Undo.
CREATE FUNCTION public.inbox_understandings_minimise()
RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  UPDATE public.inbox_understandings u SET understanding = '{}'::jsonb WHERE u.import_id = NEW.id AND u.understanding <> '{}'::jsonb;
  UPDATE public.inbox_actions a SET payload = jsonb_build_object('new_ids', COALESCE(a.payload -> 'new_ids', '{}'::jsonb))
  WHERE a.import_id = NEW.id AND a.state = 'dismissed' AND a.kind IN ('item.save', 'item.set_details');
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_understandings_minimise() FROM PUBLIC, anon, authenticated, service_role;
CREATE TRIGGER inbox_imports_understanding_minimise AFTER UPDATE OF body_purged_at ON public.inbox_imports
  FOR EACH ROW WHEN (OLD.body_purged_at IS NULL AND NEW.body_purged_at IS NOT NULL)
  EXECUTE FUNCTION public.inbox_understandings_minimise();

-- The newest reading the same person already has of the same content, made by the same model, prompt, schema and policy; null
-- when there is none: {understanding, own}, own when it is this import's, which paid for it. p_key: {model, prompt, schema,
-- policy}. The owner and the hash come from the leased job's import.
CREATE FUNCTION public.inbox_worker_understood(p_job uuid, p_token uuid, p_key jsonb)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_job public.inbox_jobs%ROWTYPE;
BEGIN
  v_job := public.clearlist_inbox_leased(p_job, p_token);
  RETURN (
    SELECT jsonb_build_object('understanding', u.understanding, 'own', u.import_id = i.id) FROM public.inbox_imports i
    JOIN public.inbox_understandings u ON u.owner_id = i.owner_id AND u.content_hash = i.content_hash
    WHERE i.id = v_job.import_id AND u.understanding <> '{}'::jsonb AND u.model = p_key ->> 'model' AND u.prompt_version = p_key ->> 'prompt'
      AND u.schema_version = p_key ->> 'schema' AND u.policy_version = p_key ->> 'policy'
    ORDER BY (u.import_id = i.id) DESC, u.updated_at DESC, u.import_id LIMIT 1);
END;
$$;

-- What the general reading of leased job p_job's import said, replacing an earlier attempt's. Nothing once its text has gone.
CREATE FUNCTION public.inbox_worker_understand(p_job uuid, p_token uuid, p_key jsonb, p_understanding jsonb)
RETURNS void
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_job public.inbox_jobs%ROWTYPE;
BEGIN
  v_job := public.clearlist_inbox_leased(p_job, p_token);
  INSERT INTO public.inbox_understandings AS u (import_id, owner_id, content_hash, model, prompt_version, schema_version, policy_version, understanding)
  SELECT i.id, i.owner_id, i.content_hash, p_key ->> 'model', p_key ->> 'prompt', p_key ->> 'schema', p_key ->> 'policy', p_understanding
  FROM public.inbox_imports i WHERE i.id = v_job.import_id AND i.body_purged_at IS NULL
  ON CONFLICT (import_id) DO UPDATE SET model = excluded.model, prompt_version = excluded.prompt_version,
    schema_version = excluded.schema_version, policy_version = excluded.policy_version, understanding = excluded.understanding;
END;
$$;

REVOKE ALL ON FUNCTION public.inbox_worker_understood(uuid, uuid, jsonb), public.inbox_worker_understand(uuid, uuid, jsonb, jsonb)
  FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_worker_understood(uuid, uuid, jsonb), public.inbox_worker_understand(uuid, uuid, jsonb, jsonb)
  TO service_role;

-- ── item.save and item.set_details ──────────────────────────────────────────

ALTER TABLE public.inbox_actions DROP CONSTRAINT inbox_actions_kind_values;
ALTER TABLE public.inbox_actions ADD CONSTRAINT inbox_actions_kind_values
  CHECK (kind IN ('trip.add_plans', 'receipt.create', 'recipe.create', 'list.add_link',
                  'trip.update_plans', 'trip.cancel_plans', 'receipt.refund',
                  'expense.create', 'bill.draft_split', 'list.add_items', 'place.save', 'reminder.suggest', 'item.save',
                  'item.set_details'));
ALTER TABLE public.inbox_actions DROP CONSTRAINT inbox_actions_review_only;
ALTER TABLE public.inbox_actions ADD CONSTRAINT inbox_actions_review_only
  CHECK (kind NOT IN ('trip.cancel_plans', 'receipt.refund', 'expense.create', 'bill.draft_split', 'item.save', 'item.set_details') OR policy = 'review');

ALTER TABLE public.inbox_destinations DROP CONSTRAINT inbox_destinations_kind_values;
ALTER TABLE public.inbox_destinations ADD CONSTRAINT inbox_destinations_kind_values
  CHECK (kind IN ('list', 'group', 'project', 'trip', 'newTrip', 'keep', 'item'));
ALTER TABLE public.inbox_destinations DROP CONSTRAINT inbox_destinations_target;
ALTER TABLE public.inbox_destinations ADD CONSTRAINT inbox_destinations_target
  CHECK ((target_id IS NULL) = (kind IS NULL OR kind IN ('newTrip', 'keep')));

-- Whether p_user may change item p_id now: {state, shared, facts}, with clearlist_inbox_target's states. 'unknown': the
-- device checks it. Either the server has no such item, or it is on the person's own list, shared with nobody
-- (clearlist_list_personal's rule): the row here is then a backup the phone may be ahead of, and answers for nothing.
-- facts only when they may.
CREATE FUNCTION public.clearlist_inbox_item(p_user uuid, p_id uuid)
RETURNS jsonb
LANGUAGE sql STABLE SET search_path = '' AS $$
  SELECT COALESCE((
    SELECT jsonb_build_object('state', s.state, 'shared', s.state <> 'gone' AND (l.user_id <> p_user
        OR EXISTS (SELECT 1 FROM public.list_shares o WHERE o.list_id IN (l.id, l.root_list_id, l.group_id) AND o.user_id <> p_user)),
      'facts', CASE WHEN s.state = 'ok' THEN i.facts END)
    FROM public.list_items i
    JOIN public.grocery_lists l ON l.id = i.list_id
    CROSS JOIN LATERAL (SELECT public.clearlist_list_role(l.id, p_user) AS role) r
    CROSS JOIN LATERAL (SELECT CASE WHEN r.role IS NULL OR i.deleted_at IS NOT NULL OR l.deleted_at IS NOT NULL THEN 'gone'
      WHEN r.role NOT IN ('owner', 'editor') THEN 'view_only' WHEN l.is_archived AND l.user_id = p_user THEN 'archived' ELSE 'ok' END AS state) s
    WHERE i.id = p_id AND (l.user_id <> p_user
      OR EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id IN (COALESCE(l.root_list_id, l.id), l.group_id)))), '{"state": "unknown", "shared": false, "facts": null}'::jsonb);
$$;

-- The item leased job p_job's capture was started from, for its owner: {id, state, facts}; null when it was started from
-- no item. An item somebody else owns and doesn't share answers 'gone', with nothing about it.
CREATE FUNCTION public.inbox_worker_item(p_job uuid, p_token uuid)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_job public.inbox_jobs%ROWTYPE;
BEGIN
  v_job := public.clearlist_inbox_leased(p_job, p_token);
  RETURN (SELECT jsonb_build_object('id', o.target_id) || (public.clearlist_inbox_item(o.owner_id, o.target_id) - 'shared')
          FROM public.inbox_origins o WHERE o.import_id = v_job.import_id AND o.kind = 'item');
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_worker_item(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_worker_item(uuid, uuid) TO service_role;

-- What inbox_choose checks before the details the person accepted go to item p_item. p_payload must be sent, name the
-- proposal's own item, hold at least one part, and say of each what it replaces ('old', null for nothing). On an item the
-- server can see, 'old' must be what the item holds now, so a value somebody changed meanwhile (or wrote themselves) is
-- shown before it goes: hint 'stale_details', DETAIL {"parts": [index]}. On one it can't see, the device checks that.
CREATE FUNCTION public.clearlist_inbox_check_details(p_user uuid, p_stored jsonb, p_item uuid, p_payload jsonb)
RETURNS void
LANGUAGE plpgsql STABLE SET search_path = '' AS $$
DECLARE
  v_error text;
  v_item jsonb;
  v_facts jsonb;
  v_stale jsonb;
BEGIN
  v_error := CASE WHEN p_payload IS NULL THEN 'Send the parts the person accepted.' ELSE public.inbox_action_payload_error('item.set_details', p_payload) END;
  IF v_error IS NULL AND (lower(p_payload #>> '{target,item}') IS DISTINCT FROM lower(p_stored #>> '{target,item}')
      OR (p_stored #>> '{target,item}')::uuid IS DISTINCT FROM p_item) THEN
    v_error := 'target.item is not the item this was proposed for.';
  ELSIF v_error IS NULL AND (p_payload -> 'parts' = '[]'::jsonb
        OR EXISTS (SELECT 1 FROM jsonb_array_elements(p_payload -> 'parts') x WHERE NOT x ? 'old')) THEN
    v_error := 'Each accepted part says what it replaces.';
  END IF;
  IF v_error IS NOT NULL THEN
    RAISE EXCEPTION 'Invalid inbox action payload' USING ERRCODE = '22023', HINT = 'invalid_payload', DETAIL = v_error;
  END IF;
  v_item := public.clearlist_inbox_item(p_user, p_item);
  IF v_item ->> 'state' <> 'ok' THEN
    RETURN;
  END IF;
  v_facts := CASE WHEN jsonb_typeof(v_item -> 'facts') = 'object' THEN v_item -> 'facts' ELSE '{"v": 1}'::jsonb END;
  SELECT jsonb_agg(x.n - 1 ORDER BY x.n) INTO v_stale
  FROM jsonb_array_elements(p_payload -> 'parts') WITH ORDINALITY x(part, n)
  CROSS JOIN LATERAL (SELECT CASE WHEN jsonb_typeof(x.part -> 'new') = 'object'
    THEN (SELECT e FROM jsonb_array_elements(CASE WHEN jsonb_typeof(v_facts -> (x.part ->> 'part')) = 'array' THEN v_facts -> (x.part ->> 'part') END) e
          WHERE e ->> 'id' = x.part #>> '{new,id}' LIMIT 1)
    ELSE v_facts -> (x.part ->> 'part') END AS value) held
  WHERE v_facts -> 'v' <> '1'::jsonb OR COALESCE(held.value, 'null'::jsonb) <> x.part -> 'old';
  IF v_stale IS NOT NULL THEN
    RAISE EXCEPTION 'The item has changed' USING ERRCODE = 'P0001', HINT = 'stale_details', DETAIL = json_build_object('parts', v_stale)::text;
  END IF;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_inbox_item(uuid, uuid), public.clearlist_inbox_check_details(uuid, jsonb, uuid, jsonb)
  FROM PUBLIC, anon, authenticated, service_role;

-- ── The functions edited where they stand ───────────────────────────────────

-- The person's whole page, the two new kinds included: inbox_state's own body under a name no app may call.
DO $$
DECLARE
  v_def text := pg_get_functiondef('public.inbox_state(text, integer)'::regprocedure);
  v_name text := 'FUNCTION public.inbox_state(';
BEGIN
  IF (length(v_def) - length(replace(v_def, v_name, ''))) <> length(v_name) THEN
    RAISE EXCEPTION 'inbox_state has changed: make clearlist_inbox_state_all by hand';
  END IF;
  EXECUTE replace(v_def, v_name, 'FUNCTION public.clearlist_inbox_state_all(');
  REVOKE ALL ON FUNCTION public.clearlist_inbox_state_all(text, integer) FROM PUBLIC, anon, authenticated, service_role;
END $$;

DO $$
DECLARE
  v_edit text[];
  v_def text;
BEGIN
  FOREACH v_edit SLICE 1 IN ARRAY ARRAY[
    -- A released app never sees either kind.
    ['public.inbox_state(text, integer)',
     $a$WHERE a.owner_id = v_uid AND (a.updated_at, a.id) > (v_from, v_from_id)) u$a$,
     $a$WHERE a.owner_id = v_uid AND a.kind NOT IN ('item.save', 'item.set_details') AND (a.updated_at, a.id) > (v_from, v_from_id)) u$a$],
    ['public.inbox_state_v2(text, integer, integer)',
     $a$public.inbox_state(p_since, p_limit)$a$, $a$public.clearlist_inbox_state_all(p_since, p_limit)$a$],
    ['public.inbox_state_v2(text, integer, integer)',
     $a$'destinations', public.inbox_flag_on('destinations', auth.uid()),$a$,
     $a$'destinations', public.inbox_flag_on('destinations', auth.uid()),
    'universal', public.inbox_flag_on('universal', auth.uid()) AND public.inbox_flag_on('destinations', auth.uid()),$a$],
    ['public.clearlist_inbox_import_v2(uuid)',
     $a$'booking', public.clearlist_inbox_last_said(i.owner_id, i.id))$a$,
     $a$'booking', public.clearlist_inbox_last_said(i.owner_id, i.id),
    'origin', (SELECT jsonb_build_object('kind', o.kind, 'id', o.target_id) FROM public.inbox_origins o WHERE o.import_id = i.id),
    'understanding', (SELECT u.understanding FROM public.inbox_understandings u
                      WHERE u.import_id = i.id AND u.understanding <> '{}'::jsonb))$a$],
    -- What an Undo puts back is in the payload, not in applied_ids.
    ['public.clearlist_inbox_action_v2(uuid)',
     $a$'records', COALESCE(a.applied_ids, '{}'::jsonb) <> '{}'::jsonb,$a$,
     $a$'records', a.kind = 'item.set_details' OR COALESCE(a.applied_ids, '{}'::jsonb) <> '{}'::jsonb,$a$],
    ['public.clearlist_inbox_target(uuid, text, uuid)',
     $a$  SELECT * INTO v_list FROM public.grocery_lists l WHERE l.id = p_id;$a$,
     $a$  IF p_kind = 'item' THEN
    RETURN public.clearlist_inbox_item(p_user, p_id) - 'facts';
  END IF;
  SELECT * INTO v_list FROM public.grocery_lists l WHERE l.id = p_id;$a$],
    -- Neither kind is filed without a choice.
    ['public.inbox_claim_apply(uuid, uuid)',
     $a$  IF v_action.state NOT IN ('approved', 'applying') THEN$a$,
     $a$  IF v_action.kind IN ('item.save', 'item.set_details')
     AND NOT EXISTS (SELECT 1 FROM public.inbox_destinations d WHERE d.action_id = p_action AND d.released_at IS NULL) THEN
    RAISE EXCEPTION 'The inbox action has no choice being filed' USING ERRCODE = 'P0001', HINT = 'not_chosen',
      DETAIL = json_build_object('state', v_action.state)::text;
  END IF;
  IF v_action.state NOT IN ('approved', 'applying') THEN$a$],
    -- A correction changes the parts of an item.set_details, never whose they are: inbox_choose says the same.
    ['public.inbox_decide(uuid, text, jsonb, integer)',
     $a$    IF v_error IS NOT NULL THEN$a$,
     $a$    IF v_error IS NULL AND v_action.kind = 'item.set_details'
       AND lower(p_payload #>> '{target,item}') IS DISTINCT FROM lower(v_action.payload #>> '{target,item}') THEN
      v_error := 'target.item is not the item this was proposed for.';
    END IF;
    IF v_error IS NOT NULL THEN$a$],
    -- 'keep' has no id, like a new trip, and is for an item.save only. 'item' is for an item.set_details, and nothing else is.
    ['public.inbox_choose(uuid, integer, uuid, jsonb, jsonb)',
     $a$NOT IN ('list', 'group', 'project', 'trip', 'newTrip')$a$, $a$NOT IN ('list', 'group', 'project', 'trip', 'newTrip', 'keep', 'item')$a$],
    ['public.inbox_choose(uuid, integer, uuid, jsonb, jsonb)',
     $a$COALESCE(p_destination ->> 'kind' = 'newTrip', true)$a$, $a$COALESCE(p_destination ->> 'kind' IN ('newTrip', 'keep'), true)$a$],
    ['public.inbox_choose(uuid, integer, uuid, jsonb, jsonb)',
     $a$OR (v_action.kind <> 'trip.add_plans' AND (v_calendar OR v_kind = 'newTrip')) THEN$a$,
     $a$OR (v_action.kind <> 'trip.add_plans' AND (v_calendar OR v_kind = 'newTrip'))
     OR (v_action.kind <> 'item.save' AND v_kind = 'keep')
     OR (v_action.kind = 'item.set_details') <> (v_kind IS NOT DISTINCT FROM 'item') THEN$a$],
    ['public.inbox_choose(uuid, integer, uuid, jsonb, jsonb)',
     $a$  IF v_action.kind = 'trip.add_plans' AND v_payload ? 'events' THEN$a$,
     $a$  IF v_action.kind = 'item.set_details' THEN
    PERFORM public.clearlist_inbox_check_details(v_uid, v_action.payload, v_id, v_payload);
  END IF;
  IF v_action.kind = 'trip.add_plans' AND v_payload ? 'events' THEN$a$],
    -- contract.ts validateActionPayload has the same rules and messages.
    ['public.inbox_action_payload_error(text, jsonb)',
     $a$'expense.create', 'bill.draft_split', 'list.add_items') THEN$a$,
     $a$'expense.create', 'bill.draft_split', 'list.add_items', 'item.save', 'item.set_details') THEN$a$],
    ['public.inbox_action_payload_error(text, jsonb)',
     $a$  ELSE -- list.add_items$a$,
     $a$  ELSIF p_kind = 'item.save' THEN
    IF EXISTS (SELECT 1 FROM jsonb_object_keys(p_payload) k WHERE k NOT IN ('new_ids', 'title', 'note', 'facts'))
       OR EXISTS (SELECT 1 FROM jsonb_object_keys(v_ids) k WHERE k <> 'item') THEN
      RETURN 'Unknown field in item.save.';
    END IF;
    IF NOT public.inbox_payload_value_ok('uuid', v_ids -> 'item') THEN
      RETURN 'new_ids.item must be a UUID.';
    END IF;
    IF (p_payload ? 'title' AND NOT public.inbox_payload_value_ok('text', p_payload -> 'title', 200))
       OR (p_payload ? 'note' AND NOT public.inbox_payload_value_ok('text', p_payload -> 'note', 2000)) THEN
      RETURN 'title or note is not valid.';
    END IF;
    v := p_payload -> 'facts';
    IF jsonb_typeof(v) IS DISTINCT FROM 'object' OR NOT public.inbox_payload_value_ok('count', v -> 'v', 1000)
       OR octet_length(v::text) > 20480 THEN
      RETURN 'facts is not valid.';
    END IF;
    IF jsonb_path_exists(v, '$.places[*] ? (@.role == "taken")') THEN
      RETURN 'Where a photo was taken stays on the device.';
    END IF;

  ELSIF p_kind = 'item.set_details' THEN
    IF EXISTS (SELECT 1 FROM jsonb_object_keys(p_payload) k WHERE k NOT IN ('new_ids', 'target', 'parts')) OR v_ids <> '{}'::jsonb THEN
      RETURN 'Unknown field in item.set_details.';
    END IF;
    t := p_payload -> 'target';
    IF jsonb_typeof(t) IS DISTINCT FROM 'object' OR EXISTS (SELECT 1 FROM jsonb_object_keys(CASE WHEN jsonb_typeof(t) = 'object' THEN t END) k
                                                             WHERE k NOT IN ('item', 'checked'))
       OR NOT public.inbox_payload_value_ok('uuid', t -> 'item') OR jsonb_typeof(t -> 'checked') IS DISTINCT FROM 'boolean' THEN
      RETURN 'target is {item, checked}.';
    END IF;
    v := p_payload -> 'parts';
    IF jsonb_typeof(v) IS DISTINCT FROM 'array' OR (CASE WHEN jsonb_typeof(v) = 'array' THEN jsonb_array_length(v) > 45 END) THEN
      RETURN 'parts must hold at most 45 parts.';
    END IF;
    v_seen := '{}';
    FOR e IN SELECT x FROM jsonb_array_elements(v) x LOOP
      IF jsonb_typeof(e) <> 'object' OR EXISTS (SELECT 1 FROM jsonb_object_keys(CASE WHEN jsonb_typeof(e) = 'object' THEN e END) k
                                                WHERE k NOT IN ('part', 'new', 'old')) THEN
        RETURN 'A part is {part, new, old}.';
      END IF;
      f := e ->> 'part';
      IF f IN ('fields', 'dates', 'places', 'links') THEN
        IF jsonb_typeof(e -> 'new') IS DISTINCT FROM 'object' OR NOT public.inbox_payload_value_ok('text', e #> '{new,id}', 24)
           OR (COALESCE(jsonb_typeof(e -> 'old'), 'null') <> 'null' AND (e #> '{old,id}') IS DISTINCT FROM (e #> '{new,id}')) THEN
          RETURN 'A part keeps the id of the one it replaces.';
        END IF;
        f := f || ':' || (e #>> '{new,id}');
      ELSIF f IN ('type', 'look', 'summary') THEN
        IF NOT public.inbox_payload_value_ok('text', e -> 'new', 280)
           OR COALESCE(jsonb_typeof(e -> 'old'), 'null') NOT IN ('null', 'string') THEN
          RETURN 'A part is not valid.';
        END IF;
      ELSIF f = 'concepts' THEN
        IF jsonb_typeof(e -> 'new') IS DISTINCT FROM 'array' OR COALESCE(jsonb_typeof(e -> 'old'), 'null') NOT IN ('null', 'array') THEN
          RETURN 'A part is not valid.';
        END IF;
      ELSE
        RETURN 'A part names a part of the details.';
      END IF;
      IF f = ANY (v_seen) THEN
        RETURN 'A part comes once.';
      END IF;
      v_seen := v_seen || f;
      IF e #> '{new,role}' = '"taken"' OR e #> '{old,role}' = '"taken"' THEN
        RETURN 'Where a photo was taken stays on the device.';
      END IF;
    END LOOP;

  ELSE -- list.add_items$a$],
    -- The origin: refused when it isn't one, kept as it was said, and nothing else is done with it.
    ['public.inbox_submit_core(uuid, text, jsonb, jsonb, uuid)',
     $a$'time_zone', 'locale', 'source', 'items'))$a$, $a$'time_zone', 'locale', 'source', 'origin', 'items'))$a$],
    ['public.inbox_submit_core(uuid, text, jsonb, jsonb, uuid)',
     $a$     OR (p_envelope ? 'source' AND jsonb_typeof(p_envelope -> 'source') <> 'object')$a$,
     $a$     OR (p_envelope ? 'source' AND jsonb_typeof(p_envelope -> 'source') <> 'object')
     OR (p_envelope ? 'origin' AND NOT COALESCE(jsonb_typeof(p_envelope -> 'origin') = 'object'
         AND (p_envelope -> 'origin') - ARRAY['kind', 'id'] = '{}'::jsonb
         AND (p_envelope -> 'origin') -> 'kind' IN ('"list"', '"group"', '"project"', '"trip"', '"item"')
         AND jsonb_typeof(p_envelope -> 'origin' -> 'id') = 'string' AND (p_envelope -> 'origin' ->> 'id') ~ c_uuid, false))$a$],
    ['public.inbox_submit_core(uuid, text, jsonb, jsonb, uuid)',
     $a$    RETURNING * INTO v_import;

    IF v_kind = 'file' AND v_dup IS NULL THEN$a$,
     $a$    RETURNING * INTO v_import;
    IF p_envelope ? 'origin' THEN
      INSERT INTO public.inbox_origins (import_id, owner_id, kind, target_id)
      VALUES (v_import.id, p_owner, p_envelope #>> '{origin,kind}', (p_envelope #>> '{origin,id}')::uuid);
    END IF;

    IF v_kind = 'file' AND v_dup IS NULL THEN$a$],
    ['public.clearlist_inbox_export(uuid, text, integer)',
     $a$      'details', (SELECT to_jsonb(t) FROM public.inbox_import_details t WHERE t.import_id = i.id AND t.owner_id = p_owner),$a$,
     $a$      'details', (SELECT to_jsonb(t) FROM public.inbox_import_details t WHERE t.import_id = i.id AND t.owner_id = p_owner),
      'understanding', (SELECT to_jsonb(u) FROM public.inbox_understandings u WHERE u.import_id = i.id AND u.owner_id = p_owner),
      'origin', (SELECT to_jsonb(o) FROM public.inbox_origins o WHERE o.import_id = i.id AND o.owner_id = p_owner),$a$],
    -- The 30-day scrub empties the details too (20261219100100).
    ['public.clearlist_scrub_items(uuid[])', 'link_price_key = NULL,', 'link_price_key = NULL, facts = NULL,']
  ] LOOP
    v_def := pg_get_functiondef(v_edit[1]::regprocedure);
    IF (length(v_def) - length(replace(v_def, v_edit[2], ''))) <> length(v_edit[2]) THEN
      RAISE EXCEPTION '% has changed: make 20270101100000''s edit by hand (%)', v_edit[1], v_edit[2];
    END IF;
    EXECUTE replace(v_def, v_edit[2], v_edit[3]);
  END LOOP;
END $$;

-- Smart Inbox: choosing where an item is saved, and events that aren't trips (ClearList V2 phase 4, P4-1 to P4-5;
-- docs/clearlist-v2/ARCHITECTURE.md A9 and A10; contract android/docs/API_CONTRACT.md §15).
--
-- NOT APPLIED to any database. Needs every inbox migration up to 20261221100000 and 20261223100000_projects. Everything
-- waits behind the flag 'destinations', seeded off.
--
-- Released apps keep the contract they have. They call inbox_state, inbox_decide, inbox_claim_apply, inbox_ack_applied and
-- inbox_undo, and file any action that is 'approved' as its kind says, on whichever of the person's devices sees it first.
-- So nothing they read changes: inbox_actions gets no column, no kind and no new code in match or payload. What a newer app
-- needs is kept beside it, and read and written only through the RPCs below:
-- - inbox_import_details: what the worker can say about an item (its type, provider, dates as printed, what shape.ts
--   suggests). The worker writes it; it files nothing.
-- - inbox_destinations: where the person chose to save an action. Ids only, never a name. inbox_choose writes it.
-- - inbox_autonomy: how much may happen by itself, for each type of item. No row is today's behaviour.
--
-- A choice never passes through 'approved' where another device could see it: inbox_choose confirms and claims in one
-- transaction, so an older app sees 'applying' (somebody else's claim, which it already leaves alone), then 'applied'.
-- inbox_claim_apply refuses to hand a chosen action to another device even when the lease has run out, because an older app
-- would file it as a new trip; a newer app takes it over with inbox_resume.
--
-- The stored action stays the one an older app can read: a concert is still trip.add_plans in inbox_actions, and becomes
-- event.create only in the answers below, with its plans' ids as the events' ids. Undo, amendments and the acknowledgement's
-- id check therefore work the same whichever app filed it.
--
-- The server can check a shared target and can't see a personal one (it is only on the person's devices): an id it doesn't
-- know is stored as unchecked and the device checks it.
--
-- Step A. Non-destructive: one flag, three tables, new functions, one trigger, three function bodies replaced
-- (inbox_claim_apply, inbox_hold_auto_file, inbox_rule_evidence_hook: same signatures, security and grants, one added
-- condition each) and one edited in place (clearlist_inbox_export). No existing row changes.

INSERT INTO public.clearlist_inbox_flags (key) VALUES ('destinations') ON CONFLICT (key) DO NOTHING;

-- ── Tables ──────────────────────────────────────────────────────────────────

-- reading: {shape: {input, result}, facts: [...]}, both in the apps' own field names (BookingShape, BookingFacts), so a
-- device can run shape again with the trips only it knows. Emptied with the import's body (below). cancel_by is
-- BookingChange's "YYYY-MM-DD[ HH:MM] Area/City"; cancel_by_zone_assumed: no zone was printed.
CREATE TABLE public.inbox_import_details (
  import_id uuid PRIMARY KEY,
  owner_id uuid NOT NULL,
  item_type text NOT NULL CONSTRAINT inbox_import_details_type_values
    CHECK (item_type IN ('travel', 'event', 'appointment', 'shopping', 'receipt', 'recipe', 'link', 'document', 'notSure')),
  subtype text CONSTRAINT inbox_import_details_subtype_format CHECK (subtype ~ '^[a-zA-Z]{1,32}$'),
  provider text CONSTRAINT inbox_import_details_provider_format CHECK (provider ~ '^[a-z0-9-]{1,40}$'),
  -- The item only says it is from the provider (a sender line anyone can write); it wasn't shared from their site.
  provider_claimed boolean NOT NULL DEFAULT false,
  cancels boolean NOT NULL DEFAULT false,
  cancel_by text CONSTRAINT inbox_import_details_cancel_by_format
    CHECK (cancel_by ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}( [0-9]{2}:[0-9]{2})? [A-Za-z0-9_+/-]{1,64}$'),
  cancel_by_zone_assumed boolean NOT NULL DEFAULT false,
  -- When the source says it was sent; null when it doesn't (the import's captured_at is then the best there is).
  sent_at timestamptz CONSTRAINT inbox_import_details_sent_at_finite CHECK (isfinite(sent_at)),
  reading jsonb NOT NULL DEFAULT '{}'::jsonb CONSTRAINT inbox_import_details_reading_shape
    CHECK (jsonb_typeof(reading) = 'object' AND octet_length(reading::text) <= 32768),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT inbox_import_details_import FOREIGN KEY (import_id, owner_id)
    REFERENCES public.inbox_imports (id, owner_id) ON DELETE CASCADE
);
CREATE INDEX inbox_import_details_owner ON public.inbox_import_details (owner_id);

-- calendar: also (or only, with no kind) the phone's calendar. shared: other people could see the target when it was
-- chosen; checked: the server knew the target and the person could write to it. device: who is filing it. released_at: the
-- choice was handed back and is asked again; the row stays, to say what was chosen before and why it didn't work.
CREATE TABLE public.inbox_destinations (
  action_id uuid PRIMARY KEY REFERENCES public.inbox_actions (id) ON DELETE CASCADE,
  import_id uuid NOT NULL,
  owner_id uuid NOT NULL,
  calendar boolean NOT NULL,
  kind text CONSTRAINT inbox_destinations_kind_values CHECK (kind IN ('list', 'group', 'project', 'trip', 'newTrip')),
  target_id uuid,
  shared boolean NOT NULL DEFAULT false,
  checked boolean NOT NULL DEFAULT false,
  device uuid NOT NULL,
  -- What the device can honestly say. iOS's editor reports saved or cancelled; Android only that the calendar was opened.
  calendar_outcome text CONSTRAINT inbox_destinations_outcome_values CHECK (calendar_outcome IN ('saved', 'cancelled', 'opened')),
  calendar_at timestamptz,
  released_at timestamptz,
  release_reason text CONSTRAINT inbox_destinations_reason_values
    CHECK (release_reason IN ('gone', 'archived', 'view_only', 'wrong_kind', 'cancelled', 'failed')),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT inbox_destinations_somewhere CHECK (calendar OR kind IS NOT NULL),
  CONSTRAINT inbox_destinations_target CHECK ((target_id IS NULL) = (kind IS NULL OR kind = 'newTrip')),
  CONSTRAINT inbox_destinations_outcome CHECK ((calendar_outcome IS NULL) = (calendar_at IS NULL) AND (calendar OR calendar_outcome IS NULL)),
  CONSTRAINT inbox_destinations_released CHECK ((released_at IS NULL) = (release_reason IS NULL)),
  CONSTRAINT inbox_destinations_import FOREIGN KEY (import_id, owner_id)
    REFERENCES public.inbox_imports (id, owner_id) ON DELETE CASCADE
);
CREATE INDEX inbox_destinations_import_owner ON public.inbox_destinations (import_id, owner_id);

-- ask: always ask. suggest: offer it, one tap accepts. auto: file by itself where every existing gate already allows it.
-- Only the types the policy can file at all may be 'auto'. A setting, like inbox_settings: "Delete Smart Inbox data" keeps
-- it, account deletion takes it.
CREATE TABLE public.inbox_autonomy (
  owner_id uuid NOT NULL REFERENCES auth.users (id) ON DELETE CASCADE,
  item_type text NOT NULL CONSTRAINT inbox_autonomy_type_values
    CHECK (item_type IN ('travel', 'event', 'appointment', 'shopping', 'receipt', 'recipe', 'link', 'document', 'notSure')),
  level text NOT NULL CONSTRAINT inbox_autonomy_level_values CHECK (level IN ('ask', 'suggest', 'auto')),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (owner_id, item_type),
  CONSTRAINT inbox_autonomy_auto CHECK (level <> 'auto' OR item_type IN ('travel', 'receipt', 'recipe'))
);

-- As 20261218110300: take back Supabase's default grants, then the service role only. Clients go through the RPCs.
DO $$ DECLARE tab text; BEGIN
  FOREACH tab IN ARRAY ARRAY['inbox_import_details', 'inbox_destinations', 'inbox_autonomy'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', tab);
    EXECUTE format('REVOKE ALL ON TABLE public.%I FROM PUBLIC, anon, authenticated, service_role', tab);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO service_role', tab);
    EXECUTE format('CREATE POLICY "clearlist: active account" ON public.%I AS RESTRICTIVE FOR ALL TO authenticated '
      'USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()))', tab);
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE ON public.%I FOR EACH ROW EXECUTE FUNCTION public.set_updated_at()', tab || '_updated_at', tab);
  END LOOP;
END $$;

-- ── Helpers (internal: no app may EXECUTE them) ───────────────────────────────────

-- Whether p_user may save to p_id as a p_kind now: {state, shared}. 'unknown': the server has no such list, so it is on the
-- person's devices only, or was never a list; the device checks it. 'gone': deleted, or not theirs (any more): one answer
-- for both, so it says nothing about anybody else's list. is_archived is the owner's own view of a list, so it only stops
-- the owner; a member's device knows what it has archived.
CREATE FUNCTION public.clearlist_inbox_target(p_user uuid, p_kind text, p_id uuid)
RETURNS jsonb
LANGUAGE plpgsql STABLE SET search_path = '' AS $$
DECLARE
  v_list public.grocery_lists%ROWTYPE;
  v_group public.grocery_lists%ROWTYPE;
  v_role text;
  v_state text := 'ok';
BEGIN
  SELECT * INTO v_list FROM public.grocery_lists l WHERE l.id = p_id;
  IF NOT FOUND THEN
    RETURN jsonb_build_object('state', 'unknown', 'shared', false);
  END IF;
  SELECT * INTO v_group FROM public.grocery_lists g WHERE g.id = v_list.group_id;
  v_role := public.clearlist_list_role(p_id, p_user);
  IF v_role IS NULL OR v_list.deleted_at IS NOT NULL THEN
    v_state := 'gone';
  ELSIF v_role NOT IN ('owner', 'editor') THEN
    v_state := 'view_only';
  ELSIF v_list.parent_list_id IS NOT NULL
     OR p_kind <> (CASE v_list.layout WHEN 'group' THEN 'group' WHEN 'project' THEN 'project' WHEN 'itinerary' THEN 'trip' ELSE 'list' END) THEN
    v_state := 'wrong_kind';
  ELSIF (v_list.is_archived AND v_list.user_id = p_user) OR (v_group.is_archived AND v_group.user_id = p_user) THEN
    v_state := 'archived';
  END IF;
  RETURN jsonb_build_object('state', v_state, 'shared', v_state <> 'gone' AND (v_list.user_id <> p_user
    OR EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id IN (v_list.id, v_list.group_id) AND s.user_id <> p_user)));
END;
$$;

-- The types an action could be, from its kind and its plans: what a level is looked up by before the worker has said more.
CREATE FUNCTION public.clearlist_inbox_action_types(p_kind text, p_payload jsonb)
RETURNS text[]
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT CASE
    WHEN p_kind LIKE 'trip.%' THEN CASE
      WHEN jsonb_path_exists(p_payload, '$.plans[*].kind ? (@ == "flight" || @ == "hotel" || @ == "train")') THEN ARRAY['travel']
      WHEN p_kind = 'trip.add_plans' THEN ARRAY['event', 'appointment'] ELSE ARRAY['travel', 'event', 'appointment'] END
    WHEN p_kind IN ('receipt.create', 'receipt.refund', 'expense.create', 'bill.draft_split') THEN ARRAY['receipt']
    WHEN p_kind = 'recipe.create' THEN ARRAY['recipe']
    WHEN p_kind = 'list.add_items' THEN ARRAY['shopping']
    ELSE ARRAY['link'] END;
$$;

-- trip.add_plans as event.create: {new_ids: {events}, events}, each event a plan, under the plan's id.
CREATE FUNCTION public.clearlist_inbox_as_event(p_payload jsonb)
RETURNS jsonb
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT jsonb_build_object('new_ids', jsonb_build_object('events', p_payload #> '{new_ids,plans}'), 'events', p_payload -> 'plans');
$$;

-- An action for an app that knows destinations: what inbox_state shows, and beside it
-- - apply: {kind, payload} to file. Until the person has chosen it is the suggestion: event.create for a short item, also
--   when shape.ts asks which trip it belongs to and an event is the answer if none;
-- - destination: what they chose, or null; asked_again: the choice that was handed back, and why;
-- - undo: null until a choice is filed; records: ClearList can remove what it added; calendar_stays: an entry may be in
--   the phone's calendar, which ClearList can't remove.
CREATE FUNCTION public.clearlist_inbox_action_v2(p_action uuid)
RETURNS jsonb
LANGUAGE sql STABLE SET search_path = '' AS $$
  SELECT public.inbox_action_json(a.id) || jsonb_build_object(
    'apply', CASE WHEN a.kind = 'trip.add_plans' AND CASE
        WHEN c.live THEN d.kind IS NULL OR d.kind NOT IN ('trip', 'newTrip')
        ELSE a.state = 'proposed' AND CASE t.reading #>> '{shape,result,decision}' WHEN 'ask'
          THEN jsonb_path_query_first(t.reading, '$.shape.result.choices[*] ? (@.kind != "joinTrip")') ->> 'kind'
          ELSE t.reading #>> '{shape,result,decision}' END = 'event' END
      THEN jsonb_build_object('kind', 'event.create', 'payload', public.clearlist_inbox_as_event(a.payload))
      ELSE jsonb_build_object('kind', a.kind, 'payload', a.payload) END,
    'destination', CASE WHEN c.live THEN jsonb_build_object('calendar', d.calendar, 'kind', d.kind, 'id', d.target_id,
      'shared', d.shared, 'checked', d.checked, 'calendar_outcome', d.calendar_outcome, 'calendar_at', d.calendar_at) END,
    'asked_again', CASE WHEN NOT c.live AND a.state = 'proposed' THEN jsonb_build_object('calendar', d.calendar, 'kind', d.kind, 'id', d.target_id,
      'reason', d.release_reason, 'at', d.released_at) END,
    'undo', CASE WHEN c.live AND a.state IN ('applied', 'undone') THEN jsonb_build_object(
      'records', COALESCE(a.applied_ids, '{}'::jsonb) <> '{}'::jsonb,
      'calendar_stays', d.calendar AND d.calendar_outcome IS DISTINCT FROM 'cancelled') END)
  FROM public.inbox_actions a
  LEFT JOIN public.inbox_destinations d ON d.action_id = a.id
  LEFT JOIN public.inbox_import_details t ON t.import_id = a.import_id
  CROSS JOIN LATERAL (SELECT CASE WHEN d.action_id IS NOT NULL THEN d.released_at IS NULL END AS live) c
  WHERE a.id = p_action;
$$;

-- What the last confirmation the person filed for a booking said, for the booking import p_import is about; null when it
-- is about none, or nothing about it is filed. The plans come from reconciliation's snapshot, so bookings filed before this
-- migration have them too; the reference from the action that first filed it (a snapshot never holds one); the cancel-by
-- date from the latest filed confirmation that stated one. In BookingFacts' field names.
CREATE FUNCTION public.clearlist_inbox_last_said(p_owner uuid, p_import uuid)
RETURNS jsonb
LANGUAGE sql STABLE SET search_path = '' AS $$
  WITH filed AS (
    SELECT v.version, v.import_id, v.action_id, v.snapshot, t.cancel_by, t.sent_at, i.captured_at, i.created_at
    FROM public.inbox_entity_versions own
    JOIN public.inbox_entity_versions v ON v.entity_id = own.entity_id AND v.owner_id = own.owner_id AND v.snapshot ->> 'kind' = 'booking'
    JOIN public.inbox_actions a ON a.id = v.action_id AND a.state = 'applied'
    JOIN public.inbox_imports i ON i.id = v.import_id
    LEFT JOIN public.inbox_import_details t ON t.import_id = v.import_id
    WHERE own.import_id = p_import AND own.owner_id = p_owner)
  SELECT jsonb_build_object(
    'entity', e.id, 'import_id', f.import_id, 'action_id', f.action_id, 'origin_action', e.origin_action,
    'sent_at', f.sent_at, 'captured_at', COALESCE(f.captured_at, f.created_at),
    'plans', (SELECT COALESCE(jsonb_agg(jsonb_build_object('plan', l.leg -> 'plan', 'cancelled', COALESCE((l.leg ->> 'cancelled')::boolean, false),
        'said', jsonb_strip_nulls(jsonb_build_object(
          'type', CASE WHEN l.leg ->> 'kind' IN ('flight', 'hotel', 'train') THEN l.leg ->> 'kind' ELSE 'other' END,
          'reference', (SELECT o.payload #> ARRAY['plans', (n.i - 1)::text, 'reference']
                        FROM public.inbox_actions o CROSS JOIN LATERAL jsonb_array_elements_text(o.payload #> '{new_ids,plans}') WITH ORDINALITY n(id, i)
                        WHERE o.id = e.origin_action AND o.owner_id = p_owner AND lower(n.id) = l.leg ->> 'plan'),
          'number', l.leg -> 'number', 'title', l.leg -> 'title', 'place', l.leg -> 'place',
          'startDate', COALESCE(l.leg ->> 'start_date', left(l.leg ->> 'starts_at', 10)), 'startTime', substr(l.leg ->> 'starts_at', 12, 5),
          'endDate', COALESCE(l.leg ->> 'end_date', left(l.leg ->> 'ends_at', 10)), 'endTime', substr(l.leg ->> 'ends_at', 12, 5),
          'costMinor', CASE WHEN l.n = 1 THEN f.snapshot #> '{price,amount_minor}' END,
          'currency', CASE WHEN l.n = 1 THEN f.snapshot #> '{price,currency}' END,
          'cancelBy', (SELECT c.cancel_by FROM filed c WHERE c.cancel_by IS NOT NULL ORDER BY c.version DESC LIMIT 1)))) ORDER BY l.n), '[]'::jsonb)
      FROM jsonb_array_elements(f.snapshot -> 'legs') WITH ORDINALITY l(leg, n)))
  FROM (SELECT * FROM filed ORDER BY version DESC LIMIT 1) f
  JOIN public.inbox_entity_versions own ON own.import_id = p_import
  JOIN public.inbox_entities e ON e.id = own.entity_id;
$$;

-- An import for an app that knows destinations: what inbox_state shows, the worker's details, and the booking it is about.
CREATE FUNCTION public.clearlist_inbox_import_v2(p_import uuid)
RETURNS jsonb
LANGUAGE sql STABLE SET search_path = '' AS $$
  SELECT public.inbox_import_json(i.id) || jsonb_build_object(
    'details', (SELECT jsonb_build_object('type', t.item_type, 'subtype', t.subtype, 'provider', t.provider,
                  'provider_claimed', t.provider_claimed, 'cancels', t.cancels, 'cancel_by', t.cancel_by,
                  'cancel_by_zone_assumed', t.cancel_by_zone_assumed, 'sent_at', t.sent_at,
                  'shape', t.reading -> 'shape', 'facts', COALESCE(t.reading -> 'facts', '[]'::jsonb))
                FROM public.inbox_import_details t WHERE t.import_id = i.id),
    'booking', public.clearlist_inbox_last_said(i.owner_id, i.id))
  FROM public.inbox_imports i WHERE i.id = p_import;
$$;

-- What the writers below answer: {action, import, unresolved}, as inbox_decide does, in the shapes above.
CREATE FUNCTION public.clearlist_inbox_answer_v2(p_action uuid)
RETURNS json
LANGUAGE sql STABLE SET search_path = '' AS $$
  SELECT json_build_object('action', public.clearlist_inbox_action_v2(a.id), 'import', public.clearlist_inbox_import_v2(a.import_id),
    'unresolved', public.inbox_unresolved(a.owner_id))
  FROM public.inbox_actions a WHERE a.id = p_action;
$$;

-- Hands a chosen action back to be asked again: proposed, the claim cleared, the choice kept with why.
CREATE FUNCTION public.clearlist_inbox_ask_again(p_action uuid, p_reason text)
RETURNS void
LANGUAGE plpgsql VOLATILE SET search_path = '' AS $$
DECLARE
  v_action public.inbox_actions%ROWTYPE;
BEGIN
  UPDATE public.inbox_destinations d SET released_at = now(), release_reason = p_reason WHERE d.action_id = p_action;
  UPDATE public.inbox_actions a SET state = 'proposed', claim_device = NULL, claim_until = NULL, version = a.version + 1
  WHERE a.id = p_action RETURNING * INTO v_action;
  PERFORM public.inbox_record_event(v_action.owner_id, v_action.import_id, 'device', 'action.asked_again',
    jsonb_build_object('action_id', v_action.id, 'version', v_action.version, 'reason', p_reason));
  PERFORM public.inbox_refresh_import(v_action.import_id);
END;
$$;

DO $$ DECLARE fn text; BEGIN
  FOREACH fn IN ARRAY ARRAY['clearlist_inbox_target(uuid, text, uuid)', 'clearlist_inbox_action_types(text, jsonb)',
    'clearlist_inbox_as_event(jsonb)', 'clearlist_inbox_action_v2(uuid)', 'clearlist_inbox_last_said(uuid, uuid)',
    'clearlist_inbox_import_v2(uuid)', 'clearlist_inbox_answer_v2(uuid)', 'clearlist_inbox_ask_again(uuid, text)'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%s FROM PUBLIC, anon, authenticated, service_role', fn);
  END LOOP;
END $$;
-- The auto-filing gate runs as whoever writes the action, the service role included, and calls these two.
GRANT EXECUTE ON FUNCTION public.clearlist_inbox_target(uuid, text, uuid), public.clearlist_inbox_action_types(text, jsonb) TO service_role;

-- ── What the newer apps call (EXECUTE to authenticated only) ─────────────────
--
-- Refusals are the device RPCs' (20261218100200), and three more hints an older app never sees:
-- - 'unavailable' (P0001): the flag 'destinations' is off for this person;
-- - 'destination_unavailable' (P0001): the target can't be saved to now; DETAIL {"reason": gone | archived | view_only |
--   wrong_kind}. Nothing changed: the item waits where it was, so ask again;
-- - 'not_chosen' (P0001): the action has no choice being filed; use the older call.

-- inbox_state with each import's details and booking and each action's destination, for an app that reads contract
-- p_contract. The answer's 'v' is the contract it is written in, never above the app's: an app sends the highest it reads.
CREATE FUNCTION public.inbox_state_v2(p_since text DEFAULT NULL, p_limit integer DEFAULT 100, p_contract integer DEFAULT 2)
RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_page jsonb := public.inbox_state(p_since, p_limit)::jsonb;
BEGIN
  IF p_contract IS NULL OR p_contract < 2 THEN
    RAISE EXCEPTION 'Invalid inbox state request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  RETURN v_page || jsonb_build_object('v', 2, 'destinations', public.inbox_flag_on('destinations', auth.uid()),
    'imports', (SELECT COALESCE(jsonb_agg(public.clearlist_inbox_import_v2((x.r ->> 'id')::uuid) ORDER BY x.n), '[]'::jsonb)
                FROM jsonb_array_elements(v_page -> 'imports') WITH ORDINALITY x(r, n)),
    'actions', (SELECT COALESCE(jsonb_agg(public.clearlist_inbox_action_v2((x.r ->> 'id')::uuid) ORDER BY x.n), '[]'::jsonb)
                FROM jsonb_array_elements(v_page -> 'actions') WITH ORDINALITY x(r, n)));
END;
$$;

-- The person saves action p_action, read at p_version, to p_destination {calendar, kind, id}, from device p_device, which
-- then files answer.action.apply there. In one transaction: the target is checked, the choice stored, the action confirmed
-- (or corrected with p_payload: the action's own kind, or event.create's) and claimed for the device for 24 hours.
-- calendar is only for trip.add_plans, the one kind with a date to come; newTrip likewise. The same call again from the
-- same device (a double tap, a lost answer) changes nothing and answers the action as it stands.
CREATE FUNCTION public.inbox_choose(p_action uuid, p_version integer, p_device uuid, p_destination jsonb, p_payload jsonb DEFAULT NULL)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_action public.inbox_actions%ROWTYPE;
  v_was public.inbox_destinations%ROWTYPE;
  v_calendar boolean;
  v_kind text;
  v_id uuid;
  v_target jsonb := '{"state": "ok", "shared": false}';
  v_payload jsonb := p_payload;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_version IS NULL OR p_device IS NULL OR jsonb_typeof(p_destination) IS DISTINCT FROM 'object'
     OR p_destination - ARRAY['calendar', 'kind', 'id'] <> '{}'::jsonb
     OR jsonb_typeof(p_destination -> 'calendar') IS DISTINCT FROM 'boolean'
     OR COALESCE(jsonb_typeof(p_destination -> 'kind'), 'null') NOT IN ('string', 'null')
     OR COALESCE(p_destination ->> 'kind', 'list') NOT IN ('list', 'group', 'project', 'trip', 'newTrip')
     OR (p_destination ->> 'id' IS NOT NULL AND NOT public.inbox_payload_value_ok('uuid', p_destination -> 'id'))
     OR (p_destination ->> 'id' IS NULL) <> COALESCE(p_destination ->> 'kind' = 'newTrip', true)
     OR (p_destination ->> 'kind' IS NULL AND NOT (p_destination ->> 'calendar')::boolean) THEN
    RAISE EXCEPTION 'Invalid inbox destination' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_calendar := (p_destination ->> 'calendar')::boolean;
  v_kind := p_destination ->> 'kind';
  v_id := (p_destination ->> 'id')::uuid;

  v_action := public.inbox_lock_action(p_action, v_uid);
  SELECT * INTO v_was FROM public.inbox_destinations d WHERE d.action_id = p_action;
  IF v_was.released_at IS NULL AND v_was.device = p_device AND v_action.version > p_version AND v_action.state IN ('applying', 'applied')
     AND (v_was.calendar, v_was.kind, v_was.target_id) IS NOT DISTINCT FROM (v_calendar, v_kind, v_id) THEN
    RETURN public.clearlist_inbox_answer_v2(p_action);
  END IF;
  IF NOT public.inbox_flag_on('destinations', v_uid) THEN
    RAISE EXCEPTION 'Choosing a destination is not available' USING ERRCODE = 'P0001', HINT = 'unavailable';
  END IF;
  IF v_action.version <> p_version THEN
    RAISE EXCEPTION 'The inbox action has changed' USING ERRCODE = 'P0001', HINT = 'stale_version',
      DETAIL = json_build_object('version', v_action.version, 'state', v_action.state)::text;
  END IF;
  -- An update, a cancellation or a refund goes where the booking or receipt already is; a split goes to its bill.
  IF v_action.kind IN ('trip.update_plans', 'trip.cancel_plans', 'receipt.refund', 'bill.draft_split')
     OR (v_action.kind <> 'trip.add_plans' AND (v_calendar OR v_kind = 'newTrip')) THEN
    RAISE EXCEPTION 'Invalid inbox destination' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF v_id IS NOT NULL THEN
    v_target := public.clearlist_inbox_target(v_uid, v_kind, v_id);
    IF v_target ->> 'state' NOT IN ('ok', 'unknown') THEN
      RAISE EXCEPTION 'The destination can''t be saved to' USING ERRCODE = 'P0001', HINT = 'destination_unavailable',
        DETAIL = json_build_object('reason', v_target ->> 'state')::text;
    END IF;
  END IF;

  -- event.create's payload back to the stored kind: the events are its plans, and the trip it proposed is kept unused.
  IF v_action.kind = 'trip.add_plans' AND v_payload ? 'events' THEN
    IF v_payload - ARRAY['new_ids', 'events'] <> '{}'::jsonb OR jsonb_typeof(v_payload -> 'new_ids') IS DISTINCT FROM 'object'
       OR (v_payload -> 'new_ids') - 'events' <> '{}'::jsonb THEN
      RAISE EXCEPTION 'Invalid inbox action payload' USING ERRCODE = '22023', HINT = 'invalid_payload', DETAIL = 'Unknown field in event.create.';
    END IF;
    v_payload := (v_action.payload - 'plans') || jsonb_build_object('plans', v_payload -> 'events',
      'new_ids', (v_action.payload -> 'new_ids') || jsonb_build_object('plans', v_payload #> '{new_ids,events}'));
  END IF;

  -- Before the action moves, so the rules' evidence hook sees a choice and leaves it to the device.
  INSERT INTO public.inbox_destinations AS d (action_id, import_id, owner_id, calendar, kind, target_id, shared, checked, device)
  VALUES (p_action, v_action.import_id, v_uid, v_calendar, v_kind, v_id, (v_target ->> 'shared')::boolean,
    v_id IS NOT NULL AND v_target ->> 'state' = 'ok', p_device)
  ON CONFLICT (action_id) DO UPDATE SET calendar = excluded.calendar, kind = excluded.kind, target_id = excluded.target_id,
    shared = excluded.shared, checked = excluded.checked, device = excluded.device, calendar_outcome = NULL, calendar_at = NULL,
    released_at = NULL, release_reason = NULL;
  IF v_payload IS NOT NULL THEN
    PERFORM public.inbox_decide(p_action, 'correct', v_payload, p_version);
  ELSIF v_action.state <> 'approved' THEN
    PERFORM public.inbox_decide(p_action, 'confirm', NULL, p_version);
  END IF;
  PERFORM public.inbox_claim_apply(p_action, p_device);
  PERFORM public.inbox_record_event(v_uid, v_action.import_id, 'user', 'action.destination', jsonb_build_object('action_id', p_action,
    'device', p_device, 'kind', CASE WHEN v_kind = 'newTrip' THEN 'new_trip' ELSE COALESCE(v_kind, 'calendar') END));
  RETURN public.clearlist_inbox_answer_v2(p_action);
END;
$$;

-- Device p_device takes over a chosen action whose filing never finished, or renews its own lease: inbox_claim_apply for a
-- choice. The target is checked again: when it can't be saved to any more, the action goes back to be asked again (state
-- 'proposed', asked_again set) and that is the answer, not a refusal. As with any reclaim, the device looks for the records
-- by id before it adds anything: the first device may have filed them without saying so.
CREATE FUNCTION public.inbox_resume(p_action uuid, p_device uuid)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_action public.inbox_actions%ROWTYPE;
  v_chosen public.inbox_destinations%ROWTYPE;
  v_state text := 'ok';
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_device IS NULL THEN
    RAISE EXCEPTION 'Invalid inbox claim' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_action := public.inbox_lock_action(p_action, v_uid);
  SELECT * INTO v_chosen FROM public.inbox_destinations d WHERE d.action_id = p_action AND d.released_at IS NULL;
  IF v_chosen.action_id IS NULL OR v_action.state <> 'applying' THEN
    RAISE EXCEPTION 'The inbox action has no choice being filed' USING ERRCODE = 'P0001', HINT = 'not_chosen',
      DETAIL = json_build_object('state', v_action.state)::text;
  END IF;
  IF v_action.claim_device <> p_device AND v_action.claim_until > now() THEN
    RAISE EXCEPTION 'Another device is applying the inbox action' USING ERRCODE = 'P0001', HINT = 'claimed',
      DETAIL = json_build_object('claim_device', v_action.claim_device, 'claim_until', v_action.claim_until)::text;
  END IF;
  IF v_chosen.target_id IS NOT NULL THEN
    v_state := public.clearlist_inbox_target(v_uid, v_chosen.kind, v_chosen.target_id) ->> 'state';
  END IF;
  IF v_state NOT IN ('ok', 'unknown') THEN
    PERFORM public.clearlist_inbox_ask_again(p_action, v_state);
  ELSE
    UPDATE public.inbox_actions a SET claim_device = p_device, claim_until = now() + interval '24 hours',
      version = a.version + CASE WHEN a.claim_device = p_device THEN 0 ELSE 1 END
    WHERE a.id = p_action;
    IF v_action.claim_device <> p_device THEN
      UPDATE public.inbox_destinations d SET device = p_device WHERE d.action_id = p_action;
      PERFORM public.inbox_record_event(v_uid, v_action.import_id, 'device', 'action.reclaimed',
        jsonb_build_object('action_id', p_action, 'version', v_action.version + 1, 'device', p_device));
    END IF;
  END IF;
  RETURN public.clearlist_inbox_answer_v2(p_action);
END;
$$;

-- The device filing p_action couldn't (p_reason: the target is 'gone', 'archived', 'view_only' or the 'wrong_kind' on this
-- device, the person 'cancelled', or it 'failed'): the action goes back to be asked again, with nothing filed. Only the
-- lease's holder, or any device once the lease has run out. Handing back what is already back changes nothing.
CREATE FUNCTION public.inbox_release(p_action uuid, p_device uuid, p_reason text)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_action public.inbox_actions%ROWTYPE;
  v_chosen public.inbox_destinations%ROWTYPE;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_device IS NULL OR p_reason IS NULL OR p_reason NOT IN ('gone', 'archived', 'view_only', 'wrong_kind', 'cancelled', 'failed') THEN
    RAISE EXCEPTION 'Invalid inbox release' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_action := public.inbox_lock_action(p_action, v_uid);
  SELECT * INTO v_chosen FROM public.inbox_destinations d WHERE d.action_id = p_action;
  IF v_chosen.released_at IS NOT NULL AND v_action.state = 'proposed' THEN
    RETURN public.clearlist_inbox_answer_v2(p_action);
  END IF;
  IF v_chosen.action_id IS NULL OR v_chosen.released_at IS NOT NULL OR v_action.state <> 'applying' THEN
    RAISE EXCEPTION 'The inbox action has no choice being filed' USING ERRCODE = 'P0001', HINT = 'not_chosen',
      DETAIL = json_build_object('state', v_action.state)::text;
  END IF;
  IF v_action.claim_device <> p_device AND v_action.claim_until > now() THEN
    RAISE EXCEPTION 'Another device is applying the inbox action' USING ERRCODE = 'P0001', HINT = 'claimed',
      DETAIL = json_build_object('claim_device', v_action.claim_device, 'claim_until', v_action.claim_until)::text;
  END IF;
  PERFORM public.clearlist_inbox_ask_again(p_action, p_reason);
  RETURN public.clearlist_inbox_answer_v2(p_action);
END;
$$;

-- Device p_device filed p_action where the person chose: inbox_ack_applied for a choice, with p_calendar when the calendar
-- was part of it: 'saved' or 'cancelled' as the editor reported, 'opened' when all it knows is that the calendar opened.
-- - Calendar alone and 'cancelled': nothing was saved, so the action is asked again, not filed. With a list too, it is filed.
-- - Late is fine. The outcome can follow the records in a second call, and only ever becomes surer (cancelled, opened,
--   saved). If the choice had been handed back meanwhile and nothing decided since, the device that filed it is believed.
-- - A trip id is refused unless they chose a new trip: a choice never makes one on the side.
CREATE FUNCTION public.inbox_ack_choice(p_action uuid, p_device uuid, p_applied jsonb DEFAULT NULL, p_calendar text DEFAULT NULL)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_action public.inbox_actions%ROWTYPE;
  v_chosen public.inbox_destinations%ROWTYPE;
  v_rank CONSTANT text[] := ARRAY['cancelled', 'opened', 'saved'];
  v_before text;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  v_action := public.inbox_lock_action(p_action, v_uid);
  v_before := v_action.state;
  SELECT * INTO v_chosen FROM public.inbox_destinations d WHERE d.action_id = p_action;
  IF v_chosen.action_id IS NULL THEN
    RAISE EXCEPTION 'The inbox action has no choice being filed' USING ERRCODE = 'P0001', HINT = 'not_chosen',
      DETAIL = json_build_object('state', v_action.state)::text;
  END IF;
  IF p_device IS NULL OR (p_calendar IS NOT NULL AND (NOT v_chosen.calendar OR NOT p_calendar = ANY (v_rank)))
     OR (p_applied IS NOT NULL AND jsonb_typeof(p_applied) <> 'object')
     OR (v_chosen.kind IS NULL AND COALESCE(p_applied, '{}'::jsonb) <> '{}'::jsonb)
     OR (v_chosen.kind IS DISTINCT FROM 'newTrip' AND EXISTS (
           SELECT 1 FROM jsonb_each(COALESCE(p_applied, '{}'::jsonb)) r WHERE lower(r.key) = lower(v_action.payload #>> '{new_ids,trip}')))
     OR (v_chosen.kind IS NULL AND p_calendar IS NULL AND v_action.state = 'applying') THEN
    RAISE EXCEPTION 'Invalid inbox acknowledgement' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;

  IF v_chosen.released_at IS NOT NULL THEN
    IF v_action.state <> 'proposed' OR v_chosen.device <> p_device
       OR (COALESCE(p_applied, '{}'::jsonb) = '{}'::jsonb AND COALESCE(p_calendar, 'cancelled') = 'cancelled') THEN
      RAISE EXCEPTION 'The inbox action isn''t being applied' USING ERRCODE = 'P0001', HINT = 'invalid_state',
        DETAIL = json_build_object('state', v_action.state)::text;
    END IF;
    UPDATE public.inbox_destinations d SET released_at = NULL, release_reason = NULL WHERE d.action_id = p_action;
    UPDATE public.inbox_actions a SET state = 'applying', claim_device = p_device, claim_until = now() WHERE a.id = p_action
    RETURNING * INTO v_action;
  END IF;

  IF v_chosen.kind IS NULL AND p_calendar = 'cancelled' AND v_action.state = 'applying' AND v_action.claim_device = p_device THEN
    PERFORM public.clearlist_inbox_ask_again(p_action, 'cancelled');
    RETURN public.clearlist_inbox_answer_v2(p_action);
  END IF;
  PERFORM public.inbox_ack_applied(p_action, p_device, p_applied);
  UPDATE public.inbox_destinations d SET calendar_outcome = p_calendar, calendar_at = now()
  WHERE d.action_id = p_action AND d.device = p_device
    AND array_position(v_rank, p_calendar) > COALESCE(array_position(v_rank, d.calendar_outcome), 0);
  IF FOUND AND v_before IN ('applied', 'undone') THEN
    -- Nothing an older app reads has changed; this only puts the row in the next page of the other devices' state.
    UPDATE public.inbox_actions a SET version = a.version WHERE a.id = p_action;
  END IF;
  RETURN public.clearlist_inbox_answer_v2(p_action);
END;
$$;

-- The person's level for every type: [{type, level, can_file}]. level null: not set, today's behaviour. can_file: 'auto' may
-- be chosen for it; whether anything then files by itself is still up to inbox_settings.auto_file and every other gate.
CREATE FUNCTION public.inbox_autonomy()
RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  RETURN (SELECT json_agg(json_build_object('type', t.type, 'level', a.level, 'can_file', t.type IN ('travel', 'receipt', 'recipe')) ORDER BY t.n)
          FROM unnest(ARRAY['travel', 'event', 'appointment', 'shopping', 'receipt', 'recipe', 'link', 'document', 'notSure'])
            WITH ORDINALITY t(type, n)
          LEFT JOIN public.inbox_autonomy a ON a.owner_id = v_uid AND a.item_type = t.type);
END;
$$;

-- Sets the level for one type (null: back to today's behaviour); answers as inbox_autonomy.
CREATE FUNCTION public.inbox_set_autonomy(p_type text, p_level text)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_type IS NULL OR p_type NOT IN ('travel', 'event', 'appointment', 'shopping', 'receipt', 'recipe', 'link', 'document', 'notSure')
     OR p_level NOT IN ('ask', 'suggest', 'auto') OR (p_level = 'auto' AND p_type NOT IN ('travel', 'receipt', 'recipe')) THEN
    RAISE EXCEPTION 'Invalid autonomy level' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF p_level IS NULL THEN
    DELETE FROM public.inbox_autonomy a WHERE a.owner_id = v_uid AND a.item_type = p_type;
  ELSE
    INSERT INTO public.inbox_autonomy AS a (owner_id, item_type, level) VALUES (v_uid, p_type, p_level)
    ON CONFLICT (owner_id, item_type) DO UPDATE SET level = excluded.level WHERE a.level <> excluded.level;
  END IF;
  RETURN public.inbox_autonomy();
END;
$$;

DO $$ DECLARE fn text; BEGIN
  FOREACH fn IN ARRAY ARRAY['inbox_state_v2(text, integer, integer)', 'inbox_choose(uuid, integer, uuid, jsonb, jsonb)',
    'inbox_resume(uuid, uuid)', 'inbox_release(uuid, uuid, text)', 'inbox_ack_choice(uuid, uuid, jsonb, text)',
    'inbox_autonomy()', 'inbox_set_autonomy(text, text)'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%s FROM PUBLIC, anon, service_role', fn);
    EXECUTE format('GRANT EXECUTE ON FUNCTION public.%s TO authenticated', fn);
  END LOOP;
END $$;

-- ── What the worker calls (service role) ────────────────────────────────────

-- The trips the server can see for leased job p_job's owner, for shape.ts: shared ones they can add to, with their days (in
-- the trip's own zone, else UTC) and places. A personal trip is only on the person's devices; the app runs shape again there.
CREATE FUNCTION public.inbox_worker_trips(p_job uuid, p_token uuid)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_job public.inbox_jobs%ROWTYPE;
  v_owner uuid;
BEGIN
  v_job := public.clearlist_inbox_leased(p_job, p_token);
  SELECT i.owner_id INTO v_owner FROM public.inbox_imports i WHERE i.id = v_job.import_id;
  RETURN (
    SELECT COALESCE(jsonb_agg(jsonb_build_object('id', t.id, 'start', to_char(t.event_at AT TIME ZONE t.zone, 'YYYY-MM-DD'),
        'end', to_char(COALESCE(t.event_end_at, t.event_at) AT TIME ZONE t.zone, 'YYYY-MM-DD'),
        'places', (SELECT COALESCE(jsonb_agg(p.name), '[]'::jsonb) FROM (
          SELECT t.event_place AS name WHERE t.event_place IS NOT NULL
          UNION ALL (SELECT s.name FROM public.grocery_lists s WHERE s.parent_list_id = t.id AND s.deleted_at IS NULL ORDER BY s.name LIMIT 20)) p))
      ORDER BY t.event_at, t.id), '[]'::jsonb)
    FROM (SELECT g.*, CASE WHEN public.clearlist_inbox_zone_ok(g.place_tz) THEN g.place_tz ELSE 'UTC' END AS zone
          FROM public.grocery_lists g
          JOIN public.list_shares me ON me.list_id = g.id AND me.user_id = v_owner
          WHERE g.layout = 'itinerary' AND g.parent_list_id IS NULL AND g.event_at IS NOT NULL
            AND EXISTS (SELECT 1 FROM public.list_shares o WHERE o.list_id = g.id AND o.user_id <> v_owner)
            AND public.clearlist_inbox_target(v_owner, 'trip', g.id) ->> 'state' = 'ok'
          ORDER BY g.event_at DESC, g.id LIMIT 50) t);
END;
$$;

-- What the worker read about leased job p_job's import, replacing what an earlier attempt wrote. p_details: {type, subtype,
-- provider, provider_claimed, cancels, cancel_by, cancel_by_zone_assumed, sent_at, reading}.
CREATE FUNCTION public.inbox_worker_details(p_job uuid, p_token uuid, p_details jsonb)
RETURNS void
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_job public.inbox_jobs%ROWTYPE;
BEGIN
  v_job := public.clearlist_inbox_leased(p_job, p_token);
  INSERT INTO public.inbox_import_details AS t (import_id, owner_id, item_type, subtype, provider, provider_claimed, cancels, cancel_by,
    cancel_by_zone_assumed, sent_at, reading)
  SELECT i.id, i.owner_id, p_details ->> 'type', p_details ->> 'subtype', p_details ->> 'provider',
    COALESCE((p_details ->> 'provider_claimed')::boolean, false), COALESCE((p_details ->> 'cancels')::boolean, false),
    p_details ->> 'cancel_by', COALESCE((p_details ->> 'cancel_by_zone_assumed')::boolean, false),
    (p_details ->> 'sent_at')::timestamptz, COALESCE(p_details -> 'reading', '{}'::jsonb)
  FROM public.inbox_imports i WHERE i.id = v_job.import_id
  ON CONFLICT (import_id) DO UPDATE SET item_type = excluded.item_type, subtype = excluded.subtype, provider = excluded.provider,
    provider_claimed = excluded.provider_claimed, cancels = excluded.cancels, cancel_by = excluded.cancel_by,
    cancel_by_zone_assumed = excluded.cancel_by_zone_assumed, sent_at = excluded.sent_at, reading = excluded.reading;
END;
$$;

REVOKE ALL ON FUNCTION public.inbox_worker_trips(uuid, uuid), public.inbox_worker_details(uuid, uuid, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_worker_trips(uuid, uuid), public.inbox_worker_details(uuid, uuid, jsonb) TO service_role;

-- ── The older functions, one condition each ─────────────────────────────────

-- 20261218100200's claim. Added: an action whose destination was chosen is never handed to another device here, lease or no
-- lease. The caller may be an older app, which would file it as its kind says (a new trip) and not where the person chose.
-- To that app it is the refusal it already handles: another device is applying it.
CREATE OR REPLACE FUNCTION public.inbox_claim_apply(p_action uuid, p_device uuid)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_action public.inbox_actions%ROWTYPE;
  v_event text;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_device IS NULL THEN
    RAISE EXCEPTION 'Invalid inbox claim' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_action := public.inbox_lock_action(p_action, v_uid);
  IF v_action.state = 'applied' THEN
    RAISE EXCEPTION 'The inbox action is already applied' USING ERRCODE = 'P0001', HINT = 'already_applied';
  END IF;
  IF v_action.state = 'applying' AND v_action.claim_device <> p_device AND (v_action.claim_until > now()
       OR EXISTS (SELECT 1 FROM public.inbox_destinations d WHERE d.action_id = p_action AND d.released_at IS NULL)) THEN
    RAISE EXCEPTION 'Another device is applying the inbox action' USING ERRCODE = 'P0001', HINT = 'claimed',
      DETAIL = json_build_object('claim_device', v_action.claim_device, 'claim_until', v_action.claim_until)::text;
  END IF;
  IF v_action.state NOT IN ('approved', 'applying') THEN
    RAISE EXCEPTION 'The inbox action can''t be claimed now' USING ERRCODE = 'P0001', HINT = 'invalid_state',
      DETAIL = json_build_object('state', v_action.state)::text;
  END IF;
  v_event := CASE WHEN v_action.state = 'approved' THEN 'action.claimed'
                  WHEN v_action.claim_device <> p_device THEN 'action.reclaimed' END;
  UPDATE public.inbox_actions a SET state = 'applying', claim_device = p_device, claim_until = now() + interval '24 hours',
    version = a.version + CASE WHEN v_event IS NULL THEN 0 ELSE 1 END
  WHERE a.id = v_action.id RETURNING * INTO v_action;
  IF v_event IS NOT NULL THEN
    PERFORM public.inbox_record_event(v_uid, v_action.import_id, 'device', v_event,
      jsonb_build_object('action_id', v_action.id, 'version', v_action.version, 'device', p_device));
  END IF;
  PERFORM public.inbox_refresh_import(v_action.import_id);
  RETURN json_build_object('action', public.inbox_action_json(v_action.id), 'import', public.inbox_import_json(v_action.import_id),
    'unresolved', public.inbox_unresolved(v_uid));
END;
$$;

-- 20261218110000's hook. Added: nothing is learned from an action whose destination was chosen. Where things go is learned
-- on the person's devices (ARCHITECTURE A10); a rule here would be learning the hint the person didn't use.
CREATE OR REPLACE FUNCTION public.inbox_rule_evidence_hook()
RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
DECLARE
  v_kind text;
BEGIN
  IF auth.uid() IS DISTINCT FROM NEW.owner_id
     OR EXISTS (SELECT 1 FROM public.inbox_destinations d WHERE d.action_id = NEW.id AND d.released_at IS NULL) THEN
    RETURN NULL;
  END IF;
  v_kind := CASE
    WHEN NEW.state = 'approved' AND OLD.state = 'proposed' AND (NEW.payload - 'new_ids') = (OLD.payload - 'new_ids') THEN 'confirmed'
    WHEN NEW.state = 'approved' AND OLD.state IN ('proposed', 'approved') THEN 'corrected'
    WHEN NEW.state = 'dismissed' AND OLD.state IN ('proposed', 'approved') THEN 'dismissed'
    WHEN NEW.state = 'undone' AND OLD.state = 'applied' THEN 'undone'
    WHEN NEW.state = 'proposed' AND OLD.state = 'approved' THEN 'withdrawn' END;
  IF v_kind IS NOT NULL THEN
    BEGIN
      PERFORM public.inbox_record_rule_evidence(NEW.id, v_kind);
    EXCEPTION WHEN OTHERS THEN
      NULL;
    END;
  END IF;
  RETURN NULL;
END;
$$;

-- 20261218110200's last gate before anything files by itself. Added, and each only ever holds more back:
-- - the person's level for a type the action could be is 'ask' or 'suggest';
-- - with the flag 'destinations' on, a booking files by itself only when it is travel, and into a trip an earlier item made
--   that nobody else can see. A new trip, an event (a restaurant table is one), a shared trip and any change to a booking
--   wait for them.
-- The reasons recorded are ones released apps already get.
CREATE OR REPLACE FUNCTION public.inbox_hold_auto_file()
RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
DECLARE
  v_domain text;
  v_reason text;
  v_reasons jsonb;
BEGIN
  IF auth.uid() IS NOT DISTINCT FROM NEW.owner_id THEN
    RETURN NEW;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM public.inbox_jobs j WHERE j.import_id = NEW.import_id AND j.state = 'leased') THEN
    RETURN NEW;
  END IF;
  SELECT i.domain INTO v_domain FROM public.inbox_imports i WHERE i.id = NEW.import_id;
  IF NOT public.inbox_flag_on('auto_file', NEW.owner_id) THEN
    v_reason := 'auto_file_off';
  ELSIF NOT COALESCE((SELECT s.smart_filing AND s.auto_file FROM public.inbox_settings s WHERE s.owner_id = NEW.owner_id), false) THEN
    v_reason := 'not_opted_in';
  ELSIF v_domain IS NOT NULL AND public.inbox_flag_on('pause:' || v_domain, NEW.owner_id) THEN
    v_reason := 'domain_paused';
  ELSIF EXISTS (SELECT 1 FROM public.inbox_autonomy l WHERE l.owner_id = NEW.owner_id AND l.level <> 'auto'
                  AND l.item_type = ANY (public.clearlist_inbox_action_types(NEW.kind, NEW.payload))) THEN
    v_reason := 'not_opted_in';
  ELSIF NEW.kind LIKE 'trip.%' AND public.inbox_flag_on('destinations', NEW.owner_id)
        AND (NEW.kind <> 'trip.add_plans'
          OR jsonb_path_exists(NEW.payload, '$.plans[*].kind ? (@ != "flight" && @ != "hotel" && @ != "train")')
          OR NOT EXISTS (
            SELECT 1 FROM public.inbox_actions a WHERE a.owner_id = NEW.owner_id AND a.id <> NEW.id AND a.state = 'applied'
              AND a.applied_ids ? lower(NEW.payload #>> '{new_ids,trip}'))
          OR public.clearlist_inbox_target(NEW.owner_id, 'trip', (NEW.payload #>> '{new_ids,trip}')::uuid)
               NOT IN ('{"state": "ok", "shared": false}', '{"state": "unknown", "shared": false}')) THEN
    v_reason := 'ambiguous_target';
  END IF;
  IF v_reason IS NULL THEN
    RETURN NEW;
  END IF;
  NEW.state := 'proposed';
  NEW.policy := 'review';
  v_reasons := CASE WHEN jsonb_typeof(NEW.match -> 'policy_reasons') = 'array' THEN NEW.match -> 'policy_reasons' ELSE '[]'::jsonb END;
  IF NOT v_reasons ? v_reason AND octet_length(NEW.match::text) < 16000 THEN
    NEW.match := jsonb_set(NEW.match, '{policy_reasons}', v_reasons || to_jsonb(v_reason));
  END IF;
  RETURN NEW;
END;
$$;

-- ── Retention and export ────────────────────────────────────────────────────

-- When an import's body goes (20261218150100), so does what was read from it. What stays is codes and dates: the type, the
-- provider, whether and by when it can be cancelled, when it was sent.
CREATE FUNCTION public.inbox_import_details_minimise()
RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  UPDATE public.inbox_import_details t SET reading = '{}'::jsonb WHERE t.import_id = NEW.id AND t.reading <> '{}'::jsonb;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_import_details_minimise() FROM PUBLIC, anon, authenticated, service_role;
CREATE TRIGGER inbox_imports_details_minimise AFTER UPDATE OF body_purged_at ON public.inbox_imports
  FOR EACH ROW WHEN (OLD.body_purged_at IS NULL AND NEW.body_purged_at IS NOT NULL)
  EXECUTE FUNCTION public.inbox_import_details_minimise();

-- The export (20261218110400) gains each import's details and choices, and the levels. Edited in place, as
-- 20261223100000 does to the account's: a missing anchor stops the migration.
DO $$
DECLARE
  v_def text := pg_get_functiondef('public.clearlist_inbox_export(uuid, text, integer)'::regprocedure);
  v_edit text[];
BEGIN
  FOREACH v_edit SLICE 1 IN ARRAY ARRAY[
    [$a$      'events', (SELECT COALESCE(jsonb_agg(to_jsonb(e) ORDER BY e.id), '[]'::jsonb)
                 FROM public.inbox_events e WHERE e.import_id = i.id AND e.owner_id = p_owner),$a$,
     $a$      'details', (SELECT to_jsonb(t) FROM public.inbox_import_details t WHERE t.import_id = i.id AND t.owner_id = p_owner),
      'destinations', (SELECT COALESCE(jsonb_agg(to_jsonb(d) ORDER BY d.created_at, d.action_id), '[]'::jsonb)
                       FROM public.inbox_destinations d WHERE d.import_id = i.id AND d.owner_id = p_owner),$a$],
    [$a$      'settings', (SELECT to_jsonb(s) FROM public.inbox_settings s WHERE s.owner_id = p_owner),$a$,
     $a$      'autonomy', (SELECT COALESCE(jsonb_agg(to_jsonb(l) ORDER BY l.item_type), '[]'::jsonb)
                   FROM public.inbox_autonomy l WHERE l.owner_id = p_owner),$a$]
  ] LOOP
    IF (length(v_def) - length(replace(v_def, v_edit[1], ''))) <> length(v_edit[1]) THEN
      RAISE EXCEPTION 'clearlist_inbox_export has changed: add the destinations sections by hand';
    END IF;
    v_def := replace(v_def, v_edit[1], v_edit[1] || E'\n' || v_edit[2]);
  END LOOP;
  EXECUTE v_def;
END $$;

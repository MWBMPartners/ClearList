-- Smart Inbox: closing a reviewed change, the printed words behind a suggestion, and learned filing on its own switch
-- (ClearList V2 phase 4; docs/clearlist-v2/ARCHITECTURE.md A10; contract android/docs/API_CONTRACT.md §15).
--
-- NOT APPLIED to any database. Needs 20261225100000_inbox_destinations and 20261230100000_ai_measures.
--
-- 1. inbox_mark_reviewed closes a message about a booking already on a trip, once the person has gone through its changes one
--    by one on their device: an update, a cancellation, or a confirmation the server read as new (trip.add_plans) because
--    only the device knows the trip. Until now the app could only dismiss it, which counted as a rejection in the AI
--    report and, for trip.add_plans, taught the rules "dismiss bookings from here" (the other two kinds have no scope to learn in).
--    The action still ends 'dismissed', because released apps read that state and the others would mislead them:
--    'applied' says the server's whole change was filed, offers an Undo that removes nothing and becomes what the booking
--    last said (clearlist_inbox_last_said); 'superseded' leaves the import waiting in needs_review for good
--    (inbox_refresh_import ignores it); a new state is one they can't read. With 'dismissed' they show it as closed, with
--    nothing to file. What tells the two apart is the event 'action.reviewed' (ids only), which the rules' evidence hook, the
--    AI report and inbox_state_v2 read. Which fields were accepted is never sent.
-- 2. inbox_state_v2's details gain 'quotes': up to three short phrases for each waiting action, from
--    inbox_extractions.evidence. Nothing is copied, so they are kept, minimised, exported and deleted with the extraction.
-- 3. inbox_learned_filing: a person can stop only the filing that rests on something learned. No row is today's behaviour.
--
-- inbox_state and every other answer a released app reads stay as they are: no column, kind, state or code is added to them.
--
-- Step A. Non-destructive: one table, new functions, and one or two lines edited in place in eight functions
-- (same signatures, security and grants). No existing row changes.

-- ── Learned filing ──────────────────────────────────────────────────────────

-- enabled false: nothing files by itself because of a learned rule. It never allows anything inbox_settings.auto_file and
-- the other gates don't. A setting, like inbox_autonomy: "Delete Smart Inbox data" keeps it, account deletion takes it.
CREATE TABLE public.inbox_learned_filing (
  owner_id uuid PRIMARY KEY REFERENCES auth.users (id) ON DELETE CASCADE,
  enabled boolean NOT NULL DEFAULT true,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE public.inbox_learned_filing ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.inbox_learned_filing FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.inbox_learned_filing TO service_role;
CREATE POLICY "clearlist: active account" ON public.inbox_learned_filing AS RESTRICTIVE FOR ALL TO authenticated
  USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()));
CREATE TRIGGER inbox_learned_filing_updated_at BEFORE UPDATE ON public.inbox_learned_filing
  FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

-- ── Helpers (internal: no app may EXECUTE them) ─────────────────────────────

-- Whether the person closed action p_action with inbox_mark_reviewed.
CREATE FUNCTION public.clearlist_inbox_was_reviewed(p_action uuid)
RETURNS boolean
LANGUAGE sql STABLE SET search_path = '' AS $$
  SELECT EXISTS (SELECT 1 FROM public.inbox_actions a JOIN public.inbox_events e ON e.import_id = a.import_id AND e.owner_id = a.owner_id
                 WHERE a.id = p_action AND e.event = 'action.reviewed' AND e.detail ->> 'action_id' = a.id::text);
$$;

-- A rule as the apps read it: clearlist_inbox_rule_view, except that a learned rule never says it files by itself while the
-- person has learned filing off. It is a suggestion then, as it is without automatic filing.
CREATE FUNCTION public.clearlist_inbox_shown_rule(p_rule public.inbox_rules, p_automation boolean, p_now timestamptz)
RETURNS jsonb
LANGUAGE sql STABLE SET search_path = '' AS $$
  SELECT CASE WHEN p_automation AND p_rule.origin = 'learned'
                AND EXISTS (SELECT 1 FROM public.inbox_learned_filing l WHERE l.owner_id = p_rule.owner_id AND NOT l.enabled)
    THEN v.r || jsonb_build_object('explanation', replace(replace(v.r ->> 'explanation',
      'and turn on automatic filing.', 'and turn on filing from what was learned.'),
      'while automatic filing is off.', 'while filing from what was learned is off.'))
    ELSE public.clearlist_inbox_rule_view(p_rule, p_automation, p_now) END
  FROM (SELECT public.clearlist_inbox_rule_view(p_rule, false, p_now) AS r) v;
$$;

-- p_quote as it may be shown: on one line, at most 80 characters. Null when there is nothing to show, when it is a machine's
-- timestamp (a page's markup, not printed words), or when it could hold a card or account number: 12 digits or more
-- with only spaces or punctuation between them once dates and times are out, an IBAN, or 6 digits or more after a word for
-- one. Checked before it is cut, so a cut never hides one.
CREATE FUNCTION public.clearlist_inbox_quote(p_quote text)
RETURNS text
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT CASE
    WHEN q.said IS NULL OR q.said = '' OR q.said ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}[T ][0-9]{2}:[0-9:.]+ ?(Z|[+-][0-9:]+)?$' THEN NULL
    WHEN regexp_replace(q.plain, '\m([0-9]{4}-[0-9]{2}-[0-9]{2}|[0-9]{1,2}[/.-][0-9]{1,2}[/.-][0-9]{4}|[0-9]{1,2}:[0-9]{2}(:[0-9]{2})?)\M', 'x', 'g')
           ~ '[0-9]([^[:alnum:]]{0,3}[0-9]){11}' THEN NULL
    WHEN q.plain ~* '\m[A-Z]{2}[0-9]{2}[^[:alnum:]]?[A-Z]{4}([^[:alnum:]]?[0-9]){6}' THEN NULL
    WHEN q.plain ~* '\m(account|acct|a/c|iban|sort code|card)[^0-9]{0,20}[0-9]([^[:alnum:]]{0,3}[0-9]){5}' THEN NULL
    WHEN char_length(q.said) > 80 THEN rtrim(left(q.said, 79)) || '…'
    ELSE q.said END
  -- plain: the same with full-width and Arabic digits as 0-9, for the checks only. Characters nobody sees go from both.
  FROM (SELECT t.said, translate(normalize(t.said, NFKC), '٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹', '01234567890123456789') AS plain
        FROM (SELECT btrim(regexp_replace(translate(p_quote, U&'\200B\200C\200D\200E\200F\202A\202B\202C\202D\202E\2060\2066\2067\2068\2069\FEFF\00AD', ''),
          '[[:space:][:cntrl:]]+', ' ', 'g')) AS said) t) q;
$$;

-- The printed words behind import p_import's waiting suggestions: [{action, field, text}], up to three for an action, in the
-- order the fields matter for its kind. Only what validation found in the source word for word ('verified'), from the
-- extraction the action was made from, and only the first booking's.
CREATE FUNCTION public.clearlist_inbox_quotes(p_import uuid)
RETURNS jsonb
LANGUAGE sql STABLE SET search_path = '' AS $$
  SELECT COALESCE(jsonb_agg(jsonb_build_object('action', q.id, 'field', q.field, 'text', q.said) ORDER BY q.ordinal, q.id, q.n), '[]'::jsonb)
  FROM (
    SELECT f.*, row_number() OVER (PARTITION BY f.id ORDER BY f.n) AS place
    FROM (
      SELECT DISTINCT ON (a.id, p.field) a.id, a.ordinal, p.n, p.field, s.said
      FROM public.inbox_actions a
      JOIN public.inbox_extractions x ON x.import_id = a.import_id AND x.owner_id = a.owner_id AND x.version = a.extraction_version
      JOIN (VALUES
        (1, 'statement', 'statement', ARRAY['trip.update_plans', 'trip.cancel_plans', 'receipt.refund']),
        (2, 'date', 'bookings[0].start.date', ARRAY['trip.add_plans', 'trip.update_plans', 'trip.cancel_plans']),
        (3, 'place', 'bookings[0].start.place', ARRAY['trip.add_plans', 'trip.update_plans']),
        (4, 'title', 'bookings[0].title', ARRAY['trip.add_plans']),
        (5, 'reference', 'references[0]', ARRAY['trip.update_plans', 'trip.cancel_plans', 'receipt.refund']),
        (6, 'reference', 'bookings[0].reference', ARRAY['trip.add_plans', 'trip.update_plans', 'trip.cancel_plans']),
        (7, 'merchant', 'merchant', ARRAY['receipt.create', 'expense.create', 'bill.draft_split']),
        (8, 'merchant', 'supplier', ARRAY['expense.create']),
        (9, 'total', 'total_minor', ARRAY['receipt.create', 'expense.create', 'bill.draft_split']),
        (10, 'total', 'refund.amount_minor', ARRAY['receipt.refund']),
        (11, 'date', 'purchased_on', ARRAY['receipt.create', 'expense.create', 'bill.draft_split']),
        (12, 'title', 'title', ARRAY['recipe.create', 'list.add_link', 'list.add_items']),
        (13, 'place', 'place.name', ARRAY['list.add_link'])
      ) p(n, field, path, kinds) ON a.kind = ANY (p.kinds)
      CROSS JOIN LATERAL (SELECT public.clearlist_inbox_quote(x.evidence #>> ARRAY[p.path, 'quote']) AS said) s
      WHERE a.import_id = p_import AND a.state = 'proposed' AND x.evidence #> ARRAY[p.path, 'verified'] = 'true'::jsonb AND s.said IS NOT NULL
      ORDER BY a.id, p.field, p.n
    ) f
  ) q WHERE q.place <= 3;
$$;

REVOKE ALL ON FUNCTION public.clearlist_inbox_was_reviewed(uuid), public.clearlist_inbox_shown_rule(public.inbox_rules, boolean, timestamptz),
  public.clearlist_inbox_quote(text), public.clearlist_inbox_quotes(uuid) FROM PUBLIC, anon, authenticated, service_role;
-- The rules' evidence hook runs as whoever writes the action, the service role included, and calls this one.
GRANT EXECUTE ON FUNCTION public.clearlist_inbox_was_reviewed(uuid) TO service_role;

-- ── What the newer apps call (EXECUTE to authenticated only) ────────────────

-- The person has gone through p_action, a message about a booking they already have, read at p_version, and their device has
-- made the changes they accepted: it closes, nothing is learned from it, and it doesn't count as dismissed. Which changes those were isn't sent. The same call
-- again changes nothing and answers the same. Refusals are inbox_undo's; another kind is 'invalid_request'. It doesn't
-- wait for the flag 'destinations', so an app never has to dismiss a change instead because the flag was turned off.
CREATE FUNCTION public.inbox_mark_reviewed(p_action uuid, p_version integer)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_action public.inbox_actions%ROWTYPE;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_version IS NULL THEN
    RAISE EXCEPTION 'Invalid inbox review' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_action := public.inbox_lock_action(p_action, v_uid);
  IF v_action.kind NOT IN ('trip.add_plans', 'trip.update_plans', 'trip.cancel_plans') THEN
    RAISE EXCEPTION 'Only a booking can be marked as reviewed' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF NOT (v_action.state = 'dismissed' AND v_action.version = p_version + 1 AND public.clearlist_inbox_was_reviewed(p_action)) THEN
    IF v_action.version <> p_version THEN
      RAISE EXCEPTION 'The inbox action has changed' USING ERRCODE = 'P0001', HINT = 'stale_version',
        DETAIL = json_build_object('version', v_action.version, 'state', v_action.state)::text;
    END IF;
    IF v_action.state <> 'proposed' THEN
      RAISE EXCEPTION 'Only a proposed inbox action can be marked as reviewed' USING ERRCODE = 'P0001', HINT = 'invalid_state',
        DETAIL = json_build_object('state', v_action.state)::text;
    END IF;
    -- Before the action moves, so the rules' evidence hook sees why.
    PERFORM public.inbox_record_event(v_uid, v_action.import_id, 'user', 'action.reviewed',
      jsonb_build_object('action_id', p_action, 'version', v_action.version + 1));
    UPDATE public.inbox_actions a SET state = 'dismissed', version = a.version + 1 WHERE a.id = p_action;
    PERFORM public.inbox_refresh_import(v_action.import_id);
  END IF;
  RETURN public.clearlist_inbox_answer_v2(p_action);
END;
$$;

-- {learned_filing}: whether learned rules may file by themselves, as far as this setting goes. True until the person turns it off.
CREATE FUNCTION public.inbox_learned_filing()
RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  RETURN json_build_object('learned_filing', COALESCE((SELECT l.enabled FROM public.inbox_learned_filing l WHERE l.owner_id = v_uid), true));
END;
$$;

-- Turns it on or off; answers as inbox_learned_filing.
CREATE FUNCTION public.inbox_set_learned_filing(p_on boolean)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_on IS NULL THEN
    RAISE EXCEPTION 'Invalid learned filing setting' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  INSERT INTO public.inbox_learned_filing AS l (owner_id, enabled) VALUES (v_uid, p_on)
  ON CONFLICT (owner_id) DO UPDATE SET enabled = excluded.enabled WHERE l.enabled <> excluded.enabled;
  RETURN public.inbox_learned_filing();
END;
$$;

REVOKE ALL ON FUNCTION public.inbox_mark_reviewed(uuid, integer), public.inbox_learned_filing(), public.inbox_set_learned_filing(boolean)
  FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_mark_reviewed(uuid, integer), public.inbox_learned_filing(), public.inbox_set_learned_filing(boolean)
  TO authenticated;

-- ── The older functions, one condition each ─────────────────────────────────

-- Edited in place, as 20261225100000 does to the export: {function, text there now, the text instead}. A text that isn't
-- there exactly once stops the migration.
-- - inbox_rule_evidence_hook: nothing is learned from a reviewed message.
-- - inbox_hold_auto_file: with learned filing off, an item a learned rule decided waits for the person, for a reason
--   released apps already get, and its note no longer says it was filed. Only ever holds more back.
-- - inbox_rules, inbox_rule_disable: what a learned rule says about itself.
-- - clearlist_inbox_action_v2: 'reviewed'. clearlist_inbox_import_v2: 'quotes'.
-- - clearlist_ai_report: a reviewed change is neither dismissed nor corrected.
-- - clearlist_inbox_export: the setting.
DO $$
DECLARE
  v_edit text[];
  v_def text;
BEGIN
  FOREACH v_edit SLICE 1 IN ARRAY ARRAY[
    ['inbox_rule_evidence_hook()',
     $a$d.released_at IS NULL) THEN$a$,
     $a$d.released_at IS NULL)
     OR (NEW.state = 'dismissed' AND public.clearlist_inbox_was_reviewed(NEW.id)) THEN$a$],
    ['inbox_hold_auto_file()',
     $a$  ELSIF NEW.kind LIKE 'trip.%' AND public.inbox_flag_on('destinations', NEW.owner_id)$a$,
     $a$  ELSIF NEW.match #>> '{rule,source}' = 'learned'
        AND EXISTS (SELECT 1 FROM public.inbox_learned_filing l WHERE l.owner_id = NEW.owner_id AND NOT l.enabled) THEN
    v_reason := 'rule_not_automated';
    NEW.match := jsonb_set(NEW.match, '{rule}', (NEW.match -> 'rule') || jsonb_build_object('automated', false, 'explanation',
      replace(NEW.match #>> '{rule,explanation}', ' Filed without asking while automatic filing is on.', ' You confirm it.')));
  ELSIF NEW.kind LIKE 'trip.%' AND public.inbox_flag_on('destinations', NEW.owner_id)$a$],
    ['inbox_rules()', 'public.clearlist_inbox_rule_view(', 'public.clearlist_inbox_shown_rule('],
    ['inbox_rule_disable(uuid, integer, boolean)', 'public.clearlist_inbox_rule_view(', 'public.clearlist_inbox_shown_rule('],
    ['clearlist_inbox_action_v2(uuid)',
     $a$'calendar_stays', d.calendar AND d.calendar_outcome IS DISTINCT FROM 'cancelled') END)$a$,
     $a$'calendar_stays', d.calendar AND d.calendar_outcome IS DISTINCT FROM 'cancelled') END,
    'reviewed', a.state = 'dismissed' AND public.clearlist_inbox_was_reviewed(a.id))$a$],
    ['clearlist_inbox_import_v2(uuid)',
     $a$'facts', COALESCE(t.reading -> 'facts', '[]'::jsonb))$a$,
     $a$'facts', COALESCE(t.reading -> 'facts', '[]'::jsonb),
                  'quotes', public.clearlist_inbox_quotes(i.id))$a$],
    ['clearlist_ai_report(integer)',
     $a$bool_or(x.state = 'dismissed') AS dismissed$a$,
     $a$bool_or(x.state = 'dismissed' AND NOT public.clearlist_inbox_was_reviewed(x.id)) AS dismissed$a$],
    ['clearlist_inbox_export(uuid, text, integer)',
     $a$                   FROM public.inbox_autonomy l WHERE l.owner_id = p_owner),$a$,
     $a$                   FROM public.inbox_autonomy l WHERE l.owner_id = p_owner),
      'learned_filing', (SELECT to_jsonb(l) FROM public.inbox_learned_filing l WHERE l.owner_id = p_owner),$a$]
  ] LOOP
    v_def := pg_get_functiondef(('public.' || v_edit[1])::regprocedure);
    IF (length(v_def) - length(replace(v_def, v_edit[2], ''))) <> length(v_edit[2]) THEN
      RAISE EXCEPTION '% has changed: edit it by hand', v_edit[1];
    END IF;
    EXECUTE replace(v_def, v_edit[2], v_edit[3]);
  END LOOP;
END $$;

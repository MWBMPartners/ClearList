-- GDPR sweep S-01 (docs/gdpr/BASELINE_DB.md DB-05 and DB-06; SECURITY_REVIEW_P1 P1-M3): what an import's
-- derived data keeps once its body is purged, and audit events that can carry no content.
--
-- 1. When the body step of the retention pass (clearlist_inbox_retention_purge, step 2b) blanks an
--    import's body, a trigger on body_purged_at runs clearlist_inbox_minimise on it, which keeps of its
--    derived rows only what a feature still reads after the import has ended, and blanks the rest:
--    - inbox_extractions.draft: the latest version keeps the facts matching reads of an earlier import
--      (match.ts factsOf, :96-122): a booking's bookings[].kind, title, reference, number, start.date,
--      start.place, end.date, end.place; a receipt's merchant, purchased_on, currency, total_minor.
--      Other domains, and older versions, become {} (matching skips them: pipeline.ts candidatesOf
--      reads only the latest version, and a recipe's or link's facts come from the import's URL, which
--      the body step already blanks).
--    - inbox_extractions.evidence: only the `verified` flag of each booking reference
--      ("bookings[i].reference"), which factsOf reads (match.ts:104); every quote goes.
--    - inbox_extractions.validation: {} (read only by the job that wrote it, through validation.job_id,
--      inbox_worker_load and inbox_worker_write; the job is over and the import can't be requeued).
--    - inbox_actions.question: null unless the action is still proposed (both apps read it only then:
--      iOS ViewsInboxRow.swift:301, ViewsInboxReconcile.swift:41; Android InboxSheet.kt:711, :795).
--    - inbox_actions.match: ids, codes, numbers and flags only (clearlist_inbox_codes), plus the rule note
--      whole (its explanation names the rule's merchant or site, as the rule itself does; the apps show it
--      on any action that isn't proposed: "Filed by your rule: ...", iOS ServicesInboxRules.swift:206-217,
--      Android InboxRules.kt:247-259).
--    - inbox_actions.applied_ids: the action's own ids and their fingerprints only (the shape
--      inbox_ack_applied accepts), which undo's compensation reads (iOS ServicesInboxApplier.swift:1244-1250,
--      Android InboxApplier.kt:1437-1445).
--    - inbox_actions.payload: kept whole while undo can still read it (applied and undone actions: undo
--      has no time limit, and both apps parse the full payload with strict parsers that require the
--      free-text fields, iOS ServicesInboxApplier.swift:1212-1297, Android InboxApplier.kt:1389-1529;
--      a dismissed action's card still shows on a filed or failed import). A superseded action (never
--      shown: InboxActionRow.isLive), and a dismissed one on an import the apps hide (dismissed, undone,
--      duplicate: UtilitiesInboxSheetModel.swift:151-153, InboxSheetModel.kt:170-172), keep only new_ids.
--    - inbox_entity_versions.snapshot: only the keys reconciliation reads (reconcile.ts BookingSnapshot,
--      ReceiptSnapshot, :103-119). The latest version is what a later amendment is checked against.
--    - inbox_typed_drafts: deleted (held drafts are never applied, and no app reads them).
--    - inbox_jobs.carry: null (only a running overnight job reads it; the worker already clears it when
--      the job completes, pipeline.ts:561, :769).
-- 2. inbox_events.detail is cleaned on every write by a trigger (and again at the body purge): only the
--    keys the writers use (ids, codes, counts and flags), each holding a number, a boolean, null, a
--    lower-case code or id, or an array of them. CONTRACT section 13: "ids, codes and counts, no content".
-- 3. Every import already body-purged is minimised once, and every existing event cleaned.
--
-- "Delete Smart Inbox Data" and account deletion still remove every row, as before. Nothing here
-- changes the wire contract: the apps already tolerate every field this blanks (question and applied_ids
-- are optional; a minimised payload is only ever one the apps don't show or parse).

-- ── Helpers ─────────────────────────────────────────────────────────────────

-- [p] with only ids, codes, numbers, booleans and nulls kept (objects and arrays of them too); any other
-- string is dropped. SQL NULL for nothing kept at the top. Depth-bounded.
CREATE OR REPLACE FUNCTION public.clearlist_inbox_codes(p jsonb, p_depth integer DEFAULT 0) RETURNS jsonb
LANGUAGE plpgsql IMMUTABLE SET search_path = '' AS $$
DECLARE
  v_out jsonb;
BEGIN
  IF p IS NULL OR p_depth > 8 THEN
    RETURN NULL;
  END IF;
  CASE jsonb_typeof(p)
    WHEN 'number', 'boolean', 'null' THEN
      RETURN p;
    WHEN 'string' THEN
      RETURN CASE WHEN (p #>> '{}') ~ '^[a-z0-9_.:\[\]-]{1,64}$' THEN p END;
    WHEN 'array' THEN
      SELECT COALESCE(jsonb_agg(c.v ORDER BY e.n), '[]'::jsonb) INTO v_out
      FROM jsonb_array_elements(p) WITH ORDINALITY e(value, n)
      CROSS JOIN LATERAL (SELECT public.clearlist_inbox_codes(e.value, p_depth + 1) AS v) c
      WHERE c.v IS NOT NULL;
      RETURN v_out;
    ELSE
      SELECT COALESCE(jsonb_object_agg(e.key, c.v), '{}'::jsonb) INTO v_out
      FROM jsonb_each(p) e
      CROSS JOIN LATERAL (SELECT public.clearlist_inbox_codes(e.value, p_depth + 1) AS v) c
      WHERE c.v IS NOT NULL AND e.key ~ '^[a-z0-9_.:\[\]-]{1,64}$';
      RETURN v_out;
  END CASE;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_inbox_codes(jsonb, integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_inbox_codes(jsonb, integer) TO service_role;

-- An event's detail as it may be stored: the keys the writers use, each with a scalar code, id, count
-- or flag, or an array of them. Anything else is dropped.
CREATE OR REPLACE FUNCTION public.clearlist_inbox_event_detail(p jsonb) RETURNS jsonb
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT COALESCE(jsonb_object_agg(e.key, c.v), '{}'::jsonb)
  FROM jsonb_each(CASE WHEN jsonb_typeof(p) = 'object' THEN p ELSE '{}'::jsonb END) e
  CROSS JOIN LATERAL (SELECT public.clearlist_inbox_codes(e.value) AS v) c
  WHERE c.v IS NOT NULL AND jsonb_typeof(c.v) <> 'object'
    AND e.key = ANY (ARRAY[
      'action', 'action_id', 'actions', 'attachment_id', 'attempts', 'channel', 'charged', 'device', 'domain',
      'duplicate_of', 'entity', 'error', 'evidence', 'fallback', 'from', 'hold', 'job_id', 'key_id', 'keys', 'kind',
      'lane', 'model_calls', 'outcome', 'platform', 'possible_amendment', 'reason', 'reasons', 'reconcile', 'records',
      'retention_days', 'reused', 'route', 'rule_id', 'rules', 'status', 'typed_drafts', 'undo_id', 'version']);
$$;
REVOKE ALL ON FUNCTION public.clearlist_inbox_event_detail(jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_inbox_event_detail(jsonb) TO service_role;

-- A detail that isn't an object of at most 4 KiB is left as it is, so the table's CHECK
-- (inbox_events_detail_shape) still refuses it as before.
CREATE OR REPLACE FUNCTION public.inbox_events_clean_detail() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  IF jsonb_typeof(NEW.detail) = 'object' AND octet_length(NEW.detail::text) <= 4096 THEN
    NEW.detail := public.clearlist_inbox_event_detail(NEW.detail);
  END IF;
  RETURN NEW;
END;
$$;
-- Firing a trigger checks no EXECUTE; nobody calls it directly. The trigger itself is made at the end.
REVOKE ALL ON FUNCTION public.inbox_events_clean_detail() FROM PUBLIC, anon, authenticated, service_role;

-- The facts matching reads of an earlier import's latest draft (match.ts factsOf): see the header.
CREATE OR REPLACE FUNCTION public.clearlist_inbox_match_facts(p_domain text, p_draft jsonb) RETURNS jsonb
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT CASE
    WHEN p_domain = 'booking' AND jsonb_typeof(p_draft -> 'bookings') = 'array' THEN jsonb_build_object('bookings', (
      SELECT COALESCE(jsonb_agg(
        (SELECT COALESCE(jsonb_object_agg(f.key, f.value), '{}'::jsonb) FROM jsonb_each(b.value) f
         WHERE f.key IN ('kind', 'title', 'reference', 'number'))
        || (SELECT COALESCE(jsonb_object_agg(f.key,
              CASE WHEN jsonb_typeof(f.value) = 'object'
                   THEN (SELECT COALESCE(jsonb_object_agg(g.key, g.value), '{}'::jsonb) FROM jsonb_each(f.value) g WHERE g.key IN ('date', 'place'))
                   ELSE f.value END), '{}'::jsonb)
            FROM jsonb_each(b.value) f WHERE f.key IN ('start', 'end'))
        ORDER BY b.n), '[]'::jsonb)
      FROM jsonb_array_elements(p_draft -> 'bookings') WITH ORDINALITY b(value, n)
      WHERE jsonb_typeof(b.value) = 'object'))
    WHEN p_domain = 'receipt' AND jsonb_typeof(p_draft) = 'object' AND p_draft ? 'merchant' THEN
      (SELECT COALESCE(jsonb_object_agg(f.key, f.value), '{}'::jsonb) FROM jsonb_each(p_draft) f
       WHERE f.key IN ('merchant', 'purchased_on', 'currency', 'total_minor'))
    ELSE '{}'::jsonb END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_inbox_match_facts(text, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_inbox_match_facts(text, jsonb) TO service_role;

-- An entity snapshot with only the keys reconciliation reads (reconcile.ts BookingSnapshot, BookingLeg,
-- ReceiptSnapshot). Values, nulls included, are kept as they are.
CREATE OR REPLACE FUNCTION public.clearlist_inbox_snapshot_keys(p jsonb) RETURNS jsonb
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT CASE WHEN jsonb_typeof(p) IS DISTINCT FROM 'object' THEN p ELSE (
    SELECT COALESCE(jsonb_object_agg(f.key,
      CASE WHEN f.key = 'legs' AND jsonb_typeof(f.value) = 'array' THEN (
        SELECT COALESCE(jsonb_agg(
          CASE WHEN jsonb_typeof(l.value) = 'object' THEN (
            SELECT COALESCE(jsonb_object_agg(g.key, g.value), '{}'::jsonb) FROM jsonb_each(l.value) g
            WHERE g.key IN ('plan', 'kind', 'number', 'title', 'starts_at', 'ends_at', 'start_date', 'end_date', 'place', 'cancelled'))
          ELSE l.value END ORDER BY l.n), '[]'::jsonb)
        FROM jsonb_array_elements(f.value) WITH ORDINALITY l(value, n))
      WHEN f.key = 'price' AND jsonb_typeof(f.value) = 'object' THEN (
        SELECT COALESCE(jsonb_object_agg(g.key, g.value), '{}'::jsonb) FROM jsonb_each(f.value) g WHERE g.key IN ('amount_minor', 'currency'))
      ELSE f.value END), '{}'::jsonb)
    FROM jsonb_each(p) f
    WHERE f.key IN ('v', 'kind', 'provider', 'legs', 'price', 'receipt', 'merchant', 'purchased_on', 'currency', 'total_minor', 'refunded_minor'))
  END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_inbox_snapshot_keys(jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_inbox_snapshot_keys(jsonb) TO service_role;

-- applied_ids as inbox_ack_applied stores it: each key an id, each value a fingerprint or null.
CREATE OR REPLACE FUNCTION public.clearlist_inbox_applied_keys(p jsonb) RETURNS jsonb
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT CASE jsonb_typeof(p)
    WHEN 'object' THEN (
      SELECT COALESCE(jsonb_object_agg(lower(e.key), e.value), '{}'::jsonb) FROM jsonb_each(p) e
      WHERE e.key ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
        AND (jsonb_typeof(e.value) = 'null'
             OR (jsonb_typeof(e.value) = 'string' AND (e.value #>> '{}') ~ '^[A-Za-z0-9+/=_.:-]{1,128}$')))
    WHEN 'array' THEN (
      SELECT COALESCE(jsonb_agg(e.value ORDER BY e.n), '[]'::jsonb) FROM jsonb_array_elements(p) WITH ORDINALITY e(value, n)
      WHERE jsonb_typeof(e.value) = 'string' AND (e.value #>> '{}') ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$')
    ELSE p END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_inbox_applied_keys(jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_inbox_applied_keys(jsonb) TO service_role;

-- ── The minimisation of one ended import ────────────────────────────────────

-- Run by the retention pass right after it blanks p_import's body (and once below for imports already
-- blanked). Every statement is idempotent and changes a row only when it would differ, so updated_at
-- (and the apps' change cursor) moves only for a row that held something to drop.
CREATE OR REPLACE FUNCTION public.clearlist_inbox_minimise(p_import uuid) RETURNS void
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_status text;
  v_latest integer;
BEGIN
  SELECT i.status INTO v_status FROM public.inbox_imports i WHERE i.id = p_import;
  IF NOT FOUND THEN
    RETURN;
  END IF;
  SELECT max(x.version) INTO v_latest FROM public.inbox_extractions x WHERE x.import_id = p_import;

  WITH next AS (
    SELECT x.id,
      CASE WHEN x.version = v_latest THEN public.clearlist_inbox_match_facts(x.domain, x.draft) ELSE '{}'::jsonb END AS draft,
      CASE WHEN jsonb_typeof(x.evidence) = 'object' THEN (
        SELECT COALESCE(jsonb_object_agg(e.key, jsonb_build_object('verified', e.value -> 'verified')), '{}'::jsonb)
        FROM jsonb_each(x.evidence) e
        WHERE x.version = v_latest AND e.key ~ '^bookings\[[0-9]{1,3}\]\.reference$' AND jsonb_typeof(e.value -> 'verified') = 'boolean')
      ELSE '{}'::jsonb END AS evidence
    FROM public.inbox_extractions x WHERE x.import_id = p_import)
  UPDATE public.inbox_extractions x SET draft = n.draft, evidence = n.evidence, validation = '{}'::jsonb
  FROM next n
  WHERE x.id = n.id AND (x.draft IS DISTINCT FROM n.draft OR x.evidence IS DISTINCT FROM n.evidence OR x.validation <> '{}'::jsonb);

  WITH next AS (
    SELECT a.id,
      CASE WHEN a.state = 'superseded' OR (a.state = 'dismissed' AND v_status IN ('dismissed', 'undone', 'duplicate'))
           THEN CASE WHEN jsonb_typeof(a.payload -> 'new_ids') IN ('object', 'array')
                     THEN jsonb_build_object('new_ids', a.payload -> 'new_ids') ELSE '{}'::jsonb END
           ELSE a.payload END AS payload,
      COALESCE(public.clearlist_inbox_codes(a.match - 'rule'), '{}'::jsonb)
        || CASE WHEN jsonb_typeof(a.match -> 'rule') = 'object' THEN jsonb_build_object('rule', a.match -> 'rule') ELSE '{}'::jsonb END AS match,
      CASE WHEN a.state = 'proposed' THEN a.question END AS question,
      public.clearlist_inbox_applied_keys(a.applied_ids) AS applied_ids
    FROM public.inbox_actions a WHERE a.import_id = p_import)
  UPDATE public.inbox_actions a SET payload = n.payload, match = n.match, question = n.question, applied_ids = n.applied_ids
  FROM next n
  WHERE a.id = n.id AND (a.payload IS DISTINCT FROM n.payload OR a.match IS DISTINCT FROM n.match
                         OR a.question IS DISTINCT FROM n.question OR a.applied_ids IS DISTINCT FROM n.applied_ids);

  UPDATE public.inbox_entity_versions v SET snapshot = public.clearlist_inbox_snapshot_keys(v.snapshot)
  WHERE v.import_id = p_import AND v.snapshot IS DISTINCT FROM public.clearlist_inbox_snapshot_keys(v.snapshot);

  DELETE FROM public.inbox_typed_drafts d WHERE d.import_id = p_import;

  UPDATE public.inbox_jobs j SET carry = NULL
  WHERE j.import_id = p_import AND j.carry IS NOT NULL AND j.state IN ('done', 'dead');

  UPDATE public.inbox_events e SET detail = public.clearlist_inbox_event_detail(e.detail)
  WHERE e.import_id = p_import AND e.detail IS DISTINCT FROM public.clearlist_inbox_event_detail(e.detail);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_inbox_minimise(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_inbox_minimise(uuid) TO service_role;

-- ── When the body goes ──────────────────────────────────────────────────────

-- The retention pass's body step (clearlist_inbox_retention_purge 2b, 20261218120000) stamps
-- body_purged_at; this runs the minimisation in the same statement's transaction. A trigger rather
-- than a new copy of the pass: the pass is unchanged, and so is every test that applies its file.
CREATE OR REPLACE FUNCTION public.inbox_imports_minimise() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  PERFORM public.clearlist_inbox_minimise(NEW.id);
  RETURN NULL;
END;
$$;
-- Firing a trigger checks no EXECUTE; nobody calls it directly.
REVOKE ALL ON FUNCTION public.inbox_imports_minimise() FROM PUBLIC, anon, authenticated, service_role;

-- ── The triggers, and once for what is already stored ───────────────────────

-- Guarded, so the file also applies to a database built without an earlier inbox file (as tests that
-- apply those files last do); in production every earlier file is there.
DO $do$
BEGIN
  IF to_regclass('public.inbox_events') IS NOT NULL THEN
    DROP TRIGGER IF EXISTS inbox_events_clean_detail ON public.inbox_events;
    CREATE TRIGGER inbox_events_clean_detail BEFORE INSERT OR UPDATE OF detail ON public.inbox_events
      FOR EACH ROW EXECUTE FUNCTION public.inbox_events_clean_detail();
    UPDATE public.inbox_events e SET detail = public.clearlist_inbox_event_detail(e.detail)
    WHERE e.detail IS DISTINCT FROM public.clearlist_inbox_event_detail(e.detail);
  END IF;
  IF EXISTS (SELECT 1 FROM information_schema.columns
             WHERE table_schema = 'public' AND table_name = 'inbox_imports' AND column_name = 'body_purged_at') THEN
    DROP TRIGGER IF EXISTS inbox_imports_minimise ON public.inbox_imports;
    CREATE TRIGGER inbox_imports_minimise AFTER UPDATE OF body_purged_at ON public.inbox_imports
      FOR EACH ROW WHEN (OLD.body_purged_at IS NULL AND NEW.body_purged_at IS NOT NULL)
      EXECUTE FUNCTION public.inbox_imports_minimise();
    EXECUTE 'SELECT public.clearlist_inbox_minimise(i.id) FROM public.inbox_imports i WHERE i.body_purged_at IS NOT NULL';
  END IF;
END
$do$;


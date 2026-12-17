-- Smart Inbox, Part 1: the device RPCs (docs/universal-inbox/PLAN.md §1, §6 and §7, batch S1-06).
--
-- NOT APPLIED to any database. Until the inbox ships, a fix goes in a later
-- migration (PLAN.md §10); this file is never edited once merged.
--
-- The server never writes personal data (PLAN.md §0 decision 4). It keeps the
-- proposed actions; a device applies each one exactly once, under the ids the
-- server allocated in its payload's new_ids, and says so. This file adds what
-- the apps call for that (EXECUTE to authenticated only):
-- - inbox_state: the delta of the caller's imports and actions since a cursor,
--   and the unresolved count (the toolbar badge);
-- - inbox_decide: confirm, correct, dismiss or send back to review, with an
--   optimistic version check;
-- - inbox_claim_apply: a 24-hour lease on one action for one device;
-- - inbox_ack_applied: the device applied it (idempotent);
-- - inbox_undo: records the compensating undo of an applied action.
-- And the payload check of CONTRACT §8 in SQL (inbox_action_payload_error),
-- which a trigger applies whenever an action is approved or its payload
-- changes after that.
--
-- Action states (inbox_actions.state) and who moves them:
--   proposed --confirm/correct--> approved --claim--> applying --ack--> applied --undo--> undone
--   proposed/approved --dismiss--> dismissed;  approved --needs_review--> proposed
--   (the worker writes proposed, or approved when the policy is auto, and
--   supersedes old proposed or approved ones; nothing else moves a state.)
-- Every move adds 1 to version, the optimistic-concurrency counter, except a
-- device renewing its own lease. The import's status follows its live
-- (non-superseded) actions: any proposed -> needs_review; else any approved or
-- applying -> ready; else any applied -> filed; else any undone -> undone;
-- else dismissed. It is only recomputed for an import already past processing.
--
-- Concurrency: every writer locks the import, then the action (FOR UPDATE), so
-- calls on one import run one at a time and a lost race reads the winner's row.
-- The worker (S1-08) takes the same order when it rewrites an import's actions.
--
-- The wire contract the apps follow is docs/universal-inbox/CONTRACT.md §11.
--
-- Step A. Non-destructive: two nullable columns and a CHECK on inbox_actions,
-- two indexes, one trigger and new functions. No existing row, policy or
-- grant changes.

-- ── The compensating undo ──────────────────────────────────────────────────

-- An undo is recorded on the action it compensates: undo_id is the
-- server-allocated id the devices mark the compensation applied under (their
-- AppliedInboxOperation marker, as for the action itself), undone_at when it
-- was asked for. The table-level SELECT grant to authenticated covers them.
ALTER TABLE public.inbox_actions
  ADD COLUMN undo_id uuid,
  ADD COLUMN undone_at timestamptz,
  ADD CONSTRAINT inbox_actions_undo CHECK ((undo_id IS NULL) = (undone_at IS NULL));

-- The state poll walks each account's changes in (updated_at, id) order; the
-- unresolved count reads each account's imports by status.
CREATE INDEX inbox_actions_owner_updated ON public.inbox_actions (owner_id, updated_at, id);
CREATE INDEX inbox_imports_owner_status ON public.inbox_imports (owner_id, status);

-- ── Actions v1 payload check (CONTRACT §8) ─────────────────────────────────

-- One value of an action payload against one rule of contract.ts:
-- 'text' a string of 1 to p_max characters (code points); 'uuid'; 'day' a
-- real calendar day YYYY-MM-DD (validCalendarDay); 'instant' TIMESTAMP as
-- V8's Date.parse takes it (month 1-12, day 1-31 whatever the month, 24:00:00
-- only on the hour, offset hours under 24); 'minor' a safe integer >= 0;
-- 'positive' a number JavaScript reads as positive and finite (between the
-- smallest subnormal and the largest double, so it neither rounds to 0 nor
-- overflows to Infinity); 'count' an integer from 1 to p_max; 'url' an http
-- or https URL of at most 2,048 characters. Numbers are compared exactly, so
-- a rule never accepts what JSON.parse would round out of range. The URL rule
-- is a strict subset of WHATWG parsing (validUrl): an ASCII host (punycode, as
-- new URL().href writes it), an optional port up to 65535, and no space or
-- control character anywhere; a host ending in a number must be a plain
-- dotted quad. So a URL accepted here always passes validUrl, while
-- userinfo, IPv6 literals, Unicode hosts, "https:host" and unencoded spaces
-- are refused here though validUrl takes them.
CREATE FUNCTION public.inbox_payload_value_ok(p_rule text, p_value jsonb, p_max integer DEFAULT NULL)
RETURNS boolean
LANGUAGE plpgsql IMMUTABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v text;
  m text[];
  n numeric;
  y integer;
  mo integer;
  v_last text;
BEGIN
  IF p_value IS NULL THEN
    RETURN false;
  END IF;
  IF p_rule IN ('minor', 'positive', 'count') THEN
    IF jsonb_typeof(p_value) <> 'number' THEN
      RETURN false;
    END IF;
    n := (p_value #>> '{}')::numeric;
    IF p_rule = 'positive' THEN
      RETURN n >= 4.9406564584124654e-324 AND n <= 1.7976931348623157e308;
    ELSIF p_rule = 'count' THEN
      RETURN n >= 1 AND n <= p_max AND n = trunc(n);
    END IF;
    RETURN n >= 0 AND n <= 9007199254740991 AND n = trunc(n);
  END IF;
  IF jsonb_typeof(p_value) <> 'string' THEN
    RETURN false;
  END IF;
  v := p_value #>> '{}';
  CASE p_rule
  WHEN 'text' THEN
    RETURN char_length(v) BETWEEN 1 AND p_max;
  WHEN 'uuid' THEN
    RETURN v ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$';
  WHEN 'day' THEN
    m := regexp_match(v, '^([0-9]{4})-([0-9]{2})-([0-9]{2})$');
    IF m IS NULL THEN
      RETURN false;
    END IF;
    y := m[1]::integer;
    mo := m[2]::integer;
    -- The proleptic Gregorian calendar, as JavaScript's Date (year 0 is a leap year).
    RETURN mo BETWEEN 1 AND 12 AND m[3]::integer BETWEEN 1 AND CASE
      WHEN mo = 2 THEN CASE WHEN (y % 4 = 0 AND y % 100 <> 0) OR y % 400 = 0 THEN 29 ELSE 28 END
      WHEN mo IN (4, 6, 9, 11) THEN 30 ELSE 31 END;
  WHEN 'instant' THEN
    m := regexp_match(v, '^[0-9]{4}-([0-9]{2})-([0-9]{2})T([0-9]{2}):([0-9]{2}):([0-9]{2})(\.([0-9]{1,3}))?(Z|[+-]([0-9]{2}):([0-9]{2}))$');
    IF m IS NULL THEN
      RETURN false;
    END IF;
    RETURN m[1]::integer BETWEEN 1 AND 12 AND m[2]::integer BETWEEN 1 AND 31 AND m[4]::integer <= 59 AND m[5]::integer <= 59
      AND (m[3]::integer <= 23 OR (m[3]::integer = 24 AND m[4]::integer = 0 AND m[5]::integer = 0 AND COALESCE(m[7]::integer, 0) = 0))
      AND (m[8] = 'Z' OR (m[9]::integer <= 23 AND m[10]::integer <= 59));
  WHEN 'url' THEN
    IF char_length(v) NOT BETWEEN 1 AND 2048 THEN
      RETURN false;
    END IF;
    m := regexp_match(v, '^https?://([a-z0-9._-]+)(:([0-9]{0,5}))?([/?#][^\u0001- \u007f-\u009f]*)?$', 'i');
    IF m IS NULL OR (CASE WHEN m[3] <> '' THEN m[3]::integer > 65535 ELSE false END) THEN
      RETURN false;
    END IF;
    -- WHATWG parses a host whose last label is a number as IPv4.
    v_last := substring(regexp_replace(m[1], '\.$', '') FROM '([^.]*)$');
    IF v_last ~ '^[0-9]+$' OR v_last ~* '^0x[0-9a-f]*$' THEN
      RETURN m[1] ~ '^((25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])\.){3}(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])$';
    END IF;
    RETURN true;
  ELSE
    RETURN false;
  END CASE;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_payload_value_ok(text, jsonb, integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_payload_value_ok(text, jsonb, integer) TO service_role;

-- Why an action payload fails CONTRACT §8, or null when it passes: the SQL
-- twin of contract.ts validateActionPayload(kind, payload), which the worker
-- also runs before it stores an action and the device before it applies one
-- (supabase/tests/inbox-device-rpcs.test.mjs checks the two agree). Unknown
-- kinds fail, so a later kind can't be approved until its schema is added
-- here. Every object level is closed (unknown keys fail) and no key may name
-- an owner, at any depth.
CREATE FUNCTION public.inbox_action_payload_error(p_kind text, p_payload jsonb)
RETURNS text
LANGUAGE plpgsql IMMUTABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_ids jsonb;
  v jsonb;
  e jsonb;
  t jsonb;
  f text;
BEGIN
  IF p_kind IS NULL OR p_kind NOT IN ('trip.add_plans', 'receipt.create', 'recipe.create', 'list.add_link') THEN
    RETURN format('Unknown action kind: %s.', p_kind);
  END IF;
  IF p_payload IS NULL OR jsonb_typeof(p_payload) <> 'object' THEN
    RETURN 'An action payload must be an object.';
  END IF;
  -- contract.ts findOwnerField: the keys of every object down to depth 8, compared without case, "_" or "-".
  IF EXISTS (
    WITH RECURSIVE walk(val, depth) AS (
      SELECT p_payload, 0
      UNION ALL
      SELECT c.val, w.depth + 1 FROM walk w
      CROSS JOIN LATERAL (
        SELECT o.value FROM jsonb_each(CASE WHEN jsonb_typeof(w.val) = 'object' THEN w.val END) o
        UNION ALL
        SELECT a.value FROM jsonb_array_elements(CASE WHEN jsonb_typeof(w.val) = 'array' THEN w.val END) a
      ) c(val)
      WHERE w.depth < 8)
    SELECT 1 FROM walk w CROSS JOIN LATERAL jsonb_object_keys(CASE WHEN jsonb_typeof(w.val) = 'object' THEN w.val END) k
    WHERE lower(translate(k, '_-', '')) IN ('owner', 'ownerid', 'ownerref', 'userid', 'user', 'uid', 'accountid', 'account',
                                            'createdby', 'sub', 'tenant', 'tenantid')) THEN
    RETURN 'An action payload must not name an owner.';
  END IF;
  v_ids := p_payload -> 'new_ids';
  IF jsonb_typeof(v_ids) IS DISTINCT FROM 'object' THEN
    RETURN 'new_ids is required.';
  END IF;

  IF p_kind = 'trip.add_plans' THEN
    IF EXISTS (SELECT 1 FROM jsonb_object_keys(p_payload) k WHERE k NOT IN ('new_ids', 'new_trip', 'plans'))
       OR EXISTS (SELECT 1 FROM jsonb_object_keys(v_ids) k WHERE k NOT IN ('trip', 'plans')) THEN
      RETURN 'Unknown field in trip.add_plans.';
    END IF;
    v := p_payload -> 'plans';
    IF jsonb_typeof(v) IS DISTINCT FROM 'array' OR (CASE WHEN jsonb_typeof(v) = 'array' THEN jsonb_array_length(v) NOT BETWEEN 1 AND 20 END) THEN
      RETURN 'plans must hold 1 to 20 plans.';
    END IF;
    e := v_ids -> 'plans';
    IF jsonb_typeof(e) IS DISTINCT FROM 'array' OR (CASE WHEN jsonb_typeof(e) = 'array' THEN
         jsonb_array_length(e) <> jsonb_array_length(v)
         OR EXISTS (SELECT 1 FROM jsonb_array_elements(e) x WHERE NOT public.inbox_payload_value_ok('uuid', x))
         OR (SELECT count(DISTINCT lower(x #>> '{}')) FROM jsonb_array_elements(e) x) <> jsonb_array_length(e) END) THEN
      RETURN 'new_ids.plans must be one distinct UUID per plan.';
    END IF;
    IF (p_payload ? 'new_trip') <> (v_ids ? 'trip') THEN
      RETURN 'new_trip and new_ids.trip go together.';
    END IF;
    IF v_ids ? 'trip' AND NOT public.inbox_payload_value_ok('uuid', v_ids -> 'trip') THEN
      RETURN 'new_ids.trip must be a UUID.';
    END IF;
    IF p_payload ? 'new_trip' THEN
      t := p_payload -> 'new_trip';
      IF jsonb_typeof(t) IS DISTINCT FROM 'object'
         OR EXISTS (SELECT 1 FROM jsonb_object_keys(CASE WHEN jsonb_typeof(t) = 'object' THEN t END) k
                    WHERE k NOT IN ('title', 'destination', 'start_date', 'end_date')) THEN
        RETURN 'new_trip is not valid.';
      END IF;
      IF NOT public.inbox_payload_value_ok('text', t -> 'title', 200)
         OR (t ? 'destination' AND NOT public.inbox_payload_value_ok('text', t -> 'destination', 200)) THEN
        RETURN 'new_trip is not valid.';
      END IF;
      IF (t ? 'start_date' AND NOT public.inbox_payload_value_ok('day', t -> 'start_date'))
         OR (t ? 'end_date' AND NOT public.inbox_payload_value_ok('day', t -> 'end_date')) THEN
        RETURN 'new_trip dates must be YYYY-MM-DD.';
      END IF;
    END IF;
    -- A plan prints a time (starts_at, ends_at) or only a day (start_date,
    -- end_date), never both for the same end: a date-only plan is untimed.
    FOR e IN SELECT x FROM jsonb_array_elements(v) x LOOP
      IF jsonb_typeof(e) <> 'object'
         OR EXISTS (SELECT 1 FROM jsonb_object_keys(CASE WHEN jsonb_typeof(e) = 'object' THEN e END) k
                    WHERE k NOT IN ('kind', 'title', 'starts_at', 'ends_at', 'start_date', 'end_date', 'place', 'reference')) THEN
        RETURN 'A plan is not valid.';
      END IF;
      IF jsonb_typeof(e -> 'kind') IS DISTINCT FROM 'string' OR (e ->> 'kind') NOT IN ('flight', 'hotel', 'train', 'event', 'other')
         OR NOT public.inbox_payload_value_ok('text', e -> 'title', 200) THEN
        RETURN 'A plan needs a kind and a title.';
      END IF;
      IF (e ? 'start_date' AND NOT public.inbox_payload_value_ok('day', e -> 'start_date'))
         OR (e ? 'end_date' AND NOT public.inbox_payload_value_ok('day', e -> 'end_date')) THEN
        RETURN 'A plan date must be YYYY-MM-DD.';
      END IF;
      IF (e ? 'starts_at' AND e ? 'start_date') OR (e ? 'ends_at' AND e ? 'end_date') THEN
        RETURN 'A plan has a time or a date, not both.';
      END IF;
      IF (e ? 'starts_at' AND NOT public.inbox_payload_value_ok('instant', e -> 'starts_at'))
         OR (e ? 'ends_at' AND NOT public.inbox_payload_value_ok('instant', e -> 'ends_at'))
         OR (e ? 'place' AND NOT public.inbox_payload_value_ok('text', e -> 'place', 300))
         OR (e ? 'reference' AND NOT public.inbox_payload_value_ok('text', e -> 'reference', 100)) THEN
        RETURN 'A plan is not valid.';
      END IF;
    END LOOP;

  ELSIF p_kind = 'receipt.create' THEN
    IF EXISTS (SELECT 1 FROM jsonb_object_keys(p_payload) k
               WHERE k NOT IN ('new_ids', 'merchant', 'purchased_on', 'currency', 'total_minor', 'items'))
       OR EXISTS (SELECT 1 FROM jsonb_object_keys(v_ids) k WHERE k NOT IN ('receipt', 'items')) THEN
      RETURN 'Unknown field in receipt.create.';
    END IF;
    IF NOT public.inbox_payload_value_ok('uuid', v_ids -> 'receipt') THEN
      RETURN 'new_ids.receipt must be a UUID.';
    END IF;
    v := p_payload -> 'items';
    IF jsonb_typeof(v) IS DISTINCT FROM 'array' OR (CASE WHEN jsonb_typeof(v) = 'array' THEN jsonb_array_length(v) > 200 END) THEN
      RETURN 'items must hold at most 200 lines.';
    END IF;
    e := v_ids -> 'items';
    IF jsonb_typeof(e) IS DISTINCT FROM 'array' OR (CASE WHEN jsonb_typeof(e) = 'array' THEN
         jsonb_array_length(e) <> jsonb_array_length(v)
         OR EXISTS (SELECT 1 FROM jsonb_array_elements(e) x WHERE NOT public.inbox_payload_value_ok('uuid', x))
         OR (SELECT count(DISTINCT lower(x #>> '{}')) FROM jsonb_array_elements(e) x) <> jsonb_array_length(e) END) THEN
      RETURN 'new_ids.items must be one distinct UUID per line.';
    END IF;
    IF NOT public.inbox_payload_value_ok('text', p_payload -> 'merchant', 200) THEN
      RETURN 'merchant is required.';
    END IF;
    IF NOT public.inbox_payload_value_ok('day', p_payload -> 'purchased_on') THEN
      RETURN 'purchased_on must be YYYY-MM-DD.';
    END IF;
    IF jsonb_typeof(p_payload -> 'currency') IS DISTINCT FROM 'string' OR (p_payload ->> 'currency') !~ '^[A-Z]{3}$' THEN
      RETURN 'currency must be an ISO 4217 code.';
    END IF;
    IF NOT public.inbox_payload_value_ok('minor', p_payload -> 'total_minor') THEN
      RETURN 'total_minor must be a non-negative integer of minor units.';
    END IF;
    FOR e IN SELECT x FROM jsonb_array_elements(v) x LOOP
      IF jsonb_typeof(e) <> 'object'
         OR EXISTS (SELECT 1 FROM jsonb_object_keys(CASE WHEN jsonb_typeof(e) = 'object' THEN e END) k
                    WHERE k NOT IN ('name', 'quantity', 'total_minor'))
         OR NOT public.inbox_payload_value_ok('text', e -> 'name', 300) OR NOT public.inbox_payload_value_ok('minor', e -> 'total_minor') THEN
        RETURN 'A receipt line is not valid.';
      END IF;
      IF e ? 'quantity' AND NOT public.inbox_payload_value_ok('positive', e -> 'quantity') THEN
        RETURN 'quantity must be positive.';
      END IF;
    END LOOP;

  ELSIF p_kind = 'recipe.create' THEN
    IF EXISTS (SELECT 1 FROM jsonb_object_keys(p_payload) k
               WHERE k NOT IN ('new_ids', 'title', 'source_url', 'servings', 'ingredients', 'steps', 'suggested_items'))
       OR EXISTS (SELECT 1 FROM jsonb_object_keys(v_ids) k WHERE k <> 'recipe') THEN
      RETURN 'Unknown field in recipe.create.';
    END IF;
    IF NOT public.inbox_payload_value_ok('uuid', v_ids -> 'recipe') THEN
      RETURN 'new_ids.recipe must be a UUID.';
    END IF;
    IF NOT public.inbox_payload_value_ok('text', p_payload -> 'title', 300) THEN
      RETURN 'title is required.';
    END IF;
    IF p_payload ? 'source_url' AND NOT public.inbox_payload_value_ok('url', p_payload -> 'source_url') THEN
      RETURN 'source_url must be an http or https URL.';
    END IF;
    IF p_payload ? 'servings' AND NOT public.inbox_payload_value_ok('count', p_payload -> 'servings', 1000) THEN
      RETURN 'servings is not valid.';
    END IF;
    FOREACH f IN ARRAY ARRAY['ingredients', 'steps'] LOOP
      t := p_payload -> f;
      IF jsonb_typeof(t) IS DISTINCT FROM 'array' OR (CASE WHEN jsonb_typeof(t) = 'array' THEN jsonb_array_length(t) > 200
           OR EXISTS (SELECT 1 FROM jsonb_array_elements(t) x WHERE NOT public.inbox_payload_value_ok('text', x, 2000)) END) THEN
        RETURN f || ' must be a list of text lines.';
      END IF;
    END LOOP;
    IF p_payload ? 'suggested_items' THEN
      v := p_payload -> 'suggested_items';
      IF jsonb_typeof(v) IS DISTINCT FROM 'array' OR (CASE WHEN jsonb_typeof(v) = 'array' THEN jsonb_array_length(v) > 200
           OR EXISTS (SELECT 1 FROM jsonb_array_elements(v) x
                      WHERE jsonb_typeof(x) <> 'object'
                         OR EXISTS (SELECT 1 FROM jsonb_object_keys(CASE WHEN jsonb_typeof(x) = 'object' THEN x END) k WHERE k NOT IN ('name', 'status'))
                         OR NOT public.inbox_payload_value_ok('text', x -> 'name', 200)
                         OR jsonb_typeof(x -> 'status') IS DISTINCT FROM 'string'
                         OR (x ->> 'status') NOT IN ('on_list', 'not_on_list')) END) THEN
        RETURN 'suggested_items is not valid.';
      END IF;
    END IF;

  ELSE -- list.add_link
    IF EXISTS (SELECT 1 FROM jsonb_object_keys(p_payload) k WHERE k NOT IN ('new_ids', 'url', 'title', 'list_hint'))
       OR EXISTS (SELECT 1 FROM jsonb_object_keys(v_ids) k WHERE k <> 'item') THEN
      RETURN 'Unknown field in list.add_link.';
    END IF;
    IF NOT public.inbox_payload_value_ok('uuid', v_ids -> 'item') THEN
      RETURN 'new_ids.item must be a UUID.';
    END IF;
    IF NOT public.inbox_payload_value_ok('url', p_payload -> 'url') THEN
      RETURN 'url must be an http or https URL.';
    END IF;
    IF (p_payload ? 'title' AND NOT public.inbox_payload_value_ok('text', p_payload -> 'title', 500))
       OR (p_payload ? 'list_hint' AND NOT public.inbox_payload_value_ok('text', p_payload -> 'list_hint', 200)) THEN
      RETURN 'title or list_hint is not valid.';
    END IF;
  END IF;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_action_payload_error(text, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_action_payload_error(text, jsonb) TO service_role;

-- No action is approved, claimed or applied with a payload that fails §8: the
-- worker's auto-approved insert is refused, and so is a confirmation of a
-- proposal whose payload fails (the user corrects it instead). A proposed
-- action is not checked here; the worker checks it with contract.ts first.
CREATE FUNCTION public.inbox_check_action_payload()
RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
DECLARE
  v_error text;
BEGIN
  IF NEW.state NOT IN ('approved', 'applying', 'applied') THEN
    RETURN NEW;
  END IF;
  -- Already checked: still past approval with the same kind and payload.
  IF TG_OP = 'UPDATE' THEN
    IF OLD.state IN ('approved', 'applying', 'applied') AND NEW.payload IS NOT DISTINCT FROM OLD.payload
       AND NEW.kind IS NOT DISTINCT FROM OLD.kind THEN
      RETURN NEW;
    END IF;
  END IF;
  v_error := public.inbox_action_payload_error(NEW.kind, NEW.payload);
  IF v_error IS NOT NULL THEN
    RAISE EXCEPTION 'Invalid inbox action payload' USING ERRCODE = '22023', HINT = 'invalid_payload', DETAIL = v_error;
  END IF;
  RETURN NEW;
END;
$$;
-- Firing a trigger checks no EXECUTE; nobody calls it directly.
REVOKE ALL ON FUNCTION public.inbox_check_action_payload() FROM PUBLIC, anon, authenticated, service_role;
CREATE TRIGGER inbox_actions_payload BEFORE INSERT OR UPDATE OF state, payload, kind ON public.inbox_actions
  FOR EACH ROW EXECUTE FUNCTION public.inbox_check_action_payload();

-- ── Helpers (service role only) ─────────────────────────────────────────────

-- An import as the apps read it: no text body (a 200-character preview of a
-- text import), no hash, no capture key; the retained original, if any.
CREATE FUNCTION public.inbox_import_json(p_import uuid)
RETURNS jsonb
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT jsonb_build_object(
    'id', i.id, 'capture_id', i.capture_id, 'item_id', i.item_id, 'channel', i.channel, 'kind', i.kind,
    'status', i.status, 'lane', i.lane, 'domain', i.domain, 'duplicate_of', i.duplicate_of, 'source', i.source,
    'url', i.url, 'text_preview', left(i.text_body, 200), 'device_id', i.device_id, 'captured_at', i.captured_at,
    'last_error', i.last_error, 'retain_until', i.retain_until, 'resolved_at', i.resolved_at,
    'created_at', i.created_at, 'updated_at', i.updated_at,
    'original', (SELECT jsonb_build_object('attachment_id', a.id, 'mime', a.sniffed_mime, 'byte_size', a.byte_size, 'page_count', a.page_count)
                 FROM public.inbox_attachments a
                 WHERE a.import_id = i.id AND a.owner_id = i.owner_id AND a.deleted_at IS NULL
                 ORDER BY a.created_at, a.id LIMIT 1))
  FROM public.inbox_imports i WHERE i.id = p_import;
$$;
REVOKE ALL ON FUNCTION public.inbox_import_json(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_import_json(uuid) TO service_role;

-- An action as the apps read it (every column but owner_id).
CREATE FUNCTION public.inbox_action_json(p_action uuid)
RETURNS jsonb
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT jsonb_build_object(
    'id', a.id, 'import_id', a.import_id, 'extraction_version', a.extraction_version, 'ordinal', a.ordinal,
    'kind', a.kind, 'payload', a.payload, 'match', a.match, 'question', a.question, 'policy', a.policy,
    'state', a.state, 'version', a.version, 'claim_device', a.claim_device, 'claim_until', a.claim_until,
    'applied_ids', a.applied_ids, 'undo_id', a.undo_id, 'undone_at', a.undone_at,
    'created_at', a.created_at, 'updated_at', a.updated_at)
  FROM public.inbox_actions a WHERE a.id = p_action;
$$;
REVOKE ALL ON FUNCTION public.inbox_action_json(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_action_json(uuid) TO service_role;

-- How many of p_user's imports need them (the toolbar badge, brief §1:
-- unresolved items, not every import): needs_review ("Needs You"), failed
-- ("Couldn't Read") and the two holds ("On Hold"), as the iOS status model's
-- isUnresolved. In-flight (received, queued, processing), ready (organised,
-- waiting for a device to apply it), duplicate and the resolved statuses
-- (filed, dismissed, undone) don't count.
CREATE FUNCTION public.inbox_unresolved(p_user uuid)
RETURNS integer
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT count(*)::integer FROM public.inbox_imports i
  WHERE i.owner_id = p_user AND i.status IN ('needs_review', 'failed', 'quota_held', 'consent_held');
$$;
REVOKE ALL ON FUNCTION public.inbox_unresolved(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_unresolved(uuid) TO service_role;

-- Brings an import's status in line with its live actions (the header's
-- rule), stamping resolved_at when it reaches filed, dismissed or undone and
-- clearing it when it leaves them; the status after. An import still in
-- received, queued, processing or a terminal worker state is left alone.
CREATE FUNCTION public.inbox_refresh_import(p_import uuid)
RETURNS text
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_status text;
  v_next text;
BEGIN
  SELECT i.status INTO v_status FROM public.inbox_imports i WHERE i.id = p_import FOR UPDATE;
  IF NOT FOUND OR v_status NOT IN ('needs_review', 'ready', 'filed', 'dismissed', 'undone') THEN
    RETURN v_status;
  END IF;
  SELECT CASE
    WHEN bool_or(a.state = 'proposed') THEN 'needs_review'
    WHEN bool_or(a.state IN ('approved', 'applying')) THEN 'ready'
    WHEN bool_or(a.state = 'applied') THEN 'filed'
    WHEN bool_or(a.state = 'undone') THEN 'undone'
    WHEN bool_or(a.state = 'dismissed') THEN 'dismissed' END
  INTO v_next
  FROM public.inbox_actions a WHERE a.import_id = p_import AND a.state <> 'superseded';
  IF v_next IS NULL OR v_next = v_status THEN
    RETURN v_status;
  END IF;
  UPDATE public.inbox_imports i SET status = v_next,
    resolved_at = CASE WHEN v_next IN ('filed', 'dismissed', 'undone') THEN now() END
  WHERE i.id = p_import;
  RETURN v_next;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_refresh_import(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_refresh_import(uuid) TO service_role;

-- Locks action p_action of p_owner for a change, its import first (the lock
-- order of every inbox writer), and returns it. Another account's action and
-- no action are the same 'not_found' (P0002).
CREATE FUNCTION public.inbox_lock_action(p_action uuid, p_owner uuid)
RETURNS public.inbox_actions
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_import uuid;
  v_action public.inbox_actions%ROWTYPE;
BEGIN
  SELECT a.import_id INTO v_import FROM public.inbox_actions a WHERE a.id = p_action AND a.owner_id = p_owner;
  IF FOUND THEN
    PERFORM 1 FROM public.inbox_imports i WHERE i.id = v_import FOR UPDATE;
    SELECT * INTO v_action FROM public.inbox_actions a WHERE a.id = p_action AND a.owner_id = p_owner FOR UPDATE;
  END IF;
  IF v_action.id IS NULL THEN
    RAISE EXCEPTION 'Inbox action not found' USING ERRCODE = 'P0002', HINT = 'not_found';
  END IF;
  RETURN v_action;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_lock_action(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_lock_action(uuid, uuid) TO service_role;

-- ── Device RPCs (authenticated clients) ─────────────────────────────────────
--
-- Refusals raise with HINT = the error code, and a JSON DETAIL where it helps:
-- - 'account_unavailable' (42501): no session, or the account's deletion has started;
-- - 'invalid_request' (22023): a missing or malformed argument;
-- - 'invalid_payload' (22023): a payload fails CONTRACT §8; DETAIL is the reason;
-- - 'not_found' (P0002): no such action of the caller's (another account's is the same);
-- - 'stale_version' (P0001): DETAIL {"version", "state"} as they are now;
-- - 'claimed' (P0001): another device holds the lease; DETAIL {"claim_device", "claim_until"};
-- - 'already_applied' (P0001): a claim of an applied action;
-- - 'invalid_state' (P0001): the action's state doesn't allow it; DETAIL {"state"}.
-- The four writers answer {action, import, unresolved}: the action and its
-- import as inbox_state shows them, and the caller's unresolved count.

-- The caller's imports and actions changed since cursor p_since (null: from
-- the beginning), at most p_limit rows (1 to 200, both kinds together) in
-- (updated_at, id) order: {cursor, more, unresolved, counts, imports,
-- actions, server_time}. Pass cursor back as p_since; while more is true, call
-- again straight away. The cursor is opaque. Once a call is caught up, the
-- cursor steps back two minutes, so a row whose transaction committed after a
-- later one started is still delivered; rows can therefore arrive more than
-- once, and the device upserts them by id. counts is the number of the
-- caller's imports in each status they have.
CREATE FUNCTION public.inbox_state(p_since text DEFAULT NULL, p_limit integer DEFAULT 100)
RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_from timestamptz := '-infinity';
  v_from_id uuid := '00000000-0000-0000-0000-000000000000';
  v_kinds text[];
  v_ats timestamptz[];
  v_ids uuid[];
  v_more boolean;
  v_at timestamptz;
  v_id uuid := '00000000-0000-0000-0000-000000000000';
  v_counts jsonb;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_limit IS NULL OR p_limit NOT BETWEEN 1 AND 200
     OR p_since !~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\.[0-9]{6}Z\|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' THEN
    RAISE EXCEPTION 'Invalid inbox state request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF p_since IS NOT NULL THEN
    BEGIN
      v_from := split_part(p_since, '|', 1)::timestamptz;
    EXCEPTION WHEN datetime_field_overflow OR invalid_datetime_format THEN
      RAISE EXCEPTION 'Invalid inbox state request' USING ERRCODE = '22023', HINT = 'invalid_request';
    END;
    v_from_id := split_part(p_since, '|', 2)::uuid;
  END IF;

  SELECT COALESCE(array_agg(c.kind ORDER BY c.at, c.id), '{}'), COALESCE(array_agg(c.at ORDER BY c.at, c.id), '{}'),
         COALESCE(array_agg(c.id ORDER BY c.at, c.id), '{}')
  INTO v_kinds, v_ats, v_ids
  FROM (
    SELECT u.kind, u.at, u.id FROM (
      SELECT 'import' AS kind, i.updated_at AS at, i.id FROM public.inbox_imports i
      WHERE i.owner_id = v_uid AND (i.updated_at, i.id) > (v_from, v_from_id)
      UNION ALL
      SELECT 'action', a.updated_at, a.id FROM public.inbox_actions a
      WHERE a.owner_id = v_uid AND (a.updated_at, a.id) > (v_from, v_from_id)) u
    ORDER BY u.at, u.id LIMIT p_limit + 1) c;
  v_more := cardinality(v_ids) > p_limit;
  IF v_more THEN
    v_at := v_ats[p_limit];
    v_id := v_ids[p_limit];
  ELSE
    v_at := now() - interval '2 minutes';
  END IF;

  SELECT COALESCE(jsonb_object_agg(s.status, s.n), '{}'::jsonb) INTO v_counts
  FROM (SELECT i.status, count(*) AS n FROM public.inbox_imports i WHERE i.owner_id = v_uid GROUP BY i.status) s;
  RETURN json_build_object(
    'cursor', to_char(v_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"') || '|' || v_id::text,
    'more', v_more,
    'unresolved', public.inbox_unresolved(v_uid),
    'counts', v_counts,
    'imports', COALESCE((SELECT jsonb_agg(public.inbox_import_json(x.id) ORDER BY x.n)
                         FROM unnest(v_kinds[1:p_limit], v_ids[1:p_limit]) WITH ORDINALITY x(kind, id, n) WHERE x.kind = 'import'), '[]'::jsonb),
    'actions', COALESCE((SELECT jsonb_agg(public.inbox_action_json(x.id) ORDER BY x.n)
                         FROM unnest(v_kinds[1:p_limit], v_ids[1:p_limit]) WITH ORDINALITY x(kind, id, n) WHERE x.kind = 'action'), '[]'::jsonb),
    'server_time', now());
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_state(text, integer) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_state(text, integer) TO authenticated;

-- The user's decision on action p_action, read at version p_version:
-- - 'confirm' a proposed action: approved, as proposed;
-- - 'correct' a proposed or approved action: approved with p_payload, which
--   must pass CONTRACT §8. The ids stay the server's: an id in p_payload's
--   new_ids that the stored payload allocated in the same slot is kept, any
--   other is replaced by a fresh one, and the answer carries the payload as
--   stored, which the device applies;
-- - 'dismiss' a proposed or approved action;
-- - 'needs_review': an approved action goes back to proposed.
-- p_payload is required for 'correct' and refused otherwise. A version other
-- than the current one is 'stale_version' (a retry of a decision that already
-- landed is answered that way too; DETAIL says where it stands). An action a
-- device has claimed ('applying') is 'claimed' until it is applied: undo it then.
CREATE FUNCTION public.inbox_decide(p_action uuid, p_decision text, p_payload jsonb DEFAULT NULL, p_version integer DEFAULT NULL)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_action public.inbox_actions%ROWTYPE;
  v_old jsonb;
  v_ids jsonb;
  v_payload jsonb;
  v_error text;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_decision IS NULL OR p_decision NOT IN ('confirm', 'correct', 'dismiss', 'needs_review') OR p_version IS NULL
     OR (p_decision = 'correct') <> (p_payload IS NOT NULL) THEN
    RAISE EXCEPTION 'Invalid inbox decision' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_action := public.inbox_lock_action(p_action, v_uid);
  IF v_action.version <> p_version THEN
    RAISE EXCEPTION 'The inbox action has changed' USING ERRCODE = 'P0001', HINT = 'stale_version',
      DETAIL = json_build_object('version', v_action.version, 'state', v_action.state)::text;
  END IF;
  IF v_action.state = 'applying' THEN
    RAISE EXCEPTION 'The inbox action is being applied' USING ERRCODE = 'P0001', HINT = 'claimed',
      DETAIL = json_build_object('claim_device', v_action.claim_device, 'claim_until', v_action.claim_until)::text;
  END IF;
  IF NOT ((v_action.state = 'proposed' AND p_decision IN ('confirm', 'correct', 'dismiss'))
          OR (v_action.state = 'approved' AND p_decision IN ('correct', 'dismiss', 'needs_review'))) THEN
    RAISE EXCEPTION 'The inbox action can''t take that decision now' USING ERRCODE = 'P0001', HINT = 'invalid_state',
      DETAIL = json_build_object('state', v_action.state)::text;
  END IF;

  v_payload := v_action.payload;
  IF p_decision = 'correct' THEN
    v_error := CASE WHEN octet_length(p_payload::text) > 65536 THEN 'The payload is over 64 KiB.'
                    ELSE public.inbox_action_payload_error(v_action.kind, p_payload) END;
    IF v_error IS NOT NULL THEN
      RAISE EXCEPTION 'Invalid inbox action payload' USING ERRCODE = '22023', HINT = 'invalid_payload', DETAIL = v_error;
    END IF;
    -- Keep the ids the server allocated, slot by slot; replace any other.
    v_old := CASE WHEN jsonb_typeof(v_action.payload -> 'new_ids') = 'object' THEN v_action.payload -> 'new_ids' ELSE '{}'::jsonb END;
    SELECT jsonb_object_agg(o.key, CASE WHEN jsonb_typeof(o.value) = 'array' THEN
        (SELECT COALESCE(jsonb_agg(to_jsonb(CASE WHEN lower(e.x) IN (
            SELECT lower(k.x) FROM jsonb_array_elements_text(CASE WHEN jsonb_typeof(v_old -> o.key) = 'array' THEN v_old -> o.key END) k(x))
          THEN lower(e.x) ELSE gen_random_uuid()::text END) ORDER BY e.n), '[]'::jsonb)
         FROM jsonb_array_elements_text(o.value) WITH ORDINALITY e(x, n))
      ELSE to_jsonb(CASE WHEN jsonb_typeof(v_old -> o.key) = 'string' AND lower(o.value #>> '{}') = lower(v_old ->> o.key)
                         THEN lower(o.value #>> '{}') ELSE gen_random_uuid()::text END) END)
    INTO v_ids FROM jsonb_each(p_payload -> 'new_ids') o;
    v_payload := jsonb_set(p_payload, '{new_ids}', v_ids);
  END IF;

  UPDATE public.inbox_actions a SET payload = v_payload, version = a.version + 1,
    state = CASE p_decision WHEN 'dismiss' THEN 'dismissed' WHEN 'needs_review' THEN 'proposed' ELSE 'approved' END
  WHERE a.id = v_action.id RETURNING * INTO v_action;
  PERFORM public.inbox_record_event(v_uid, v_action.import_id, 'user',
    'action.' || CASE p_decision WHEN 'confirm' THEN 'confirmed' WHEN 'correct' THEN 'corrected' WHEN 'dismiss' THEN 'dismissed'
                 ELSE 'reopened' END,
    jsonb_build_object('action_id', v_action.id, 'version', v_action.version));
  PERFORM public.inbox_refresh_import(v_action.import_id);
  RETURN json_build_object('action', public.inbox_action_json(v_action.id), 'import', public.inbox_import_json(v_action.import_id),
    'unresolved', public.inbox_unresolved(v_uid));
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_decide(uuid, text, jsonb, integer) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_decide(uuid, text, jsonb, integer) TO authenticated;

-- Device p_device (the app's device id) takes a 24-hour lease on approved
-- action p_action before applying it (PLAN.md §7): state applying,
-- claim_device and claim_until set. While the lease is live no other device
-- can claim ('claimed'); the holder claiming again renews it (no new
-- version). Once it has expired any device may claim it again (a reclaim):
-- before inserting anything, that device checks its AppliedInboxOperation
-- marker and the new_ids, because the first holder may have applied it
-- without acknowledging. An applied action is 'already_applied'; proposed,
-- dismissed, undone and superseded ones are 'invalid_state'.
CREATE FUNCTION public.inbox_claim_apply(p_action uuid, p_device uuid)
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
  IF v_action.state = 'applying' AND v_action.claim_device <> p_device AND v_action.claim_until > now() THEN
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
REVOKE ALL ON FUNCTION public.inbox_claim_apply(uuid, uuid) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_claim_apply(uuid, uuid) TO authenticated;

-- The lease holder p_device applied action p_action (its records and its
-- marker saved together): state applied, the lease cleared. p_applied, if
-- given, is a JSON object from the id of each record the device inserted
-- (one of the payload's new_ids) to that record's fingerprint at insert time
-- (a string of 1 to 128 characters from [A-Za-z0-9+/=_.:-], or null); a
-- device that found the action already applied sends {} or nothing. It is
-- kept as applied_ids, for whichever device undoes the action later. An ack
-- of an action already applied (applied, or undone since) changes nothing
-- and answers with the action as it stands, from any device: a replay is
-- harmless. Otherwise the caller must hold the lease: another device's lease,
-- live or expired, is 'claimed' (a device that finds the action applied
-- without holding the lease claims it first, once it is free, then acks with
-- nothing inserted); an action not being applied is 'invalid_state'.
CREATE FUNCTION public.inbox_ack_applied(p_action uuid, p_device uuid, p_applied jsonb DEFAULT NULL)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_action public.inbox_actions%ROWTYPE;
  v_applied jsonb;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_device IS NULL OR (p_applied IS NOT NULL AND (jsonb_typeof(p_applied) <> 'object' OR octet_length(p_applied::text) > 16384)) THEN
    RAISE EXCEPTION 'Invalid inbox acknowledgement' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_action := public.inbox_lock_action(p_action, v_uid);
  IF v_action.state NOT IN ('applied', 'undone') THEN
    IF v_action.state <> 'applying' THEN
      RAISE EXCEPTION 'The inbox action isn''t being applied' USING ERRCODE = 'P0001', HINT = 'invalid_state',
        DETAIL = json_build_object('state', v_action.state)::text;
    END IF;
    IF v_action.claim_device <> p_device THEN
      RAISE EXCEPTION 'Another device is applying the inbox action' USING ERRCODE = 'P0001', HINT = 'claimed',
        DETAIL = json_build_object('claim_device', v_action.claim_device, 'claim_until', v_action.claim_until)::text;
    END IF;
    -- Each key one of the payload's new_ids, each value a fingerprint or null.
    IF EXISTS (
      SELECT 1 FROM jsonb_each(COALESCE(p_applied, '{}'::jsonb)) r
      WHERE lower(r.key) NOT IN (
              SELECT lower(x.value #>> '{}') FROM jsonb_each(CASE WHEN jsonb_typeof(v_action.payload -> 'new_ids') = 'object'
                                                                  THEN v_action.payload -> 'new_ids' END) s
              CROSS JOIN LATERAL jsonb_array_elements(CASE jsonb_typeof(s.value) WHEN 'array' THEN s.value
                                                           ELSE jsonb_build_array(s.value) END) x)
         OR NOT (jsonb_typeof(r.value) = 'null'
                 OR (jsonb_typeof(r.value) = 'string' AND (r.value #>> '{}') ~ '^[A-Za-z0-9+/=_.:-]{1,128}$'))) THEN
      RAISE EXCEPTION 'Invalid inbox acknowledgement' USING ERRCODE = '22023', HINT = 'invalid_request';
    END IF;
    SELECT COALESCE(jsonb_object_agg(lower(r.key), r.value), '{}'::jsonb) INTO v_applied FROM jsonb_each(COALESCE(p_applied, '{}'::jsonb)) r;
    UPDATE public.inbox_actions a SET state = 'applied', applied_ids = v_applied, claim_device = NULL, claim_until = NULL,
      version = a.version + 1
    WHERE a.id = v_action.id RETURNING * INTO v_action;
    PERFORM public.inbox_record_event(v_uid, v_action.import_id, 'device', 'action.applied',
      jsonb_build_object('action_id', v_action.id, 'version', v_action.version, 'device', p_device,
                         'records', (SELECT count(*) FROM jsonb_object_keys(v_applied))));
    PERFORM public.inbox_refresh_import(v_action.import_id);
  END IF;
  RETURN json_build_object('action', public.inbox_action_json(v_action.id), 'import', public.inbox_import_json(v_action.import_id),
    'unresolved', public.inbox_unresolved(v_uid));
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_ack_applied(uuid, uuid, jsonb) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_ack_applied(uuid, uuid, jsonb) TO authenticated;

-- The user undoes applied action p_action, read at version p_version. The
-- server records the compensation: state undone, a fresh undo_id and
-- undone_at, and an event; it touches no record. Every device then removes
-- the records in applied_ids whose fingerprint is unchanged and keeps any
-- that were edited since (brief §2: a compensating change that never
-- clobbers later edits; the field-level check is the device's), marking the
-- compensation done under undo_id. Repeating an undo that landed (the action
-- undone at p_version + 1) changes nothing and answers the same. Another
-- version is 'stale_version'; an action that isn't applied is 'invalid_state'
-- (dismiss it instead).
CREATE FUNCTION public.inbox_undo(p_action uuid, p_version integer)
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
    RAISE EXCEPTION 'Invalid inbox undo' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_action := public.inbox_lock_action(p_action, v_uid);
  IF NOT (v_action.state = 'undone' AND v_action.version = p_version + 1) THEN
    IF v_action.version <> p_version THEN
      RAISE EXCEPTION 'The inbox action has changed' USING ERRCODE = 'P0001', HINT = 'stale_version',
        DETAIL = json_build_object('version', v_action.version, 'state', v_action.state)::text;
    END IF;
    IF v_action.state <> 'applied' THEN
      RAISE EXCEPTION 'Only an applied inbox action can be undone' USING ERRCODE = 'P0001', HINT = 'invalid_state',
        DETAIL = json_build_object('state', v_action.state)::text;
    END IF;
    UPDATE public.inbox_actions a SET state = 'undone', undo_id = gen_random_uuid(), undone_at = now(), version = a.version + 1
    WHERE a.id = v_action.id RETURNING * INTO v_action;
    PERFORM public.inbox_record_event(v_uid, v_action.import_id, 'user', 'action.undone',
      jsonb_build_object('action_id', v_action.id, 'version', v_action.version, 'undo_id', v_action.undo_id));
    PERFORM public.inbox_refresh_import(v_action.import_id);
  END IF;
  RETURN json_build_object('action', public.inbox_action_json(v_action.id), 'import', public.inbox_import_json(v_action.import_id),
    'unresolved', public.inbox_unresolved(v_uid));
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_undo(uuid, integer) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_undo(uuid, integer) TO authenticated;

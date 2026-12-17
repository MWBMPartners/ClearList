-- Smart Inbox, Part 1: the remaining domains' adapters, second migration
-- (docs/universal-inbox/PLAN.md §9 batch S2-10, CONTRACT.md §16 and §17).
--
-- NOT APPLIED to any database. Until the inbox ships, a fix goes in a later
-- migration (PLAN.md §10); this file is never edited once merged, and it edits
-- no merged migration: both functions below are replaced in place with
-- CREATE OR REPLACE.
-- Needs 20261218110200_inbox_ops and 20261218110300_inbox_domains.
--
-- What it changes:
-- - inbox_action_payload_error (20261218110300): the same body, except that a
--   receipt.create line's quantity must now be a whole number from 1 to 999,
--   the bound the receipt schema, a draft split's lines (S2-09) and the iOS
--   validator keep (S1-L4, server half). Every other payload gets the same
--   answer, word for word; contract.ts validateActionPayload has the same
--   rule and the same message (supabase/tests/inbox-contract-vectors.json);
-- - clearlist_inbox_export (20261218110200): each import's entry also lists
--   its typed drafts ("typed_drafts": every inbox_typed_drafts row of the
--   owner for that import, held or superseded, in (extraction_version,
--   ordinal) order), so the UK GDPR export holds everything stored about the
--   owner (CONTRACT §17.3). The rest of the answer is unchanged.
--
-- Step A. Non-destructive: two functions replaced in place, no table, column,
-- grant or policy changed. The inbox tables are empty until the inbox ships.

-- ── The payload check ───────────────────────────────────────────────────────

CREATE OR REPLACE FUNCTION public.inbox_action_payload_error(p_kind text, p_payload jsonb)
RETURNS text
LANGUAGE plpgsql IMMUTABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_ids jsonb;
  v jsonb;
  e jsonb;
  t jsonb;
  f text;
  a jsonb;
  c jsonb;
  v_seen text[];
  v_fields text[];
BEGIN
  IF p_kind IS NULL OR p_kind NOT IN ('trip.add_plans', 'receipt.create', 'recipe.create', 'list.add_link',
                                      'trip.update_plans', 'trip.cancel_plans', 'receipt.refund',
                                      'expense.create', 'bill.draft_split', 'list.add_items') THEN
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
      IF e ? 'quantity' AND NOT public.inbox_payload_value_ok('count', e -> 'quantity', 999) THEN
        RETURN 'quantity must be a whole number from 1 to 999.';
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

  ELSIF p_kind = 'list.add_link' THEN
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

  -- S2-03: the reconciling kinds. Each names the action whose apply made the records (target.action) and carries
  -- field-level guards (from, to); see CONTRACT §8.
  ELSIF p_kind = 'trip.update_plans' THEN
    IF EXISTS (SELECT 1 FROM jsonb_object_keys(p_payload) k WHERE k NOT IN ('new_ids', 'target', 'plans'))
       OR EXISTS (SELECT 1 FROM jsonb_object_keys(v_ids) k) THEN
      RETURN 'Unknown field in trip.update_plans.';
    END IF;
    t := p_payload -> 'target';
    IF jsonb_typeof(t) IS DISTINCT FROM 'object'
       OR EXISTS (SELECT 1 FROM jsonb_object_keys(CASE WHEN jsonb_typeof(t) = 'object' THEN t END) k WHERE k <> 'action')
       OR NOT public.inbox_payload_value_ok('uuid', t -> 'action') THEN
      RETURN 'target.action must be a UUID.';
    END IF;
    v := p_payload -> 'plans';
    IF jsonb_typeof(v) IS DISTINCT FROM 'array' OR (CASE WHEN jsonb_typeof(v) = 'array' THEN jsonb_array_length(v) NOT BETWEEN 1 AND 20 END) THEN
      RETURN 'plans must hold 1 to 20 plans.';
    END IF;
    v_seen := '{}';
    FOR e IN SELECT x FROM jsonb_array_elements(v) x LOOP
      IF jsonb_typeof(e) <> 'object'
         OR EXISTS (SELECT 1 FROM jsonb_object_keys(CASE WHEN jsonb_typeof(e) = 'object' THEN e END) k WHERE k NOT IN ('id', 'changes'))
         OR NOT public.inbox_payload_value_ok('uuid', CASE WHEN jsonb_typeof(e) = 'object' THEN e -> 'id' END) THEN
        RETURN 'A plan must be {id, changes} with a UUID id.';
      END IF;
      IF lower(e ->> 'id') = ANY (v_seen) THEN
        RETURN 'Each plan appears once.';
      END IF;
      v_seen := v_seen || lower(e ->> 'id');
    END LOOP;
    FOR e IN SELECT x FROM jsonb_array_elements(v) x LOOP
      a := e -> 'changes';
      IF jsonb_typeof(a) IS DISTINCT FROM 'array' OR (CASE WHEN jsonb_typeof(a) = 'array' THEN jsonb_array_length(a) NOT BETWEEN 1 AND 6 END) THEN
        RETURN 'A plan holds 1 to 6 changes.';
      END IF;
      v_fields := '{}';
      FOR c IN SELECT x FROM jsonb_array_elements(a) x LOOP
        IF jsonb_typeof(c) <> 'object'
           OR EXISTS (SELECT 1 FROM jsonb_object_keys(CASE WHEN jsonb_typeof(c) = 'object' THEN c END) k WHERE k NOT IN ('field', 'from', 'to'))
           OR NOT (jsonb_typeof(c) = 'object' AND c ? 'from' AND c ? 'to') THEN
          RETURN 'A change is {field, from, to}.';
        END IF;
        IF jsonb_typeof(c -> 'field') IS DISTINCT FROM 'string'
           OR (c ->> 'field') NOT IN ('title', 'starts_at', 'ends_at', 'start_date', 'end_date', 'place') THEN
          RETURN 'A change names a plan field.';
        END IF;
        f := c ->> 'field';
        IF f = ANY (v_fields) THEN
          RETURN 'A field changes once per plan.';
        END IF;
        v_fields := v_fields || f;
        -- null (unset), or what trip.add_plans takes for the field.
        IF NOT ((jsonb_typeof(c -> 'from') = 'null'
                 OR public.inbox_payload_value_ok(CASE WHEN f IN ('title', 'place') THEN 'text' WHEN f IN ('start_date', 'end_date') THEN 'day' ELSE 'instant' END,
                                                  c -> 'from', CASE f WHEN 'title' THEN 200 WHEN 'place' THEN 300 END))
                AND (jsonb_typeof(c -> 'to') = 'null'
                 OR public.inbox_payload_value_ok(CASE WHEN f IN ('title', 'place') THEN 'text' WHEN f IN ('start_date', 'end_date') THEN 'day' ELSE 'instant' END,
                                                  c -> 'to', CASE f WHEN 'title' THEN 200 WHEN 'place' THEN 300 END))) THEN
          RETURN 'A change value is not valid for its field.';
        END IF;
        IF f = 'title' AND jsonb_typeof(c -> 'to') = 'null' THEN
          RETURN 'A plan keeps its title.';
        END IF;
        IF (c -> 'from') = (c -> 'to') THEN
          RETURN 'A change must change the value.';
        END IF;
      END LOOP;
      IF (EXISTS (SELECT 1 FROM jsonb_array_elements(a) x WHERE x ->> 'field' = 'starts_at' AND jsonb_typeof(x -> 'to') <> 'null')
          AND EXISTS (SELECT 1 FROM jsonb_array_elements(a) x WHERE x ->> 'field' = 'start_date' AND jsonb_typeof(x -> 'to') <> 'null'))
         OR (EXISTS (SELECT 1 FROM jsonb_array_elements(a) x WHERE x ->> 'field' = 'ends_at' AND jsonb_typeof(x -> 'to') <> 'null')
          AND EXISTS (SELECT 1 FROM jsonb_array_elements(a) x WHERE x ->> 'field' = 'end_date' AND jsonb_typeof(x -> 'to') <> 'null')) THEN
        RETURN 'A plan has a time or a date, not both.';
      END IF;
    END LOOP;

  ELSIF p_kind = 'trip.cancel_plans' THEN
    IF EXISTS (SELECT 1 FROM jsonb_object_keys(p_payload) k WHERE k NOT IN ('new_ids', 'target', 'plans', 'refund'))
       OR EXISTS (SELECT 1 FROM jsonb_object_keys(v_ids) k) THEN
      RETURN 'Unknown field in trip.cancel_plans.';
    END IF;
    t := p_payload -> 'target';
    IF jsonb_typeof(t) IS DISTINCT FROM 'object'
       OR EXISTS (SELECT 1 FROM jsonb_object_keys(CASE WHEN jsonb_typeof(t) = 'object' THEN t END) k WHERE k <> 'action')
       OR NOT public.inbox_payload_value_ok('uuid', t -> 'action') THEN
      RETURN 'target.action must be a UUID.';
    END IF;
    v := p_payload -> 'plans';
    IF jsonb_typeof(v) IS DISTINCT FROM 'array' OR (CASE WHEN jsonb_typeof(v) = 'array' THEN jsonb_array_length(v) NOT BETWEEN 1 AND 20 END) THEN
      RETURN 'plans must hold 1 to 20 plans.';
    END IF;
    v_seen := '{}';
    FOR e IN SELECT x FROM jsonb_array_elements(v) x LOOP
      IF jsonb_typeof(e) <> 'object'
         OR EXISTS (SELECT 1 FROM jsonb_object_keys(CASE WHEN jsonb_typeof(e) = 'object' THEN e END) k WHERE k NOT IN ('id', 'title'))
         OR NOT public.inbox_payload_value_ok('uuid', CASE WHEN jsonb_typeof(e) = 'object' THEN e -> 'id' END) THEN
        RETURN 'A plan must be {id, title?} with a UUID id.';
      END IF;
      IF lower(e ->> 'id') = ANY (v_seen) THEN
        RETURN 'Each plan appears once.';
      END IF;
      v_seen := v_seen || lower(e ->> 'id');
    END LOOP;
    IF EXISTS (SELECT 1 FROM jsonb_array_elements(v) x WHERE x ? 'title' AND NOT public.inbox_payload_value_ok('text', x -> 'title', 200)) THEN
      RETURN 'A plan title is not valid.';
    END IF;
    IF p_payload ? 'refund' THEN
      t := p_payload -> 'refund';
      IF jsonb_typeof(t) IS DISTINCT FROM 'object'
         OR EXISTS (SELECT 1 FROM jsonb_object_keys(CASE WHEN jsonb_typeof(t) = 'object' THEN t END) k WHERE k NOT IN ('amount_minor', 'currency'))
         OR NOT (CASE WHEN public.inbox_payload_value_ok('minor', t -> 'amount_minor') THEN (t ->> 'amount_minor')::numeric >= 1 ELSE false END)
         OR jsonb_typeof(t -> 'currency') IS DISTINCT FROM 'string' OR (t ->> 'currency') !~ '^[A-Z]{3}$' THEN
        RETURN 'refund is not valid.';
      END IF;
    END IF;

  ELSIF p_kind = 'receipt.refund' THEN
    IF EXISTS (SELECT 1 FROM jsonb_object_keys(p_payload) k
               WHERE k NOT IN ('new_ids', 'target', 'currency', 'amount_minor', 'refunded_on', 'changes'))
       OR EXISTS (SELECT 1 FROM jsonb_object_keys(v_ids) k WHERE k <> 'line') THEN
      RETURN 'Unknown field in receipt.refund.';
    END IF;
    IF NOT public.inbox_payload_value_ok('uuid', v_ids -> 'line') THEN
      RETURN 'new_ids.line must be a UUID.';
    END IF;
    t := p_payload -> 'target';
    IF jsonb_typeof(t) IS DISTINCT FROM 'object'
       OR EXISTS (SELECT 1 FROM jsonb_object_keys(CASE WHEN jsonb_typeof(t) = 'object' THEN t END) k WHERE k NOT IN ('action', 'receipt'))
       OR NOT public.inbox_payload_value_ok('uuid', t -> 'action') OR NOT public.inbox_payload_value_ok('uuid', t -> 'receipt') THEN
      RETURN 'target.action and target.receipt must be UUIDs.';
    END IF;
    IF jsonb_typeof(p_payload -> 'currency') IS DISTINCT FROM 'string' OR (p_payload ->> 'currency') !~ '^[A-Z]{3}$' THEN
      RETURN 'currency must be an ISO 4217 code.';
    END IF;
    IF NOT (CASE WHEN public.inbox_payload_value_ok('minor', p_payload -> 'amount_minor') THEN (p_payload ->> 'amount_minor')::numeric >= 1 ELSE false END) THEN
      RETURN 'amount_minor must be a positive integer of minor units.';
    END IF;
    IF p_payload ? 'refunded_on' AND NOT public.inbox_payload_value_ok('day', p_payload -> 'refunded_on') THEN
      RETURN 'refunded_on must be YYYY-MM-DD.';
    END IF;
    IF p_payload ? 'changes' THEN
      v := p_payload -> 'changes';
      IF jsonb_typeof(v) IS DISTINCT FROM 'array' OR (CASE WHEN jsonb_typeof(v) = 'array' THEN jsonb_array_length(v) > 1
           OR EXISTS (SELECT 1 FROM jsonb_array_elements(v) x
                      WHERE jsonb_typeof(x) <> 'object'
                         OR EXISTS (SELECT 1 FROM jsonb_object_keys(CASE WHEN jsonb_typeof(x) = 'object' THEN x END) k WHERE k NOT IN ('field', 'from', 'to'))
                         OR jsonb_typeof(x -> 'field') IS DISTINCT FROM 'string' OR (x ->> 'field') <> 'total_minor'
                         OR NOT public.inbox_payload_value_ok('minor', x -> 'from') OR NOT public.inbox_payload_value_ok('minor', x -> 'to')
                         OR (x -> 'from') = (x -> 'to')) END) THEN
        RETURN 'changes is not valid.';
      END IF;
    END IF;

  -- S2-09: the remaining domains' kinds (CONTRACT §8). An expense.create and a bill.draft_split of one import share
  -- new_ids.bill; each is checked on its own here.
  ELSIF p_kind = 'expense.create' THEN
    IF EXISTS (SELECT 1 FROM jsonb_object_keys(p_payload) k WHERE k NOT IN ('new_ids', 'title', 'spent_on', 'currency', 'amount_minor'))
       OR EXISTS (SELECT 1 FROM jsonb_object_keys(v_ids) k WHERE k NOT IN ('bill', 'line')) THEN
      RETURN 'Unknown field in expense.create.';
    END IF;
    IF NOT public.inbox_payload_value_ok('uuid', v_ids -> 'bill') OR NOT public.inbox_payload_value_ok('uuid', v_ids -> 'line')
       OR lower(v_ids ->> 'bill') = lower(v_ids ->> 'line') THEN
      RETURN 'new_ids.bill and new_ids.line must be two different UUIDs.';
    END IF;
    IF NOT public.inbox_payload_value_ok('text', p_payload -> 'title', 200) THEN
      RETURN 'title is required.';
    END IF;
    IF NOT public.inbox_payload_value_ok('day', p_payload -> 'spent_on') THEN
      RETURN 'spent_on must be YYYY-MM-DD.';
    END IF;
    IF jsonb_typeof(p_payload -> 'currency') IS DISTINCT FROM 'string' OR (p_payload ->> 'currency') !~ '^[A-Z]{3}$' THEN
      RETURN 'currency must be an ISO 4217 code.';
    END IF;
    IF NOT (CASE WHEN public.inbox_payload_value_ok('minor', p_payload -> 'amount_minor')
                 THEN (p_payload ->> 'amount_minor')::numeric BETWEEN 1 AND 1000000000 ELSE false END) THEN
      RETURN 'amount_minor must be 1 to 1,000,000,000 minor units.';
    END IF;

  ELSIF p_kind = 'bill.draft_split' THEN
    IF EXISTS (SELECT 1 FROM jsonb_object_keys(p_payload) k
               WHERE k NOT IN ('new_ids', 'merchant', 'billed_on', 'currency', 'lines', 'service_minor', 'tip_minor', 'tax_minor',
                               'discount_minor', 'total_minor'))
       OR EXISTS (SELECT 1 FROM jsonb_object_keys(v_ids) k WHERE k NOT IN ('bill', 'lines')) THEN
      RETURN 'Unknown field in bill.draft_split.';
    END IF;
    IF NOT public.inbox_payload_value_ok('uuid', v_ids -> 'bill') THEN
      RETURN 'new_ids.bill must be a UUID.';
    END IF;
    v := p_payload -> 'lines';
    IF jsonb_typeof(v) IS DISTINCT FROM 'array' OR (CASE WHEN jsonb_typeof(v) = 'array' THEN jsonb_array_length(v) NOT BETWEEN 1 AND 200 END) THEN
      RETURN 'lines must hold 1 to 200 lines.';
    END IF;
    e := v_ids -> 'lines';
    IF jsonb_typeof(e) IS DISTINCT FROM 'array' OR (CASE WHEN jsonb_typeof(e) = 'array' THEN
         jsonb_array_length(e) <> jsonb_array_length(v)
         OR EXISTS (SELECT 1 FROM jsonb_array_elements(e) x WHERE NOT public.inbox_payload_value_ok('uuid', x))
         OR (SELECT count(DISTINCT lower(x #>> '{}')) FROM jsonb_array_elements(e) x) <> jsonb_array_length(e)
         OR EXISTS (SELECT 1 FROM jsonb_array_elements(e) x WHERE lower(x #>> '{}') = lower(v_ids ->> 'bill')) END) THEN
      RETURN 'new_ids.lines must be one distinct UUID per line.';
    END IF;
    IF NOT public.inbox_payload_value_ok('text', p_payload -> 'merchant', 200) THEN
      RETURN 'merchant is required.';
    END IF;
    IF p_payload ? 'billed_on' AND NOT public.inbox_payload_value_ok('day', p_payload -> 'billed_on') THEN
      RETURN 'billed_on must be YYYY-MM-DD.';
    END IF;
    IF jsonb_typeof(p_payload -> 'currency') IS DISTINCT FROM 'string' OR (p_payload ->> 'currency') !~ '^[A-Z]{3}$' THEN
      RETURN 'currency must be an ISO 4217 code.';
    END IF;
    FOR e IN SELECT x FROM jsonb_array_elements(v) x LOOP
      IF jsonb_typeof(e) <> 'object'
         OR EXISTS (SELECT 1 FROM jsonb_object_keys(CASE WHEN jsonb_typeof(e) = 'object' THEN e END) k
                    WHERE k NOT IN ('name', 'quantity', 'total_minor'))
         OR NOT public.inbox_payload_value_ok('text', e -> 'name', 200)
         OR NOT (CASE WHEN public.inbox_payload_value_ok('minor', e -> 'total_minor')
                      THEN (e ->> 'total_minor')::numeric <= 1000000000 ELSE false END) THEN
        RETURN 'A bill line is not valid.';
      END IF;
      IF e ? 'quantity' AND NOT public.inbox_payload_value_ok('count', e -> 'quantity', 999) THEN
        RETURN 'quantity must be a whole number from 1 to 999.';
      END IF;
    END LOOP;
    FOREACH f IN ARRAY ARRAY['service_minor', 'tip_minor', 'tax_minor', 'discount_minor', 'total_minor'] LOOP
      IF p_payload ? f AND NOT (CASE WHEN public.inbox_payload_value_ok('minor', p_payload -> f)
                                     THEN (p_payload ->> f)::numeric <= 1000000000 ELSE false END) THEN
        RETURN f || ' must be 0 to 1,000,000,000 minor units.';
      END IF;
    END LOOP;

  ELSE -- list.add_items
    IF EXISTS (SELECT 1 FROM jsonb_object_keys(p_payload) k WHERE k NOT IN ('new_ids', 'items', 'list_hint'))
       OR EXISTS (SELECT 1 FROM jsonb_object_keys(v_ids) k WHERE k <> 'items') THEN
      RETURN 'Unknown field in list.add_items.';
    END IF;
    v := p_payload -> 'items';
    IF jsonb_typeof(v) IS DISTINCT FROM 'array' OR (CASE WHEN jsonb_typeof(v) = 'array' THEN jsonb_array_length(v) NOT BETWEEN 1 AND 100 END) THEN
      RETURN 'items must hold 1 to 100 items.';
    END IF;
    e := v_ids -> 'items';
    IF jsonb_typeof(e) IS DISTINCT FROM 'array' OR (CASE WHEN jsonb_typeof(e) = 'array' THEN
         jsonb_array_length(e) <> jsonb_array_length(v)
         OR EXISTS (SELECT 1 FROM jsonb_array_elements(e) x WHERE NOT public.inbox_payload_value_ok('uuid', x))
         OR (SELECT count(DISTINCT lower(x #>> '{}')) FROM jsonb_array_elements(e) x) <> jsonb_array_length(e) END) THEN
      RETURN 'new_ids.items must be one distinct UUID per item.';
    END IF;
    FOR e IN SELECT x FROM jsonb_array_elements(v) x LOOP
      IF jsonb_typeof(e) <> 'object'
         OR EXISTS (SELECT 1 FROM jsonb_object_keys(CASE WHEN jsonb_typeof(e) = 'object' THEN e END) k WHERE k NOT IN ('name', 'quantity', 'unit'))
         OR NOT public.inbox_payload_value_ok('text', e -> 'name', 200)
         OR (e ? 'unit' AND NOT public.inbox_payload_value_ok('text', e -> 'unit', 20)) THEN
        RETURN 'An item is not valid.';
      END IF;
      IF e ? 'quantity' AND NOT (CASE WHEN public.inbox_payload_value_ok('positive', e -> 'quantity')
                                      THEN (e ->> 'quantity')::numeric <= 9999 ELSE false END) THEN
        RETURN 'quantity must be more than 0 and at most 9999.';
      END IF;
    END LOOP;
    IF p_payload ? 'list_hint' AND NOT public.inbox_payload_value_ok('text', p_payload -> 'list_hint', 200) THEN
      RETURN 'list_hint is not valid.';
    END IF;
  END IF;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_action_payload_error(text, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_action_payload_error(text, jsonb) TO service_role;


-- ── Export (UK GDPR access) ────────────────────────────────────────────────

-- clearlist_inbox_export (20261218110200), unchanged but for 'typed_drafts' in
-- each import's entry: {import, attachments, extractions, actions, events,
-- task, calls, entity_link, typed_drafts}.
-- Applied only where 20261218110200 has created the function (a test that leaves
-- that file out must still apply this one, and then that file, in either order).
DO $migration$
BEGIN
  IF to_regprocedure('public.clearlist_inbox_export(uuid,text,integer)') IS NOT NULL THEN
    EXECUTE $f$
CREATE OR REPLACE FUNCTION public.clearlist_inbox_export(p_owner uuid, p_cursor text, p_limit integer)
RETURNS jsonb
LANGUAGE plpgsql STABLE SET search_path = '' AS $$
DECLARE
  v_from timestamptz := '-infinity';
  v_from_id uuid := '00000000-0000-0000-0000-000000000000';
  v_ids uuid[];
  v_more boolean;
  v_last record;
  v_account jsonb;
  v_imports jsonb;
  v_originals jsonb;
BEGIN
  IF p_owner IS NULL OR p_limit IS NULL OR p_limit NOT BETWEEN 1 AND 100
     OR p_cursor !~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\.[0-9]{6}Z\|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' THEN
    RAISE EXCEPTION 'Invalid inbox export request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF p_cursor IS NOT NULL THEN
    BEGIN
      v_from := split_part(p_cursor, '|', 1)::timestamptz;
    EXCEPTION WHEN datetime_field_overflow OR invalid_datetime_format THEN
      RAISE EXCEPTION 'Invalid inbox export request' USING ERRCODE = '22023', HINT = 'invalid_request';
    END;
    v_from_id := split_part(p_cursor, '|', 2)::uuid;
  END IF;

  SELECT COALESCE(array_agg(x.id ORDER BY x.created_at, x.id), '{}') INTO v_ids FROM (
    SELECT i.id, i.created_at FROM public.inbox_imports i
    WHERE i.owner_id = p_owner AND (i.created_at, i.id) > (v_from, v_from_id)
    ORDER BY i.created_at, i.id LIMIT p_limit + 1) x;
  v_more := cardinality(v_ids) > p_limit;
  v_ids := v_ids[1:p_limit];
  SELECT i.created_at, i.id INTO v_last FROM public.inbox_imports i WHERE i.id = v_ids[cardinality(v_ids)];

  SELECT COALESCE(jsonb_agg(jsonb_build_object(
      'import', to_jsonb(i),
      'attachments', (SELECT COALESCE(jsonb_agg(to_jsonb(a) ORDER BY a.created_at, a.id), '[]'::jsonb)
                      FROM public.inbox_attachments a WHERE a.import_id = i.id AND a.owner_id = p_owner),
      'extractions', (SELECT COALESCE(jsonb_agg(to_jsonb(x) ORDER BY x.version), '[]'::jsonb)
                      FROM public.inbox_extractions x WHERE x.import_id = i.id AND x.owner_id = p_owner),
      'actions', (SELECT COALESCE(jsonb_agg(to_jsonb(a) ORDER BY a.extraction_version, a.ordinal), '[]'::jsonb)
                  FROM public.inbox_actions a WHERE a.import_id = i.id AND a.owner_id = p_owner),
      'events', (SELECT COALESCE(jsonb_agg(to_jsonb(e) ORDER BY e.id), '[]'::jsonb)
                 FROM public.inbox_events e WHERE e.import_id = i.id AND e.owner_id = p_owner),
      'task', (SELECT to_jsonb(t) FROM public.clearlist_ai_tasks t WHERE t.feature = 'inbox' AND t.unit_ref = i.id::text AND t.user_id = p_owner),
      'calls', (SELECT COALESCE(jsonb_agg(jsonb_build_object('model', s.model, 'mode', s.mode, 'state', s.state, 'tokens_in', s.tokens_in,
                  'tokens_out', s.tokens_out, 'cache_read_tokens', s.cache_read_tokens, 'cache_write_tokens', s.cache_write_tokens,
                  'cost_micro_usd', s.cost_micro_usd, 'at', s.at, 'ended_at', s.ended_at) ORDER BY s.at, s.id), '[]'::jsonb)
                FROM public.clearlist_ai_spend s JOIN public.clearlist_ai_tasks t ON t.id = s.task_id
                WHERE t.feature = 'inbox' AND t.unit_ref = i.id::text AND t.user_id = p_owner AND s.user_id = p_owner),
      'entity_link', (SELECT to_jsonb(v) FROM public.inbox_entity_versions v WHERE v.import_id = i.id AND v.owner_id = p_owner),
      'typed_drafts', (SELECT COALESCE(jsonb_agg(to_jsonb(d) ORDER BY d.extraction_version, d.ordinal, d.id), '[]'::jsonb)
                       FROM public.inbox_typed_drafts d WHERE d.import_id = i.id AND d.owner_id = p_owner))
    ORDER BY i.created_at, i.id), '[]'::jsonb) INTO v_imports
  FROM public.inbox_imports i WHERE i.id = ANY (v_ids) AND i.owner_id = p_owner;

  SELECT COALESCE(jsonb_agg(jsonb_build_object('import_id', a.import_id, 'attachment_id', a.id, 'mime', a.sniffed_mime,
      'byte_size', a.byte_size, 'page_count', a.page_count) ORDER BY i.created_at, i.id, a.created_at, a.id), '[]'::jsonb) INTO v_originals
  FROM public.inbox_attachments a JOIN public.inbox_imports i ON i.id = a.import_id
  WHERE a.import_id = ANY (v_ids) AND a.owner_id = p_owner AND a.deleted_at IS NULL;

  IF p_cursor IS NULL THEN
    v_account := jsonb_build_object(
      'settings', (SELECT to_jsonb(s) FROM public.inbox_settings s WHERE s.owner_id = p_owner),
      'settings_effective', public.inbox_settings_json(p_owner)::jsonb,
      'notify_prefs', public.clearlist_inbox_notify_json(p_owner, now())::jsonb,
      'notifications', (SELECT COALESCE(jsonb_agg(to_jsonb(n) ORDER BY n.id), '[]'::jsonb) FROM public.inbox_notifications n WHERE n.owner_id = p_owner),
      'capture_keys', (SELECT COALESCE(jsonb_agg(to_jsonb(k) - 'key_hash' ORDER BY k.created_at, k.id), '[]'::jsonb)
                       FROM public.inbox_capture_keys k WHERE k.owner_id = p_owner),
      'plan_grants', (SELECT COALESCE(jsonb_agg(to_jsonb(g) ORDER BY g.created_at, g.id), '[]'::jsonb)
                      FROM public.clearlist_plan_grants g WHERE g.user_id = p_owner),
      'rules', (SELECT COALESCE(jsonb_agg(to_jsonb(r) ORDER BY r.created_at, r.id), '[]'::jsonb) FROM public.inbox_rules r WHERE r.owner_id = p_owner),
      'rule_evidence', (SELECT COALESCE(jsonb_agg(to_jsonb(e) ORDER BY e.decided_at, e.id), '[]'::jsonb)
                        FROM public.inbox_rule_evidence e WHERE e.owner_id = p_owner),
      'entities', (SELECT COALESCE(jsonb_agg(jsonb_build_object(
                      'entity', to_jsonb(e),
                      'versions', (SELECT COALESCE(jsonb_agg(to_jsonb(v) ORDER BY v.created_at, v.id), '[]'::jsonb)
                                   FROM public.inbox_entity_versions v WHERE v.entity_id = e.id AND v.owner_id = p_owner),
                      'refs', (SELECT COALESCE(jsonb_agg(jsonb_build_object('ref_kind', r.ref_kind, 'import_id', r.import_id, 'created_at', r.created_at)
                                 ORDER BY r.created_at, r.id), '[]'::jsonb)
                               FROM public.inbox_entity_refs r WHERE r.entity_id = e.id AND r.owner_id = p_owner))
                    ORDER BY e.created_at, e.id), '[]'::jsonb)
                   FROM public.inbox_entities e WHERE e.owner_id = p_owner),
      'events', (SELECT COALESCE(jsonb_agg(to_jsonb(e) ORDER BY e.id), '[]'::jsonb)
                 FROM public.inbox_events e WHERE e.owner_id = p_owner AND e.import_id IS NULL),
      'counts', jsonb_build_object('imports', (SELECT count(*) FROM public.inbox_imports i WHERE i.owner_id = p_owner),
        'originals', (SELECT count(*) FROM public.inbox_attachments a WHERE a.owner_id = p_owner AND a.deleted_at IS NULL)));
  END IF;

  RETURN jsonb_build_object('v', 1, 'generated_at', now(), 'owner_id', p_owner,
    'cursor', CASE WHEN v_more THEN to_char(v_last.created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"') || '|' || v_last.id::text END,
    'more', v_more, 'account', v_account, 'imports', v_imports, 'originals', v_originals);
END;
$$;
    $f$;
    REVOKE ALL ON FUNCTION public.clearlist_inbox_export(uuid, text, integer) FROM PUBLIC, anon, authenticated, service_role;
  END IF;
END
$migration$;

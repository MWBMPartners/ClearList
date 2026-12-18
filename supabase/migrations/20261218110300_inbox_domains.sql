-- Smart Inbox, Part 1: the remaining domains (docs/universal-inbox/BRIEF.md §3
-- "Domain adapters", PLAN.md §7 and §8, batch S2-09).
--
-- NOT APPLIED to any database. Until the inbox ships, a fix goes in a later
-- migration (PLAN.md §10); this file is never edited once merged.
-- Needs 20261218100000_inbox_core, 20261218100100_inbox_queue_ledger,
-- 20261218100200_inbox_device_rpcs, 20261218100300_inbox_worker and
-- 20261218110100_inbox_reconcile.
--
-- What it adds:
-- - the Actions v1 kinds expense.create (a personal expense: a restaurant
--   receipt or a paid invoice), bill.draft_split (a draft split of a
--   restaurant bill) and list.add_items (shopping-list items):
--   inbox_action_payload_error (20261218110100) is replaced with the same body
--   plus their rules (CONTRACT §8; the messages are contract.ts's, word for
--   word). The CHECK inbox_actions_kind_values already lists them (S1-01);
-- - the CHECK inbox_actions_review_only, widened: an expense or a draft split
--   is never policy = 'auto' either;
-- - inbox_typed_drafts: a typed draft for a module ClearList doesn't have
--   (budget.expense behind domain:budget, place.save behind domain:places,
--   reminder.suggest behind domain:invoices), stored and never applied, with
--   its SQL check inbox_typed_draft_error (the twin of contract.ts
--   validateTypedDraft) and the worker's writer inbox_worker_write_drafts
--   (service role, under the job's lease).
--
-- Access (PLAN.md §2): inbox_typed_drafts is service-only, like the
-- reconciliation tables: RLS on, the restrictive "active account" policy, no
-- client privilege. Every row belongs to an extraction of an inbox import of
-- the same owner (same-owner foreign keys), so account deletion removes them
-- by cascade through inbox_imports, and a row never moves to another owner or
-- import (the core's keep-import trigger).
--
-- Step A. Non-destructive: one new table, three new functions, one CHECK
-- replaced by a wider one on inbox_actions (whose rows all pass it: the inbox
-- is empty until it ships), and inbox_action_payload_error replaced in place
-- with the same answer for every kind it knew.

-- ── The payload check ───────────────────────────────────────────────────────

-- The SQL twin of contract.ts validateActionPayload, now with the remaining
-- domains' kinds: 20261218110100's body unchanged for the seven it knew
-- (receipt.refund moves from ELSE to its own branch), then their rules.
-- supabase/tests/inbox-device-rpcs.test.mjs and inbox-extract-more.test.mjs
-- check the two give the same answer, word for word.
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

-- ── Review-only kinds ───────────────────────────────────────────────────────

-- An expense or a draft split is never auto-filed (PLAN.md §8: restaurant
-- splits and invoices are always reviewed): the worker can only propose it.
ALTER TABLE public.inbox_actions DROP CONSTRAINT inbox_actions_review_only;
ALTER TABLE public.inbox_actions
  ADD CONSTRAINT inbox_actions_review_only
    CHECK (kind NOT IN ('trip.cancel_plans', 'receipt.refund', 'expense.create', 'bill.draft_split') OR policy = 'review');

-- ── Typed drafts ────────────────────────────────────────────────────────────

-- The SQL twin of contract.ts validateTypedDraft: why a typed draft fails, or
-- null. Closed objects, no owner field at any depth, the same bounds and the
-- same messages, word for word (supabase/tests/inbox-extract-more.test.mjs).
CREATE FUNCTION public.inbox_typed_draft_error(p_kind text, p_draft jsonb)
RETURNS text
LANGUAGE plpgsql IMMUTABLE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF p_kind IS NULL OR p_kind NOT IN ('budget.expense', 'place.save', 'reminder.suggest') THEN
    RETURN format('Unknown typed draft kind: %s.', p_kind);
  END IF;
  IF p_draft IS NULL OR jsonb_typeof(p_draft) <> 'object' THEN
    RETURN 'A typed draft must be an object.';
  END IF;
  IF EXISTS (
    WITH RECURSIVE walk(val, depth) AS (
      SELECT p_draft, 0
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
    RETURN 'A typed draft must not name an owner.';
  END IF;

  IF p_kind = 'budget.expense' THEN
    IF EXISTS (SELECT 1 FROM jsonb_object_keys(p_draft) k WHERE k NOT IN ('merchant', 'purchased_on', 'currency', 'total_minor')) THEN
      RETURN 'Unknown field in budget.expense.';
    END IF;
    IF NOT public.inbox_payload_value_ok('text', p_draft -> 'merchant', 200) THEN
      RETURN 'merchant is required.';
    END IF;
    IF NOT public.inbox_payload_value_ok('day', p_draft -> 'purchased_on') THEN
      RETURN 'purchased_on must be YYYY-MM-DD.';
    END IF;
    IF jsonb_typeof(p_draft -> 'currency') IS DISTINCT FROM 'string' OR (p_draft ->> 'currency') !~ '^[A-Z]{3}$' THEN
      RETURN 'currency must be an ISO 4217 code.';
    END IF;
    IF NOT public.inbox_payload_value_ok('minor', p_draft -> 'total_minor') THEN
      RETURN 'total_minor must be a non-negative integer of minor units.';
    END IF;

  ELSIF p_kind = 'place.save' THEN
    IF EXISTS (SELECT 1 FROM jsonb_object_keys(p_draft) k WHERE k NOT IN ('name', 'url', 'address', 'city', 'country', 'category')) THEN
      RETURN 'Unknown field in place.save.';
    END IF;
    IF NOT public.inbox_payload_value_ok('text', p_draft -> 'name', 200) THEN
      RETURN 'name is required.';
    END IF;
    IF p_draft ? 'url' AND NOT public.inbox_payload_value_ok('url', p_draft -> 'url') THEN
      RETURN 'url must be an http or https URL.';
    END IF;
    IF (p_draft ? 'address' AND NOT public.inbox_payload_value_ok('text', p_draft -> 'address', 500))
       OR (p_draft ? 'city' AND NOT public.inbox_payload_value_ok('text', p_draft -> 'city', 100))
       OR (p_draft ? 'country' AND NOT public.inbox_payload_value_ok('text', p_draft -> 'country', 100)) THEN
      RETURN 'address, city or country is not valid.';
    END IF;
    IF p_draft ? 'category' AND (jsonb_typeof(p_draft -> 'category') IS DISTINCT FROM 'string'
       OR (p_draft ->> 'category') NOT IN ('restaurant', 'cafe', 'bar', 'bakery', 'attraction', 'museum', 'park', 'shop', 'venue', 'other')) THEN
      RETURN 'category is not a place category.';
    END IF;

  ELSE -- reminder.suggest
    IF EXISTS (SELECT 1 FROM jsonb_object_keys(p_draft) k
               WHERE k NOT IN ('supplier', 'reference', 'issued_on', 'due_on', 'currency', 'amount_minor')) THEN
      RETURN 'Unknown field in reminder.suggest.';
    END IF;
    IF NOT public.inbox_payload_value_ok('text', p_draft -> 'supplier', 200) THEN
      RETURN 'supplier is required.';
    END IF;
    IF p_draft ? 'reference' AND NOT public.inbox_payload_value_ok('text', p_draft -> 'reference', 40) THEN
      RETURN 'reference is not valid.';
    END IF;
    IF (p_draft ? 'issued_on' AND NOT public.inbox_payload_value_ok('day', p_draft -> 'issued_on'))
       OR (p_draft ? 'due_on' AND NOT public.inbox_payload_value_ok('day', p_draft -> 'due_on')) THEN
      RETURN 'issued_on and due_on must be YYYY-MM-DD.';
    END IF;
    IF (p_draft ? 'currency') <> (p_draft ? 'amount_minor') THEN
      RETURN 'currency and amount_minor go together.';
    END IF;
    IF p_draft ? 'currency' AND (jsonb_typeof(p_draft -> 'currency') IS DISTINCT FROM 'string' OR (p_draft ->> 'currency') !~ '^[A-Z]{3}$') THEN
      RETURN 'currency must be an ISO 4217 code.';
    END IF;
    IF p_draft ? 'amount_minor' AND NOT (CASE WHEN public.inbox_payload_value_ok('minor', p_draft -> 'amount_minor')
                                              THEN (p_draft ->> 'amount_minor')::numeric BETWEEN 1 AND 1000000000 ELSE false END) THEN
      RETURN 'amount_minor must be 1 to 1,000,000,000 minor units.';
    END IF;
    IF NOT (p_draft ? 'due_on') AND NOT (p_draft ? 'amount_minor') THEN
      RETURN 'A reminder needs a due date or an amount.';
    END IF;
  END IF;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_typed_draft_error(text, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_typed_draft_error(text, jsonb) TO service_role;

-- One typed draft: what an import would make in a module ClearList doesn't
-- have yet (BRIEF §3 "Domain adapters"), kept behind the domain's flag and
-- never applied. kind and flag go together; draft passes
-- inbox_typed_draft_error. Written by the worker under the extraction version
-- it came from (ordinal numbers the drafts of one extraction, so a rerun
-- rewrites the same slots); a rerun's new version marks the older ones
-- superseded. state 'held' is the only live state: nothing applies a held
-- draft. A later batch, once the module exists, turns held drafts into
-- actions of their own.
CREATE TABLE public.inbox_typed_drafts (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  import_id uuid NOT NULL,
  owner_id uuid NOT NULL,
  extraction_version integer NOT NULL,
  ordinal smallint NOT NULL DEFAULT 0 CONSTRAINT inbox_typed_drafts_ordinal_range CHECK (ordinal BETWEEN 0 AND 4),
  kind text NOT NULL CONSTRAINT inbox_typed_drafts_kind_values CHECK (kind IN ('budget.expense', 'place.save', 'reminder.suggest')),
  flag text NOT NULL,
  draft jsonb NOT NULL CONSTRAINT inbox_typed_drafts_draft_shape
    CHECK (jsonb_typeof(draft) = 'object' AND octet_length(draft::text) <= 16384),
  state text NOT NULL DEFAULT 'held' CONSTRAINT inbox_typed_drafts_state_values CHECK (state IN ('held', 'superseded')),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT inbox_typed_drafts_flag CHECK (flag = CASE kind WHEN 'budget.expense' THEN 'domain:budget'
                                                             WHEN 'place.save' THEN 'domain:places' ELSE 'domain:invoices' END),
  CONSTRAINT inbox_typed_drafts_valid CHECK (public.inbox_typed_draft_error(kind, draft) IS NULL),
  CONSTRAINT inbox_typed_drafts_slot UNIQUE (import_id, extraction_version, ordinal),
  CONSTRAINT inbox_typed_drafts_import FOREIGN KEY (import_id, owner_id)
    REFERENCES public.inbox_imports (id, owner_id) ON DELETE CASCADE,
  CONSTRAINT inbox_typed_drafts_extraction FOREIGN KEY (import_id, extraction_version)
    REFERENCES public.inbox_extractions (import_id, version) ON DELETE CASCADE
);
CREATE INDEX inbox_typed_drafts_owner_state ON public.inbox_typed_drafts (owner_id, state);
CREATE TRIGGER inbox_typed_drafts_updated_at BEFORE UPDATE ON public.inbox_typed_drafts
  FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();
-- A row keeps its owner and import (the core's trigger function).
CREATE TRIGGER inbox_typed_drafts_keep_owner BEFORE UPDATE OF owner_id, import_id ON public.inbox_typed_drafts
  FOR EACH ROW EXECUTE FUNCTION public.inbox_keep_import();

-- As 20261218100000: take back Supabase's default grants; only the service
-- role reads and writes (like the reconciliation tables). The restrictive
-- policy keeps an account whose deletion has started out even if a grant is
-- added later. The owner gets them through the export (S2-12), not a read.
ALTER TABLE public.inbox_typed_drafts ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.inbox_typed_drafts FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.inbox_typed_drafts TO service_role;
CREATE POLICY "clearlist: active account" ON public.inbox_typed_drafts AS RESTRICTIVE FOR ALL TO authenticated
  USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()));

-- What the worker calls after inbox_worker_write (S2-10 wires it), under the
-- same lease: the typed drafts of the extraction this job wrote, in their
-- slots. p_drafts is [{ordinal, kind, draft}] (at most 5; the flag follows
-- from the kind). A rerun rewrites the same slots; the import's other held
-- drafts (an earlier version, or a slot this write leaves out) become
-- superseded. An empty list supersedes them all. Answers {version, drafts:
-- [{ordinal, id, kind}]}. Refusals: invalid_request (22023: a malformed list,
-- or no extraction written by this job), invalid_payload (22023, DETAIL the
-- reason, as validateTypedDraft words it) and stale_lease (P0001).
CREATE FUNCTION public.inbox_worker_write_drafts(p_job uuid, p_token uuid, p_drafts jsonb DEFAULT '[]'::jsonb)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_job public.inbox_jobs%ROWTYPE;
  v_owner uuid;
  v_version integer;
  v_d jsonb;
  v_kind text;
  v_error text;
  v_ordinal integer;
  v_ordinals integer[] := '{}';
  v_id uuid;
  v_out jsonb := '[]'::jsonb;
BEGIN
  IF p_job IS NULL OR p_token IS NULL OR jsonb_typeof(COALESCE(p_drafts, '[]'::jsonb)) <> 'array'
     OR jsonb_array_length(COALESCE(p_drafts, '[]'::jsonb)) > 5 THEN
    RAISE EXCEPTION 'Invalid inbox worker write' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_job := public.clearlist_inbox_leased(p_job, p_token);
  SELECT i.owner_id INTO v_owner FROM public.inbox_imports i WHERE i.id = v_job.import_id FOR UPDATE;
  SELECT x.version INTO v_version FROM public.inbox_extractions x
  WHERE x.import_id = v_job.import_id AND x.validation ->> 'job_id' = p_job::text ORDER BY x.version DESC LIMIT 1;
  IF v_version IS NULL THEN
    RAISE EXCEPTION 'Invalid inbox worker write' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;

  FOR v_d IN SELECT * FROM jsonb_array_elements(COALESCE(p_drafts, '[]'::jsonb)) LOOP
    IF jsonb_typeof(v_d) <> 'object' OR jsonb_typeof(v_d -> 'ordinal') IS DISTINCT FROM 'number'
       OR NOT ((v_d ->> 'ordinal')::numeric BETWEEN 0 AND 4) OR (v_d ->> 'ordinal')::numeric <> trunc((v_d ->> 'ordinal')::numeric)
       OR jsonb_typeof(v_d -> 'kind') IS DISTINCT FROM 'string'
       OR EXISTS (SELECT 1 FROM jsonb_object_keys(v_d) k WHERE k NOT IN ('ordinal', 'kind', 'draft')) THEN
      RAISE EXCEPTION 'Invalid inbox worker write' USING ERRCODE = '22023', HINT = 'invalid_request';
    END IF;
    v_ordinal := (v_d ->> 'ordinal')::integer;
    IF v_ordinal = ANY (v_ordinals) THEN
      RAISE EXCEPTION 'Invalid inbox worker write' USING ERRCODE = '22023', HINT = 'invalid_request';
    END IF;
    v_kind := v_d ->> 'kind';
    v_error := public.inbox_typed_draft_error(v_kind, v_d -> 'draft');
    IF v_error IS NOT NULL THEN
      RAISE EXCEPTION 'Invalid typed draft' USING ERRCODE = '22023', HINT = 'invalid_payload', DETAIL = v_error;
    END IF;
    v_ordinals := v_ordinals || v_ordinal;
    INSERT INTO public.inbox_typed_drafts AS t (import_id, owner_id, extraction_version, ordinal, kind, flag, draft, state)
    VALUES (v_job.import_id, v_owner, v_version, v_ordinal, v_kind,
            CASE v_kind WHEN 'budget.expense' THEN 'domain:budget' WHEN 'place.save' THEN 'domain:places' ELSE 'domain:invoices' END,
            v_d -> 'draft', 'held')
    ON CONFLICT ON CONSTRAINT inbox_typed_drafts_slot DO UPDATE SET kind = EXCLUDED.kind, flag = EXCLUDED.flag, draft = EXCLUDED.draft,
      state = 'held'
    RETURNING t.id INTO v_id;
    v_out := v_out || jsonb_build_array(jsonb_build_object('ordinal', v_ordinal, 'id', v_id, 'kind', v_kind));
  END LOOP;

  UPDATE public.inbox_typed_drafts t SET state = 'superseded'
  WHERE t.import_id = v_job.import_id AND t.state = 'held'
    AND (t.extraction_version <> v_version OR NOT (t.ordinal = ANY (v_ordinals)));
  RETURN jsonb_build_object('version', v_version, 'drafts', v_out);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_worker_write_drafts(uuid, uuid, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_worker_write_drafts(uuid, uuid, jsonb) TO service_role;

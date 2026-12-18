-- Smart Inbox, Part 1: reconciliation of amendments, cancellations and refunds
-- (docs/universal-inbox/BRIEF.md §4 "Reconciliation", PLAN.md §2 and §8, batch S2-03).
--
-- NOT APPLIED to any database. Until the inbox ships, a fix goes in a later
-- migration (PLAN.md §10); this file is never edited once merged.
-- Needs 20261218100000_inbox_core and 20261218100200_inbox_device_rpcs.
--
-- What it adds:
-- - inbox_entities: one real thing a user's imports describe, a booking or a
--   receipt (an order), with its state and its version number. It belongs to
--   the import that first described it (origin_import) and names the action
--   whose apply made its records on the device (origin_action): the server
--   ids a later amendment, cancellation or refund targets;
-- - inbox_entity_versions: the version history and the links. Every import
--   reconciled against an entity has one row: origin (version 1), amends,
--   cancels or refunds (the next version, with the entity's facts as of then
--   in snapshot and the fields that changed), or duplicates and uncertain (a
--   link with no version);
-- - inbox_entity_refs: the stable references, kept only as keyed hashes
--   (SHA-256 of the owner, the kind and the normalised value; computed by
--   reconcile.ts): a booking reference or order number ('ref'), the
--   normalised text of a delivery ('content', so a repeat is caught before
--   any paid step) and a receipt's merchant, day, currency and total
--   ('receipt', corroboration only). No raw reference is stored here;
-- - inbox_reconcile_lookup and inbox_reconcile_record (service role): what
--   reconcile.ts reads and what the worker records once it has written the
--   action, with an optimistic version check ('stale_entity');
-- - inbox_entity_history (authenticated): the caller's own history for one
--   of their imports;
-- - the Actions v1 kinds trip.update_plans, trip.cancel_plans and
--   receipt.refund: inbox_actions_kind_values is widened, a CHECK keeps a
--   cancellation or a refund from ever being written as auto, and
--   inbox_action_payload_error (20261218100200) is replaced with the same
--   body plus their rules (CONTRACT §8; the messages are contract.ts's, word
--   for word).
--
-- Access (PLAN.md §2): RLS is on, with the restrictive "active account"
-- policy. Clients read and write none of the three tables (like the queue):
-- the owner reads their own history through inbox_entity_history only, and
-- the hashes are never served. Every row belongs to an inbox import of the
-- same owner (same-owner foreign keys), so account deletion removes them by
-- cascade through inbox_imports, and a row never moves to another owner or
-- import (the core's keep-owner triggers).
--
-- Step A. Non-destructive: three new tables, new functions, one CHECK
-- replaced by a wider one and one CHECK added on inbox_actions (whose rows
-- all pass both: the inbox is empty until it ships), and
-- inbox_action_payload_error replaced in place with the same answer for
-- every kind it knew.

-- ── Entities ────────────────────────────────────────────────────────────────

CREATE TABLE public.inbox_entities (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  owner_id uuid NOT NULL,
  kind text NOT NULL CONSTRAINT inbox_entities_kind_values CHECK (kind IN ('booking', 'receipt')),
  state text NOT NULL DEFAULT 'active' CONSTRAINT inbox_entities_state_values CHECK (state IN ('active', 'cancelled', 'refunded')),
  version integer NOT NULL DEFAULT 1 CONSTRAINT inbox_entities_version_range CHECK (version BETWEEN 1 AND 1000),
  origin_import uuid NOT NULL,
  origin_action uuid CONSTRAINT inbox_entities_origin_action REFERENCES public.inbox_actions (id) ON DELETE SET NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT inbox_entities_id_owner UNIQUE (id, owner_id),
  CONSTRAINT inbox_entities_origin_import FOREIGN KEY (origin_import, owner_id)
    REFERENCES public.inbox_imports (id, owner_id) ON DELETE CASCADE
);
CREATE INDEX inbox_entities_owner ON public.inbox_entities (owner_id, updated_at);
CREATE INDEX inbox_entities_origin_import ON public.inbox_entities (origin_import, owner_id);
CREATE INDEX inbox_entities_origin_action ON public.inbox_entities (origin_action) WHERE origin_action IS NOT NULL;
CREATE TRIGGER inbox_entities_updated_at BEFORE UPDATE ON public.inbox_entities
  FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

-- ── Version history and links ───────────────────────────────────────────────

-- One row per import reconciled against an entity (one link per import, so
-- a rerun finds its first answer). relation: origin, amends, cancels and
-- refunds make a version (1, then each next number), with snapshot the
-- entity's facts as of that version (booking legs with the server ids of
-- their plans, or a receipt's totals; never a raw reference); duplicates and
-- uncertain only link. changed: the fields the version changed; reasons:
-- reconcile.ts's codes. action_id: the action the import proposed.
CREATE TABLE public.inbox_entity_versions (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  owner_id uuid NOT NULL,
  entity_id uuid NOT NULL,
  import_id uuid NOT NULL,
  extraction_version integer CONSTRAINT inbox_entity_versions_extraction_range CHECK (extraction_version BETWEEN 1 AND 1000),
  relation text NOT NULL CONSTRAINT inbox_entity_versions_relation_values
    CHECK (relation IN ('origin', 'amends', 'cancels', 'refunds', 'duplicates', 'uncertain')),
  version integer CONSTRAINT inbox_entity_versions_version_range CHECK (version BETWEEN 1 AND 1000),
  action_id uuid CONSTRAINT inbox_entity_versions_action REFERENCES public.inbox_actions (id) ON DELETE SET NULL,
  snapshot jsonb CONSTRAINT inbox_entity_versions_snapshot_shape
    CHECK (jsonb_typeof(snapshot) = 'object' AND octet_length(snapshot::text) <= 16384),
  changed text[] NOT NULL DEFAULT '{}' CONSTRAINT inbox_entity_versions_changed_codes
    CHECK (cardinality(changed) <= 20 AND array_to_string(changed, ' ') ~ '^([a-z][a-z0-9_]{0,39}( |$))*$'),
  reasons text[] NOT NULL DEFAULT '{}' CONSTRAINT inbox_entity_versions_reasons_codes
    CHECK (cardinality(reasons) <= 20 AND array_to_string(reasons, ' ') ~ '^([a-z][a-z0-9_]{0,39}( |$))*$'),
  created_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT inbox_entity_versions_import UNIQUE (import_id),
  CONSTRAINT inbox_entity_versions_number UNIQUE (entity_id, version),
  CONSTRAINT inbox_entity_versions_numbered
    CHECK ((version IS NOT NULL) = (relation IN ('origin', 'amends', 'cancels', 'refunds')) AND (relation <> 'origin' OR version = 1)),
  CONSTRAINT inbox_entity_versions_snapshot CHECK ((snapshot IS NOT NULL) = (version IS NOT NULL)),
  CONSTRAINT inbox_entity_versions_entity FOREIGN KEY (entity_id, owner_id)
    REFERENCES public.inbox_entities (id, owner_id) ON DELETE CASCADE,
  CONSTRAINT inbox_entity_versions_import_owner FOREIGN KEY (import_id, owner_id)
    REFERENCES public.inbox_imports (id, owner_id) ON DELETE CASCADE
);
CREATE INDEX inbox_entity_versions_entity ON public.inbox_entity_versions (entity_id, owner_id);
CREATE INDEX inbox_entity_versions_owner_import ON public.inbox_entity_versions (import_id, owner_id);
CREATE INDEX inbox_entity_versions_action ON public.inbox_entity_versions (action_id) WHERE action_id IS NOT NULL;

-- ── Stable references (keyed hashes) ────────────────────────────────────────

-- A reference an entity is known by, as reconcile.ts's keyed hash. The same
-- hash may name two entities of one owner (two bookings under one number):
-- reconcile.ts then abstains. import_id: the import that first showed it.
CREATE TABLE public.inbox_entity_refs (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  owner_id uuid NOT NULL,
  entity_id uuid NOT NULL,
  ref_kind text NOT NULL CONSTRAINT inbox_entity_refs_kind_values CHECK (ref_kind IN ('ref', 'content', 'receipt')),
  ref_hash text NOT NULL CONSTRAINT inbox_entity_refs_hash_format CHECK (ref_hash ~ '^[0-9a-f]{64}$'),
  import_id uuid NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT inbox_entity_refs_key UNIQUE (entity_id, ref_kind, ref_hash),
  CONSTRAINT inbox_entity_refs_entity FOREIGN KEY (entity_id, owner_id)
    REFERENCES public.inbox_entities (id, owner_id) ON DELETE CASCADE,
  CONSTRAINT inbox_entity_refs_import FOREIGN KEY (import_id, owner_id)
    REFERENCES public.inbox_imports (id, owner_id) ON DELETE CASCADE
);
CREATE INDEX inbox_entity_refs_lookup ON public.inbox_entity_refs (owner_id, ref_kind, ref_hash);
CREATE INDEX inbox_entity_refs_owner_import ON public.inbox_entity_refs (import_id, owner_id);

-- ── Rows keep their owner and import (the core's trigger functions) ─────────

CREATE TRIGGER inbox_entities_keep_owner BEFORE UPDATE OF owner_id ON public.inbox_entities
  FOR EACH ROW EXECUTE FUNCTION public.inbox_keep_owner();
CREATE TRIGGER inbox_entity_versions_keep_owner BEFORE UPDATE OF owner_id, import_id ON public.inbox_entity_versions
  FOR EACH ROW EXECUTE FUNCTION public.inbox_keep_import();
CREATE TRIGGER inbox_entity_refs_keep_owner BEFORE UPDATE OF owner_id, import_id ON public.inbox_entity_refs
  FOR EACH ROW EXECUTE FUNCTION public.inbox_keep_import();

-- ── Row-level security and grants ───────────────────────────────────────────

-- As 20261218100000: take back Supabase's default grants; only the service
-- role reads and writes. The restrictive policy keeps an account whose
-- deletion has started out even if a grant is added later.
DO $$ DECLARE tab text; BEGIN
  FOREACH tab IN ARRAY ARRAY['inbox_entities', 'inbox_entity_versions', 'inbox_entity_refs'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', tab);
    EXECUTE format('REVOKE ALL ON TABLE public.%I FROM PUBLIC, anon, authenticated, service_role', tab);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO service_role', tab);
    EXECUTE format('CREATE POLICY "clearlist: active account" ON public.%I AS RESTRICTIVE FOR ALL TO authenticated '
      'USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()))', tab);
  END LOOP;
END $$;
REVOKE ALL ON SEQUENCE public.inbox_entity_refs_id_seq FROM PUBLIC, anon, authenticated;
GRANT USAGE, SELECT ON SEQUENCE public.inbox_entity_refs_id_seq TO service_role;

-- ── The new action kinds ────────────────────────────────────────────────────

-- trip.update_plans, trip.cancel_plans and receipt.refund join Actions v1
-- (CONTRACT §8). A cancellation or a refund is never auto-filed: the worker
-- can only propose it, and the person confirms it (BRIEF §4).
ALTER TABLE public.inbox_actions DROP CONSTRAINT inbox_actions_kind_values;
ALTER TABLE public.inbox_actions
  ADD CONSTRAINT inbox_actions_kind_values
    CHECK (kind IN ('trip.add_plans', 'receipt.create', 'recipe.create', 'list.add_link',
                    'trip.update_plans', 'trip.cancel_plans', 'receipt.refund',
                    'expense.create', 'bill.draft_split', 'list.add_items', 'place.save', 'reminder.suggest')),
  ADD CONSTRAINT inbox_actions_review_only CHECK (kind NOT IN ('trip.cancel_plans', 'receipt.refund') OR policy = 'review');

-- The SQL twin of contract.ts validateActionPayload, now with the three
-- reconciling kinds: 20261218100200's body unchanged for the four it knew
-- (list.add_link moves from ELSE to its own branch), then their rules.
-- supabase/tests/inbox-device-rpcs.test.mjs and inbox-reconcile.test.mjs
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
                                      'trip.update_plans', 'trip.cancel_plans', 'receipt.refund') THEN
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

  ELSE -- receipt.refund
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
  END IF;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_action_payload_error(text, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_action_payload_error(text, jsonb) TO service_role;

-- ── Reconciliation (service role) ───────────────────────────────────────────
--
-- Refusals raise with HINT = the error code: 'invalid_request' (22023),
-- 'account_unavailable' (42501), 'not_found' (P0002), 'stale_entity'
-- (P0001, DETAIL {"version"} or {"reason"}: reconcile again).

-- p_owner's entities known by any of p_refs ([{kind, hash}], at most 50),
-- for import p_import, newest first, at most 20: {id, kind, state, version,
-- latest_version, origin_import, origin_action, origin_state, matches:
-- [{kind, hash, import}] (which of p_refs matched, and the import that
-- recorded it), snapshot, linked}. References p_import recorded itself
-- never match, an entity p_import created is left out, and an entity
-- p_import already moved to a new version is answered as it stood before
-- (version and snapshot), with linked {relation, version, action}: so a
-- rerun of the same import reaches the same decision.
CREATE FUNCTION public.inbox_reconcile_lookup(p_owner uuid, p_import uuid, p_refs jsonb)
RETURNS jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_self public.inbox_entity_versions%ROWTYPE;
BEGIN
  IF p_owner IS NULL OR p_import IS NULL OR jsonb_typeof(p_refs) IS DISTINCT FROM 'array'
     OR (CASE WHEN jsonb_typeof(p_refs) = 'array' THEN jsonb_array_length(p_refs) > 50
           OR EXISTS (SELECT 1 FROM jsonb_array_elements(p_refs) x
                      WHERE jsonb_typeof(x) <> 'object'
                         OR COALESCE(CASE WHEN jsonb_typeof(x) = 'object' THEN x ->> 'kind' END, '') NOT IN ('ref', 'content', 'receipt')
                         OR COALESCE(CASE WHEN jsonb_typeof(x) = 'object' THEN x ->> 'hash' END, '') !~ '^[0-9a-f]{64}$') END) THEN
    RAISE EXCEPTION 'Invalid reconcile lookup' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT * INTO v_self FROM public.inbox_entity_versions v WHERE v.import_id = p_import AND v.owner_id = p_owner;
  RETURN COALESCE((
    SELECT jsonb_agg(jsonb_build_object(
      'id', x.id, 'kind', x.kind, 'state', x.state, 'version', x.base, 'latest_version', x.version,
      'origin_import', x.origin_import, 'origin_action', x.origin_action,
      'origin_state', (SELECT a.state FROM public.inbox_actions a WHERE a.id = x.origin_action),
      'matches', x.matches,
      'snapshot', (SELECT v.snapshot FROM public.inbox_entity_versions v WHERE v.entity_id = x.id AND v.version = x.base),
      'linked', CASE WHEN v_self.entity_id = x.id
                     THEN jsonb_build_object('relation', v_self.relation, 'version', v_self.version, 'action', v_self.action_id) END)
      ORDER BY x.updated_at DESC, x.id)
    FROM (
      SELECT e.id, e.kind, e.state, e.version, e.origin_import, e.origin_action, e.updated_at, m.matches,
             CASE WHEN v_self.entity_id = e.id AND v_self.version IS NOT NULL THEN v_self.version - 1 ELSE e.version END AS base
      FROM (SELECT r.entity_id, jsonb_agg(DISTINCT jsonb_build_object('kind', r.ref_kind, 'hash', r.ref_hash, 'import', r.import_id)) AS matches
            FROM public.inbox_entity_refs r
            WHERE r.owner_id = p_owner AND r.import_id <> p_import
              AND (r.ref_kind, r.ref_hash) IN (SELECT y ->> 'kind', y ->> 'hash' FROM jsonb_array_elements(p_refs) y)
            GROUP BY r.entity_id) m
      JOIN public.inbox_entities e ON e.id = m.entity_id AND e.owner_id = p_owner
      WHERE e.origin_import <> p_import
      ORDER BY e.updated_at DESC, e.id
      LIMIT 20) x), '[]'::jsonb);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_reconcile_lookup(uuid, uuid, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_reconcile_lookup(uuid, uuid, jsonb) TO service_role;

-- Records what reconcile.ts decided for p_owner's import p_import, after the
-- worker wrote its action (reconcile.ts recordFor builds p_record):
--   {relation, entity, entity_kind, base_version, state, extraction_version,
--    action, duplicate_of, refs: [{kind, hash}], snapshot, changed, reasons}
-- - origin: a new entity (entity_kind; entity null) at version 1. Refused
--   with 'stale_entity' when one of its 'ref' hashes already names an entity
--   of the owner's (another import made it meanwhile: reconcile again);
-- - amends, cancels, refunds: the entity's next version, only from
--   base_version (else 'stale_entity', DETAIL {"version"}); cancels sets
--   state (cancelled, or active for a partial cancellation), refunds sets
--   refunded, amends active;
-- - duplicates: a link; the import's duplicate_of becomes duplicate_of (an
--   import already linked to the entity; default the entity's current
--   version's) unless it has one;
-- - uncertain: a link, for the review to show.
-- The refs are added to the entity (a known one is kept as it was), and an
-- event 'reconcile.<relation>' is written. One link per import: a repeat
-- changes nothing and answers {existing: true}, except that it fills in an
-- action left empty. Answers {entity, version, relation, existing}. One
-- owner's records run one at a time.
CREATE FUNCTION public.inbox_reconcile_record(p_owner uuid, p_import uuid, p_record jsonb)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_rel text;
  v_entity public.inbox_entities%ROWTYPE;
  v_link public.inbox_entity_versions%ROWTYPE;
  v_entity_id uuid;
  v_action uuid;
  v_dup uuid;
  v_version integer;
  v_xv integer;
  v_base integer;
  v_state text;
  v_snapshot jsonb;
  v_refs jsonb;
  v_changed text[];
  v_reasons text[];
  v_uuid constant text := '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$';
  v_code constant text := '^[a-z][a-z0-9_]{0,39}$';
BEGIN
  IF p_owner IS NULL OR p_import IS NULL OR jsonb_typeof(p_record) IS DISTINCT FROM 'object'
     OR EXISTS (SELECT 1 FROM jsonb_object_keys(CASE WHEN jsonb_typeof(p_record) = 'object' THEN p_record END) k
                WHERE k NOT IN ('relation', 'entity', 'entity_kind', 'base_version', 'state', 'extraction_version', 'action',
                                'duplicate_of', 'refs', 'snapshot', 'changed', 'reasons')) THEN
    RAISE EXCEPTION 'Invalid reconcile record' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_rel := p_record ->> 'relation';
  v_refs := COALESCE(NULLIF(p_record -> 'refs', 'null'::jsonb), '[]'::jsonb);
  v_snapshot := NULLIF(p_record -> 'snapshot', 'null'::jsonb);
  IF v_rel IS NULL OR v_rel NOT IN ('origin', 'amends', 'cancels', 'refunds', 'duplicates', 'uncertain')
     -- the entity: none for origin (with its kind), one for every other relation
     OR (v_rel = 'origin') <> (NULLIF(p_record -> 'entity', 'null'::jsonb) IS NULL)
     OR (v_rel <> 'origin' AND lower(p_record ->> 'entity') !~ v_uuid)
     OR (v_rel = 'origin' AND COALESCE(p_record ->> 'entity_kind', '') NOT IN ('booking', 'receipt'))
     -- a numbered relation names the version it was decided from, and holds the new version's snapshot
     OR (v_rel IN ('amends', 'cancels', 'refunds') AND (jsonb_typeof(p_record -> 'base_version') IS DISTINCT FROM 'number'
         OR (p_record ->> 'base_version') !~ '^[1-9][0-9]{0,3}$'))
     OR (v_rel IN ('origin', 'amends', 'cancels', 'refunds')) <> (v_snapshot IS NOT NULL)
     OR (v_snapshot IS NOT NULL AND (jsonb_typeof(v_snapshot) <> 'object' OR octet_length(v_snapshot::text) > 16384))
     OR (p_record ? 'state' AND (v_rel <> 'cancels' OR COALESCE(p_record ->> 'state', '') NOT IN ('active', 'cancelled')))
     OR (NULLIF(p_record -> 'extraction_version', 'null'::jsonb) IS NOT NULL
         AND COALESCE(p_record ->> 'extraction_version', '') !~ '^[1-9][0-9]{0,3}$')
     OR (NULLIF(p_record -> 'action', 'null'::jsonb) IS NOT NULL AND lower(p_record ->> 'action') !~ v_uuid)
     OR (NULLIF(p_record -> 'duplicate_of', 'null'::jsonb) IS NOT NULL
         AND (v_rel <> 'duplicates' OR lower(p_record ->> 'duplicate_of') !~ v_uuid))
     OR jsonb_typeof(v_refs) <> 'array'
     OR (CASE WHEN jsonb_typeof(v_refs) = 'array' THEN jsonb_array_length(v_refs) > 40
           OR EXISTS (SELECT 1 FROM jsonb_array_elements(v_refs) x
                      WHERE jsonb_typeof(x) <> 'object'
                         OR COALESCE(CASE WHEN jsonb_typeof(x) = 'object' THEN x ->> 'kind' END, '') NOT IN ('ref', 'content', 'receipt')
                         OR COALESCE(CASE WHEN jsonb_typeof(x) = 'object' THEN x ->> 'hash' END, '') !~ '^[0-9a-f]{64}$') END)
     OR (p_record ? 'base_version' AND v_rel NOT IN ('amends', 'cancels', 'refunds'))
     OR EXISTS (SELECT 1 FROM unnest(ARRAY['changed', 'reasons']) f
                WHERE p_record ? f AND (jsonb_typeof(p_record -> f) <> 'array'
                  OR (CASE WHEN jsonb_typeof(p_record -> f) = 'array' THEN jsonb_array_length(p_record -> f) > 20
                        OR EXISTS (SELECT 1 FROM jsonb_array_elements(p_record -> f) x
                                   WHERE jsonb_typeof(x) <> 'string' OR (x #>> '{}') !~ v_code) END))) THEN
    RAISE EXCEPTION 'Invalid reconcile record' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_entity_id := CASE WHEN v_rel <> 'origin' THEN (p_record ->> 'entity')::uuid END;
  v_action := (NULLIF(p_record -> 'action', 'null'::jsonb) #>> '{}')::uuid;
  v_dup := (NULLIF(p_record -> 'duplicate_of', 'null'::jsonb) #>> '{}')::uuid;
  v_xv := (NULLIF(p_record -> 'extraction_version', 'null'::jsonb) #>> '{}')::integer;
  v_base := CASE WHEN v_rel IN ('amends', 'cancels', 'refunds') THEN (p_record ->> 'base_version')::integer END;
  SELECT COALESCE(array_agg(x ORDER BY n), '{}') INTO v_changed FROM jsonb_array_elements_text(COALESCE(p_record -> 'changed', '[]')) WITH ORDINALITY c(x, n);
  SELECT COALESCE(array_agg(x ORDER BY n), '{}') INTO v_reasons FROM jsonb_array_elements_text(COALESCE(p_record -> 'reasons', '[]')) WITH ORDINALITY c(x, n);

  IF NOT public.clearlist_user_active(p_owner) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended('inbox-reconcile:' || p_owner::text, 0));
  PERFORM 1 FROM public.inbox_imports i WHERE i.id = p_import AND i.owner_id = p_owner FOR UPDATE;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'Inbox import not found' USING ERRCODE = 'P0002', HINT = 'not_found';
  END IF;
  IF v_action IS NOT NULL AND NOT EXISTS (SELECT 1 FROM public.inbox_actions a WHERE a.id = v_action AND a.import_id = p_import AND a.owner_id = p_owner) THEN
    RAISE EXCEPTION 'The action is not this import''s' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;

  -- One link per import: a repeat answers the first, filling in an action it lacked.
  SELECT * INTO v_link FROM public.inbox_entity_versions v WHERE v.import_id = p_import;
  IF FOUND THEN
    IF v_link.action_id IS NULL AND v_action IS NOT NULL AND v_link.relation = v_rel
       AND (v_rel = 'origin' OR v_link.entity_id = v_entity_id) THEN
      UPDATE public.inbox_entity_versions v SET action_id = v_action WHERE v.id = v_link.id RETURNING * INTO v_link;
      IF v_rel = 'origin' THEN
        UPDATE public.inbox_entities e SET origin_action = v_action WHERE e.id = v_link.entity_id AND e.origin_action IS NULL;
      END IF;
    END IF;
    RETURN jsonb_build_object('entity', v_link.entity_id, 'version', v_link.version, 'relation', v_link.relation, 'existing', true);
  END IF;

  IF v_rel = 'origin' THEN
    IF EXISTS (SELECT 1 FROM public.inbox_entity_refs r
               WHERE r.owner_id = p_owner AND r.ref_kind = 'ref'
                 AND r.ref_hash IN (SELECT x ->> 'hash' FROM jsonb_array_elements(v_refs) x WHERE x ->> 'kind' = 'ref')) THEN
      RAISE EXCEPTION 'The entity is known already' USING ERRCODE = 'P0001', HINT = 'stale_entity',
        DETAIL = json_build_object('reason', 'known_reference')::text;
    END IF;
    INSERT INTO public.inbox_entities (owner_id, kind, origin_import, origin_action)
    VALUES (p_owner, p_record ->> 'entity_kind', p_import, v_action) RETURNING * INTO v_entity;
    v_version := 1;
  ELSE
    SELECT * INTO v_entity FROM public.inbox_entities e WHERE e.id = v_entity_id AND e.owner_id = p_owner FOR UPDATE;
    IF NOT FOUND THEN
      RAISE EXCEPTION 'Inbox entity not found' USING ERRCODE = 'P0002', HINT = 'not_found';
    END IF;
    IF v_rel IN ('amends', 'cancels', 'refunds') THEN
      IF v_entity.version <> v_base THEN
        RAISE EXCEPTION 'The inbox entity has changed' USING ERRCODE = 'P0001', HINT = 'stale_entity',
          DETAIL = json_build_object('version', v_entity.version)::text;
      END IF;
      IF v_entity.version >= 1000 THEN
        RAISE EXCEPTION 'Invalid reconcile record' USING ERRCODE = '22023', HINT = 'invalid_request';
      END IF;
      v_version := v_entity.version + 1;
      v_state := CASE v_rel WHEN 'amends' THEN 'active' WHEN 'refunds' THEN 'refunded' ELSE COALESCE(p_record ->> 'state', 'cancelled') END;
      UPDATE public.inbox_entities e SET version = v_version, state = v_state WHERE e.id = v_entity.id RETURNING * INTO v_entity;
    ELSIF v_rel = 'duplicates' THEN
      IF v_dup IS NOT NULL AND NOT EXISTS (SELECT 1 FROM public.inbox_entity_versions v WHERE v.entity_id = v_entity.id AND v.import_id = v_dup) THEN
        RAISE EXCEPTION 'Invalid reconcile record' USING ERRCODE = '22023', HINT = 'invalid_request';
      END IF;
      v_dup := COALESCE(v_dup, (SELECT v.import_id FROM public.inbox_entity_versions v WHERE v.entity_id = v_entity.id AND v.version = v_entity.version));
      UPDATE public.inbox_imports i SET duplicate_of = v_dup WHERE i.id = p_import AND i.duplicate_of IS NULL AND v_dup <> p_import;
    END IF;
  END IF;

  INSERT INTO public.inbox_entity_versions (owner_id, entity_id, import_id, extraction_version, relation, version, action_id, snapshot, changed, reasons)
  VALUES (p_owner, v_entity.id, p_import, v_xv, v_rel, v_version, v_action, CASE WHEN v_version IS NOT NULL THEN v_snapshot END, v_changed, v_reasons)
  RETURNING * INTO v_link;
  INSERT INTO public.inbox_entity_refs (owner_id, entity_id, ref_kind, ref_hash, import_id)
  SELECT p_owner, v_entity.id, x ->> 'kind', x ->> 'hash', p_import FROM jsonb_array_elements(v_refs) x
  ON CONFLICT (entity_id, ref_kind, ref_hash) DO NOTHING;
  PERFORM public.inbox_record_event(p_owner, p_import, 'system', 'reconcile.' || v_rel,
    jsonb_build_object('entity', v_entity.id, 'version', v_version, 'action', v_action));
  RETURN jsonb_build_object('entity', v_entity.id, 'version', v_version, 'relation', v_rel, 'existing', false);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_reconcile_record(uuid, uuid, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_reconcile_record(uuid, uuid, jsonb) TO service_role;

-- ── The owner's history (authenticated clients) ─────────────────────────────

-- The entity the caller's import p_import is linked to, and its history,
-- oldest first: {entity: {id, kind, state, version, origin_import,
-- origin_action, created_at, updated_at}, versions: [{import_id, relation,
-- version, action_id, changed, reasons, created_at}]}. No reference, hash or
-- snapshot is served. 'not_found' (P0002) for an import with no link and for
-- anyone else's; 'account_unavailable' (42501) without a session or once the
-- account's deletion has started; 'invalid_request' (22023) without p_import.
CREATE FUNCTION public.inbox_entity_history(p_import uuid)
RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_entity uuid;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_import IS NULL THEN
    RAISE EXCEPTION 'Invalid entity history request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT v.entity_id INTO v_entity FROM public.inbox_entity_versions v WHERE v.import_id = p_import AND v.owner_id = v_uid;
  IF v_entity IS NULL THEN
    RAISE EXCEPTION 'Inbox entity not found' USING ERRCODE = 'P0002', HINT = 'not_found';
  END IF;
  RETURN json_build_object(
    'entity', (SELECT json_build_object('id', e.id, 'kind', e.kind, 'state', e.state, 'version', e.version,
                 'origin_import', e.origin_import, 'origin_action', e.origin_action, 'created_at', e.created_at, 'updated_at', e.updated_at)
               FROM public.inbox_entities e WHERE e.id = v_entity AND e.owner_id = v_uid),
    'versions', COALESCE((SELECT json_agg(json_build_object('import_id', v.import_id, 'relation', v.relation, 'version', v.version,
                   'action_id', v.action_id, 'changed', v.changed, 'reasons', v.reasons, 'created_at', v.created_at) ORDER BY v.created_at, v.id)
                 FROM public.inbox_entity_versions v WHERE v.entity_id = v_entity AND v.owner_id = v_uid), '[]'::json));
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_entity_history(uuid) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_entity_history(uuid) TO authenticated;

-- Balances, settle up, payment links, quick expenses and recurring bills
-- (holiday plan M8, 12 November 2026). Balances are derived on the phones
-- from the bills and settlements of a list or a trip's tree
-- (20261107160000); the server keeps none. This file:
-- - caps a bill's gross total (lines + service + tip + tax) at 1,000,000,000
--   minor units, so every share and every one-bill debt fits a settlement;
-- - ties a bill's settlement to the bill's currency; lets only its recorder,
--   its recipient or the list's owner undo one; requires a guest party to be
--   on a bill of the list (or trip); lets someone who left the list still be
--   settled with when they hold a place on one of its bills; refuses the
--   same payment twice within five minutes; groups a converted settle-up's
--   rows;
-- - adds the bill sources 'expense' (quick expenses) and 'recurring' (made
--   from a template), and recurring templates (bill_recurrences) whose bills
--   the server makes once, under the template's row lock, when an owner's or
--   editor's app asks;
-- - adds payment handles to clearlist_profiles (own row only) and an RPC that
--   reads them for the members of a list the caller is on;
-- - adds the fx function's per-account limit.
--
-- Step A, after 20261107160100. Non-destructive: one table, nullable columns
-- with CHECKs, a widened CHECK, three trigger functions, seven functions, one
-- replaced policy and two replaced function bodies. It changes no rows. Older
-- apps never send the new columns and read 'expense' and 'recurring' as
-- 'manual'. Later files (M9) replace none of the functions replaced here.

-- ── Recurring templates ─────────────────────────────────────────────────────

CREATE TABLE public.bill_recurrences (
  id uuid PRIMARY KEY,
  list_id uuid NOT NULL REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  created_by uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  name text NOT NULL CONSTRAINT bill_recurrences_name_length CHECK (char_length(name) BETWEEN 1 AND 200),
  currency text NOT NULL CONSTRAINT bill_recurrences_currency_format CHECK (currency ~ '^[A-Z]{3}$'),
  amount_minor bigint NOT NULL CONSTRAINT bill_recurrences_amount_range CHECK (amount_minor BETWEEN 1 AND 1000000000),
  -- RecurringInterval's raw values (the apps' item recurrence).
  repeats text NOT NULL CONSTRAINT bill_recurrences_repeats_values CHECK (repeats IN ('weekly', 'biweekly', 'monthly')),
  -- The first bill's date. Monthly dates count from it and keep its day,
  -- falling on a shorter month's last day (31 Jan, 28 Feb, 31 Mar).
  anchor_date date NOT NULL
    CONSTRAINT bill_recurrences_anchor_range CHECK (anchor_date BETWEEN DATE '2000-01-01' AND DATE '2999-12-31'),
  payer_user_id uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  payer_guest text CONSTRAINT bill_recurrences_payer_guest_length CHECK (char_length(payer_guest) BETWEEN 1 AND 60),
  -- [{"user_id": "<uuid>" | "name": "<guest>", "weight": 1..1000, "parts": 0..720720}],
  -- normalised by bill_recurrences_guard; the parts add up to 720720.
  shares jsonb NOT NULL
    CONSTRAINT bill_recurrences_shares_size CHECK (jsonb_typeof(shares) = 'array' AND octet_length(shares::text) <= 16384),
  paused boolean NOT NULL DEFAULT false,
  -- Server-owned: how many bills it has made, the next one's date and the
  -- latest one (no FK, so the two tables embed without ambiguity).
  next_index integer NOT NULL DEFAULT 0 CONSTRAINT bill_recurrences_next_index_range CHECK (next_index BETWEEN 0 AND 100000),
  next_due date NOT NULL DEFAULT DATE '2000-01-01',
  last_bill_id uuid,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  last_modified_by uuid,
  deleted_at timestamptz,
  CONSTRAINT bill_recurrences_payer_one CHECK (payer_user_id IS NULL OR payer_guest IS NULL)
);
CREATE INDEX bill_recurrences_list ON public.bill_recurrences (list_id);
CREATE INDEX bill_recurrences_created_by ON public.bill_recurrences (created_by);
CREATE INDEX bill_recurrences_payer ON public.bill_recurrences (payer_user_id);

-- ── Bills: two sources, recurring bills ─────────────────────────────────────

-- The inline CHECK's generated name (20261107160000_bills.sql:33).
ALTER TABLE public.bills DROP CONSTRAINT bills_source_check;
ALTER TABLE public.bills ADD CONSTRAINT bills_source_check
  CHECK (source IN ('scan', 'manual', 'expense', 'recurring'));
ALTER TABLE public.bills
  ADD COLUMN recurrence_id uuid REFERENCES public.bill_recurrences(id) ON DELETE SET NULL,
  ADD COLUMN recurrence_index integer
    CONSTRAINT bills_recurrence_index_range CHECK (recurrence_index BETWEEN 0 AND 100000);
-- One bill per occurrence, whatever races.
CREATE UNIQUE INDEX bills_recurrence_occurrence ON public.bills (recurrence_id, recurrence_index)
  WHERE recurrence_id IS NOT NULL;

-- ── Settlements: converted and chunked groups ───────────────────────────────

ALTER TABLE public.bill_settlements
  -- The rows of one converted settle-up, or of one payment past 10^9.
  ADD COLUMN group_id uuid,
  -- A converted settle-up: what was paid, in which currency, at which day's rates.
  ADD COLUMN paid_minor bigint CONSTRAINT bill_settlements_paid_range CHECK (paid_minor BETWEEN 0 AND 1000000000),
  ADD COLUMN paid_currency text CONSTRAINT bill_settlements_paid_currency_format CHECK (paid_currency ~ '^[A-Z]{3}$'),
  ADD COLUMN fx_date date CONSTRAINT bill_settlements_fx_date_range CHECK (fx_date BETWEEN DATE '1999-01-04' AND DATE '9999-12-31'),
  ADD CONSTRAINT bill_settlements_paid_shape CHECK (
    (paid_minor IS NULL) = (paid_currency IS NULL) AND (paid_currency IS NULL) = (fx_date IS NULL)
    AND (paid_minor IS NULL OR group_id IS NOT NULL));
CREATE INDEX bill_settlements_group ON public.bill_settlements (group_id) WHERE group_id IS NOT NULL;

-- ── Payment handles (own row; co-members read them through the RPC) ─────────

-- Profiles stay owner-only for SELECT (20260926182918:51-54): the handles
-- reach co-members only through clearlist_payment_links, never through REST.
-- Lowercase; the apps normalise what's typed or pasted first.
ALTER TABLE public.clearlist_profiles
  ADD COLUMN pay_monzo text
    CONSTRAINT clearlist_profiles_pay_monzo_format CHECK (pay_monzo ~ '^[a-z0-9][a-z0-9-]{0,38}[a-z0-9]$'),
  ADD COLUMN pay_paypal text
    CONSTRAINT clearlist_profiles_pay_paypal_format CHECK (pay_paypal ~ '^[a-z0-9]{1,20}$'),
  ADD COLUMN pay_revolut text
    CONSTRAINT clearlist_profiles_pay_revolut_format CHECK (pay_revolut ~ '^[a-z0-9]{3,32}$');

-- ── Helpers ─────────────────────────────────────────────────────────────────

-- The index-th date of a template. Postgres clamps a month's addition to the
-- month's end, from the anchor each time, as the apps do.
CREATE FUNCTION public.clearlist_recurrence_date(p_anchor date, p_repeats text, p_index integer)
RETURNS date
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT CASE p_repeats
    WHEN 'weekly' THEN p_anchor + 7 * p_index
    WHEN 'biweekly' THEN p_anchor + 14 * p_index
    ELSE (p_anchor + make_interval(months => p_index))::date END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_recurrence_date(date, text, integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_recurrence_date(date, text, integer) TO service_role;

-- Whether p_user may be a party to a settlement on p_list, in the tree whose
-- root is p_root: on the list now, or holding a member's place on a live bill
-- of the tree (someone who left can still pay or be paid back). Internal.
CREATE FUNCTION public.clearlist_settlement_member(p_root uuid, p_list uuid, p_user uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT public.clearlist_bill_list_role(p_list, p_user) IS NOT NULL
      OR EXISTS (SELECT 1 FROM public.bill_participants p JOIN public.bills b ON b.id = p.bill_id
                 WHERE p.user_id = p_user AND p.deleted_at IS NULL AND b.deleted_at IS NULL
                   AND p.list_id IN (SELECT l.id FROM public.grocery_lists l WHERE l.id = p_root OR l.root_list_id = p_root));
$$;

-- Whether a guest called p_name (NFC, case-insensitive, as the apps match
-- guests) holds a place on a live bill of the tree whose root is p_root.
-- Internal.
CREATE FUNCTION public.clearlist_settlement_guest(p_root uuid, p_name text)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT EXISTS (SELECT 1 FROM public.bill_participants p JOIN public.bills b ON b.id = p.bill_id
                 WHERE p.kind = 'guest' AND p.deleted_at IS NULL AND b.deleted_at IS NULL
                   AND p.list_id IN (SELECT l.id FROM public.grocery_lists l WHERE l.id = p_root OR l.root_list_id = p_root)
                   AND lower(normalize(p.name, NFC)) = lower(normalize(p_name, NFC)));
$$;

DO $$ DECLARE fn text; BEGIN
  FOREACH fn IN ARRAY ARRAY['clearlist_settlement_member(uuid, uuid, uuid)', 'clearlist_settlement_guest(uuid, text)'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%s FROM PUBLIC, anon, authenticated', fn);
    EXECUTE format('GRANT EXECUTE ON FUNCTION public.%s TO service_role', fn);
  END LOOP;
END $$;

-- The caller manages a template: its creator, its paying member or the
-- list's owner, while still on the list (as clearlist_bill_manager, M7 §1.1).
CREATE FUNCTION public.clearlist_manages_recurrence(p_recurrence uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT EXISTS (
    SELECT 1 FROM public.bill_recurrences r
    CROSS JOIN LATERAL (SELECT public.clearlist_bill_list_role(r.list_id, auth.uid()) AS role) x
    WHERE r.id = p_recurrence AND r.deleted_at IS NULL AND x.role IS NOT NULL
      AND (x.role = 'owner' OR r.created_by = auth.uid() OR r.payer_user_id = auth.uid()));
$$;
REVOKE ALL ON FUNCTION public.clearlist_manages_recurrence(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.clearlist_manages_recurrence(uuid) TO authenticated, service_role;

-- ── Guards ──────────────────────────────────────────────────────────────────

-- Fires after bills_guard (trigger names sort 'bills_guard' < 'bills_limits').
-- Recurring bills come only from clearlist_add_recurring_bill, which marks
-- its transaction with the template it serves (clearlist.recurrence; clients
-- can't set it: PostgREST runs only functions in the exposed schemas, and
-- set_config is pg_catalog's). A referential SET NULL (pg_trigger_depth > 1)
-- is let through, as bill_settlements_guard does (M7 review N3).
CREATE FUNCTION public.bills_limits() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_making boolean := NEW.recurrence_id IS NOT NULL
    AND current_setting('clearlist.recurrence', true) IS NOT DISTINCT FROM NEW.recurrence_id::text;
  v_lines bigint;
BEGIN
  IF auth.uid() IS NOT NULL AND pg_trigger_depth() = 1 AND NOT v_making THEN
    IF TG_OP = 'INSERT' THEN
      NEW.recurrence_id := NULL; NEW.recurrence_index := NULL;
      IF NEW.source = 'recurring' THEN NEW.source := 'manual'; END IF;
    ELSE
      NEW.recurrence_id := OLD.recurrence_id; NEW.recurrence_index := OLD.recurrence_index;
      IF (NEW.source = 'recurring') IS DISTINCT FROM (OLD.source = 'recurring') THEN NEW.source := OLD.source; END IF;
    END IF;
  END IF;
  -- The gross total (the lines plus what's added on top) fits 10^9. The
  -- row's own lock (an UPDATE's) or nothing to add yet (an INSERT) means no
  -- line can be added meanwhile: line writes lock this row first.
  IF NEW.deleted_at IS NULL AND (TG_OP = 'INSERT' OR OLD.deleted_at IS NOT NULL
      OR (NEW.service_minor, NEW.tip_minor, NEW.tax_minor) IS DISTINCT FROM (OLD.service_minor, OLD.tip_minor, OLD.tax_minor)) THEN
    SELECT COALESCE(sum(l.total_minor), 0) INTO v_lines
    FROM public.bill_lines l WHERE l.bill_id = NEW.id AND l.deleted_at IS NULL;
    IF v_lines + NEW.service_minor + NEW.tip_minor + NEW.tax_minor > 1000000000 THEN
      RAISE EXCEPTION 'The bill is too large to split' USING ERRCODE = '23514';
    END IF;
  END IF;
  RETURN NEW;
END;
$$;

-- Fires after bill_lines_guard, which has refused anyone off the list or not
-- managing the bill and locked the bill row (FOR NO KEY UPDATE) in this
-- statement. Adds the extras to bill_lines_guard's sum of the lines.
CREATE FUNCTION public.bill_lines_limits() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_extras bigint;
  v_others bigint;
BEGIN
  IF NEW.deleted_at IS NULL THEN
    SELECT b.service_minor + b.tip_minor + b.tax_minor INTO v_extras FROM public.bills b WHERE b.id = NEW.bill_id;
    SELECT COALESCE(sum(l.total_minor), 0) INTO v_others
    FROM public.bill_lines l WHERE l.bill_id = NEW.bill_id AND l.deleted_at IS NULL AND l.id <> NEW.id;
    IF v_others + NEW.total_minor + COALESCE(v_extras, 0) > 1000000000 THEN
      RAISE EXCEPTION 'The bill is too large to split' USING ERRCODE = '23514';
    END IF;
  END IF;
  RETURN NEW;
END;
$$;

-- 20261107160000's body with M8's rules. A settlement names two different
-- parties of the list's tree (on the list, or a member who holds a place on
-- one of its live bills, or a guest on one of its live bills); a bill's
-- settlement is in the bill's currency and on the bill's own list (a trip's
-- settlement that names no bill sits on the root; one that names a stop's
-- bill sits on that stop, and trip balances count both). The same payment
-- (parties, currency, amount, in the tree) recorded again within five minutes
-- is refused: two phones marking one debt paid. Guest names compare after
-- NFC and lowercasing, as the apps key guests. After it's recorded, an end
-- user changes only whether it's deleted. A referential action is let
-- through (M7 review N3).
CREATE OR REPLACE FUNCTION public.bill_settlements_guard() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_root uuid;
  v_bill record;
BEGIN
  NEW.updated_at := clock_timestamp();
  IF v_uid IS NOT NULL THEN NEW.last_modified_by := v_uid; END IF;
  IF TG_OP = 'UPDATE' THEN
    IF v_uid IS NOT NULL AND pg_trigger_depth() = 1 THEN
      NEW.list_id := OLD.list_id; NEW.bill_id := OLD.bill_id;
      NEW.from_user_id := OLD.from_user_id; NEW.from_guest := OLD.from_guest;
      NEW.to_user_id := OLD.to_user_id; NEW.to_guest := OLD.to_guest;
      NEW.amount_minor := OLD.amount_minor; NEW.currency := OLD.currency;
      NEW.settled_at := OLD.settled_at; NEW.created_by := OLD.created_by;
      NEW.group_id := OLD.group_id; NEW.paid_minor := OLD.paid_minor;
      NEW.paid_currency := OLD.paid_currency; NEW.fx_date := OLD.fx_date;
    END IF;
    NEW.id := OLD.id; NEW.created_at := OLD.created_at;
    RETURN NEW;
  END IF;
  -- Before anything is read: someone off the list learns nothing (M7's oracle fix).
  IF v_uid IS NOT NULL AND (NOT public.clearlist_account_active()
                           OR public.clearlist_bill_list_role(NEW.list_id, v_uid) IS NULL) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501';
  END IF;
  IF v_uid IS NOT NULL THEN NEW.created_by := v_uid; END IF;
  NEW.created_at := now();
  NEW.settled_at := CASE WHEN NEW.settled_at IS NULL OR NEW.settled_at > now() + interval '1 day' THEN now()
                         ELSE NEW.settled_at END;
  NEW.from_guest := NULLIF(trim(NEW.from_guest), '');
  NEW.to_guest := NULLIF(trim(NEW.to_guest), '');
  SELECT COALESCE(l.root_list_id, l.id) INTO v_root FROM public.grocery_lists l WHERE l.id = NEW.list_id;
  IF (NEW.from_user_id IS NULL AND NEW.from_guest IS NULL) OR (NEW.to_user_id IS NULL AND NEW.to_guest IS NULL)
     OR NEW.from_user_id = NEW.to_user_id
     OR lower(normalize(NEW.from_guest, NFC)) = lower(normalize(NEW.to_guest, NFC))
     OR (NEW.from_user_id IS NOT NULL AND NOT public.clearlist_settlement_member(v_root, NEW.list_id, NEW.from_user_id))
     OR (NEW.to_user_id IS NOT NULL AND NOT public.clearlist_settlement_member(v_root, NEW.list_id, NEW.to_user_id))
     OR (NEW.from_guest IS NOT NULL AND NOT public.clearlist_settlement_guest(v_root, NEW.from_guest))
     OR (NEW.to_guest IS NOT NULL AND NOT public.clearlist_settlement_guest(v_root, NEW.to_guest)) THEN
    RAISE EXCEPTION 'A settlement is between two people on the list' USING ERRCODE = '23514';
  END IF;
  IF NEW.bill_id IS NOT NULL THEN
    SELECT b.list_id, b.currency INTO v_bill FROM public.bills b WHERE b.id = NEW.bill_id;
    IF NOT FOUND OR v_bill.list_id <> NEW.list_id THEN
      RAISE EXCEPTION 'A settlement is between two people on the list' USING ERRCODE = '23514';
    END IF;
    IF v_bill.currency <> NEW.currency THEN
      RAISE EXCEPTION 'A bill is settled in its own currency' USING ERRCODE = '23514';
    END IF;
  END IF;
  -- The same payment twice. The lock queues two phones recording it at once;
  -- the second then sees the first's committed row (each statement here
  -- takes a new snapshot). A retried insert of the same id (a lost reply)
  -- passes and is then ignored as a duplicate.
  PERFORM pg_advisory_xact_lock(hashtextextended('settlement:' || v_root::text || ':'
    || COALESCE(NEW.from_user_id::text, 'g:' || lower(normalize(NEW.from_guest, NFC))) || ':'
    || COALESCE(NEW.to_user_id::text, 'g:' || lower(normalize(NEW.to_guest, NFC))) || ':' || NEW.currency, 0));
  IF EXISTS (SELECT 1 FROM public.bill_settlements s
             WHERE s.list_id IN (SELECT l.id FROM public.grocery_lists l WHERE l.id = v_root OR l.root_list_id = v_root)
               AND s.deleted_at IS NULL AND s.id <> NEW.id
               AND (NEW.group_id IS NULL OR s.group_id IS DISTINCT FROM NEW.group_id)
               AND s.currency = NEW.currency AND s.amount_minor = NEW.amount_minor
               AND s.from_user_id IS NOT DISTINCT FROM NEW.from_user_id
               AND lower(normalize(s.from_guest, NFC)) IS NOT DISTINCT FROM lower(normalize(NEW.from_guest, NFC))
               AND s.to_user_id IS NOT DISTINCT FROM NEW.to_user_id
               AND lower(normalize(s.to_guest, NFC)) IS NOT DISTINCT FROM lower(normalize(NEW.to_guest, NFC))
               AND s.created_at > now() - interval '5 minutes') THEN
    RAISE EXCEPTION 'This payment was already recorded' USING ERRCODE = '23505';
  END IF;
  RETURN NEW;
END;
$$;

-- A template's own columns: who made it and its counters are the server's;
-- its people are on the list, its shares add up to the whole bill, and the
-- bill it makes fits M7's 50 people. Fields are checked when they change, so
-- the template survives someone leaving; resuming checks that the parts still
-- add up. The service role (account deletion) and referential actions skip
-- the checks; a payer released by an account deletion pauses the template.
CREATE FUNCTION public.bill_recurrences_guard() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_user boolean := auth.uid() IS NOT NULL AND pg_trigger_depth() = 1;
  v_making boolean;
  v_share jsonb;
  v_shares jsonb := '[]'::jsonb;
  v_sum bigint := 0;
  v_users uuid[] := '{}';
  v_names text[] := '{}';
  v_member uuid;
  v_name text;
  v_weight integer;
  v_parts integer;
  v_today date := (now() AT TIME ZONE 'UTC')::date;
  v_k integer;
BEGIN
  NEW.updated_at := clock_timestamp();
  IF v_uid IS NOT NULL THEN NEW.last_modified_by := v_uid; END IF;
  IF TG_OP = 'INSERT' THEN
    -- Before anything is read: someone off the list learns nothing.
    IF v_uid IS NOT NULL AND (NOT public.clearlist_account_active()
                             OR public.clearlist_bill_list_role(NEW.list_id, v_uid) IS NULL) THEN
      RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501';
    END IF;
    IF v_uid IS NOT NULL THEN NEW.created_by := v_uid; END IF;
    NEW.created_at := now();
    NEW.next_index := 0;
    NEW.last_bill_id := NULL;
  ELSE
    NEW.id := OLD.id; NEW.list_id := OLD.list_id; NEW.created_at := OLD.created_at;
    v_making := current_setting('clearlist.recurrence', true) IS NOT DISTINCT FROM NEW.id::text;
    IF v_user THEN
      NEW.created_by := OLD.created_by;
      IF NOT v_making THEN NEW.next_index := OLD.next_index; NEW.last_bill_id := OLD.last_bill_id; END IF;
    END IF;
  END IF;
  NEW.name := trim(NEW.name);
  NEW.payer_guest := NULLIF(trim(NEW.payer_guest), '');
  IF v_user THEN
    IF TG_OP = 'INSERT' AND (SELECT count(*) FROM public.bill_recurrences r
                             WHERE r.list_id = NEW.list_id AND r.deleted_at IS NULL) >= 20 THEN
      RAISE EXCEPTION 'A list can have at most 20 recurring bills' USING ERRCODE = '23514';
    END IF;
    IF (TG_OP = 'INSERT' OR NEW.anchor_date IS DISTINCT FROM OLD.anchor_date)
       AND (NEW.anchor_date < v_today - 62 OR NEW.anchor_date > v_today + 366) THEN
      RAISE EXCEPTION 'Choose a first date within a year' USING ERRCODE = '23514';
    END IF;
    IF TG_OP = 'INSERT' OR NEW.shares IS DISTINCT FROM OLD.shares THEN
      -- Separate checks: SQL doesn't promise to evaluate OR's operands in order,
      -- and jsonb_array_length and the element reads raise on other shapes.
      IF jsonb_typeof(NEW.shares) IS DISTINCT FROM 'array' THEN
        RAISE EXCEPTION 'Choose who shares it' USING ERRCODE = '23514';
      END IF;
      IF jsonb_array_length(NEW.shares) NOT BETWEEN 1 AND 50 THEN
        RAISE EXCEPTION 'Choose who shares it' USING ERRCODE = '23514';
      END IF;
      FOR v_share IN SELECT e.value FROM jsonb_array_elements(NEW.shares) e LOOP
        IF jsonb_typeof(v_share) <> 'object' THEN
          RAISE EXCEPTION 'The shares aren''t valid' USING ERRCODE = '23514';
        END IF;
        -- COALESCE: a missing key reads as NULL, and NULL !~ … would let it through.
        IF COALESCE(v_share->>'weight', '') !~ '^[0-9]{1,4}$' OR COALESCE(v_share->>'parts', '') !~ '^[0-9]{1,6}$'
           OR (v_share ? 'user_id') = (v_share ? 'name') THEN
          RAISE EXCEPTION 'The shares aren''t valid' USING ERRCODE = '23514';
        END IF;
        v_weight := (v_share->>'weight')::integer;
        v_parts := (v_share->>'parts')::integer;
        IF v_weight NOT BETWEEN 1 AND 1000 OR v_parts > 720720 THEN
          RAISE EXCEPTION 'The shares aren''t valid' USING ERRCODE = '23514';
        END IF;
        IF v_share ? 'user_id' THEN
          IF COALESCE(v_share->>'user_id', '') !~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' THEN
            RAISE EXCEPTION 'The shares aren''t valid' USING ERRCODE = '23514';
          END IF;
          v_member := lower(v_share->>'user_id')::uuid;
          IF v_member = ANY (v_users) OR public.clearlist_bill_list_role(NEW.list_id, v_member) IS NULL THEN
            RAISE EXCEPTION 'Only members of the list can share it' USING ERRCODE = '23514';
          END IF;
          v_users := v_users || v_member;
          v_shares := v_shares || jsonb_build_array(jsonb_build_object('user_id', v_member, 'weight', v_weight, 'parts', v_parts));
        ELSE
          v_name := NULLIF(trim(v_share->>'name'), '');
          IF v_name IS NULL OR char_length(v_name) > 60 OR lower(normalize(v_name, NFC)) = ANY (v_names) THEN
            RAISE EXCEPTION 'Each guest needs a different name' USING ERRCODE = '23514';
          END IF;
          v_names := v_names || lower(normalize(v_name, NFC));
          v_shares := v_shares || jsonb_build_array(jsonb_build_object('name', v_name, 'weight', v_weight, 'parts', v_parts));
        END IF;
        v_sum := v_sum + v_parts;
      END LOOP;
      IF v_sum <> 720720 THEN
        RAISE EXCEPTION 'The shares must add up to the whole bill' USING ERRCODE = '23514';
      END IF;
      NEW.shares := v_shares;
    ELSIF OLD.paused AND NOT NEW.paused AND (SELECT COALESCE(sum((e.value->>'parts')::bigint), 0)
                                             FROM jsonb_array_elements(NEW.shares) e) <> 720720 THEN
      -- An account deletion took someone's share out and paused it: their
      -- part has to go to someone before it makes bills again.
      RAISE EXCEPTION 'The shares must add up to the whole bill' USING ERRCODE = '23514';
    END IF;
    IF NOT NEW.paused AND (TG_OP = 'INSERT' OR OLD.paused
        OR NEW.payer_user_id IS DISTINCT FROM OLD.payer_user_id OR NEW.payer_guest IS DISTINCT FROM OLD.payer_guest) THEN
      IF NEW.payer_user_id IS NULL AND NEW.payer_guest IS NULL THEN
        RAISE EXCEPTION 'Choose who pays it' USING ERRCODE = '23514';
      END IF;
      IF NEW.payer_user_id IS NOT NULL AND public.clearlist_bill_list_role(NEW.list_id, NEW.payer_user_id) IS NULL THEN
        RAISE EXCEPTION 'The payer must be on the list' USING ERRCODE = '23514';
      END IF;
    END IF;
    -- Each bill holds the shares' people and a payer outside them: at most
    -- 50 (M7's bill_participants_guard would refuse the 51st and the bill).
    IF (TG_OP = 'INSERT' OR NEW.shares IS DISTINCT FROM OLD.shares
        OR NEW.payer_user_id IS DISTINCT FROM OLD.payer_user_id OR NEW.payer_guest IS DISTINCT FROM OLD.payer_guest)
       AND jsonb_array_length(NEW.shares)
           + (CASE WHEN (NEW.payer_user_id IS NOT NULL
                         AND NOT NEW.shares @> jsonb_build_array(jsonb_build_object('user_id', NEW.payer_user_id)))
                     OR (NEW.payer_guest IS NOT NULL AND NOT EXISTS (
                         SELECT 1 FROM jsonb_array_elements(NEW.shares) e
                         WHERE lower(normalize(e.value->>'name', NFC)) = lower(normalize(NEW.payer_guest, NFC))))
                   THEN 1 ELSE 0 END) > 50 THEN
      RAISE EXCEPTION 'The bill has too many people' USING ERRCODE = '23514';
    END IF;
    -- Resuming skips the dates that passed while it was paused.
    IF TG_OP = 'UPDATE' AND OLD.paused AND NOT NEW.paused THEN
      v_k := NEW.next_index;
      WHILE v_k < 100000 AND public.clearlist_recurrence_date(NEW.anchor_date, NEW.repeats, v_k) < v_today LOOP
        v_k := v_k + 1;
      END LOOP;
      NEW.next_index := v_k;
    END IF;
  ELSIF TG_OP = 'UPDATE' AND OLD.payer_user_id IS NOT NULL AND NEW.payer_user_id IS NULL THEN
    NEW.paused := true;
  END IF;
  NEW.next_due := public.clearlist_recurrence_date(NEW.anchor_date, NEW.repeats, NEW.next_index);
  RETURN NEW;
END;
$$;

DO $$ DECLARE spec record; BEGIN
  FOR spec IN SELECT * FROM (VALUES ('bills_limits', 'bills'), ('bill_lines_limits', 'bill_lines'),
                                    ('bill_recurrences_guard', 'bill_recurrences')) AS t(fn, tab) LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%I() FROM PUBLIC, anon, authenticated', spec.fn);
    EXECUTE format('CREATE TRIGGER %I BEFORE INSERT OR UPDATE ON public.%I FOR EACH ROW EXECUTE FUNCTION public.%I()',
                   spec.fn, spec.tab, spec.fn);
  END LOOP;
END $$;

-- ── Row-level security ──────────────────────────────────────────────────────

ALTER TABLE public.bill_recurrences ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.bill_recurrences FROM PUBLIC, anon, authenticated;
GRANT SELECT, INSERT, UPDATE ON TABLE public.bill_recurrences TO authenticated;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.bill_recurrences TO service_role;
CREATE POLICY "clearlist: active account" ON public.bill_recurrences AS RESTRICTIVE FOR ALL TO authenticated
  USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()));
CREATE POLICY "bill_recurrences: member read" ON public.bill_recurrences FOR SELECT TO authenticated
  USING (public.clearlist_bill_role(list_id) IS NOT NULL);
CREATE POLICY "bill_recurrences: owner or editor create" ON public.bill_recurrences FOR INSERT TO authenticated
  WITH CHECK (created_by = (SELECT auth.uid()) AND public.clearlist_bill_role(list_id) IN ('owner', 'editor'));
CREATE POLICY "bill_recurrences: manager update" ON public.bill_recurrences FOR UPDATE TO authenticated
  USING (public.clearlist_manages_recurrence(id))
  WITH CHECK (public.clearlist_bill_role(list_id) IS NOT NULL);

-- Who may undo (soft-delete) or restore a settlement: whoever recorded it,
-- whoever it says received the money, or the list's owner. Not the payer
-- named by someone else's record (M7 input N15). The INSERT policy is
-- 20261107160000's, unchanged.
DROP POLICY "bill_settlements: party or owner update" ON public.bill_settlements;
CREATE POLICY "bill_settlements: recorder, recipient or owner update" ON public.bill_settlements FOR UPDATE TO authenticated
  USING (public.clearlist_bill_role(list_id) IS NOT NULL
         AND (created_by = (SELECT auth.uid()) OR to_user_id = (SELECT auth.uid())
              OR public.clearlist_bill_role(list_id) = 'owner'))
  WITH CHECK (public.clearlist_bill_role(list_id) IS NOT NULL);

-- ── Realtime ────────────────────────────────────────────────────────────────

-- Guarded, as 20261107160000: the test databases have no publication.
DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM pg_publication WHERE pubname = 'supabase_realtime') THEN
    BEGIN
      ALTER PUBLICATION supabase_realtime ADD TABLE public.bill_recurrences;
    EXCEPTION WHEN duplicate_object THEN NULL;
    END;
  END IF;
END $$;

-- ── Recurring bills: made once, by whichever owner's or editor's app asks ───

-- Makes the template's p_index-th bill when it's due (its date is at most
-- tomorrow in UTC: no time zone is east of UTC+14) and p_index is the next
-- one: the bill (source 'recurring', closed), one line, a place for each
-- share's person still on the list and each guest, the shares' claims, and
-- the payer. Under the template's row lock, so two phones asking at once make
-- one bill; the other gets 'exists'. The caller becomes the bill's creator.
CREATE FUNCTION public.clearlist_add_recurring_bill(p_recurrence uuid, p_index integer)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_list uuid;
  v_role text;
  v_rec record;
  v_bill uuid := gen_random_uuid();
  v_line uuid := gen_random_uuid();
  v_share jsonb;
  v_person uuid;
  v_payer uuid;
  v_member uuid;
  v_pos integer := 0;
  v_existing uuid;
BEGIN
  IF v_uid IS NULL OR p_recurrence IS NULL OR p_index IS NULL OR NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'Not allowed' USING ERRCODE = '42501';
  END IF;
  -- Authorised before the lock (a template's list never changes), so nobody
  -- else can make this lock a template. A missing template answers the same.
  SELECT r.list_id INTO v_list FROM public.bill_recurrences r WHERE r.id = p_recurrence;
  v_role := CASE WHEN v_list IS NOT NULL THEN public.clearlist_bill_list_role(v_list, v_uid) END;
  IF v_role IS NULL OR v_role NOT IN ('owner', 'editor') THEN
    RETURN json_build_object('status', 'forbidden');
  END IF;
  SELECT * INTO v_rec FROM public.bill_recurrences r WHERE r.id = p_recurrence FOR UPDATE;
  IF v_rec.deleted_at IS NOT NULL THEN RETURN json_build_object('status', 'gone'); END IF;
  IF p_index < v_rec.next_index THEN
    SELECT b.id INTO v_existing FROM public.bills b WHERE b.recurrence_id = p_recurrence AND b.recurrence_index = p_index;
    RETURN json_build_object('status', 'exists', 'bill_id', v_existing, 'next_index', v_rec.next_index, 'next_due', v_rec.next_due);
  END IF;
  IF p_index > v_rec.next_index THEN
    RETURN json_build_object('status', 'stale', 'next_index', v_rec.next_index, 'next_due', v_rec.next_due);
  END IF;
  IF v_rec.paused THEN
    RETURN json_build_object('status', 'paused', 'next_index', v_rec.next_index, 'next_due', v_rec.next_due);
  END IF;
  IF v_rec.next_due > (now() AT TIME ZONE 'UTC')::date + 1 THEN
    RETURN json_build_object('status', 'not_due', 'next_index', v_rec.next_index, 'next_due', v_rec.next_due);
  END IF;

  -- The M7 guards check every write below as the caller's (on the list, and
  -- the new bill's creator, so its manager); RLS doesn't apply here.
  PERFORM set_config('clearlist.recurrence', p_recurrence::text, true);
  INSERT INTO public.bills (id, list_id, source, mode, currency, merchant, bill_date, status, recurrence_id, recurrence_index)
  VALUES (v_bill, v_rec.list_id, 'recurring', 'one_paid', v_rec.currency, v_rec.name, v_rec.next_due, 'open',
          p_recurrence, v_rec.next_index);
  INSERT INTO public.bill_lines (id, bill_id, name, quantity, total_minor, position)
  VALUES (v_line, v_bill, v_rec.name, 1, v_rec.amount_minor, 0);
  FOR v_share IN SELECT e.value FROM jsonb_array_elements(v_rec.shares) e LOOP
    IF v_share ? 'user_id' THEN
      v_member := (v_share->>'user_id')::uuid;
      -- Someone who left the list: their share stays unclaimed on this bill.
      CONTINUE WHEN public.clearlist_bill_list_role(v_rec.list_id, v_member) IS NULL;
      v_person := gen_random_uuid();
      INSERT INTO public.bill_participants (id, bill_id, user_id, position) VALUES (v_person, v_bill, v_member, v_pos);
      IF v_member = v_rec.payer_user_id THEN v_payer := v_person; END IF;
    ELSE
      v_person := gen_random_uuid();
      INSERT INTO public.bill_participants (id, bill_id, name, position) VALUES (v_person, v_bill, v_share->>'name', v_pos);
      IF lower(normalize(v_share->>'name', NFC)) = lower(normalize(v_rec.payer_guest, NFC)) THEN v_payer := v_person; END IF;
    END IF;
    v_pos := v_pos + 1;
    IF (v_share->>'parts')::integer > 0 THEN
      INSERT INTO public.bill_claims (line_id, participant_id, parts) VALUES (v_line, v_person, (v_share->>'parts')::integer);
    END IF;
  END LOOP;
  -- A payer outside the shares has a place with no claims.
  IF v_payer IS NULL AND v_rec.payer_user_id IS NOT NULL
     AND public.clearlist_bill_list_role(v_rec.list_id, v_rec.payer_user_id) IS NOT NULL THEN
    v_payer := gen_random_uuid();
    INSERT INTO public.bill_participants (id, bill_id, user_id, position) VALUES (v_payer, v_bill, v_rec.payer_user_id, v_pos);
  ELSIF v_payer IS NULL AND v_rec.payer_guest IS NOT NULL THEN
    v_payer := gen_random_uuid();
    INSERT INTO public.bill_participants (id, bill_id, name, position) VALUES (v_payer, v_bill, v_rec.payer_guest, v_pos);
  END IF;
  IF v_payer IS NOT NULL THEN
    UPDATE public.bills SET payer_participant_id = v_payer WHERE id = v_bill;
  END IF;
  UPDATE public.bills SET status = 'closed' WHERE id = v_bill;
  UPDATE public.bill_recurrences SET next_index = next_index + 1, last_bill_id = v_bill WHERE id = p_recurrence;
  PERFORM set_config('clearlist.recurrence', '', true);
  RETURN json_build_object('status', 'created', 'bill_id', v_bill, 'next_index', v_rec.next_index + 1,
    'next_due', public.clearlist_recurrence_date(v_rec.anchor_date, v_rec.repeats, v_rec.next_index + 1));
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_add_recurring_bill(uuid, integer) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.clearlist_add_recurring_bill(uuid, integer) TO authenticated, service_role;

-- ── Payment links of the people on a list ───────────────────────────────────

-- The handles of the members of p_list's tree (its root's owner and members)
-- who have set one and whose accounts are active, for a caller on that list.
-- Someone off the list, or a list that doesn't exist, gets the same 42501.
CREATE FUNCTION public.clearlist_payment_links(p_list uuid)
RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_root uuid;
  v_owner uuid;
  v_links json;
BEGIN
  IF auth.uid() IS NULL OR NOT public.clearlist_account_active()
     OR public.clearlist_bill_list_role(p_list, auth.uid()) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501';
  END IF;
  SELECT COALESCE(l.root_list_id, l.id) INTO v_root FROM public.grocery_lists l WHERE l.id = p_list;
  SELECT l.user_id INTO v_owner FROM public.grocery_lists l WHERE l.id = v_root;
  SELECT COALESCE(json_agg(json_build_object('user_id', p.id, 'monzo', p.pay_monzo, 'paypal', p.pay_paypal,
                                             'revolut', p.pay_revolut) ORDER BY p.id), '[]'::json)
  INTO v_links
  FROM public.clearlist_profiles p
  WHERE (p.id = v_owner OR p.id IN (SELECT s.user_id FROM public.list_shares s
                                    WHERE s.list_id = v_root AND s.role IN ('owner', 'editor', 'viewer')))
    AND (p.pay_monzo IS NOT NULL OR p.pay_paypal IS NOT NULL OR p.pay_revolut IS NOT NULL)
    AND public.clearlist_user_active(p.id);
  RETURN v_links;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_payment_links(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.clearlist_payment_links(uuid) TO authenticated, service_role;

-- ── fx: per-account limit (service role) ────────────────────────────────────

-- One row of clearlist_api_usage (endpoint 'fx'; the table has no endpoint
-- CHECK, and the scan allowance counts only 'parse-receipt') per validated
-- request, cache hits included: 10 a minute, 60 an hour, 300 a day per
-- account, rolling. Over a limit: 'rate_limited' with retry_after, when the
-- latest-freeing full window's oldest needed row ages out; a refusal records
-- nothing. The rates themselves are user-free rows of clearlist_apple_cache
-- (keys fx:v1:latest and fx:v1:pause; its put allows up to 30 days). p_user
-- comes from the function's server-side getUser: only service_role may call
-- it, and concurrent requests of one account queue on its lock.
CREATE FUNCTION public.clearlist_reserve_fx_call(p_user uuid)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  c_minute CONSTANT integer := 10;
  c_hour CONSTANT integer := 60;
  c_day CONSTANT integer := 300;
  v_minute integer;
  v_hour integer;
  v_day integer;
  v_until timestamptz;
BEGIN
  IF p_user IS NULL THEN RAISE EXCEPTION 'Invalid fx reservation' USING ERRCODE = '22023'; END IF;
  IF NOT public.clearlist_user_active(p_user) THEN
    RETURN json_build_object('allowed', false, 'reason', 'account_unavailable', 'retry_after', NULL);
  END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended('fx:' || p_user::text, 0));
  SELECT count(*) FILTER (WHERE a.called_at > now() - interval '1 minute'),
         count(*) FILTER (WHERE a.called_at > now() - interval '1 hour'),
         count(*)
    INTO v_minute, v_hour, v_day
  FROM public.clearlist_api_usage a
  WHERE a.user_id = p_user AND a.endpoint = 'fx' AND a.called_at > now() - interval '24 hours';
  IF v_minute >= c_minute OR v_hour >= c_hour OR v_day >= c_day THEN
    v_until := greatest(
      CASE WHEN v_minute >= c_minute THEN (SELECT a.called_at FROM public.clearlist_api_usage a
        WHERE a.user_id = p_user AND a.endpoint = 'fx' AND a.called_at > now() - interval '1 minute'
        ORDER BY a.called_at OFFSET v_minute - c_minute LIMIT 1) + interval '1 minute' END,
      CASE WHEN v_hour >= c_hour THEN (SELECT a.called_at FROM public.clearlist_api_usage a
        WHERE a.user_id = p_user AND a.endpoint = 'fx' AND a.called_at > now() - interval '1 hour'
        ORDER BY a.called_at OFFSET v_hour - c_hour LIMIT 1) + interval '1 hour' END,
      CASE WHEN v_day >= c_day THEN (SELECT a.called_at FROM public.clearlist_api_usage a
        WHERE a.user_id = p_user AND a.endpoint = 'fx' AND a.called_at > now() - interval '24 hours'
        ORDER BY a.called_at OFFSET v_day - c_day LIMIT 1) + interval '24 hours' END);
    RETURN json_build_object('allowed', false, 'reason', 'rate_limited',
      'retry_after', greatest(1, ceil(extract(epoch FROM v_until - now())))::int);
  END IF;
  INSERT INTO public.clearlist_api_usage (user_id, endpoint, success) VALUES (p_user, 'fx', true);
  RETURN json_build_object('allowed', true, 'reason', NULL, 'retry_after', NULL);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_reserve_fx_call(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_reserve_fx_call(uuid) TO service_role;

-- ── Account deletion ────────────────────────────────────────────────────────

-- 20261107160000's body, plus: the payment handles go; templates the person
-- paid lose their payer and pause; their shares leave the templates (which
-- pause, as their parts no longer add up); templates they made lose the
-- creator. delete-account already calls this (functions/delete-account/handler.ts:108-111).
CREATE OR REPLACE FUNCTION public.clearlist_release_bills(p_user uuid)
RETURNS integer
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_count integer;
  tab text;
BEGIN
  IF NOT EXISTS (SELECT 1 FROM public.clearlist_account_deletions
    WHERE user_id = p_user AND phase = 'apple_revoked') THEN
    RAISE EXCEPTION 'No authorized pending deletion' USING ERRCODE = '42501';
  END IF;
  UPDATE public.bill_participants SET user_id = NULL WHERE user_id = p_user;
  GET DIAGNOSTICS v_count = ROW_COUNT;
  UPDATE public.bill_settlements SET from_user_id = NULL WHERE from_user_id = p_user;
  UPDATE public.bill_settlements SET to_user_id = NULL WHERE to_user_id = p_user;
  UPDATE public.bill_settlements SET created_by = NULL WHERE created_by = p_user;
  UPDATE public.bills SET created_by = NULL WHERE created_by = p_user;
  UPDATE public.bills SET closed_by = NULL WHERE closed_by = p_user;
  UPDATE public.clearlist_profiles SET pay_monzo = NULL, pay_paypal = NULL, pay_revolut = NULL
    WHERE id = p_user AND (pay_monzo IS NOT NULL OR pay_paypal IS NOT NULL OR pay_revolut IS NOT NULL);
  UPDATE public.bill_recurrences SET payer_user_id = NULL, paused = true WHERE payer_user_id = p_user;
  UPDATE public.bill_recurrences
    SET shares = (SELECT COALESCE(jsonb_agg(e.value ORDER BY e.n), '[]'::jsonb)
                  FROM jsonb_array_elements(shares) WITH ORDINALITY AS e(value, n)
                  WHERE e.value->>'user_id' IS DISTINCT FROM p_user::text),
        paused = true
    WHERE shares @> jsonb_build_array(jsonb_build_object('user_id', p_user));
  UPDATE public.bill_recurrences SET created_by = NULL WHERE created_by = p_user;
  FOREACH tab IN ARRAY ARRAY['bills', 'bill_lines', 'bill_participants', 'bill_claims', 'bill_settlements', 'bill_recurrences'] LOOP
    EXECUTE format('UPDATE public.%I SET last_modified_by = NULL WHERE last_modified_by = $1', tab) USING p_user;
  END LOOP;
  RETURN v_count;
END;
$$;

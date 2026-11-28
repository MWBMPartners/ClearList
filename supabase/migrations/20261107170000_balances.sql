-- Balances, settle up, payment links, quick expenses and recurring bills
-- (holiday plan M8, 12 November 2026). Balances are derived on the phones
-- from the bills and settlements of a list or a trip's tree
-- (20261107160000); the server keeps none. This file:
-- - caps a bill's gross total (lines + service + tip + tax) at 1,000,000,000
--   minor units, so every share and every one-bill debt fits a settlement;
-- - ties a bill's settlement to the bill's currency; requires a guest party
--   to be on a bill of the list (or trip); lets someone who left the list
--   still be settled with when they hold a place on one of its bills; groups
--   a converted settle-up's rows;
-- - makes both sides agree (the owner's rule, 13 November): a payer's record
--   of a payment to someone who can confirm it waits ('pending') until they
--   confirm or decline it (two RPCs, a whole group at once, and only while
--   all of it waits); a recipient's own record, or one to someone without an
--   account, counts at once ('confirmed'); someone who left the list but
--   holds a place on one of its bills still confirms (the conductor's
--   decision of 13 November); balances count confirmed ones only; one live
--   pending record per payment, and the same confirmed payment not again
--   within five minutes; the recorder cancels a pending one, the recipient
--   (or whoever confirmed it) or the list's owner undoes a confirmed one, and
--   only the recipient or whoever confirmed it restores one; a group is
--   cancelled, undone and restored whole (a deferred constraint trigger);
--   and list-notify announces each step once (a prepare RPC);
-- - adds the bill sources 'expense' (quick expenses) and 'recurring' (made
--   from a template), and recurring templates (bill_recurrences, at most 20
--   a tree) whose bills the server makes once, under the template's row
--   lock, when an owner's or editor's app asks; a list back from the bin
--   makes at most its latest due bill and the three before it;
-- - adds payment handles to clearlist_profiles (own row only) and an RPC that
--   reads them for the members of a list the caller is on;
-- - adds the fx function's per-account limit.
--
-- Step A, after 20261107160100. Non-destructive: one table, nullable columns
-- with CHECKs (and bill_settlements.status, NOT NULL with a constant
-- default), a widened CHECK, five trigger functions (one behind a constraint
-- trigger), fifteen functions, one replaced policy and two replaced function
-- bodies. It changes no rows: a
-- settlement from before it reads as confirmed. Older apps never send the
-- new columns and read 'expense' and 'recurring' as 'manual'. Later files
-- (M9) replace none of the functions replaced here.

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

-- ── Settlements: both sides agree (the owner's rule, 13 November) ────────────

-- "One side says I've sent it, the other confirms it, and when both sides
-- agree it's done." Balances count confirmed settlements only. All five are
-- server-owned (bill_settlements_guard and the RPCs below write them). A row
-- from before this file reads as confirmed (the default, a catalog-only
-- change: no row is rewritten).
ALTER TABLE public.bill_settlements
  ADD COLUMN status text NOT NULL DEFAULT 'confirmed'
    CONSTRAINT bill_settlements_status_values CHECK (status IN ('pending', 'confirmed')),
  -- When and by whom it was confirmed: its recipient (or, for a converted
  -- settle-up, the other person) through clearlist_confirm_settlement, or its
  -- recorder when it counted at once.
  ADD COLUMN confirmed_at timestamptz,
  ADD COLUMN confirmed_by uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  -- "I haven't received it": a pending settlement its recipient declined,
  -- tombstoned at the same moment so the payer's app can say so. Final.
  ADD COLUMN declined_at timestamptz,
  -- When list-notify announced it to the one who confirms it, and when it
  -- announced the answer to the payer: each event once.
  ADD COLUMN notified_at timestamptz,
  ADD COLUMN answer_notified_at timestamptz,
  ADD CONSTRAINT bill_settlements_status_shape CHECK (
    (status = 'confirmed' OR (confirmed_at IS NULL AND confirmed_by IS NULL))
    AND (declined_at IS NULL OR (status = 'pending' AND deleted_at IS NOT NULL)));
CREATE INDEX bill_settlements_confirmed_by ON public.bill_settlements (confirmed_by);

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

-- The live lists of the tree whose root is p_root: the root, its stops and
-- sub-stops, each with its parent and its root live (liveness as
-- clearlist_bill_list_role reads it, 20261107160100). A deleted stop's bills
-- and settlements count neither for who may be a party nor as the same
-- payment twice (review N2): nobody can answer or cancel a row there.
-- Internal.
CREATE FUNCTION public.clearlist_settlement_lists(p_root uuid)
RETURNS SETOF uuid
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT l.id FROM public.grocery_lists l
  LEFT JOIN public.grocery_lists p ON p.id = l.parent_list_id
  LEFT JOIN public.grocery_lists r ON r.id = l.root_list_id
  WHERE (l.id = p_root OR l.root_list_id = p_root)
    AND l.deleted_at IS NULL AND p.deleted_at IS NULL AND r.deleted_at IS NULL;
$$;

-- Whether p_user may be a party to a settlement on p_list, in the tree whose
-- root is p_root: on the list now, or, on a live list, holding a member's
-- place on a live bill of the tree's live lists (someone who left can still
-- pay or be paid back, and confirm what they were paid). Internal.
CREATE FUNCTION public.clearlist_settlement_member(p_root uuid, p_list uuid, p_user uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT public.clearlist_bill_list_role(p_list, p_user) IS NOT NULL
      OR (p_list IN (SELECT public.clearlist_settlement_lists(p_root))
          AND EXISTS (SELECT 1 FROM public.bill_participants p JOIN public.bills b ON b.id = p.bill_id
                      WHERE p.user_id = p_user AND p.deleted_at IS NULL AND b.deleted_at IS NULL
                        AND p.list_id IN (SELECT public.clearlist_settlement_lists(p_root))));
$$;

-- Whether a guest called p_name (NFC, case-insensitive, as the apps match
-- guests) holds a place on a live bill of the tree's live lists. Internal.
CREATE FUNCTION public.clearlist_settlement_guest(p_root uuid, p_name text)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT EXISTS (SELECT 1 FROM public.bill_participants p JOIN public.bills b ON b.id = p.bill_id
                 WHERE p.kind = 'guest' AND p.deleted_at IS NULL AND b.deleted_at IS NULL
                   AND p.list_id IN (SELECT public.clearlist_settlement_lists(p_root))
                   AND lower(normalize(p.name, NFC)) = lower(normalize(p_name, NFC)));
$$;

-- A settlement party's key, as the apps key parties: the account, or 'g:'
-- and the guest's name after NFC and lowercasing; NULL for a former member.
-- Internal.
CREATE FUNCTION public.clearlist_settlement_party(p_user uuid, p_guest text)
RETURNS text
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT COALESCE(p_user::text, 'g:' || lower(normalize(p_guest, NFC)));
$$;

-- Who confirms a settlement: its recipient; for a converted settle-up (paid
-- fields set: debts both ways netted at one phone's rates, so the server
-- can't tell which way the money went), the person who didn't record it.
-- NULL when that person has no account (a guest, a former member). From the
-- row alone, so a recorder released by an account deletion (created_by and
-- their party NULL) still leaves the other person. Internal.
CREATE FUNCTION public.clearlist_settlement_authority(p_paid bigint, p_from uuid, p_to uuid, p_by uuid)
RETURNS uuid
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT CASE WHEN p_paid IS NULL OR p_from IS NOT DISTINCT FROM p_by THEN p_to ELSE p_from END;
$$;

-- Who hears its answer: the other side of clearlist_settlement_authority (the
-- payer; for a converted settle-up, its recorder). Internal.
CREATE FUNCTION public.clearlist_settlement_counterpart(p_paid bigint, p_from uuid, p_to uuid, p_by uuid)
RETURNS uuid
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT CASE WHEN p_paid IS NULL OR p_from IS NOT DISTINCT FROM p_by THEN p_from ELSE p_to END;
$$;

DO $$ DECLARE fn text; BEGIN
  FOREACH fn IN ARRAY ARRAY['clearlist_settlement_lists(uuid)',
                            'clearlist_settlement_member(uuid, uuid, uuid)', 'clearlist_settlement_guest(uuid, text)',
                            'clearlist_settlement_party(uuid, text)', 'clearlist_settlement_authority(bigint, uuid, uuid, uuid)',
                            'clearlist_settlement_counterpart(bigint, uuid, uuid, uuid)'] LOOP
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
-- one of its live bills, or a guest on one of its live bills; the tree's
-- deleted stops don't count); a bill's settlement is in the bill's currency
-- and on the bill's own list (a trip's settlement that names no bill sits on
-- the root; one that names a stop's bill sits on that stop, and trip
-- balances count both). Guest names compare after NFC and lowercasing, as the
-- apps key guests.
--
-- Both sides agree (the owner's rule, 13 November). The guard sets status:
-- a settlement counts at once ('confirmed') when its recorder is the one who
-- confirms it (clearlist_settlement_authority: its recipient, or for a
-- converted settle-up the other person), or when that person can't (a guest,
-- a former member, an account being deleted); otherwise it waits ('pending')
-- for them (clearlist_confirm_settlement / clearlist_decline_settlement
-- below), someone who left the list but holds a place on one of its bills
-- included (the conductor's decision of 13 November: their place is what
-- lets them be paid, so it lets them confirm it). The status columns are
-- stamped before anything can return, so no client-sent value is kept.
--
-- The rows of one group (a converted settle-up, or a payment past 10^9 in
-- chunks; at most 20) are one payment between two people, written in one
-- request (one transaction) by one recorder, so the answer RPC can treat
-- them as one; bill_settlements_group_whole keeps them deleted or live
-- together.
--
-- The same payment (parties, currency, amount, anywhere in the tree's live
-- lists) twice: while one is pending it is never recorded again (23505; the
-- person who confirms it is told to, with its id in HINT); a confirmed one
-- recorded or confirmed in the last five minutes isn't either (23505: two
-- phones marking one debt paid). Checked at insert and when a cancelled
-- pending one comes back, under one advisory lock per tree and pair of
-- people.
--
-- After it's recorded, an end user changes only whether it's deleted; its
-- status columns change only inside the answer RPC (its transaction-local
-- marker, for this payment's rows), and list-notify's markers only for the
-- service role. One brought back is checked as a new record is: both its
-- people still parties (review N1), never part of a declined payment, and a
-- pending one against doubles. A referential action is let through (M7
-- review N3).
CREATE OR REPLACE FUNCTION public.bill_settlements_guard() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_user boolean := auth.uid() IS NOT NULL AND pg_trigger_depth() = 1;
  v_root uuid;
  v_bill record;
  v_from text;
  v_to text;
  v_auth uuid;
  v_match record;
BEGIN
  NEW.updated_at := clock_timestamp();
  IF v_uid IS NOT NULL THEN NEW.last_modified_by := v_uid; END IF;
  IF TG_OP = 'UPDATE' THEN
    IF v_user THEN
      NEW.list_id := OLD.list_id; NEW.bill_id := OLD.bill_id;
      NEW.from_user_id := OLD.from_user_id; NEW.from_guest := OLD.from_guest;
      NEW.to_user_id := OLD.to_user_id; NEW.to_guest := OLD.to_guest;
      NEW.amount_minor := OLD.amount_minor; NEW.currency := OLD.currency;
      NEW.settled_at := OLD.settled_at; NEW.created_by := OLD.created_by;
      NEW.group_id := OLD.group_id; NEW.paid_minor := OLD.paid_minor;
      NEW.paid_currency := OLD.paid_currency; NEW.fx_date := OLD.fx_date;
      NEW.notified_at := OLD.notified_at; NEW.answer_notified_at := OLD.answer_notified_at;
      IF current_setting('clearlist.settlement', true) IS DISTINCT FROM COALESCE(OLD.group_id, OLD.id)::text THEN
        NEW.status := OLD.status; NEW.confirmed_at := OLD.confirmed_at;
        NEW.confirmed_by := OLD.confirmed_by; NEW.declined_at := OLD.declined_at;
      END IF;
    END IF;
    NEW.id := OLD.id; NEW.created_at := OLD.created_at;
    -- Only an end user bringing one back is checked again, below.
    IF NOT v_user OR OLD.deleted_at IS NULL OR NEW.deleted_at IS NOT NULL THEN
      RETURN NEW;
    END IF;
    -- A declined payment stays declined, all of it (review B1).
    IF NEW.group_id IS NOT NULL AND EXISTS (SELECT 1 FROM public.bill_settlements s
                                            WHERE s.group_id = NEW.group_id AND s.declined_at IS NOT NULL) THEN
      RAISE EXCEPTION 'A group is one payment between two people, recorded at once' USING ERRCODE = '23514';
    END IF;
  ELSE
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
  END IF;
  -- Its two people: recorded now, or brought back (a former member, or a
  -- place gone since, can't be settled with).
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
  v_from := public.clearlist_settlement_party(NEW.from_user_id, NEW.from_guest);
  v_to := public.clearlist_settlement_party(NEW.to_user_id, NEW.to_guest);
  IF TG_OP = 'UPDATE' THEN
    -- A confirmed one comes back unchecked for doubles (its Undo).
    IF NEW.status <> 'pending' THEN
      RETURN NEW;
    END IF;
  ELSE
    IF NEW.bill_id IS NOT NULL THEN
      SELECT b.list_id, b.currency INTO v_bill FROM public.bills b WHERE b.id = NEW.bill_id;
      IF NOT FOUND OR v_bill.list_id <> NEW.list_id THEN
        RAISE EXCEPTION 'A settlement is between two people on the list' USING ERRCODE = '23514';
      END IF;
      IF v_bill.currency <> NEW.currency THEN
        RAISE EXCEPTION 'A bill is settled in its own currency' USING ERRCODE = '23514';
      END IF;
    END IF;
    -- Who confirms it, and whether they can: an active account (a party, so
    -- on the list or holding a place on one of its bills).
    v_auth := public.clearlist_settlement_authority(NEW.paid_minor, NEW.from_user_id, NEW.to_user_id, NEW.created_by);
    IF v_uid IS NOT NULL THEN
      NEW.declined_at := NULL; NEW.notified_at := NULL; NEW.answer_notified_at := NULL;
      IF v_auth IS NOT NULL AND v_auth <> v_uid AND public.clearlist_user_active(v_auth) THEN
        NEW.status := 'pending'; NEW.confirmed_at := NULL; NEW.confirmed_by := NULL;
      ELSE
        NEW.status := 'confirmed'; NEW.confirmed_at := now(); NEW.confirmed_by := v_uid;
      END IF;
    ELSIF NEW.status = 'confirmed' THEN
      -- The service role records what it says it is (a CHECK keeps the shape).
      NEW.confirmed_at := COALESCE(NEW.confirmed_at, now());
    END IF;
    -- A retried insert of an id that's already there (a lost reply) passes
    -- and is then ignored as a duplicate (Prefer: resolution=ignore-duplicates).
    -- Its status columns are already the server's (review S1): should that row
    -- be gone by the time this one reaches the primary key, this one is stored
    -- as the guard decided, never as sent.
    IF EXISTS (SELECT 1 FROM public.bill_settlements s WHERE s.id = NEW.id) THEN
      RETURN NEW;
    END IF;
    -- One payment: a converted settle-up nets two people's debts, so one of
    -- them records it; and every other row of the group was written in this
    -- transaction (created_at is its start) by the same recorder, in the same
    -- tree, with the same paid fields, between the same two people (chunks
    -- also in one direction and currency). At most 20 rows (2 x 10^10 in
    -- chunks; the apps send no more).
    IF NEW.group_id IS NOT NULL
       AND ((v_uid IS NOT NULL AND NEW.paid_minor IS NOT NULL
             AND v_uid IS DISTINCT FROM NEW.from_user_id AND v_uid IS DISTINCT FROM NEW.to_user_id)
            OR EXISTS (SELECT 1 FROM public.bill_settlements s
                       WHERE s.group_id = NEW.group_id AND NOT COALESCE(
                         s.created_at = now() AND s.created_by IS NOT DISTINCT FROM NEW.created_by
                         AND s.list_id IN (SELECT l.id FROM public.grocery_lists l WHERE l.id = v_root OR l.root_list_id = v_root)
                         AND (s.paid_minor, s.paid_currency, s.fx_date) IS NOT DISTINCT FROM (NEW.paid_minor, NEW.paid_currency, NEW.fx_date)
                         AND ((public.clearlist_settlement_party(s.from_user_id, s.from_guest) = v_from
                               AND public.clearlist_settlement_party(s.to_user_id, s.to_guest) = v_to
                               AND (NEW.paid_minor IS NOT NULL OR s.currency = NEW.currency))
                              OR (NEW.paid_minor IS NOT NULL
                                  AND public.clearlist_settlement_party(s.from_user_id, s.from_guest) = v_to
                                  AND public.clearlist_settlement_party(s.to_user_id, s.to_guest) = v_from)), false))) THEN
      RAISE EXCEPTION 'A group is one payment between two people, recorded at once' USING ERRCODE = '23514';
    END IF;
    IF NEW.group_id IS NOT NULL AND (SELECT count(*) FROM public.bill_settlements s WHERE s.group_id = NEW.group_id) >= 20 THEN
      RAISE EXCEPTION 'A group is one payment between two people, recorded at once' USING ERRCODE = '23514';
    END IF;
  END IF;

  -- The same payment twice. The lock queues two phones recording (or
  -- restoring) a payment between the same two people at once; the second
  -- then sees the first's committed row (each statement here takes a new
  -- snapshot).
  PERFORM pg_advisory_xact_lock(hashtextextended('settlement:' || v_root::text || ':'
    || least(v_from, v_to) || ':' || greatest(v_from, v_to), 0));
  -- A pending one: whoever confirms it is told to, anyone else that it waits.
  SELECT s.id, public.clearlist_settlement_authority(s.paid_minor, s.from_user_id, s.to_user_id, s.created_by) = v_uid AS mine
  INTO v_match
  FROM public.bill_settlements s
  WHERE s.list_id IN (SELECT public.clearlist_settlement_lists(v_root))
    AND s.deleted_at IS NULL AND s.status = 'pending' AND s.id <> NEW.id
    AND (NEW.group_id IS NULL OR s.group_id IS DISTINCT FROM NEW.group_id)
    AND s.currency = NEW.currency AND s.amount_minor = NEW.amount_minor
    AND public.clearlist_settlement_party(s.from_user_id, s.from_guest) = v_from
    AND public.clearlist_settlement_party(s.to_user_id, s.to_guest) = v_to
  ORDER BY 2 DESC NULLS LAST, s.id
  LIMIT 1;
  IF FOUND THEN
    IF v_match.mine THEN
      RAISE EXCEPTION 'This payment is waiting for you to confirm it' USING ERRCODE = '23505', HINT = v_match.id::text;
    END IF;
    RAISE EXCEPTION 'This payment is waiting to be confirmed' USING ERRCODE = '23505';
  END IF;
  -- A confirmed one, recorded or confirmed in the last five minutes.
  IF EXISTS (SELECT 1 FROM public.bill_settlements s
             WHERE s.list_id IN (SELECT public.clearlist_settlement_lists(v_root))
               AND s.deleted_at IS NULL AND s.status = 'confirmed' AND s.id <> NEW.id
               AND (NEW.group_id IS NULL OR s.group_id IS DISTINCT FROM NEW.group_id)
               AND s.currency = NEW.currency AND s.amount_minor = NEW.amount_minor
               AND public.clearlist_settlement_party(s.from_user_id, s.from_guest) = v_from
               AND public.clearlist_settlement_party(s.to_user_id, s.to_guest) = v_to
               AND COALESCE(s.confirmed_at, s.created_at) > now() - interval '5 minutes') THEN
    RAISE EXCEPTION 'This payment was already recorded' USING ERRCODE = '23505';
  END IF;
  RETURN NEW;
END;
$$;

-- A group is cancelled, undone and restored whole (review B1): at the end of
-- the transaction (so one PATCH ?group_id=eq.<G> passes however its rows are
-- ordered), the rows of every group a write touched are all deleted or all
-- live, whoever wrote them; a PATCH of one row of a group, or one row of it
-- sent already deleted, is refused (23514) and nothing of it is kept.
-- Deferred: PostgREST commits each request, and the error comes back as the
-- request's.
CREATE FUNCTION public.bill_settlements_group_whole() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF (SELECT count(DISTINCT s.deleted_at IS NULL) FROM public.bill_settlements s WHERE s.group_id = NEW.group_id) > 1 THEN
    RAISE EXCEPTION 'A group is one payment between two people, recorded at once' USING ERRCODE = '23514';
  END IF;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.bill_settlements_group_whole() FROM PUBLIC, anon, authenticated;
CREATE CONSTRAINT TRIGGER bill_settlements_group_whole AFTER INSERT OR UPDATE OF deleted_at ON public.bill_settlements
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW WHEN (NEW.group_id IS NOT NULL)
  EXECUTE FUNCTION public.bill_settlements_group_whole();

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
  v_root uuid;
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
    -- At most 20 live templates in a list's tree (a trip and its stops
    -- together), counted under one lock per tree so two at once can't make 21
    -- (review N7; the next statement's snapshot sees the first's committed
    -- row). A retried id doesn't count itself, so it's ignored, not refused.
    -- (A deleted template never comes back: the update policy needs it live.)
    IF TG_OP = 'INSERT' THEN
      SELECT COALESCE(l.root_list_id, l.id) INTO v_root FROM public.grocery_lists l WHERE l.id = NEW.list_id;
      PERFORM pg_advisory_xact_lock(hashtextextended('bill_recurrences:' || v_root::text, 0));
      IF (SELECT count(*) FROM public.bill_recurrences r
          WHERE r.list_id IN (SELECT l.id FROM public.grocery_lists l WHERE l.id = v_root OR l.root_list_id = v_root)
            AND r.deleted_at IS NULL AND r.id <> NEW.id) >= 20 THEN
        RAISE EXCEPTION 'A list can have at most 20 recurring bills' USING ERRCODE = '23514';
      END IF;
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

-- Who may tombstone a settlement or bring it back (an end user's UPDATE
-- changes only deleted_at): a pending one, only whoever recorded it ("Cancel"
-- and its Undo); a confirmed one, whoever it says received the money or
-- whoever confirmed it (the recipient, or a recorder who stood in for a
-- recipient without an account), and the list's owner may undo a live one
-- but never bring one back ("Undo" and its restore: the conductor's decision
-- of 13 November, so an owner who owes money can't put back a payment its
-- recipient took back). Never a declined one. Not the payer named by
-- someone else's record (M7 input N15). A group's rows go together
-- (bill_settlements_group_whole), so someone allowed only some of them is
-- refused the whole. Confirming and declining go through the RPCs below. The
-- INSERT policy is 20261107160000's, unchanged.
DROP POLICY "bill_settlements: party or owner update" ON public.bill_settlements;
CREATE POLICY "bill_settlements: cancel, undo or restore" ON public.bill_settlements FOR UPDATE TO authenticated
  USING (public.clearlist_bill_role(list_id) IS NOT NULL AND declined_at IS NULL
         AND ((status = 'pending' AND created_by = (SELECT auth.uid()))
              OR (status = 'confirmed' AND (to_user_id = (SELECT auth.uid()) OR confirmed_by = (SELECT auth.uid())
                                            OR (deleted_at IS NULL AND public.clearlist_bill_role(list_id) = 'owner')))))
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

-- A list back from the bin (or the trip, or the stop, it sits in): each of
-- its live, unpaused templates keeps at most its latest due date and the
-- three before it, and the older dates that passed while the list was
-- deleted are skipped, as a resume skips a pause's (review N4). So the next
-- asks make at most four bills, not one for every missed week. A template
-- nobody asked for while its list was live still catches up in full (§7: a
-- year of monthly rent after a long absence, twelve a pull). Under each
-- template's row lock, in id order; through bill_recurrences_guard as a
-- trigger's write (next_due recomputed).
CREATE FUNCTION public.grocery_lists_restore_recurrences() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_today date := (now() AT TIME ZONE 'UTC')::date;
  v_rec record;
  v_k integer;
BEGIN
  FOR v_rec IN SELECT r.id, r.anchor_date, r.repeats, r.next_index FROM public.bill_recurrences r
               WHERE r.list_id IN (SELECT l.id FROM public.grocery_lists l
                                   WHERE l.id = NEW.id OR l.parent_list_id = NEW.id OR l.root_list_id = NEW.id)
                 AND r.deleted_at IS NULL AND NOT r.paused
               ORDER BY r.id FOR UPDATE LOOP
    -- The latest index due by tomorrow in UTC (the RPC's "due").
    v_k := v_rec.next_index;
    WHILE v_k < 100000 AND public.clearlist_recurrence_date(v_rec.anchor_date, v_rec.repeats, v_k + 1) <= v_today + 1 LOOP
      v_k := v_k + 1;
    END LOOP;
    IF v_k - 3 > v_rec.next_index THEN
      UPDATE public.bill_recurrences SET next_index = v_k - 3 WHERE id = v_rec.id;
    END IF;
  END LOOP;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.grocery_lists_restore_recurrences() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER grocery_lists_restore_recurrences AFTER UPDATE OF deleted_at ON public.grocery_lists
  FOR EACH ROW WHEN (OLD.deleted_at IS NOT NULL AND NEW.deleted_at IS NULL)
  EXECUTE FUNCTION public.grocery_lists_restore_recurrences();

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

-- ── Settlements: the one who confirms it confirms or declines it ────────────

-- The answer to a pending payment, for all its rows at once (a group is one
-- payment: a converted settle-up, or chunks), or for none of them. Only the
-- person who confirms it (clearlist_settlement_authority), on an active
-- account, on the list or (someone who left) still holding a place on a live
-- bill of the tree, the place that let them be paid (the conductor's
-- decision of 13 November); a missing row answers as someone else's does
-- ('forbidden'), and the caller is authorised before any row is locked (a
-- payment's people never change under an end user). Then its rows are
-- locked in id order, so a second phone, the recorder's cancel and the other
-- answer queue here, and the state is read again under the lock. A payment
-- is answered only while every row of it is live and pending (review B1:
-- never half of a group):
-- - confirm: 'confirmed' (its rows become confirmed, stamped now and by the
--   caller); 'already' (all of it is confirmed); 'gone' (anything else:
--   cancelled, declined or undone meanwhile, even in part);
-- - decline: 'declined' (its rows are tombstoned, declined_at = deleted_at =
--   now); 'already' (all of it is declined); 'confirmed' (all of it was
--   confirmed: undo it instead); 'gone' (anything else).
-- Every reply but 'forbidden' carries the payment's rows as stored ("rows"),
-- for the echo rule. The writes go through bill_settlements_guard, which lets
-- the status columns change only under this transaction's marker naming this
-- payment (clearlist.settlement: its group, or its id), cleared before it
-- returns. Internal: the two RPCs below call it.
CREATE FUNCTION public.clearlist_answer_settlement(p_settlement uuid, p_confirm boolean)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_row record;
  v_state record;
  v_status text;
BEGIN
  IF v_uid IS NULL OR p_settlement IS NULL OR p_confirm IS NULL OR NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'Not allowed' USING ERRCODE = '42501';
  END IF;
  SELECT s.list_id, s.group_id,
         public.clearlist_settlement_authority(s.paid_minor, s.from_user_id, s.to_user_id, s.created_by) AS authority,
         (SELECT COALESCE(l.root_list_id, l.id) FROM public.grocery_lists l WHERE l.id = s.list_id) AS root
  INTO v_row FROM public.bill_settlements s WHERE s.id = p_settlement;
  IF NOT FOUND OR v_row.authority IS DISTINCT FROM v_uid
     OR NOT public.clearlist_settlement_member(v_row.root, v_row.list_id, v_uid) THEN
    RETURN json_build_object('status', 'forbidden');
  END IF;
  PERFORM 1 FROM public.bill_settlements s
  WHERE (v_row.group_id IS NULL AND s.id = p_settlement) OR s.group_id = v_row.group_id
  ORDER BY s.id FOR UPDATE;
  SELECT count(*) AS total,
         count(*) FILTER (WHERE s.deleted_at IS NULL AND s.status = 'pending') AS pending,
         count(*) FILTER (WHERE s.deleted_at IS NULL AND s.status = 'confirmed') AS confirmed,
         count(*) FILTER (WHERE s.declined_at IS NOT NULL) AS declined,
         bool_and(public.clearlist_settlement_authority(s.paid_minor, s.from_user_id, s.to_user_id, s.created_by)
                  IS NOT DISTINCT FROM v_uid) AS mine
  INTO v_state
  FROM public.bill_settlements s
  WHERE (v_row.group_id IS NULL AND s.id = p_settlement) OR s.group_id = v_row.group_id;
  -- Released by an account deletion while this waited.
  IF NOT v_state.mine THEN
    RETURN json_build_object('status', 'forbidden');
  END IF;
  v_status := CASE
    WHEN v_state.pending = v_state.total THEN CASE WHEN p_confirm THEN 'confirmed' ELSE 'declined' END
    WHEN v_state.confirmed = v_state.total THEN CASE WHEN p_confirm THEN 'already' ELSE 'confirmed' END
    WHEN v_state.declined = v_state.total AND NOT p_confirm THEN 'already'
    ELSE 'gone' END;
  IF v_state.pending = v_state.total THEN
    PERFORM set_config('clearlist.settlement', COALESCE(v_row.group_id, p_settlement)::text, true);
    IF p_confirm THEN
      UPDATE public.bill_settlements s SET status = 'confirmed', confirmed_at = now(), confirmed_by = v_uid
      WHERE ((v_row.group_id IS NULL AND s.id = p_settlement) OR s.group_id = v_row.group_id)
        AND s.deleted_at IS NULL AND s.status = 'pending';
    ELSE
      UPDATE public.bill_settlements s SET deleted_at = now(), declined_at = now()
      WHERE ((v_row.group_id IS NULL AND s.id = p_settlement) OR s.group_id = v_row.group_id)
        AND s.deleted_at IS NULL AND s.status = 'pending';
    END IF;
    PERFORM set_config('clearlist.settlement', '', true);
  END IF;
  RETURN json_build_object('status', v_status, 'rows',
    (SELECT json_agg(to_json(s) ORDER BY s.id) FROM public.bill_settlements s
     WHERE (v_row.group_id IS NULL AND s.id = p_settlement) OR s.group_id = v_row.group_id));
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_answer_settlement(uuid, boolean) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_answer_settlement(uuid, boolean) TO service_role;

-- "Confirm": the recipient's prompt, and what the app does on "This payment
-- is waiting for you to confirm it" (the HINT names the row).
CREATE FUNCTION public.clearlist_confirm_settlement(p_settlement uuid)
RETURNS json
LANGUAGE sql SECURITY DEFINER SET search_path = '' AS $$
  SELECT public.clearlist_answer_settlement(p_settlement, true);
$$;

-- "I haven't received it".
CREATE FUNCTION public.clearlist_decline_settlement(p_settlement uuid)
RETURNS json
LANGUAGE sql SECURITY DEFINER SET search_path = '' AS $$
  SELECT public.clearlist_answer_settlement(p_settlement, false);
$$;

DO $$ DECLARE fn text; BEGIN
  FOREACH fn IN ARRAY ARRAY['clearlist_confirm_settlement(uuid)', 'clearlist_decline_settlement(uuid)'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%s FROM PUBLIC, anon', fn);
    EXECUTE format('GRANT EXECUTE ON FUNCTION public.%s TO authenticated, service_role', fn);
  END LOOP;
END $$;

-- ── Notification: "Alex says they paid you £23.40" ──────────────────────────

-- Called by list-notify's kind "settlement" (service role), once for each
-- event of a payment (all its rows together):
-- - 'pending': by its recorder, while it waits, to the one who confirms it;
-- - 'confirmed' / 'declined': by the one who confirmed (through the RPC, not a
--   record that counted at once) or declined it, to the payer (for a
--   converted settle-up, its recorder).
-- The one who'd hear it must be on the list (a stop's members are its
-- trip's), on an active account, and not muting it (read on the trip's
-- root, as clearlist_prepare_bill_notification does); otherwise 'nothing',
-- unmarked. The event is marked on the rows (notified_at /
-- answer_notified_at) under their row locks, even when no device is
-- reached, so a second call answers 'nothing'. At most one alert of each
-- kind a minute from one person to another in a tree ('wait'), read from
-- those marks under an advisory lock (not clearlist_list_notifications: one
-- person settling with three people in a minute reaches all three). The
-- actor is authorised (active; the row's recorder, on the list, or the one
-- who confirms it, on the list or holding a place as the answer RPC allows)
-- before any row is locked; anyone else, a missing row or
-- another list's is 'forbidden'. The amount is a converted settle-up's paid
-- total, else the payment's rows added up (chunks share one currency).
CREATE FUNCTION public.clearlist_prepare_settlement_notification(p_list uuid, p_settlement uuid, p_actor uuid)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_row record;
  v_event text;
  v_to uuid;
  v_root uuid;
  v_last timestamptz;
  v_amount bigint;
  v_currency text;
  v_list record;
  v_actor text;
  v_payer text;
  v_devices json;
BEGIN
  IF p_list IS NULL OR p_settlement IS NULL OR p_actor IS NULL THEN
    RAISE EXCEPTION 'Invalid settlement notification' USING ERRCODE = '22023';
  END IF;
  SELECT s.list_id, s.group_id, s.created_by,
         public.clearlist_settlement_authority(s.paid_minor, s.from_user_id, s.to_user_id, s.created_by) AS authority,
         (SELECT COALESCE(l.root_list_id, l.id) FROM public.grocery_lists l WHERE l.id = s.list_id) AS root
  INTO v_row FROM public.bill_settlements s WHERE s.id = p_settlement;
  -- The one who confirms it may have left and still hold a place (they
  -- answer as clearlist_answer_settlement lets them); a recorder must be on it.
  IF NOT FOUND OR v_row.list_id <> p_list OR NOT public.clearlist_user_active(p_actor)
     OR (v_row.created_by IS DISTINCT FROM p_actor AND v_row.authority IS DISTINCT FROM p_actor)
     OR (public.clearlist_bill_list_role(p_list, p_actor) IS NULL
         AND (v_row.authority IS DISTINCT FROM p_actor OR NOT public.clearlist_settlement_member(v_row.root, p_list, p_actor))) THEN
    RETURN json_build_object('status', 'forbidden');
  END IF;
  PERFORM 1 FROM public.bill_settlements s
  WHERE (v_row.group_id IS NULL AND s.id = p_settlement) OR s.group_id = v_row.group_id
  ORDER BY s.id FOR UPDATE;
  SELECT s.list_id, s.group_id, s.status, s.deleted_at, s.declined_at, s.created_by, s.confirmed_by, s.notified_at,
         s.answer_notified_at, s.from_user_id, s.from_guest, s.paid_minor, s.paid_currency, s.currency,
         public.clearlist_settlement_authority(s.paid_minor, s.from_user_id, s.to_user_id, s.created_by) AS authority,
         public.clearlist_settlement_counterpart(s.paid_minor, s.from_user_id, s.to_user_id, s.created_by) AS counterpart
  INTO v_row FROM public.bill_settlements s WHERE s.id = p_settlement;
  v_event := CASE
    WHEN v_row.deleted_at IS NULL AND v_row.status = 'pending' AND v_row.created_by = p_actor THEN 'pending'
    WHEN v_row.deleted_at IS NULL AND v_row.status = 'confirmed' AND v_row.authority = p_actor
         AND v_row.confirmed_by = p_actor AND v_row.created_by IS DISTINCT FROM p_actor THEN 'confirmed'
    WHEN v_row.declined_at IS NOT NULL AND v_row.authority = p_actor THEN 'declined' END;
  -- Its recorder or the one who confirms it with nothing of theirs to
  -- announce now (answered, cancelled, undone, or a record that counted at
  -- once), or released by an account deletion while this waited.
  IF v_event IS NULL THEN
    RETURN json_build_object('status', CASE WHEN v_row.created_by = p_actor OR v_row.authority = p_actor
                                            THEN 'nothing' ELSE 'forbidden' END);
  END IF;
  IF (v_event = 'pending' AND v_row.notified_at IS NOT NULL) OR (v_event <> 'pending' AND v_row.answer_notified_at IS NOT NULL) THEN
    RETURN json_build_object('status', 'nothing');
  END IF;
  v_to := CASE WHEN v_event = 'pending' THEN v_row.authority ELSE v_row.counterpart END;
  IF v_to IS NULL OR v_to = p_actor OR public.clearlist_bill_list_role(p_list, v_to) IS NULL
     OR NOT public.clearlist_user_active(v_to) THEN
    RETURN json_build_object('status', 'nothing');
  END IF;

  SELECT l.name, l.emoji, l.list_type, COALESCE(l.root_list_id, l.id) AS root INTO v_list
  FROM public.grocery_lists l WHERE l.id = p_list;
  v_root := v_list.root;
  PERFORM pg_advisory_xact_lock(hashtextextended('list-notify:' || v_root || ':' || p_actor || ':' || v_to || ':settlement', 0));
  SELECT max(CASE WHEN v_event = 'pending' THEN s.notified_at ELSE s.answer_notified_at END) INTO v_last
  FROM public.bill_settlements s
  WHERE s.list_id IN (SELECT l.id FROM public.grocery_lists l WHERE l.id = v_root OR l.root_list_id = v_root)
    AND CASE WHEN v_event = 'pending'
          THEN s.created_by = p_actor
               AND public.clearlist_settlement_authority(s.paid_minor, s.from_user_id, s.to_user_id, s.created_by) = v_to
          ELSE public.clearlist_settlement_authority(s.paid_minor, s.from_user_id, s.to_user_id, s.created_by) = p_actor
               AND public.clearlist_settlement_counterpart(s.paid_minor, s.from_user_id, s.to_user_id, s.created_by) = v_to END;
  IF v_last > now() - interval '60 seconds' THEN
    RETURN json_build_object('status', 'wait',
      'retry_after', greatest(1, ceil(extract(epoch FROM v_last + interval '60 seconds' - now())))::int);
  END IF;

  IF v_row.paid_minor IS NOT NULL THEN
    v_amount := v_row.paid_minor;
    v_currency := v_row.paid_currency;
  ELSE
    SELECT sum(s.amount_minor) INTO v_amount FROM public.bill_settlements s
    WHERE ((v_row.group_id IS NULL AND s.id = p_settlement) OR s.group_id = v_row.group_id)
      AND s.status = v_row.status AND (s.deleted_at IS NULL) = (v_row.deleted_at IS NULL)
      AND (s.declined_at IS NULL) = (v_row.declined_at IS NULL);
    v_currency := v_row.currency;
  END IF;
  -- Someone else recorded what the payer paid ("Olive says Vera paid you").
  IF v_event = 'pending' AND v_row.paid_minor IS NULL AND v_row.from_user_id IS DISTINCT FROM p_actor THEN
    v_payer := COALESCE((SELECT left(NULLIF(trim(p.display_name), ''), 60) FROM public.clearlist_profiles p WHERE p.id = v_row.from_user_id),
                        v_row.from_guest, 'Someone');
  END IF;
  SELECT COALESCE(json_agg(json_build_object('token', d.token, 'environment', d.environment, 'platform', d.platform)), '[]'::json)
  INTO v_devices
  FROM public.clearlist_push_devices d
  WHERE d.user_id = v_to
    AND NOT EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = v_root AND s.user_id = v_to AND s.alerts_muted);

  IF v_event = 'pending' THEN
    UPDATE public.bill_settlements s SET notified_at = now()
    WHERE (v_row.group_id IS NULL AND s.id = p_settlement) OR s.group_id = v_row.group_id;
  ELSE
    UPDATE public.bill_settlements s SET answer_notified_at = now()
    WHERE (v_row.group_id IS NULL AND s.id = p_settlement) OR s.group_id = v_row.group_id;
  END IF;
  SELECT left(NULLIF(trim(p.display_name), ''), 60) INTO v_actor FROM public.clearlist_profiles p WHERE p.id = p_actor;
  RETURN json_build_object('status', 'send', 'actor', COALESCE(v_actor, 'Someone'),
    'list', json_build_object('name', v_list.name, 'emoji', v_list.emoji, 'type', v_list.list_type),
    'settlement', json_build_object('id', p_settlement, 'event', v_event, 'amount_minor', v_amount, 'currency', v_currency,
                                    'converted', v_row.paid_minor IS NOT NULL, 'payer', v_payer),
    'batches', json_build_array(json_build_object('count', 1, 'names', '[]'::json, 'all_done', false,
                                                  'note', NULL, 'devices', v_devices)));
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_prepare_settlement_notification(uuid, uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_prepare_settlement_notification(uuid, uuid, uuid) TO service_role;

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

-- 20261107160000's body, plus: pending payments that name them (as payer,
-- recipient or recorder) are withdrawn (tombstoned, not declined: they never
-- counted, and a former member can't be settled with); nothing names them as
-- a settlement's confirmer any more; the payment handles
-- go; templates the person paid lose their payer and pause; their shares
-- leave the templates (which pause, as their parts no longer add up);
-- templates they made lose the creator. delete-account already calls this
-- (functions/delete-account/handler.ts:108-111).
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
  UPDATE public.bill_settlements SET deleted_at = now()
    WHERE deleted_at IS NULL AND status = 'pending' AND p_user IN (from_user_id, to_user_id, created_by);
  UPDATE public.bill_settlements SET from_user_id = NULL WHERE from_user_id = p_user;
  UPDATE public.bill_settlements SET to_user_id = NULL WHERE to_user_id = p_user;
  UPDATE public.bill_settlements SET created_by = NULL WHERE created_by = p_user;
  UPDATE public.bill_settlements SET confirmed_by = NULL WHERE confirmed_by = p_user;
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

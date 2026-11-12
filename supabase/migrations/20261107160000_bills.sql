-- Bills (holiday plan M7, 7 November 2026): scan or type a restaurant bill on
-- a shared list, and everyone on it picks what they had. A bill has lines
-- (what the receipt lists), participants (members of the list, or guests
-- named by whoever runs the bill), claims (who had how much of each line) and
-- the receipt's extras. Settlements record who paid whom; M8 builds balances
-- on them. Personal bills never come here: they stay on the device and in the
-- user's own iCloud.
--
-- Money is integer minor units of the bill's ISO 4217 currency: at most
-- 1,000,000,000 per amount and for a bill's lines together. A claim is
-- integer parts: one unit of a line is 720720 parts (the lcm of 1..16), so a
-- unit shared by up to 16 people is exact.
--
-- Who may do what (every check goes through clearlist_bill_list_role, which
-- asks M5's clearlist_list_role: a trip's stop answers with the caller's role
-- on the trip's root):
-- - members of the list (any role) read its bills, add themselves to an open
--   bill and set their own claims;
-- - owners and editors create bills;
-- - a bill's managers (its creator, the member who paid, the list's owner)
--   edit it, add and remove people, claim for anyone, close and reopen it.
--
-- Step A. Non-destructive: five new tables with their functions, triggers and
-- policies, one more list-notification kind, a notification RPC and a
-- deletion RPC. Older apps never read the new tables.

-- ── Tables ──────────────────────────────────────────────────────────────────

CREATE TABLE public.bills (
  id uuid PRIMARY KEY,
  list_id uuid NOT NULL REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  created_by uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  source text NOT NULL DEFAULT 'manual' CHECK (source IN ('scan', 'manual')),
  mode text NOT NULL DEFAULT 'one_paid' CHECK (mode IN ('one_paid', 'pay_at_table')),
  -- A participant of this bill (checked by bills_guard; no FK, so the tables
  -- embed without ambiguity and a bill can be inserted before its people).
  payer_participant_id uuid,
  currency text NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
  merchant text CONSTRAINT bills_merchant_length CHECK (char_length(merchant) BETWEEN 1 AND 200),
  -- The day of the meal, as list_items.day_date (20261107150000): no app
  -- reads a date outside 1970..9999, nor 'infinity'.
  bill_date date CONSTRAINT bills_bill_date_range CHECK (bill_date BETWEEN DATE '1970-01-01' AND DATE '9999-12-31'),
  service_minor bigint NOT NULL DEFAULT 0 CHECK (service_minor BETWEEN 0 AND 1000000000),
  service_split text NOT NULL DEFAULT 'pro_rata' CHECK (service_split IN ('pro_rata', 'equal')),
  tip_minor bigint NOT NULL DEFAULT 0 CHECK (tip_minor BETWEEN 0 AND 1000000000),
  tip_split text NOT NULL DEFAULT 'pro_rata' CHECK (tip_split IN ('pro_rata', 'equal')),
  -- Tax added on top of the line prices (US sales tax). Tax already in the
  -- prices (UK VAT) is not an extra.
  tax_minor bigint NOT NULL DEFAULT 0 CHECK (tax_minor BETWEEN 0 AND 1000000000),
  tax_split text NOT NULL DEFAULT 'pro_rata' CHECK (tax_split IN ('pro_rata', 'equal')),
  discount_minor bigint NOT NULL DEFAULT 0 CHECK (discount_minor BETWEEN 0 AND 1000000000),
  discount_split text NOT NULL DEFAULT 'pro_rata' CHECK (discount_split IN ('pro_rata', 'equal')),
  -- What the receipt printed as its total, to check the lines against.
  receipt_total_minor bigint CHECK (receipt_total_minor BETWEEN 0 AND 1000000000),
  status text NOT NULL DEFAULT 'open' CHECK (status IN ('open', 'closed')),
  closed_at timestamptz,
  closed_by uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  -- When list-notify announced it (server only): a bill is announced once.
  notified_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  last_modified_by uuid,
  deleted_at timestamptz
);
CREATE INDEX bills_list ON public.bills (list_id);
CREATE INDEX bills_created_by ON public.bills (created_by);

CREATE TABLE public.bill_lines (
  id uuid PRIMARY KEY,
  bill_id uuid NOT NULL REFERENCES public.bills(id) ON DELETE CASCADE,
  -- The bill's list, stamped by bill_lines_guard: realtime filters on it.
  list_id uuid NOT NULL REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  name text NOT NULL CONSTRAINT bill_lines_name_length CHECK (char_length(name) BETWEEN 1 AND 200),
  quantity integer NOT NULL DEFAULT 1 CHECK (quantity BETWEEN 1 AND 999),
  unit_price_minor bigint CHECK (unit_price_minor BETWEEN 0 AND 1000000000),
  total_minor bigint NOT NULL CHECK (total_minor BETWEEN 0 AND 1000000000),
  position integer NOT NULL DEFAULT 0 CHECK (position BETWEEN 0 AND 10000),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  last_modified_by uuid,
  deleted_at timestamptz
);
CREATE INDEX bill_lines_bill ON public.bill_lines (bill_id);
CREATE INDEX bill_lines_list ON public.bill_lines (list_id);

CREATE TABLE public.bill_participants (
  id uuid PRIMARY KEY,
  bill_id uuid NOT NULL REFERENCES public.bills(id) ON DELETE CASCADE,
  list_id uuid NOT NULL REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  user_id uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  -- Stamped by bill_participants_guard, never sent by apps: 'member' (named
  -- from their profile), 'guest' (named by whoever added them) or 'former'
  -- (the account was deleted; the place and its claims stay, unnamed).
  kind text NOT NULL DEFAULT 'guest' CHECK (kind IN ('member', 'guest', 'former')),
  name text CONSTRAINT bill_participants_name_length CHECK (char_length(name) BETWEEN 1 AND 60),
  position integer NOT NULL DEFAULT 0 CHECK (position BETWEEN 0 AND 10000),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  last_modified_by uuid,
  deleted_at timestamptz,
  CONSTRAINT bill_participants_kind_shape CHECK (
    (kind = 'member' AND user_id IS NOT NULL)
    OR (kind = 'guest' AND user_id IS NULL AND name IS NOT NULL)
    OR (kind = 'former' AND user_id IS NULL AND name IS NULL)),
  CONSTRAINT bill_participants_one_per_member UNIQUE (bill_id, user_id)
);
CREATE INDEX bill_participants_list ON public.bill_participants (list_id);
CREATE INDEX bill_participants_user ON public.bill_participants (user_id);

CREATE TABLE public.bill_claims (
  line_id uuid NOT NULL REFERENCES public.bill_lines(id) ON DELETE CASCADE,
  participant_id uuid NOT NULL REFERENCES public.bill_participants(id) ON DELETE CASCADE,
  -- Stamped from the line by bill_claims_guard.
  bill_id uuid NOT NULL REFERENCES public.bills(id) ON DELETE CASCADE,
  list_id uuid NOT NULL REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  -- Units x 720720. 0 = no claim (an unclaim is an update, so realtime sees it).
  parts integer NOT NULL CHECK (parts BETWEEN 0 AND 719999280),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  last_modified_by uuid,
  PRIMARY KEY (line_id, participant_id)
);
CREATE INDEX bill_claims_participant ON public.bill_claims (participant_id);
CREATE INDEX bill_claims_bill ON public.bill_claims (bill_id);
CREATE INDEX bill_claims_list ON public.bill_claims (list_id);

-- Who paid whom (M8 nets them with the bills). A party is a member, a guest
-- by name, or neither: an account that was deleted.
CREATE TABLE public.bill_settlements (
  id uuid PRIMARY KEY,
  list_id uuid NOT NULL REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  bill_id uuid REFERENCES public.bills(id) ON DELETE SET NULL,
  from_user_id uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  from_guest text CONSTRAINT bill_settlements_from_guest_length CHECK (char_length(from_guest) BETWEEN 1 AND 60),
  to_user_id uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  to_guest text CONSTRAINT bill_settlements_to_guest_length CHECK (char_length(to_guest) BETWEEN 1 AND 60),
  amount_minor bigint NOT NULL CHECK (amount_minor BETWEEN 1 AND 1000000000),
  currency text NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
  -- As grocery_lists_event_at_finite (20261107140100): no app reads 'infinity'.
  settled_at timestamptz CONSTRAINT bill_settlements_settled_at_finite CHECK (isfinite(settled_at)),
  created_by uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  last_modified_by uuid,
  deleted_at timestamptz,
  CONSTRAINT bill_settlements_from_one CHECK (from_user_id IS NULL OR from_guest IS NULL),
  CONSTRAINT bill_settlements_to_one CHECK (to_user_id IS NULL OR to_guest IS NULL)
);
CREATE INDEX bill_settlements_list ON public.bill_settlements (list_id);
CREATE INDEX bill_settlements_bill ON public.bill_settlements (bill_id);
CREATE INDEX bill_settlements_from_user ON public.bill_settlements (from_user_id);
CREATE INDEX bill_settlements_to_user ON public.bill_settlements (to_user_id);

-- ── Access helpers ──────────────────────────────────────────────────────────

-- The role p_user holds on p_list ('owner', 'editor' or 'viewer'), or NULL:
-- not a member, or the list (or the trip it's a stop of) is deleted.
-- Internal: only definer code calls it (no client EXECUTE), so nobody can
-- probe another person's memberships. The role is M5's clearlist_list_role
-- (a stop answers with the role on its trip's root); that helper doesn't look
-- at deleted_at, so the deleted check is here. Every bill policy and trigger
-- goes through it.
CREATE FUNCTION public.clearlist_bill_list_role(p_list uuid, p_user uuid)
RETURNS text
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT public.clearlist_list_role(p_list, p_user)
  WHERE EXISTS (SELECT 1 FROM public.grocery_lists l
                LEFT JOIN public.grocery_lists r ON r.id = l.root_list_id
                WHERE l.id = p_list AND l.deleted_at IS NULL AND r.deleted_at IS NULL);
$$;
REVOKE ALL ON FUNCTION public.clearlist_bill_list_role(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_bill_list_role(uuid, uuid) TO service_role;

-- Whether p_user manages p_bill: its creator, the member who paid, or the
-- list's owner, while still on the list. The creator and the payer manage in
-- any role, a viewer included (design §1.1). Internal, as above.
CREATE FUNCTION public.clearlist_bill_manager(p_bill uuid, p_user uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT EXISTS (
    SELECT 1 FROM public.bills b
    CROSS JOIN LATERAL (SELECT public.clearlist_bill_list_role(b.list_id, p_user) AS role) r
    WHERE b.id = p_bill AND b.deleted_at IS NULL AND r.role IS NOT NULL
      AND (r.role = 'owner' OR b.created_by = p_user
           OR EXISTS (SELECT 1 FROM public.bill_participants p
                      WHERE p.id = b.payer_participant_id AND p.user_id = p_user AND p.deleted_at IS NULL)));
$$;
REVOKE ALL ON FUNCTION public.clearlist_bill_manager(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_bill_manager(uuid, uuid) TO service_role;

-- The caller's versions, for the policies below.
CREATE FUNCTION public.clearlist_bill_role(p_list uuid)
RETURNS text
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT public.clearlist_bill_list_role(p_list, auth.uid());
$$;

CREATE FUNCTION public.clearlist_manages_bill(p_bill uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT public.clearlist_bill_manager(p_bill, auth.uid());
$$;

-- An open bill the caller manages: its lines and people can change.
CREATE FUNCTION public.clearlist_edits_bill(p_bill uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT EXISTS (SELECT 1 FROM public.bills b WHERE b.id = p_bill AND b.status = 'open')
    AND public.clearlist_bill_manager(p_bill, auth.uid());
$$;

-- An open bill on a list the caller belongs to: they can add themselves.
CREATE FUNCTION public.clearlist_can_join_bill(p_bill uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT EXISTS (SELECT 1 FROM public.bills b
    WHERE b.id = p_bill AND b.status = 'open' AND b.deleted_at IS NULL
      AND public.clearlist_bill_list_role(b.list_id, auth.uid()) IS NOT NULL);
$$;

-- Whether the caller may set claims for p_participant: their own place on an
-- open bill, or anyone's on an open bill they manage.
CREATE FUNCTION public.clearlist_can_claim(p_participant uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT EXISTS (
    SELECT 1 FROM public.bill_participants p JOIN public.bills b ON b.id = p.bill_id
    WHERE p.id = p_participant AND p.deleted_at IS NULL AND b.deleted_at IS NULL AND b.status = 'open'
      AND public.clearlist_bill_list_role(b.list_id, auth.uid()) IS NOT NULL
      AND (p.user_id = auth.uid() OR public.clearlist_bill_manager(b.id, auth.uid())));
$$;

DO $$ DECLARE fn text; BEGIN
  FOREACH fn IN ARRAY ARRAY['clearlist_bill_role(uuid)', 'clearlist_manages_bill(uuid)', 'clearlist_edits_bill(uuid)',
                             'clearlist_can_join_bill(uuid)', 'clearlist_can_claim(uuid)'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%s FROM PUBLIC, anon', fn);
    EXECUTE format('GRANT EXECUTE ON FUNCTION public.%s TO authenticated, service_role', fn);
  END LOOP;
END $$;

-- ── Guards (server-owned columns, shapes, limits) ───────────────────────────
--
-- Every guard stamps updated_at with clock_timestamp(), not now(). A BEFORE ROW
-- trigger fires with the row already locked, so a later writer of the same row
-- stamps after the earlier one committed: per row, the stamps follow commit
-- order. now() is the transaction's start, so two overlapping writes could
-- commit in the opposite order to their stamps, and the apps order rows by
-- this stamp (SYNC_SPEC §12, the M7 iOS sync fix).

-- Who created it, when it closed and whether it was announced are the
-- server's. A closed bill changes only by being reopened or deleted, and the
-- write that deletes it changes nothing else (a reopen in the same write is a
-- reopen, then an edit). The
-- service role (account deletion) may clear people; nobody else can. The
-- payer row is locked FOR SHARE, so removing that person at the same moment
-- (bill_participants_guard reads the payer) waits and then refuses, or wins
-- and this refuses.
CREATE FUNCTION public.bills_guard() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
BEGIN
  NEW.updated_at := clock_timestamp();
  IF v_uid IS NOT NULL THEN NEW.last_modified_by := v_uid; END IF;
  IF TG_OP = 'INSERT' THEN
    IF v_uid IS NOT NULL THEN NEW.created_by := v_uid; END IF;
    NEW.created_at := now();
    NEW.notified_at := NULL;
    NEW.payer_participant_id := NULL; -- set once that participant exists
    NEW.closed_at := CASE WHEN NEW.status = 'closed' THEN now() END;
    NEW.closed_by := CASE WHEN NEW.status = 'closed' THEN v_uid END;
    RETURN NEW;
  END IF;
  NEW.id := OLD.id;
  NEW.list_id := OLD.list_id;
  NEW.created_at := OLD.created_at;
  IF v_uid IS NOT NULL THEN
    NEW.created_by := OLD.created_by;
    NEW.notified_at := OLD.notified_at;
    NEW.closed_at := OLD.closed_at;
    NEW.closed_by := OLD.closed_by;
  END IF;
  IF NEW.status IS DISTINCT FROM OLD.status THEN
    NEW.closed_at := CASE WHEN NEW.status = 'closed' THEN now() END;
    NEW.closed_by := CASE WHEN NEW.status = 'closed' THEN v_uid END;
  ELSIF OLD.status = 'closed' AND v_uid IS NOT NULL
     AND (NEW.source, NEW.mode, NEW.payer_participant_id, NEW.currency, NEW.merchant, NEW.bill_date,
          NEW.service_minor, NEW.service_split, NEW.tip_minor, NEW.tip_split, NEW.tax_minor, NEW.tax_split,
          NEW.discount_minor, NEW.discount_split, NEW.receipt_total_minor)
         IS DISTINCT FROM
         (OLD.source, OLD.mode, OLD.payer_participant_id, OLD.currency, OLD.merchant, OLD.bill_date,
          OLD.service_minor, OLD.service_split, OLD.tip_minor, OLD.tip_split, OLD.tax_minor, OLD.tax_split,
          OLD.discount_minor, OLD.discount_split, OLD.receipt_total_minor) THEN
    RAISE EXCEPTION 'Reopen the bill to change it' USING ERRCODE = '23514';
  END IF;
  IF NEW.payer_participant_id IS NOT NULL AND NEW.payer_participant_id IS DISTINCT FROM OLD.payer_participant_id THEN
    PERFORM 1 FROM public.bill_participants p
    WHERE p.id = NEW.payer_participant_id AND p.bill_id = NEW.id AND p.deleted_at IS NULL FOR SHARE;
    IF NOT FOUND THEN
      RAISE EXCEPTION 'The payer must be on the bill' USING ERRCODE = '23514';
    END IF;
  END IF;
  RETURN NEW;
END;
$$;

-- A line sits on its bill's list, the bill's lines add up to at most
-- 1,000,000,000 and number at most 300, and a line never holds more claims
-- than its quantity. Locks the bill row FOR NO KEY UPDATE, so concurrent line
-- edits on one bill queue, as do a close (an UPDATE of the bill) and claims
-- (FOR SHARE), while the foreign-key checks of new places, claims and
-- settlements (KEY SHARE) don't wait. A line edit locks its line, then the
-- bill, as a claim does.
--
-- RLS judges "an open bill" on the statement's snapshot, so a line write
-- queued behind a manager's close would otherwise get the closed row and
-- pass. The bill's status is read again under the lock, for end users.
--
-- BEFORE triggers run before RLS judges an INSERT, so every guard first
-- refuses an end user who can't read the bill (42501, as RLS would) before
-- any check that reads it: otherwise the refusals ("too large", "too many
-- people", "someone already claimed", "between two people on the list")
-- would tell a stranger who knows a UUID a bill's totals, its claims or who
-- is on a list, and a stranger could lock its rows. An UPDATE's triggers only
-- run on rows RLS already let the caller update. A member who may not make
-- the change (not a manager; a claim for someone else's place) is refused
-- next, before any row lock, as RLS would refuse them after it.
CREATE FUNCTION public.bill_lines_guard() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_bill record;
  v_total bigint;
  v_count integer;
  v_claimed bigint;
BEGIN
  NEW.updated_at := clock_timestamp();
  IF auth.uid() IS NOT NULL THEN NEW.last_modified_by := auth.uid(); END IF;
  IF TG_OP = 'UPDATE' THEN
    NEW.id := OLD.id; NEW.bill_id := OLD.bill_id; NEW.created_at := OLD.created_at;
  ELSE
    NEW.created_at := now();
    IF auth.uid() IS NOT NULL AND (NOT public.clearlist_account_active() OR public.clearlist_bill_list_role(
         (SELECT b.list_id FROM public.bills b WHERE b.id = NEW.bill_id), auth.uid()) IS NULL) THEN
      RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501';
    END IF;
    IF auth.uid() IS NOT NULL AND NOT public.clearlist_bill_manager(NEW.bill_id, auth.uid()) THEN
      RAISE EXCEPTION 'Only the bill''s managers change its lines' USING ERRCODE = '42501';
    END IF;
  END IF;
  SELECT b.list_id, b.status, b.deleted_at INTO v_bill FROM public.bills b WHERE b.id = NEW.bill_id FOR NO KEY UPDATE;
  IF auth.uid() IS NOT NULL AND (v_bill.status IS DISTINCT FROM 'open' OR v_bill.deleted_at IS NOT NULL) THEN
    RAISE EXCEPTION '%', CASE WHEN v_bill.deleted_at IS NOT NULL THEN 'The bill was deleted' ELSE 'Reopen the bill to change it' END
      USING ERRCODE = '42501';
  END IF;
  NEW.list_id := v_bill.list_id;
  IF NEW.deleted_at IS NULL THEN
    SELECT COALESCE(sum(l.total_minor), 0), count(*) INTO v_total, v_count
    FROM public.bill_lines l WHERE l.bill_id = NEW.bill_id AND l.deleted_at IS NULL AND l.id <> NEW.id;
    IF v_total + NEW.total_minor > 1000000000 THEN
      RAISE EXCEPTION 'The bill is too large to split' USING ERRCODE = '23514';
    END IF;
    IF v_count >= 300 THEN
      RAISE EXCEPTION 'The bill has too many lines' USING ERRCODE = '23514';
    END IF;
    IF TG_OP = 'UPDATE' THEN
      SELECT COALESCE(sum(c.parts), 0) INTO v_claimed
      FROM public.bill_claims c JOIN public.bill_participants p ON p.id = c.participant_id AND p.deleted_at IS NULL
      WHERE c.line_id = NEW.id;
      IF v_claimed > NEW.quantity::bigint * 720720 THEN
        RAISE EXCEPTION 'More of this line is claimed than its quantity' USING ERRCODE = '23514';
      END IF;
    END IF;
  END IF;
  RETURN NEW;
END;
$$;

-- A member must be on the list and is named from their profile (a client
-- can't label someone else); a guest needs a name. The payer can't be
-- removed. An account deletion (service role, user_id set NULL) leaves an
-- unnamed 'former' place, so everyone else's split still adds up.
--
-- A place that comes back (a member re-joining, a manager undoing a removal)
-- keeps, on each line, only what nobody else claimed while it was away:
-- removed places' claims don't count, so others may have taken those units.
-- Removed lines are cut too (their claims can't grow while they're removed,
-- so the cut is exact), so a line can always be restored, and a restore
-- racing the return waits on the line's lock and counts the cut. Its lines
-- are locked first, in id order, as a claim locks its line.
--
-- For end users the bill must still be open and live when the guard runs
-- (RLS judged it on the statement's snapshot, so a close that committed
-- since would otherwise let the write through). It's read without a lock:
-- bills_guard locks the bill and then the payer's place, and a lock here
-- would take them the other way round.
CREATE FUNCTION public.bill_participants_guard() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_list uuid;
  v_bill record;
  v_count integer;
  v_claim record;
  v_others bigint;
BEGIN
  NEW.updated_at := clock_timestamp();
  IF auth.uid() IS NOT NULL THEN NEW.last_modified_by := auth.uid(); END IF;
  IF TG_OP = 'UPDATE' THEN
    NEW.id := OLD.id; NEW.bill_id := OLD.bill_id; NEW.list_id := OLD.list_id; NEW.created_at := OLD.created_at;
    IF OLD.user_id IS NOT NULL AND NEW.user_id IS NULL AND auth.uid() IS NULL THEN
      NEW.kind := 'former'; NEW.name := NULL;
      RETURN NEW;
    END IF;
    IF auth.uid() IS NOT NULL THEN
      SELECT b.status, b.deleted_at INTO v_bill FROM public.bills b WHERE b.id = NEW.bill_id;
      IF v_bill.status IS DISTINCT FROM 'open' OR v_bill.deleted_at IS NOT NULL THEN
        RAISE EXCEPTION '%', CASE WHEN v_bill.deleted_at IS NOT NULL THEN 'The bill was deleted' ELSE 'Reopen the bill to change it' END
          USING ERRCODE = '42501';
      END IF;
    END IF;
    NEW.user_id := OLD.user_id; NEW.kind := OLD.kind;
    IF OLD.kind <> 'guest' THEN NEW.name := OLD.name; END IF;
    IF OLD.kind = 'guest' THEN NEW.name := NULLIF(trim(NEW.name), ''); END IF;
    IF NEW.deleted_at IS NOT NULL AND OLD.deleted_at IS NULL AND EXISTS (SELECT 1 FROM public.bills b
        WHERE b.payer_participant_id = NEW.id AND b.deleted_at IS NULL) THEN
      RAISE EXCEPTION 'Choose another payer first' USING ERRCODE = '23514';
    END IF;
    IF NOT (NEW.deleted_at IS NULL AND OLD.deleted_at IS NOT NULL) THEN RETURN NEW; END IF;
    -- Coming back: the same checks as joining.
    IF NEW.kind = 'member' AND public.clearlist_bill_list_role(NEW.list_id, NEW.user_id) IS NULL THEN
      RAISE EXCEPTION 'Only members of the list can be on its bills' USING ERRCODE = '23514';
    END IF;
  ELSE
    SELECT b.list_id, b.status, b.deleted_at INTO v_bill FROM public.bills b WHERE b.id = NEW.bill_id;
    v_list := v_bill.list_id;
    IF auth.uid() IS NOT NULL AND (NOT public.clearlist_account_active()
                                   OR public.clearlist_bill_list_role(v_list, auth.uid()) IS NULL) THEN
      RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501';
    END IF;
    IF auth.uid() IS NOT NULL AND (v_bill.status IS DISTINCT FROM 'open' OR v_bill.deleted_at IS NOT NULL) THEN
      RAISE EXCEPTION '%', CASE WHEN v_bill.deleted_at IS NOT NULL THEN 'The bill was deleted' ELSE 'Reopen the bill to change it' END
        USING ERRCODE = '42501';
    END IF;
    NEW.list_id := v_list;
    NEW.created_at := now();
    IF NEW.user_id IS NOT NULL THEN
      IF public.clearlist_bill_list_role(v_list, NEW.user_id) IS NULL THEN
        RAISE EXCEPTION 'Only members of the list can be on its bills' USING ERRCODE = '23514';
      END IF;
      NEW.kind := 'member';
      SELECT left(NULLIF(trim(p.display_name), ''), 60) INTO NEW.name
      FROM public.clearlist_profiles p WHERE p.id = NEW.user_id;
    ELSE
      NEW.kind := 'guest';
      NEW.name := NULLIF(trim(NEW.name), '');
      IF NEW.name IS NULL THEN RAISE EXCEPTION 'A guest needs a name' USING ERRCODE = '23514'; END IF;
    END IF;
  END IF;
  SELECT count(*) INTO v_count FROM public.bill_participants p
  WHERE p.bill_id = NEW.bill_id AND p.deleted_at IS NULL AND p.id <> NEW.id;
  IF v_count >= 50 THEN RAISE EXCEPTION 'The bill has too many people' USING ERRCODE = '23514'; END IF;
  IF TG_OP = 'UPDATE' THEN
    FOR v_claim IN
      SELECT c.line_id, c.parts, l.quantity FROM public.bill_claims c
      JOIN public.bill_lines l ON l.id = c.line_id
      WHERE c.participant_id = NEW.id AND c.parts > 0
      ORDER BY c.line_id FOR UPDATE OF l
    LOOP
      SELECT COALESCE(sum(o.parts), 0) INTO v_others
      FROM public.bill_claims o JOIN public.bill_participants p ON p.id = o.participant_id AND p.deleted_at IS NULL
      WHERE o.line_id = v_claim.line_id AND o.participant_id <> NEW.id;
      IF v_others + v_claim.parts > v_claim.quantity::bigint * 720720 THEN
        UPDATE public.bill_claims SET parts = greatest(0, v_claim.quantity::bigint * 720720 - v_others)::integer
        WHERE line_id = v_claim.line_id AND participant_id = NEW.id;
      END IF;
    END LOOP;
  END IF;
  RETURN NEW;
END;
$$;

-- A claim and its line are on the same bill, a removed line takes no new
-- claims, and a line's claims never add up to more than its quantity. The
-- line row is locked first, so two people taking the last Peroni at once
-- queue here and the second is refused. A claim's key never changes (realtime
-- and the apps key claims by it). Only a claim that grows is checked, so
-- unclaiming, or a server write that leaves the parts alone, always passes.
--
-- After the line, an end user's claim takes the bill FOR SHARE and needs it
-- open and live: that conflicts with a close's row lock, so a claim and a
-- close of its bill queue, and a claim queued behind a close is refused
-- (RLS judged the bill open on the statement's snapshot). The lock order
-- stays line, then bill, as for a line edit. The refusal is 42501, as RLS
-- gives for a closed bill, so the apps never read it as an over-claim.
CREATE FUNCTION public.bill_claims_guard() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_line record;
  v_place record;
  v_bill record;
  v_others bigint;
BEGIN
  NEW.updated_at := clock_timestamp();
  IF auth.uid() IS NOT NULL THEN NEW.last_modified_by := auth.uid(); END IF;
  IF TG_OP = 'UPDATE' THEN
    NEW.line_id := OLD.line_id; NEW.participant_id := OLD.participant_id; NEW.created_at := OLD.created_at;
  ELSE
    NEW.created_at := now();
    IF auth.uid() IS NOT NULL AND (NOT public.clearlist_account_active() OR public.clearlist_bill_list_role(
         (SELECT l.list_id FROM public.bill_lines l WHERE l.id = NEW.line_id), auth.uid()) IS NULL) THEN
      RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501';
    END IF;
  END IF;
  -- A line's and a place's bill never change, so this needs no lock.
  SELECT l.bill_id INTO v_line FROM public.bill_lines l WHERE l.id = NEW.line_id;
  SELECT p.bill_id, p.user_id INTO v_place FROM public.bill_participants p WHERE p.id = NEW.participant_id;
  IF v_line.bill_id IS NULL OR v_place.bill_id IS DISTINCT FROM v_line.bill_id THEN
    RAISE EXCEPTION 'The claim is for another bill' USING ERRCODE = '23514';
  END IF;
  IF TG_OP = 'INSERT' AND auth.uid() IS NOT NULL AND v_place.user_id IS DISTINCT FROM auth.uid()
     AND NOT public.clearlist_bill_manager(v_line.bill_id, auth.uid()) THEN
    RAISE EXCEPTION 'Only the bill''s managers claim for someone else' USING ERRCODE = '42501';
  END IF;
  SELECT l.bill_id, l.list_id, l.quantity, l.deleted_at INTO v_line
  FROM public.bill_lines l WHERE l.id = NEW.line_id FOR UPDATE;
  IF auth.uid() IS NOT NULL THEN
    SELECT b.status, b.deleted_at INTO v_bill FROM public.bills b WHERE b.id = v_line.bill_id FOR SHARE;
    IF v_bill.status IS DISTINCT FROM 'open' OR v_bill.deleted_at IS NOT NULL THEN
      RAISE EXCEPTION '%', CASE WHEN v_bill.deleted_at IS NOT NULL THEN 'The bill was deleted' ELSE 'Reopen the bill to change it' END
        USING ERRCODE = '42501';
    END IF;
  END IF;
  NEW.bill_id := v_line.bill_id;
  NEW.list_id := v_line.list_id;
  IF NEW.parts > 0 AND (TG_OP = 'INSERT' OR NEW.parts > OLD.parts) THEN
    IF v_line.deleted_at IS NOT NULL THEN
      RAISE EXCEPTION 'The line was removed' USING ERRCODE = '23514';
    END IF;
    SELECT COALESCE(sum(c.parts), 0) INTO v_others
    FROM public.bill_claims c JOIN public.bill_participants p ON p.id = c.participant_id AND p.deleted_at IS NULL
    WHERE c.line_id = NEW.line_id AND c.participant_id <> NEW.participant_id;
    IF v_others + NEW.parts > v_line.quantity::bigint * 720720 THEN
      RAISE EXCEPTION 'Someone already claimed the rest of this line' USING ERRCODE = '23514';
    END IF;
  END IF;
  RETURN NEW;
END;
$$;

-- A settlement names two different parties on the list. After it's recorded,
-- people change only when it was settled and whether it's deleted. A
-- referential action (a bill's or an account's ON DELETE SET NULL) runs from
-- a trigger, below the caller's own write, and is let through: pinning it
-- would leave bill_id naming a bill that's gone, or refuse the delete.
CREATE FUNCTION public.bill_settlements_guard() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  NEW.updated_at := clock_timestamp();
  IF auth.uid() IS NOT NULL THEN NEW.last_modified_by := auth.uid(); END IF;
  IF TG_OP = 'UPDATE' THEN
    IF auth.uid() IS NOT NULL AND pg_trigger_depth() = 1 THEN
      NEW.list_id := OLD.list_id; NEW.bill_id := OLD.bill_id;
      NEW.from_user_id := OLD.from_user_id; NEW.from_guest := OLD.from_guest;
      NEW.to_user_id := OLD.to_user_id; NEW.to_guest := OLD.to_guest;
      NEW.amount_minor := OLD.amount_minor; NEW.currency := OLD.currency;
      NEW.created_by := OLD.created_by;
    END IF;
    NEW.id := OLD.id; NEW.created_at := OLD.created_at;
    RETURN NEW;
  END IF;
  IF auth.uid() IS NOT NULL AND (NOT public.clearlist_account_active()
                                 OR public.clearlist_bill_list_role(NEW.list_id, auth.uid()) IS NULL) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501';
  END IF;
  IF auth.uid() IS NOT NULL THEN NEW.created_by := auth.uid(); END IF;
  NEW.created_at := now();
  NEW.from_guest := NULLIF(trim(NEW.from_guest), '');
  NEW.to_guest := NULLIF(trim(NEW.to_guest), '');
  IF (NEW.from_user_id IS NULL AND NEW.from_guest IS NULL) OR (NEW.to_user_id IS NULL AND NEW.to_guest IS NULL)
     OR NEW.from_user_id = NEW.to_user_id OR lower(NEW.from_guest) = lower(NEW.to_guest)
     OR (NEW.from_user_id IS NOT NULL AND public.clearlist_bill_list_role(NEW.list_id, NEW.from_user_id) IS NULL)
     OR (NEW.to_user_id IS NOT NULL AND public.clearlist_bill_list_role(NEW.list_id, NEW.to_user_id) IS NULL)
     OR (NEW.bill_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM public.bills b
         WHERE b.id = NEW.bill_id AND b.list_id = NEW.list_id)) THEN
    RAISE EXCEPTION 'A settlement is between two people on the list' USING ERRCODE = '23514';
  END IF;
  RETURN NEW;
END;
$$;

DO $$ DECLARE tab text; BEGIN
  FOREACH tab IN ARRAY ARRAY['bills', 'bill_lines', 'bill_participants', 'bill_claims', 'bill_settlements'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%I() FROM PUBLIC, anon, authenticated', tab || '_guard');
    EXECUTE format('CREATE TRIGGER %I BEFORE INSERT OR UPDATE ON public.%I FOR EACH ROW EXECUTE FUNCTION public.%I()',
                   tab || '_guard', tab, tab || '_guard');
  END LOOP;
END $$;

-- ── Row-level security and grants ───────────────────────────────────────────

-- Clients write through RLS-governed INSERT and UPDATE only; rows are soft-
-- deleted (deleted_at) or unclaimed (parts = 0), so realtime sees every change.
DO $$ DECLARE tab text; BEGIN
  FOREACH tab IN ARRAY ARRAY['bills', 'bill_lines', 'bill_participants', 'bill_claims', 'bill_settlements'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', tab);
    EXECUTE format('REVOKE ALL ON TABLE public.%I FROM PUBLIC, anon, authenticated', tab);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE ON TABLE public.%I TO authenticated', tab);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO service_role', tab);
    EXECUTE format('CREATE POLICY "clearlist: active account" ON public.%I AS RESTRICTIVE FOR ALL TO authenticated USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()))', tab);
    EXECUTE format('CREATE POLICY "%s: member read" ON public.%I FOR SELECT TO authenticated USING (public.clearlist_bill_role(list_id) IS NOT NULL)', tab, tab);
  END LOOP;
END $$;

CREATE POLICY "bills: owner or editor create" ON public.bills FOR INSERT TO authenticated
  WITH CHECK (created_by = (SELECT auth.uid()) AND public.clearlist_bill_role(list_id) IN ('owner', 'editor'));
CREATE POLICY "bills: manager update" ON public.bills FOR UPDATE TO authenticated
  USING (public.clearlist_manages_bill(id))
  WITH CHECK (public.clearlist_bill_role(list_id) IS NOT NULL);

CREATE POLICY "bill_lines: manager insert" ON public.bill_lines FOR INSERT TO authenticated
  WITH CHECK (public.clearlist_edits_bill(bill_id));
CREATE POLICY "bill_lines: manager update" ON public.bill_lines FOR UPDATE TO authenticated
  USING (public.clearlist_edits_bill(bill_id)) WITH CHECK (public.clearlist_edits_bill(bill_id));

CREATE POLICY "bill_participants: manager adds, members join" ON public.bill_participants FOR INSERT TO authenticated
  WITH CHECK (public.clearlist_edits_bill(bill_id)
              OR (user_id = (SELECT auth.uid()) AND public.clearlist_can_join_bill(bill_id)));
CREATE POLICY "bill_participants: manager or self update" ON public.bill_participants FOR UPDATE TO authenticated
  USING (public.clearlist_edits_bill(bill_id)
         OR (user_id = (SELECT auth.uid()) AND public.clearlist_can_join_bill(bill_id)))
  WITH CHECK (public.clearlist_edits_bill(bill_id)
              OR (user_id = (SELECT auth.uid()) AND public.clearlist_can_join_bill(bill_id)));

CREATE POLICY "bill_claims: claimer or manager insert" ON public.bill_claims FOR INSERT TO authenticated
  WITH CHECK (public.clearlist_can_claim(participant_id));
CREATE POLICY "bill_claims: claimer or manager update" ON public.bill_claims FOR UPDATE TO authenticated
  USING (public.clearlist_can_claim(participant_id)) WITH CHECK (public.clearlist_can_claim(participant_id));

-- M8 may widen these; M7 ships no settlement UI.
CREATE POLICY "bill_settlements: party or owner record" ON public.bill_settlements FOR INSERT TO authenticated
  WITH CHECK (created_by = (SELECT auth.uid()) AND public.clearlist_bill_role(list_id) IS NOT NULL
              AND (from_user_id = (SELECT auth.uid()) OR to_user_id = (SELECT auth.uid())
                   OR public.clearlist_bill_role(list_id) = 'owner'
                   OR (bill_id IS NOT NULL AND public.clearlist_manages_bill(bill_id))));
CREATE POLICY "bill_settlements: party or owner update" ON public.bill_settlements FOR UPDATE TO authenticated
  USING (public.clearlist_bill_role(list_id) IS NOT NULL
         AND (created_by = (SELECT auth.uid()) OR from_user_id = (SELECT auth.uid())
              OR to_user_id = (SELECT auth.uid()) OR public.clearlist_bill_role(list_id) = 'owner'))
  WITH CHECK (public.clearlist_bill_role(list_id) IS NOT NULL);

-- ── Realtime ────────────────────────────────────────────────────────────────

-- Every row carries list_id, so the list's channel filters on it. Default
-- replica identity: nothing is hard-deleted by clients. Guarded, because the
-- test databases have no publication (bootstrap.py creates it).
DO $$ DECLARE tab text; BEGIN
  IF EXISTS (SELECT 1 FROM pg_publication WHERE pubname = 'supabase_realtime') THEN
    FOREACH tab IN ARRAY ARRAY['bills', 'bill_lines', 'bill_participants', 'bill_claims', 'bill_settlements'] LOOP
      BEGIN
        EXECUTE format('ALTER PUBLICATION supabase_realtime ADD TABLE public.%I', tab);
      EXCEPTION WHEN duplicate_object THEN NULL;
      END;
    END LOOP;
  END IF;
END $$;

-- ── Notification: "Sam scanned a receipt at Dishoom — pick what you had" ────

ALTER TABLE public.clearlist_list_notifications DROP CONSTRAINT clearlist_list_notifications_kind_check;
ALTER TABLE public.clearlist_list_notifications ADD CONSTRAINT clearlist_list_notifications_kind_check
  CHECK (kind IN ('collected', 'given', 'shopping', 'noted', 'bill'));

-- Called by list-notify (service role) for the bill's creator, once per bill:
-- to the bill's other member participants who are still on the list, are
-- active and haven't muted it. At most one bill announcement per person and
-- list a minute. 'nothing' (unmarked) while nobody else is on the bill, so a
-- later call can still announce it. As clearlist_prepare_list_notification
-- (20261107150000), mutes are read on the trip's root (memberships live
-- there), while the rate-limit row stays the bill's own list. The caller is
-- authorised before the bill is locked, so nobody but its creator can make
-- this lock a bill (its list and creator don't change under an end user).
CREATE FUNCTION public.clearlist_prepare_bill_notification(p_list uuid, p_bill uuid, p_actor uuid)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_bill record;
  v_list record;
  v_last timestamptz;
  v_actor text;
  v_devices json;
BEGIN
  IF p_list IS NULL OR p_bill IS NULL OR p_actor IS NULL THEN
    RAISE EXCEPTION 'Invalid bill notification' USING ERRCODE = '22023';
  END IF;
  SELECT b.list_id, b.created_by INTO v_bill FROM public.bills b WHERE b.id = p_bill AND b.deleted_at IS NULL;
  IF NOT FOUND OR v_bill.list_id <> p_list OR v_bill.created_by IS DISTINCT FROM p_actor
     OR NOT public.clearlist_user_active(p_actor) OR public.clearlist_bill_list_role(p_list, p_actor) IS NULL THEN
    RETURN json_build_object('status', 'forbidden');
  END IF;
  SELECT b.list_id, b.created_by, b.merchant, b.source, b.status, b.notified_at INTO v_bill
  FROM public.bills b WHERE b.id = p_bill AND b.deleted_at IS NULL FOR UPDATE;
  -- Deleted, or its creator released by an account deletion, while this waited.
  IF NOT FOUND OR v_bill.created_by IS DISTINCT FROM p_actor THEN
    RETURN json_build_object('status', 'forbidden');
  END IF;
  IF v_bill.notified_at IS NOT NULL OR v_bill.status <> 'open'
     OR NOT EXISTS (SELECT 1 FROM public.bill_lines l WHERE l.bill_id = p_bill AND l.deleted_at IS NULL)
     OR NOT EXISTS (SELECT 1 FROM public.bill_participants p WHERE p.bill_id = p_bill AND p.deleted_at IS NULL
                    AND p.user_id IS NOT NULL AND p.user_id <> p_actor) THEN
    RETURN json_build_object('status', 'nothing');
  END IF;

  PERFORM pg_advisory_xact_lock(hashtextextended('list-notify:' || p_list || ':' || p_actor || ':bill', 0));
  SELECT n.sent_at INTO v_last FROM public.clearlist_list_notifications n
  WHERE n.list_id = p_list AND n.actor_id = p_actor AND n.kind = 'bill';
  IF v_last > now() - interval '60 seconds' THEN
    RETURN json_build_object('status', 'wait',
      'retry_after', greatest(1, ceil(extract(epoch FROM v_last + interval '60 seconds' - now())))::int);
  END IF;

  SELECT l.name, l.emoji, l.list_type, COALESCE(l.root_list_id, l.id) AS root INTO v_list
  FROM public.grocery_lists l WHERE l.id = p_list;
  SELECT COALESCE(json_agg(json_build_object('token', d.token, 'environment', d.environment, 'platform', d.platform)), '[]'::json)
  INTO v_devices
  FROM public.bill_participants p JOIN public.clearlist_push_devices d ON d.user_id = p.user_id
  WHERE p.bill_id = p_bill AND p.deleted_at IS NULL AND p.user_id <> p_actor
    AND public.clearlist_bill_list_role(p_list, p.user_id) IS NOT NULL
    AND public.clearlist_user_active(p.user_id)
    AND NOT EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = v_list.root AND s.user_id = p.user_id AND s.alerts_muted);

  UPDATE public.bills SET notified_at = now() WHERE id = p_bill;
  INSERT INTO public.clearlist_list_notifications (list_id, actor_id, kind) VALUES (p_list, p_actor, 'bill')
  ON CONFLICT (list_id, actor_id, kind) DO UPDATE SET sent_at = now();
  SELECT left(NULLIF(trim(p.display_name), ''), 60) INTO v_actor FROM public.clearlist_profiles p WHERE p.id = p_actor;
  RETURN json_build_object('status', 'send', 'actor', COALESCE(v_actor, 'Someone'),
    'list', json_build_object('name', v_list.name, 'emoji', v_list.emoji, 'type', v_list.list_type),
    'bill', json_build_object('id', p_bill, 'merchant', v_bill.merchant, 'source', v_bill.source),
    'batches', json_build_array(json_build_object('count', 1, 'names', '[]'::json, 'all_done', false,
                                                  'note', NULL, 'devices', v_devices)));
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_prepare_bill_notification(uuid, uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_prepare_bill_notification(uuid, uuid, uuid) TO service_role;

-- ── Account deletion ────────────────────────────────────────────────────────

-- delete-account calls this before the Auth delete. The person's places on
-- other people's bills stay, so everyone else's split still adds up, but no
-- longer say who they were ("Former member"); their settlements keep the
-- amount without naming them. Bills on lists they own go with those lists.
-- The foreign keys do the same at the Auth delete; this makes the cleanup
-- explicit, and it's retried with the rest of the deletion.
CREATE FUNCTION public.clearlist_release_bills(p_user uuid)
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
  FOREACH tab IN ARRAY ARRAY['bills', 'bill_lines', 'bill_participants', 'bill_claims', 'bill_settlements'] LOOP
    EXECUTE format('UPDATE public.%I SET last_modified_by = NULL WHERE last_modified_by = $1', tab) USING p_user;
  END LOOP;
  RETURN v_count;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_release_bills(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_release_bills(uuid) TO service_role;

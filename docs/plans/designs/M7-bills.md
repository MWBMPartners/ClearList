# M7 design: scan and split bills

Design for plan §6 M7 (`docs/plans/2026-11-holidays-itineraries-bills.md:477-542`), with the data model
M8 needs (`:544-583`) so M8 adds no table and changes no shape. Builders implement this without more design
decisions. Order: maths core and its tests first (both platforms), then backend, then iOS, then Android, then
docs.

Citations are `file:line` on `feature/holiday-planning` at `6bc59f20` (after M1's backend). iOS paths are
relative to `ios/Clearlist/` unless they start with `ClearlistTests/`; Android paths are relative to
`android/`, and `…/` stands for `src/main/kotlin/com/mwbm/clearlist/<module path>/`. M1, M2, M4 and M5 land
first and move lines, so re-find each anchor by its symbol name.

**Numbering.** M1 took migration `20261107120000` and Room 2, M2 `20261107130000` and Room 3, M4
`20261107140000` and Room 4, M5 `2026110715xxxx` and Room 5. M7 takes **`20261107160000_bills.sql`** and
**Room version 6**. If an earlier milestone didn't bump Room or took a later timestamp, take the next free
number; the numbers may be re-sequenced at build time.

**Scope:**
- "Scan Bill" in any list's More menu, "Split a Bill" on the Receipts screen;
- `parse-receipt` `mode: "bill"`, manual entry;
- the claim screen and extras;
- shared-list bills on the server, with realtime and the `list-notify` kind `bill`;
- personal bills on the device, with a text or image summary;
- the `Settlement` model on every tier (no settlement UI; that's M8).

**Not in scope** (M8 or later): balances, "Mark as paid", payment links, currency conversion, quick expenses,
recurring bills, grocery auto-splits (M9.9), "I didn't have any" (M9.10), bills from the personal-key AI route.

**There is no Receipts tab.** Both apps have two tabs, Lists and Analytics (`ContentView.swift:60-75`,
`app/…/shell/ShellRoutes.kt:57-65`). The Receipts screen is pushed from Analytics (`ViewsAnalyticsView.swift:142-170`,
`feature/analytics/…/AnalyticsScreen.kt:118`). The plan's "Receipts tab" means that screen.

---

## 0. The model in one paragraph

A **bill** has one currency. Its **lines** are what the receipt lists ("3 × Peroni", £16.50). Its
**participants** are people who were there: list members, or guests known only by a name. A **claim** says
how much of one line one participant had, in integer **parts**, where one unit of a line is 720,720 parts.
The bill's **extras** are service, tip, tax added on top, and a discount, each split *by what they had*
(`pro_rata`) or *equally* (`equal`). In **`one_paid`** mode one participant paid and everyone else owes
them their share. In **`pay_at_table`** mode everyone pays their own share, and the app suggests a
cash-friendly amount. Nothing claimed is spread silently: unclaimed amounts show as unclaimed until someone
claims them or a manager chooses "Split the Rest Evenly". The split is computed by one pure function,
`BillMath.split`, identical on both platforms. Every person's amount, plus the unclaimed amount, adds up
exactly to the bill total.

- **Shared-list bills** live in Supabase.
  - Any member of the list can read them, join them and set their own claims.
  - Owners and editors create them.
  - Each bill's **managers** run it: its creator, the member who paid, and the list's owner.
- **Personal bills** live in SwiftData with CloudKit on iOS, and in Room on Android. Their guests never
  reach our server.

---

## 1. Data model

### 1.1 Concepts and invariants (all tiers)

| Concept | Fields | Rules |
|---|---|---|
| Bill | `id`, `listID?`, `createdBy?`, `source` (`scan` / `manual`), `mode` (`one_paid` / `pay_at_table`), `payerParticipantID?`, `currency`, `merchant?`, `billDate?` (calendar date), `service/tip/tax/discount` (`…Minor` + `…Split`), `receiptTotalMinor?`, `status` (`open` / `closed`), `closedAt?`, `closedBy?` | `currency` is 3 uppercase letters. Every amount is 0…1,000,000,000 minor units, and so is the sum of the lines. The discount must not exceed the sum of the lines (§2.2). A closed bill can't change until it's reopened. |
| BillLine | `id`, `billID`, `name` (1–200), `quantity` (1–999), `unitPriceMinor?`, `totalMinor`, `position` | `totalMinor` is what the maths uses. `unitPriceMinor` is for display only. At most 300 lines per bill. |
| BillParticipant | `id`, `billID`, kind `member` (`userID`), `guest` (`name`, 1–60), `former` (an account that was deleted), or, on the device only, `me`; `position` | A member appears at most once per bill. At most 50 people per bill. |
| BillClaim | `lineID`, `participantID`, `parts` (0…quantity × 720720) | Key (`lineID`, `participantID`). The claims on a line add up to at most quantity × 720720. `parts = 0` means no claim. |
| Settlement | `id`, `listID`, `billID?`, from (`userID` or guest name, or neither = former member), to (the same), `amountMinor` (≥ 1), `currency`, `settledAt?`, `createdBy?` | It's recorded on a list. A trip-level settlement (M8) uses the trip's root list id as `listID` (M5's `root_list_id`); that's the plan's "`tripID?`". |

**Parts.** `BillMath.partsPerUnit = 720_720 = lcm(1…16)`.
- One unit shared by any group of up to 16 people is exact, and so are halves, thirds, quarters and so on.
- Sums and capacity checks are integer arithmetic on every tier.
- The largest value, 999 × 720720 = 719,999,280, fits a Postgres `integer` and a Swift or Kotlin `Int`.
- **Why not numerator/denominator pairs:** checking that a line isn't over-claimed means adding fractions
  with different denominators, and the lcm overflows 64 bits (lcm(1…50) ≈ 3 × 10²¹; Swift has no BigInt).
  It would also take two wire columns per claim.
- **Why not milli-units:** a third isn't exact.
- Leftovers under 1/720720 of a unit (sharing among 17 or more people) go to people in rank order (§2.3).
  They're financially invisible: the minor-unit rounding absorbs them.

**Managers** of a bill: its creator, the participant who paid (when that's a member), and the list's owner,
each only while still on the list.
- Managers edit the bill and its lines, add and remove people, claim for anyone (guests included), use
  Share Among and Split the Rest Evenly, and close, reopen or delete the bill.
- A personal bill has one manager, the device's user.

### 1.2 Where each lives

| | Shared list (`list.isSharedRemotely`) | Personal list, or Receipts ▸ Split a Bill |
|---|---|---|
| Bill, lines, participants, claims, settlements | Supabase, tables in §1.3. The device keeps a read cache and an outbox (§7), not SwiftData or Room. | iOS: SwiftData models in the CloudKit store (§1.5). Android: Room v6 (§1.6). Never sent to our server; not in personal backup. |
| Guests | Rows on the server (name only). Members of the list can see them. | On the device and in the user's iCloud only (plan §9). |
| Member names | Stamped from the member's profile into `bill_participants.name` by the server. | Not applicable: `me` plus guests. |

- **A personal list that's shared later keeps its bills personal.** They stay on the device; uploading
  them would put guest names on the server.
- **Stopping sharing a list hides its server bills from the app.** They stay on the server, out of the
  apps' reach, and sharing the list again doesn't bring them back. Stop Sharing gives the owner's copy
  new ids (API_CONTRACT §5.12), so the next share uploads a new row, and the old row is left with its
  bills; only the owner can still read them, through the API. They go with the owner's account (§1.8).
  This is a known limitation; there's no copy-down in M7. (Corrected after the seams review, S5: this
  said they came back.)

### 1.3 Server: `supabase/migrations/20261107160000_bills.sql`

> **As built.** The migration is the authority; it differs from the SQL below where `supabase/BACKEND_REVIEW.md`
> ("7 November: bills") says so. In short: every guard refuses someone off the list before it reads the bill;
> after the M7 backend review the guards also re-read the bill's status after their locks (a close or delete
> that commits while a line, claim or place write waits stops it, `42501` "Reopen the bill to change it" or
> "The bill was deleted"), refuse a member who isn't a manager before any lock, lock the bill
> `FOR NO KEY UPDATE` for line edits and `FOR SHARE` for claims, cut a returning place's claims on removed lines
> too, let a referential `SET NULL` through to settlements, and keep a closed bill's fields fixed in the write
> that deletes it; the notification RPC authorises before it locks.

The SQL below is the complete file as designed. It follows the house style: comments that say why, `SET search_path = ''`
on every function, fully-qualified names, and grants like `20261018120000_shared_list_push.sql:42-49`. The list
helpers `is_list_owner` / `is_list_member` / `has_list_role` refuse cross-user probes
(`20260926190855_guard_deleting_account_rpc_access.sql:251-282`). So every bill policy goes through new
functions:
- the caller-only helpers `clearlist_bill_role(list)`, `clearlist_manages_bill(bill)`,
  `clearlist_edits_bill(bill)`, `clearlist_can_join_bill(bill)` and `clearlist_can_claim(participant)`;
- internal `(…, p_user)` helpers that only definer code calls. Clients have no EXECUTE on them, so nobody
  can probe another person's membership.

**M5 hook (conductor's correction after the M5 design):** `clearlist_bill_list_role` is the only place
that maps a list to a role. M5's migration (`20261107150000_trips.sql`, docs/plans/designs/M5-trips.md)
runs **before** this one and defines `public.clearlist_list_role(p_list uuid, p_user uuid)`, which already
resolves a stop through its trip root. So this function's body is
`SELECT public.clearlist_list_role(p_list, p_user)`: delegate to M5's helper and don't copy the
`list_shares` lookup below. If M5 hasn't landed when M7 is built, use the body below and leave a
follow-up note. Either way no bill policy changes.

```sql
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
-- Who may do what (every check goes through clearlist_bill_list_role):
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
  bill_date date,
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
  settled_at timestamptz,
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
-- not a member, or the list is deleted. Internal: only definer code calls it
-- (no client EXECUTE), so nobody can probe another person's memberships.
-- With M5 landed, the body is `SELECT public.clearlist_list_role(p_list, p_user)`
-- (M5 resolves stops through their trip root). Every bill policy and trigger goes through it.
CREATE FUNCTION public.clearlist_bill_list_role(p_list uuid, p_user uuid)
RETURNS text
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT CASE WHEN l.user_id = p_user THEN 'owner'
    ELSE (SELECT s.role FROM public.list_shares s
          WHERE s.list_id = l.id AND s.user_id = p_user AND s.role IN ('owner', 'editor', 'viewer')) END
  FROM public.grocery_lists l
  WHERE l.id = p_list AND l.deleted_at IS NULL AND p_user IS NOT NULL;
$$;
REVOKE ALL ON FUNCTION public.clearlist_bill_list_role(uuid, uuid) FROM PUBLIC, anon, authenticated;

-- Whether p_user manages p_bill: its creator, the member who paid, or the
-- list's owner, while still on the list. Internal, as above.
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

-- Who created it, when it closed and whether it was announced are the
-- server's. A closed bill changes only by being reopened or deleted. The
-- service role (account deletion) may clear people; nobody else can.
CREATE FUNCTION public.bills_guard() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
BEGIN
  NEW.updated_at := now();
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
  ELSIF OLD.status = 'closed' AND v_uid IS NOT NULL AND NEW.deleted_at IS NOT DISTINCT FROM OLD.deleted_at
     AND (NEW.source, NEW.mode, NEW.payer_participant_id, NEW.currency, NEW.merchant, NEW.bill_date,
          NEW.service_minor, NEW.service_split, NEW.tip_minor, NEW.tip_split, NEW.tax_minor, NEW.tax_split,
          NEW.discount_minor, NEW.discount_split, NEW.receipt_total_minor)
         IS DISTINCT FROM
         (OLD.source, OLD.mode, OLD.payer_participant_id, OLD.currency, OLD.merchant, OLD.bill_date,
          OLD.service_minor, OLD.service_split, OLD.tip_minor, OLD.tip_split, OLD.tax_minor, OLD.tax_split,
          OLD.discount_minor, OLD.discount_split, OLD.receipt_total_minor) THEN
    RAISE EXCEPTION 'Reopen the bill to change it' USING ERRCODE = '23514';
  END IF;
  IF NEW.payer_participant_id IS NOT NULL AND NEW.payer_participant_id IS DISTINCT FROM OLD.payer_participant_id
     AND NOT EXISTS (SELECT 1 FROM public.bill_participants p
                     WHERE p.id = NEW.payer_participant_id AND p.bill_id = NEW.id AND p.deleted_at IS NULL) THEN
    RAISE EXCEPTION 'The payer must be on the bill' USING ERRCODE = '23514';
  END IF;
  RETURN NEW;
END;
$$;

-- A line sits on its bill's list, the bill's lines add up to at most
-- 1,000,000,000 and number at most 300, and a line never holds more claims
-- than its quantity. Locks the bill row, so concurrent line edits on one bill
-- queue (lines lock their bill; claims lock their line; never the reverse).
CREATE FUNCTION public.bill_lines_guard() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_list uuid;
  v_total bigint;
  v_count integer;
  v_claimed bigint;
BEGIN
  NEW.updated_at := now();
  IF auth.uid() IS NOT NULL THEN NEW.last_modified_by := auth.uid(); END IF;
  IF TG_OP = 'UPDATE' THEN
    NEW.id := OLD.id; NEW.bill_id := OLD.bill_id; NEW.created_at := OLD.created_at;
  ELSE
    NEW.created_at := now();
  END IF;
  SELECT b.list_id INTO v_list FROM public.bills b WHERE b.id = NEW.bill_id FOR UPDATE;
  NEW.list_id := v_list;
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
CREATE FUNCTION public.bill_participants_guard() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_list uuid;
  v_count integer;
BEGIN
  NEW.updated_at := now();
  IF auth.uid() IS NOT NULL THEN NEW.last_modified_by := auth.uid(); END IF;
  IF TG_OP = 'UPDATE' THEN
    NEW.id := OLD.id; NEW.bill_id := OLD.bill_id; NEW.list_id := OLD.list_id; NEW.created_at := OLD.created_at;
    IF OLD.user_id IS NOT NULL AND NEW.user_id IS NULL AND auth.uid() IS NULL THEN
      NEW.kind := 'former'; NEW.name := NULL;
      RETURN NEW;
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
    SELECT b.list_id INTO v_list FROM public.bills b WHERE b.id = NEW.bill_id;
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
  RETURN NEW;
END;
$$;

-- A claim and its line are on the same bill, a removed line takes no new
-- claims, and a line's claims never add up to more than its quantity. The
-- line row is locked first, so two people taking the last Peroni at once
-- queue here and the second is refused.
CREATE FUNCTION public.bill_claims_guard() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_line record;
  v_bill uuid;
  v_others bigint;
BEGIN
  NEW.updated_at := now();
  IF auth.uid() IS NOT NULL THEN NEW.last_modified_by := auth.uid(); END IF;
  NEW.created_at := CASE WHEN TG_OP = 'UPDATE' THEN OLD.created_at ELSE now() END;
  SELECT l.bill_id, l.list_id, l.quantity, l.deleted_at INTO v_line
  FROM public.bill_lines l WHERE l.id = NEW.line_id FOR UPDATE;
  SELECT p.bill_id INTO v_bill FROM public.bill_participants p WHERE p.id = NEW.participant_id;
  IF v_line.bill_id IS NULL OR v_bill IS DISTINCT FROM v_line.bill_id THEN
    RAISE EXCEPTION 'The claim is for another bill' USING ERRCODE = '23514';
  END IF;
  NEW.bill_id := v_line.bill_id;
  NEW.list_id := v_line.list_id;
  IF NEW.parts > 0 THEN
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
-- people change only when it was settled and whether it's deleted.
CREATE FUNCTION public.bill_settlements_guard() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  NEW.updated_at := now();
  IF auth.uid() IS NOT NULL THEN NEW.last_modified_by := auth.uid(); END IF;
  IF TG_OP = 'UPDATE' THEN
    IF auth.uid() IS NOT NULL THEN
      NEW.list_id := OLD.list_id; NEW.bill_id := OLD.bill_id;
      NEW.from_user_id := OLD.from_user_id; NEW.from_guest := OLD.from_guest;
      NEW.to_user_id := OLD.to_user_id; NEW.to_guest := OLD.to_guest;
      NEW.amount_minor := OLD.amount_minor; NEW.currency := OLD.currency;
      NEW.created_by := OLD.created_by;
    END IF;
    NEW.id := OLD.id; NEW.created_at := OLD.created_at;
    RETURN NEW;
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
-- to the bill's other member participants who are active and haven't muted
-- the list. At most one bill announcement per person and list a minute.
-- 'nothing' (unmarked) while nobody else is on the bill, so a later call can
-- still announce it.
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
  SELECT b.list_id, b.created_by, b.merchant, b.source, b.status, b.notified_at INTO v_bill
  FROM public.bills b WHERE b.id = p_bill AND b.deleted_at IS NULL FOR UPDATE;
  IF NOT FOUND OR v_bill.list_id <> p_list OR v_bill.created_by IS DISTINCT FROM p_actor
     OR NOT public.clearlist_user_active(p_actor) OR public.clearlist_bill_list_role(p_list, p_actor) IS NULL THEN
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

  SELECT COALESCE(json_agg(json_build_object('token', d.token, 'environment', d.environment, 'platform', d.platform)), '[]'::json)
  INTO v_devices
  FROM public.bill_participants p JOIN public.clearlist_push_devices d ON d.user_id = p.user_id
  WHERE p.bill_id = p_bill AND p.deleted_at IS NULL AND p.user_id <> p_actor
    AND public.clearlist_bill_list_role(p_list, p.user_id) IS NOT NULL
    AND public.clearlist_user_active(p.user_id)
    AND NOT EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = p_list AND s.user_id = p.user_id AND s.alerts_muted);

  UPDATE public.bills SET notified_at = now() WHERE id = p_bill;
  INSERT INTO public.clearlist_list_notifications (list_id, actor_id, kind) VALUES (p_list, p_actor, 'bill')
  ON CONFLICT (list_id, actor_id, kind) DO UPDATE SET sent_at = now();
  SELECT l.name, l.emoji, l.list_type INTO v_list FROM public.grocery_lists l WHERE l.id = p_list;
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
```

Notes for the SQL builder:
- **Check these against PGlite while writing the tests:**
  - a referential `ON DELETE SET NULL` fires `bill_participants_guard` as an UPDATE with `auth.uid()` NULL
    (Postgres runs RI actions as SQL, so row triggers fire);
  - the RLS `WITH CHECK` sees the trigger-stamped `created_by`.

  If either doesn't hold, stop and report. Don't weaken the shape check.
- **The `kind_check` name:** `clearlist_list_notifications_kind_check` is Postgres's generated name for the
  inline CHECK at `20261018120000_shared_list_push.sql:37`. Verify it with `\d` in the test before relying
  on it.
- **`set_updated_at` isn't used:** the guards stamp `updated_at` themselves, so each table has one trigger.

### 1.4 Access matrix (what the RLS tests prove)

| Actor | Read | Create bill | Edit bill / lines / people | Own claim | Others' claims | Join | Close, reopen, delete |
|---|---|---|---|---|---|---|---|
| List owner | ✓ | ✓ | ✓ (manager) | ✓ | ✓ | ✓ | ✓ |
| Creator of the bill, in any role (one made a viewer later included) | ✓ | owner or editor | ✓ (manager) | ✓ | ✓ | ✓ | ✓ |
| Payer of the bill (a member whose place pays it), in any role, **a viewer included** | ✓ | owner or editor | ✓ (manager) | ✓ | ✓ | ✓ | ✓ |
| Editor, neither | ✓ | ✓ | ✗ | ✓ | ✗ | ✓ | ✗ |
| Viewer, neither | ✓ | ✗ | ✗ | ✓ | ✗ | ✓ | ✗ |
| Not a member, or the list is deleted | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ |
| Account pending deletion | ✗ (restrictive policy) | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ |
| Anyone, on a closed bill | ✓ | – | only reopen or delete | ✗ | ✗ | ✗ | managers |

Guests have no accounts. Only managers write their claims, which is the plan's "the payer or creator can
claim for guests".

Managers are exactly §1.1's: the creator, the participant who paid when that's a member, and the list's
owner, each only while still on the list. The list role doesn't matter for the creator or the payer: a viewer
whose place a manager makes the payer manages the bill (edits it and its people, claims for guests, closes,
reopens and deletes it) until the payer changes (decision after the M7 backend review, N1; the SQL and iOS
already behave so, and `bills-rls.test.mjs` "a viewer whose place pays the bill manages it" pins it).

### 1.5 iOS: SwiftData models (`ModelsBill.swift`, new)

These are CloudKit-safe:
- every stored property is optional or defaulted;
- enums are stored as `String`, with no stored enum cases;
- to-many relationships are optional `stored*` arrays;
- there are no unique constraints.

Register all five in `ClearlistApp.swift:97-117`'s `Schema([...])`. They're new CloudKit record types, so
older builds ignore them.

```swift
/// A personal bill to split: this device and the user's iCloud only. Shared-list bills are server rows (`SharedBills`).
@Model final class Bill {
    var id: UUID = UUID()
    /// The list it was started from; nil from Receipts ▸ Split a Bill.
    var listID: UUID? = nil
    var source: String = BillSource.manual.rawValue          // "scan" | "manual"
    var mode: String = BillMode.onePaid.rawValue             // "one_paid" | "pay_at_table"
    var payerParticipantID: UUID? = nil
    var currency: String = "GBP"
    var merchant: String? = nil
    /// The day of the meal, "yyyy-MM-dd": a calendar date with no time zone.
    var billDate: String? = nil
    var serviceMinor: Int = 0
    var serviceSplit: String = BillSplit.proRata.rawValue    // "pro_rata" | "equal"
    var tipMinor: Int = 0
    var tipSplit: String = BillSplit.proRata.rawValue
    var taxMinor: Int = 0
    var taxSplit: String = BillSplit.proRata.rawValue
    var discountMinor: Int = 0
    var discountSplit: String = BillSplit.proRata.rawValue
    var receiptTotalMinor: Int? = nil
    var status: String = BillStatus.open.rawValue            // "open" | "closed"
    var closedAt: Date? = nil
    var createdAt: Date = Date()
    var updatedAt: Date = Date()
    @Relationship(deleteRule: .cascade, inverse: \BillLine.bill) var storedLines: [BillLine]? = []
    @Relationship(deleteRule: .cascade, inverse: \BillParticipant.bill) var storedParticipants: [BillParticipant]? = []
    @Relationship(deleteRule: .cascade, inverse: \BillClaim.bill) var storedClaims: [BillClaim]? = []
    init() {}
}
@Model final class BillLine {
    var id: UUID = UUID(); var name: String = ""; var quantity: Int = 1; var unitPriceMinor: Int? = nil
    var totalMinor: Int = 0; var position: Int = 0; var bill: Bill? = nil; init() {}
}
@Model final class BillParticipant {
    /// The device's user ("You"). Exactly one per personal bill.
    var id: UUID = UUID(); var isMe: Bool = false; var guestName: String? = nil; var position: Int = 0
    var bill: Bill? = nil; init() {}
}
@Model final class BillClaim {
    var id: UUID = UUID(); var lineID: UUID? = nil; var participantID: UUID? = nil; var parts: Int = 0
    var updatedAt: Date = Date(); var bill: Bill? = nil; init() {}
}
@Model final class BillSettlement {
    var id: UUID = UUID(); var listID: UUID? = nil; var billID: UUID? = nil
    var fromIsMe: Bool = false; var fromName: String? = nil; var toIsMe: Bool = false; var toName: String? = nil
    var amountMinor: Int = 0; var currency: String = "GBP"; var settledAt: Date? = nil; var createdAt: Date = Date()
    init() {}
}
```

- **Enum wrappers** are pure, in `UtilitiesBillMath.swift`:
  - `enum BillMode: String { case onePaid = "one_paid", payAtTable = "pay_at_table" }`;
  - `BillSplit { proRata = "pro_rata", equal }`;
  - `BillStatus { open, closed }`;
  - `BillSource { scan, manual }`.

  Decoding unknown values:
  - mode → `.onePaid`;
  - split → `.proRata`;
  - **status → `.closed`**, read-only, so a future status can never be edited by an old build;
  - source → `.manual`.
- **Duplicate claims.** Two devices can each create a claim record for one (`lineID`, `participantID`)
  pair, and CloudKit can merge both. `Bill.snapshot()` keeps the one with the latest `updatedAt` and deletes
  the others on the next write.
- **Deletion.** Personal bills are hard-deleted (CloudKit propagates deletions). Claims whose line or
  participant no longer exists are ignored by the maths and pruned on the next write.
- **Deleting a list** doesn't delete its personal bills. They stay under Receipts ▸ Bills (decision D14).
- **Owner step:** deploy the CloudKit schema (five new record types) to Production before release.

### 1.6 Android: Room v6

- New `core/database/…/entity/BillEntities.kt`. Its columns mirror §1.5 and store enums as their raw
  strings, as `ReceiptItemEntity.category` does (`ReceiptEntities.kt:63`).
  - `BillEntity` (`bills`, index `listId`).
  - `BillLineEntity` (`bill_lines`, FK `billId` CASCADE, index `billId`).
  - `BillParticipantEntity` (`bill_participants`, FK CASCADE, index `billId`).
  - `BillClaimEntity` (`bill_claims`, primary key (`lineId`, `participantId`), FK `billId` CASCADE, index
    `billId`).
  - `BillSettlementEntity` (`bill_settlements`, index `listId`).
- Types:
  - money as `Long`, `parts` as `Int`;
  - instants through `ColumnConverters` (`ColumnConverters.kt:26-45`);
  - `billDate` as `String?`.
- Add all five to `@Database(entities=…)` (`ClearlistDatabase.kt:53-74`), and set `VERSION = 6` (`:119`).
- **`MIGRATION_5_6`** in `ClearlistMigrations.kt`. Build the project once with the entities, then copy each
  table's `createSql` and index SQL **verbatim** from the exported
  `schemas/com.mwbm.clearlist.core.database.ClearlistDatabase/6.json`. That way the migration and the
  entities can't disagree. Commit `6.json`.
- **DAO** `dao/BillDao.kt`, in the conventions of `ReceiptDao.kt:14-106`:
  - `observeBills(listId: UUID?)` and `observeBill(id)` (`@Transaction` `BillWithRows`);
  - `@Upsert` for each entity;
  - `@Transaction save(bill, lines, participants, claims)`;
  - `deleteBill(id)`.
- `RoomBillStore : BillStore` (the interface is in `core/data`), like `RoomReceiptStore`.
- Personal bills are device data: no account scope, like receipts.

### 1.7 Bounds (`ServerBounds`, both platforms)

Add to `ServerBounds` (iOS `ServicesSharedListItemMerge.swift:16-22`, Android `core/common/…/ServerBounds.kt:13-71`):

| Constant | Value | Applied to |
|---|---|---|
| `billMerchantLength` | 200 | merchant (text: grapheme-safe cut, counting scalars) |
| `billLineNameLength` | 200 | line name |
| `billGuestNameLength` | 60 | guest names; settlement guest names |
| `billMaxMinor` | 1_000_000_000 | each amount, and the sum of the lines |
| `billMaxQuantity` | 999 | line quantity |
| `billMaxLines` / `billMaxPeople` | 300 / 50 | editor limits |

- Text is **cut**, through `ServerBounds.text(_:limit:)`; an empty result is dropped.
- Amounts outside the range, and quantities outside 1…999, are clamped in the editor, and the user sees
  the clamped value.
- These bounds apply to personal bills too, so a bill behaves the same wherever it lives.

### 1.8 Account deletion

- **`delete-account`** (`functions/delete-account/handler.ts`):
  - `DeletionStore` gains `releaseBills(userID): Promise<void>` (rpc `clearlist_release_bills`, `{p_user}`).
  - The handler calls it after `handOverSharedItems` and before `deleteUser` (`handler.ts:184-186`).
  - Update `delete-account/README.md`'s step list.
- **What happens to the person's data:**

  | Data | Effect |
  |---|---|
  | Bills on lists they own | Go with those lists (`grocery_lists.user_id` cascades, `public-schema.sql:1480`; `bills.list_id` cascades). |
  | Their places on other people's bills | Become `former` ("Former member"), unnamed, with their claims, so co-members' amounts don't change. |
  | Their settlements | Lose the name and keep the amount. |
  | Guest names they typed on others' lists | Stay with the list, as items they added do (`20260926182918:118-134`). |

- **Defence in depth:** the FKs (`SET NULL`) and `bill_participants_guard` give the same result at the Auth
  delete. A `delete-account` deployed before this step still anonymises.
- **Personal bills** aren't on the server. They stay in the user's iCloud or on the device, like personal
  lists. Account deletion on iOS (`ServicesAccountLifecycle.swift:162`) doesn't touch them, and the privacy
  text says so (§9).

---

## 2. The maths (`BillMath`)

### 2.1 Where it lives

- **iOS: `UtilitiesBillMath.swift`**, `nonisolated enum BillMath`.
  - It imports only Foundation and CryptoKit: no SwiftUI or UIKit.
  - It holds the value types `BillSnapshot`, `BillMath.Input`, `BillMath.Result` and `BillDraft`, and the
    enum wrappers.
  - Display helpers (units as fractions, titles, the summary text) go in **`UtilitiesBillText.swift`**,
    also pure.
- **Android: `core/features-logic`**, as `…/core/featureslogic/BillMath.kt`, `BillText.kt` and `Bills.kt`
  (the domain types).
- **Why there and not a new `core/bills`:**
  - `core/features-logic` is already pure JVM (`build.gradle.kts:1-3`).
  - It's already linted at minSdk 26 by `:compat:lint`, and run on ART by `:compat:device`
    (`compat/device/build.gradle.kts:28-44`). The maths uses `MessageDigest` and Long arithmetic, so it
    needs that ART run.
  - It already holds the receipt domain (`Receipts.kt:32-186`).
  - A new module would add settings, compat and lint wiring for nothing.

Constants: `partsPerUnit = 720_720`, `maxMinor = 1_000_000_000`, `maxQuantity = 999`. Every value is a 64-bit
signed integer (Swift `Int`, Kotlin `Long`; `parts` fits either).

### 2.2 Input and validation

`Input`:
- `billID`;
- `participants`: the participant ids not deleted, in any order;
- `lines`: `(id, position, quantity, totalMinor)`, not deleted;
- `claims`: `(lineID, participantID, parts)`;
- `service`, `tip`, `tax`, `discount`: each `(amountMinor, split)`.

`BillMath.problems(input) -> [Problem]`, in this order. The UI shows them, and `split` still runs where it
can.

| Problem | When | Effect on `split` |
|---|---|---|
| `.tooLarge` | any amount < 0 or > `maxMinor`; the sum of the lines > `maxMinor`; quantity ∉ 1…999 | `split` returns `nil`. The editor won't save. |
| `.overclaimed(lineID)` | the claims on a line add up to more than quantity × `partsPerUnit` (stale local state) | that line's claims are scaled out of the computation (treated as unclaimed) until fixed |
| `.discountExceedsItems` | discount > the sum of the lines | the effective discount is min(discount, the sum of the lines) |
| `.totalMismatch(printed, computed)` | `receiptTotalMinor` is set and ≠ the computed total | warning only |
| `.noParticipants` | no participants | everything stays unclaimed |

- A claim is ignored when it has parts ≤ 0, or points at an unknown or deleted line or participant.
- Two claims for the same pair can't occur: the key is unique, and the snapshot dedupes them.

**Bill total** = Σ line totals + service + tip + tax − min(discount, Σ line totals). It's always ≥ 0.

### 2.3 The split algorithm (normative; implement it exactly)

There are **buckets**: each participant, and one **unclaimed** bucket. `split` runs a sequence of
**allocation steps**. Each step shares an integer amount A ≥ 0 among buckets with integer weights w ≥ 0,
using the largest-remainder method:

```
allocate(A, buckets with weights w_b > 0 only; W = Σ w_b > 0):
  floor_b = (A × w_b) div W          remainder_b = (A × w_b) mod W        // exact integers
  L = A − Σ floor_b                  // 0 ≤ L < number of buckets
  give +1 to the first L buckets in TIE ORDER; everyone else gets floor_b
```

Buckets with weight 0 take no part: they get 0 and never a leftover. They couldn't anyway, because the
leftover L never exceeds the number of positive remainders.

**Tie order** for a step. Buckets are sorted by these keys, in turn:
1. `remainder_b`, larger first (all remainders in a step share the denominator W, so integers compare
   exactly).
2. **Burden.**
   - On **charge** steps (lines, service, tip, tax), lower burden first.
   - On the **discount** step, higher burden first.
3. **Rank**, lower first: the first 8 bytes of `SHA-256(UTF-8("<billID>:<participantID>"))`, read as an
   **unsigned** big-endian 64-bit integer. Both ids are lowercase canonical UUID strings: Swift
   `uuidString.lowercased()`, Kotlin `UUID.toString()`. In Kotlin, compare with
   `java.lang.Long.compareUnsigned`.
4. The participant id string, ascending (a 64-bit collision guard).

The **unclaimed bucket** sorts after every participant at keys 2 to 4.

**Burden** is a per-participant integer that starts at 0. After each step, every participant who got
floor + 1 adds +1 on charge steps and −1 on the discount step. It counts the extra pennies each person has
paid, so ties rotate within a bill. The rank changes with the bill id, so no one is favoured across bills.

**Steps, in this order:**
1. **Lines**, sorted by (`position` ascending, id string ascending).
   - For a line ℓ with total T and quantity q: claimants are the participants with claims cℓ,p > 0;
     unclaimed weight = q·720720 − Σ cℓ,p.
   - `allocate(T, {p: cℓ,p, unclaimed: that remainder})`. W = q·720720.
   - A line with T = 0 allocates 0 to everyone, and the step leaves burdens unchanged.
   - The results are each bucket's per-line amounts, and `items_b` = their sum.
2. **Service, tip, tax**, in that order. Each extra amount E > 0:
   - `pro_rata` with Σ lines > 0: `allocate(E, {b: items_b})` over every bucket, the unclaimed one
     included. So the unclaimed share of an extra stays unclaimed.
   - `equal`, or `pro_rata` when Σ lines = 0: `allocate(E, {p: 1})` over the participants only. With no
     participants it's `{unclaimed: 1}`.
3. **Discount** D′ = min(discount, Σ lines), when D′ > 0. The same weights as above, with the discount tie
   order.

Each bucket's **total** = items + service + tip + tax − discount. Σ over every bucket = the bill total,
exactly. This holds because every step distributes exactly its amount.

**Overflow check:**
- Line steps: A·w ≤ 10⁹ × 999·720720 ≈ 7.2 × 10¹⁷.
- Extra steps: A·w ≤ 10⁹ × 10⁹ = 10¹⁸.
- Both are below 2⁶³ ≈ 9.22 × 10¹⁸.
- The server enforces Σ lines ≤ 10⁹, and `problems` refuses anything larger.

`Result`:
- `shares: [participantID: Share]`;
- `unclaimed: Share`;
- `total`;
- `claimed = total − unclaimed.total`.

`Share` holds `items`, `service`, `tip`, `tax`, `discount` (positive), `total`, and `lines: [lineID: Int]`.

### 2.4 What's derived from the result

- **Progress:**
  - "£84.00 of £118.00 claimed" is `claimed` of `total`;
  - the bar's fraction is `claimed / total`, or 1 when `total = 0`.
- **`one_paid`:**
  - every participant p ≠ payer owes the payer `shares[p].total`;
  - a negative total (an equal discount on a small order) means the payer owes p;
  - the unclaimed total is owed by nobody, and the UI says so;
  - M8's debts are exactly these pairs, per bill and currency.
- **`pay_at_table`:** each person puts in `shares[p].total`. The suggested cash amount is
  `cash(amount, currency)`:

  ```
  step(code) = GBP, EUR, CHF → 50 · JPY, ISK, CLP → 100 · KRW, PYG, UGX → 1000 · VND → 10000
               · otherwise 10^exponent(code)   (MinorUnits.exponent, M1; exponent 0 → 1)
  cash(a, code) = a ≤ 0 ? 0 : ceil(a / step) × step     (integer: ((a + step − 1) / step) × step)
  ```

  - It's shown only when `step > 1` and `cash ≠ a`.
  - "Everyone's Totals" also shows Σ cash − total as "Rounded up for cash: £x over the bill."
- **No negatives:** a person's total is never negative when the discount's split is `pro_rata` and
  discount ≤ Σ lines. Their discount share ≤ ⌈D·items/Σ⌉ ≤ items. An `equal` discount can make a small
  order negative. That's shown as a credit ("−£1.00") and allowed (decision D10).

### 2.5 Claim actions (pure functions; they return new absolute `parts`)

Notation: for target participant t on line ℓ, **available(t)** = q·720720 − Σ parts of the other
participants on ℓ.

| Action | Result |
|---|---|
| **Tap** (`nextTapParts(current, available)`) | If current < available: min((current div U + 1) × U, available), i.e. up to the next whole unit. Otherwise 0, which cycles back to none. U = 720720. |
| **Claim All** | available(t) |
| **Claim Part** k ∈ {2, 3, 4} | min(U div k, available(t)), replacing t's claim |
| **Unclaim** | 0 |
| **Share Among** G (managers; a set of participants, \|G\| ≥ 1) | pool = q·U − Σ parts of the participants **not in G**. Each g ∈ G gets pool div \|G\|. The leftover pool mod \|G\| parts go one each to the members of G in rank order (§2.3, key 3). People outside G keep their claims. |
| **Split the Rest Evenly** (managers; among every participant) | For each line with R = q·U − Σ parts > 0, each participant gets + R div n. The leftover R mod n parts go one each in rank order. Lines are processed in step order. Running it again changes nothing. |

Tap vectors (U = 720720):

| q | others | current | Next tap |
|---|---|---|---|
| 3 | 0 | 0 | U |
| 3 | 0 | U | 2U |
| 3 | 0 | 3U | 0 |
| 1 | U/2 | 0 | U/2 |
| 1 | U/2 | U/2 | 0 |
| 2 | 0 | U/2 | U |
| 2 | U | U | 0 |

### 2.6 Units shown as text (`BillText.units(parts)`)

1. whole = parts div U, f = parts mod U.
2. If f = 0, show `whole`.
3. Otherwise reduce f/U by their gcd to a/b.
   - If a/b is one of ½ ⅓ ⅔ ¼ ¾ ⅕ ⅖ ⅗ ⅘ ⅙ ⅚ ⅛ ⅜ ⅝ ⅞, show `"\(whole > 0 ? whole : "")\(glyph)"`.
   - Otherwise, if b ≤ 16, show `"\(whole > 0 ? "\(whole) " : "")\(a)/\(b)"`.
   - Otherwise, show the decimal parts/U to 2 places in the current locale.
4. Vectors:
   - 720720 → "1"
   - 360360 → "½"
   - 1081080 → "1½"
   - 480480 → "⅔"
   - 1201200 → "1⅔"
   - 102960 → "1/7"
   - 42395 → "0.06"
   - 0 → "0"

### 2.7 Shared test vectors

The canonical file is **`ios/ClearlistTests/BillVectors.json`**. Android carries the same JSON as a Kotlin raw
string (`core/features-logic/src/test/…/BillVectors.kt`, `object BillVectors { const val JSON = """…""" }`).
`:app`'s `BillVectorsSourcesTest` asserts the two are identical through `clearlist.iosProject`
(`app/build.gradle.kts:164-187`). Each vector is `{name, bill, participants, lines[], claims[], extras{},
expected{total, shares{id: {items, service, tip, tax, discount, total, lines{}}}, unclaimed{…}}}`.

IDs are `00000000-0000-4000-8000-0000000000XX`:
- the bill is `XX = b1`;
- participants A, B, C, D are `a1` to `a4`;
- lines are `c1`, `c2`, `c3`;
- V13's seven people are `d1` to `d7`.

With bill `b1`, the ranks are:
- A = 17478095568315608512
- B = 5326424462815014561
- C = 16670368784199658422
- D = 2609954655890560384

So the **rank order is D, B, C, A**. V13's rank order is d3, d2, d6, d5, d1, d7, d4. Tests pin these four
ranks (`tieRanksMatchSHA256`).

Every vector below was computed with a reference implementation of §2.3, and every one sums exactly. U =
720720. Amounts are minor units.

| # | Input | Expected (per bucket: items / extras / **total**) |
|---|---|---|
| V1 | GBP. c1 q1 1250 → A all; c2 q1 1100 → B all | A **1250**, B **1100**, unclaimed 0. Total 2350. |
| V2 | c1 q1 1000, shared A, B, C (U/3 each) | A **333**, B **334**, C **333**. The tie goes to the lowest rank, B. |
| V3 | c1 and c2, each q1 1000, each shared A, B, C | per line: A 333/333, B **334**/333, C 333/**334**. Totals A **666**, B **667**, C **667**. Burden moves the 2nd penny to C. |
| V4 | c1 1250 → A, c2 1100 → B, c3 950 → C; service 413 pro rata | service A 156, B 138, C 119. Totals A **1406**, B **1238**, C **1069**. Total 3713. |
| V5 | c1 "3 × Peroni" q3 1650: A 2U, B U; c2 Dal q1 895: A U/2, B U/2; discount 255 pro rata | lines A 1100 + 447, B 550 + **448** (the tie goes to B). Discount A 155, B 100. Totals A **1392**, B **898**. Total 2290. |
| V6 | c1 q3 1650: A U; c2 q1 450 unclaimed; service 263 pro rata | A items 550, service 69, **619**. B **0**. Unclaimed items 1550, service 194, **1744**. Total 2363. |
| V7 (all unclaimed) | c1 q1 1200, c2 q2 900, no claims; service 300 pro rata; tip 600 equal; people A, B, C | A, B, C tip 200 each, totals **200**. Unclaimed items 2100 + service 300 = **2400**. Total 3000. |
| V8 (JPY, exponent 0) | c1 980 → A; c2 480 shared A, B, C; c3 q3 1650: A U, B U, C U; service 900 equal | A items 1690, service 300, **1990**. B 710 + 300 = **1010**. C **1010**. Total 4010. Cash (step 100): 2000, 1100, 1100. |
| V9 (tiny remainders) | c1 q1 1, c2 q1 2, both shared A, B, C | c1: B gets 1. c2: A and C get 1. Totals A **1**, B **1**, C **1**. |
| V10 (credit) | c1 100 → A, c2 1000 → B; discount 400 equal | A 100 − 200 = **−100**. B 1000 − 200 = **800**. Total 700. |
| V11 (halves) | c1 bottle q2 3000: A U, B U/2, C U/2; c2 q1 1450 → C; tip 450 pro rata | items A 1500, B 750, C 2200. Tip A 152, B 76, C 222. Totals A **1652**, B **826**, C **2422**. Total 4900. |
| V12 (USD tax and equal tip) | c1 1895 → A; c2 q2 2400: B U, C U; c3 1100 → D; tip 1079 equal; tax 479 pro rata | tip D, B, C 270, A 269. Tax A 168, B **107**, C 106, D 98 (B wins the tax tie on rank, with equal burden). Totals A **2332**, B **1577**, C **1576**, D **1468**. Total 6953. Cash (step 100): 2400, 1600, 1600, 1500. |
| V13 (7 ways) | c1 q1 10000, shared by d1 to d7 (U/7 = 102960 each) | d3, d2, d6, d5 **1429**; d1, d7, d4 **1428**. |
| V14 (after Split the Rest Evenly) | c1 q3 1650 with A U; Split the Rest Evenly among A, B, C makes A U + 480480, B 480480, C 480480 | A **916**, B **367**, C **367**. |
| V15 (zero lines) | c1 q1 0 → A; people A, B; tip 500 pro rata (Σ lines = 0, so it falls back to equal) | A tip **250**, B tip **250**. |

Cash vectors for V4 (GBP, step 50): 1406 → 1450, 1238 → 1250, 1069 → 1100. "Rounded up for cash: £0.87 over
the bill."

### 2.8 Property tests (the same on both platforms)

They use one generator, SplitMix64, so both platforms generate the same 1,000 bills:
- `state = seed; next(): state &+= 0x9E3779B97F4A7C15; z = state; z = (z ^ (z >>> 30)) &* 0xBF58476D1CE4E5B9; z = (z ^ (z >>> 27)) &* 0x94D049BB133111EB; return z ^ (z >>> 31)`.
  - `>>>` is a logical shift (Kotlin `ushr`), and arithmetic wraps (Swift `&+ &*`).
- `r(n) = (next() >>> 1) mod n`.
- Trial t ∈ 0…999 uses seed 0x5EED + t.
- **Ids:** the bill is `"00000000-0000-4000-8000-" + 12-hex(t)`. Each person and line takes the next
  counter, from 0x100000, in the same format.
- **People:** n = 1 + r(8).
- **Lines:** 1 + r(8) lines. Each has:
  - q = [1, 1, 1, 2, 3, 4, 6][r(7)];
  - T = [0, 1, 2, 99, 1 + r(20000), 1 + r(20_000_000)][r(6)];
  - position r(4).
- **Claims:** for each line, then each person in order, with r(2) = 0, parts = [U, U/2, U/3, U/7, U/16,
  1 + r(U)][r(6)], capped at the capacity that's left.
- **Extras:** each of service, tip and tax with r(2) = 0 gets amount r(5001), split [pro_rata, equal][r(2)].
  The discount, when r(2) = 0 and Σ lines > 0, gets r(Σ + 1), pro_rata.

Properties:
1. **`everyBucketSumsToTheBillTotal`:**
   - Σ of the bucket totals = the bill total;
   - each line's per-bucket amounts sum to its total;
   - each extra's allocations sum to its amount.
2. **`noNegativesWithoutAnEqualDiscount`:** with the generator's pro_rata discounts, every bucket's total is
   ≥ 0.
3. **`inputOrderNeverChangesTheResult`:** shuffling the participant, line and claim arrays (with r) gives an
   identical `Result`.
4. **`eachStepIsWithinOneMinorUnitOfExact`:** every bucket's allocation in every step is floor(A·w/W) or
   that + 1.
5. **`equalSplitsStayWithinOnePenny`:** for 500 trials, take m = 1 + r(12) lines of the same total, each
   shared equally among the same n people (n ∈ {2, 3, 4, 5, 6, 7, 8, 9}, U divisible by n), plus an equal
   tip. Then max total − min total ≤ 1.
6. **`extraPenniesSpreadAcrossBills`:**
   - For k = 1…1000, take bill id `"00000000-0000-4000-8000-%012d"(k)` and one 1000 line shared by A, B and
     C.
   - The extra penny goes to **A 337, B 333, C 330** times. These are pinned exact counts, so the platforms
     must agree to the bit.
   - Fairness statement: no one is favoured across bills, and no count is more than 5σ (≈ 75) from 333.
7. **`splitIsIdempotent`:**
   - `split` twice gives equal results;
   - Split the Rest Evenly twice gives the same claims as once;
   - `problems` is empty after Split the Rest Evenly when there are participants.

---

## 3. `parse-receipt` `mode: "bill"`

### 3.1 Request

```
POST /functions/v1/parse-receipt     (timeout 90 s, as grocery)
{"mode":"bill","imageBase64":"<base64 JPEG>","currencyHint":"GBP"}      or   {"mode":"bill","ocrText":"…","currencyHint":"GBP"}
```

- `currencyHint` is optional: the device's currency setting (`CurrencyFormat.currencyCode`; Android
  `CurrencyFormat` `SETTINGS_KEY`). It's used only when the bill doesn't show its currency.
- `mode` is optional. Absent means grocery, exactly as today. Any value other than `"bill"` gives **422
  "Unsupported mode"** before any reservation. `null` counts as a value and is refused.
- The image rules and body cap are unchanged (`validation.ts:19-23,43-61`).

### 3.2 Keeping the grocery path byte for byte

- **`validation.ts`:**
  - `RequestBody` gains `mode?: "bill"` and `currencyHint?: string`.
  - In `validateRequestBody`, the `mode` check goes right after the object check (`:44`).
  - `currencyHint` is kept only when it matches `^[A-Z]{3}$`, else dropped.
  - **With no `mode`, the function returns exactly `{ imageBase64, ocrText }`, as now.**
- **`handler.ts`:** step 3 ends with
  `return body.mode === "bill" ? await scanBill(store, user.id, q, body, config.anthropicKey, fetcher) : await scan(...)`.
  `scan` (`:133-209`), `receiptRequest`, `RECEIPT_PARSING_PROMPT`, `RECEIPT_SCHEMA` and `parseReceiptJson`
  are **not edited**.
- **New files:**

  | File | Contents |
  |---|---|
  | `parse-receipt/bill.ts` | `BILL_PARSING_PROMPT`, `BILL_SCHEMA`, `billRequest(body, apiKey)`. The headers, `MODEL`, `max_tokens`, `fallbacks` and effort are those of `receiptRequest` (`anthropic.ts:92-119`); `system` is the bill prompt and the schema is `BILL_SCHEMA`. Content is the image plus an optional OCR text block `Supplementary on-device OCR text (use for any unclear regions):\n\n…`, or the text `Parse this bill. On-device OCR text lines:\n\n…`. |
  | `parse-receipt/bill-validation.ts` | `parseBillJson(raw, currencyHint)` and `BillParseError` (codes `NO_LINES`, `TOO_LARGE`). |
  | `parse-receipt/bill-scan.ts` | `scanBill`: the same reservation, finish and refund structure as `scan`, line for line, with the bill request and parser, and the reply in §3.4. |
  | `_shared/money.ts` | Moved from `link-preview/parse.ts:35-85`: `EXPONENTS`, `exponent`, `NO_MINOR_UNIT`, `knownCurrency`, and `decimalToMinor(text, e): bigint` (half-up beyond the exponent). `link-preview/parse.ts` imports and re-exports `exponent`, so its tests are unchanged. |

- **Snapshot tests (the guarantee).** Before touching `parse-receipt`, at `6bc59f20`, a builder runs a
  throwaway script that records these through the current handler with the `receipt-handler.test.mjs`
  harness:
  - `init.body` for `{imageBase64:"/9j/AA==", ocrText:"Milk 1.75"}`;
  - `init.body` for `{ocrText:"Milk 1.75"}`;
  - `await res.text()` for a 200 with `reply()` from `receipt-replies.mjs`.

  The outputs are committed as string literals in `supabase/tests/receipt-snapshots.mjs`. The test
  "grocery requests and replies are byte-for-byte unchanged without a mode" asserts `===` against them, so
  any later edit to the grocery prompt, schema, key order or reply fails it.

**M9 booking import reuses this mechanism.** It adds `mode: "booking"` to the same check, with its own
prompt, schema, parser and reply key. When booking arrives, fold `scanBill` into a `scanMode(mode)` for
non-grocery modes. Grocery stays separate and snapshot-pinned.

### 3.3 Prompt and schema

```text
You are a restaurant and bar bill parser. Look at the bill image (or OCR text if no image) and extract what was ordered, so a group can split it.

CRITICAL RULES:
1. Return ONLY a valid JSON object — no markdown, no code fences, no explanation.
2. lines: every ordered item that has a price, in printed order. name is the item as printed, without its quantity or price (e.g. "Peroni", "House Black Dal"). quantity is the printed count ("3 x Peroni", "Peroni x3", "3 Peroni"), default 1, always a whole number. totalPrice is the line's printed amount (for "3 x Peroni 16.50" it is 16.50). unitPrice is the price of one if printed or obvious, otherwise null.
3. A discount, promotion or void printed directly under a line is subtracted from that line's totalPrice. A discount on the whole bill goes in discount, as a positive number.
4. Never list service charge, tips, taxes, deposits, cover charges, subtotals, totals, payments, change or card details as lines.
5. serviceCharge: a service charge added to the bill (including "optional" or "discretionary" service), else null.
6. tip: a tip or gratuity printed or handwritten on the bill, else null.
7. tax: sales tax or VAT. taxIncluded is true when the tax is already inside the line prices (UK VAT: "VAT included"), false when it is added on top (US sales tax).
8. total: the final amount to pay as printed, else null. subtotal likewise.
9. currency: the ISO 4217 code of the bill's currency (GBP, EUR, USD, JPY…) from its symbols, address or language; null if you can't tell.
10. merchant: the restaurant or shop's name as printed, without its address; null if absent. date: YYYY-MM-DD or null.
11. Amounts are numbers in the bill's currency as printed (16.50, not 1650). Use null for anything absent — never 0 for a missing value.
```

`BILL_SCHEMA` follows `RECEIPT_SCHEMA`'s style (`anthropic.ts:56-85`):
- every object is closed, with `required` = every key;
- it uses `anyOf` with `null`, `integer`, `boolean` and `format: "date"`, all supported by structured outputs;
- it has no numeric, length or array bounds, which structured outputs don't support, so `bill-validation.ts`
  enforces them;
- the existing `walk` check (`receipt-handler.test.mjs:142-151`) runs on it too.

```js
{ type: "object", additionalProperties: false,
  required: ["merchant","date","currency","lines","subtotal","serviceCharge","tip","tax","taxIncluded","discount","total"],
  properties: {
    merchant: nullable({type:"string"}), date: nullable({type:"string",format:"date"}), currency: nullable({type:"string"}),
    lines: { type: "array", items: { type: "object", additionalProperties: false,
      required: ["name","quantity","unitPrice","totalPrice"],
      properties: { name:{type:"string"}, quantity:{type:"integer"}, unitPrice: nullable({type:"number"}), totalPrice:{type:"number"} } } },
    subtotal: nullable({type:"number"}), serviceCharge: nullable({type:"number"}), tip: nullable({type:"number"}),
    tax: nullable({type:"number"}), taxIncluded: {type:"boolean"}, discount: nullable({type:"number"}), total: nullable({type:"number"}) } }
```

### 3.4 Validation, clamping and reply

`parseBillJson(raw, hint)` works like this:
1. Size, fences and parse: as `parseReceiptJson` (`validation.ts:74-75`). `lines` must be an array (else 502);
   its length is checked in step 4, once promotions and nameless lines are gone (M7 backend review, N14: the
   raw count used to give 502 "…unexpected format" for a bill that would have held 300 lines).
2. **Currency:**
   - c = `trim(currency).toUpperCase()`. It's valid when it matches `^[A-Z]{3}$`, `knownCurrency(c)` holds,
     and it isn't in `NO_MINOR_UNIT`. Then `currencyFromReceipt = true`.
   - Otherwise use `hint` if it's valid, then `"GBP"`, and set `currencyFromReceipt = false`.
3. **Money** `toMinor(n, e)`:
   - the value must be a finite number, and `String(Math.abs(n))` must have no `e`;
   - `decimalToMinor` converts it;
   - the result must be ≤ 1,000,000,000.
4. **Each line:**
   - **name:**
     - `cleanText` (`_shared/notice-text.ts`; the list in §4.2): line breaks become spaces; unpaired
       surrogates (Swift's `JSONDecoder` refuses them), controls and invisible characters are removed; ZWJ and
       ZWNJ stay only between two characters;
     - collapse whitespace and trim;
     - cut to 200 code points at a grapheme boundary (`Intl.Segmenter`), then trim again;
     - drop the line if the name is empty.
   - **quantity:**
     - an integer 1–999 is kept;
     - an integer > 999 becomes 999;
     - anything else becomes 1.
   - **total:**
     - a negative total adds |minor| to the discount and drops the line;
     - one over the cap throws `TOO_LARGE`.
   - **unitPrice** (display only):
     - a number ≥ 0 → `toMinor`; null when it's negative, missing or over the cap (it never fails the scan);
     - when null and total mod q = 0, use total ÷ q.
   - **More than 300 lines** left (`bill_lines_guard`'s cap) throws `TOO_LARGE`.
5. **Extras:**
   - service, tip and tax added on top: a number ≥ 0 → minor (over the cap throws `TOO_LARGE`); a negative
     value or null → null;
   - discount: |n| → minor.
   - When `taxIncluded` is true, tax goes to `taxIncludedMinor` (for information) and `taxMinor` is null.
     Included VAT is display only: over the cap it's null, not fatal.
6. `subtotal` and `total` (display only): a number ≥ 0 within the cap → minor, else null.
7. **Sizes:**
   - Σ lines + service + tip + tax added on top > 10⁹ throws `TOO_LARGE`. Included VAT doesn't count: it's
     already inside the lines (M7 backend review, N9).
   - The discount is clamped to Σ lines.
8. **Merchant:** cleaned as names are and cut to **200 code points** at a grapheme boundary, then trimmed,
   which is what `bills_merchant_length` counts (it said 200 graphemes, which can be thousands of code points;
   review S4); empty → null. **Date:** a real `YYYY-MM-DD` from **1970** on (`bills_bill_date_range`), else
   null. Being lenient here means a scan isn't wasted on a smudged date.
9. If no lines are left, throw `NO_LINES`.

Every value in the reply therefore fits the bill tables as it is; the apps still re-bound it
(`BillDraft.bounded()`).

Reply 200:
```json
{"bill":{"merchant":"Dishoom Covent Garden","date":"2026-11-07","currency":"GBP","currencyFromReceipt":true,
         "lines":[{"name":"Peroni","quantity":3,"unitPriceMinor":550,"totalMinor":1650}],
         "subtotalMinor":9840,"serviceMinor":1230,"tipMinor":null,"taxMinor":null,"taxIncludedMinor":1640,
         "discountMinor":null,"totalMinor":11070},
 "freeScansRemaining":2,"freeScansPerMonth":4,"resetsAt":"2026-12-01T00:00:00Z"}
```
The legacy `scansUsedToday` and `scansRemaining` keys aren't in it: no old build sends `mode`.

**The allowance:** `scanBill` calls the same `store.reserve` RPC, `clearlist_reserve_receipt_scan`, whose
endpoint is `'parse-receipt'`. So bill and grocery scans share the 4 a month (owner decision 4). Every path
out calls `finish`, and every failure refunds:

| Failure | Status, message | errorCode |
|---|---|---|
| Network | 504 | `NETWORK` |
| HTTP ≠ 2xx | 502 | `HTTP_n` |
| Bad envelope or bad JSON | 502 `UNEXPECTED_FORMAT` | `JSON_PARSE_ERROR` |
| Refusal | 422 "Couldn't read this bill." | `REFUSAL` |
| `max_tokens` | 502 "This bill is too long to read in one scan." | `MAX_TOKENS` |
| Other stop reason | 502 | `UNEXPECTED_STOP` |
| `NO_LINES` | 422 "Couldn't find any items on this bill." | `NO_LINES` |
| `TOO_LARGE` (an amount over 10⁹ that the maths uses, the total over 10⁹, or more than 300 lines) | 422 "This bill is too large to split." | `TOO_LARGE` |
| Crash | (the `finally`) | `INTERNAL` |

The 401, 402, 403, 413, 422 and 429 denials before reservation are as for grocery (`handler.ts:82-94`).
**Clients facing an old server:** a 200 with `receipt` and no `bill` is treated as "Bill reading isn't
available yet." and falls back to the device's OCR (§5.3). ROLLOUT deploys `parse-receipt` before the apps.

Parse vectors (`bill-parse.test.mjs`):

| Input | Result |
|---|---|
| `totalPrice:16.5`, GBP | 1650 |
| `totalPrice:1500`, currency `"JPY"` | 1500 |
| `totalPrice:12.3456`, `"KWD"` | 12346 |
| `currency:null`, hint `"EUR"` | EUR, `currencyFromReceipt:false` |
| `currency:"XXX"`, no hint | GBP, false |
| line `{name:"Peroni promo", totalPrice:-2.00}` | dropped; discount + 200 |
| `quantity:0` | 1 |
| `quantity:2.5` | 1 |
| `quantity:5000` | 999 |
| `tax:16.40, taxIncluded:true` | `taxMinor:null`, `taxIncludedMinor:1640` |
| `date:"2026-02-30"` | `date:null` |
| a name of 250 "é" | 200 graphemes |
| lines all with empty names | `NO_LINES` |
| a line of 20,000,000.00 GBP | `TOO_LARGE` |
| 301 named lines | `TOO_LARGE` |
| 300 named lines, 11 promotions, 2 nameless lines | 300 lines; the promotions in the discount |
| a merchant of 200 × ("a" + 30 combining marks) | 6 of them (186 code points) |
| `date:"1969-12-31"` | `date:null` |
| 9,000,000.00 of lines, `tax:1,500,000, taxIncluded:true` | accepted; `taxIncludedMinor:150000000` |
| `unitPrice`, `subtotal` or `total` of 20,000,000.00 | that field null; the scan succeeds |
| a name with an unpaired surrogate | the surrogate removed |

---

## 4. `list-notify` kind `bill`

### 4.1 Contract

- **Request:** `{ "listId": "<uuid>", "kind": "bill", "billId": "<uuid>" }`.
  - `billId` is required for `bill`, and `itemIds` must be absent or empty, else 400.
  - `readBody` (`handler.ts:131-139`) gains this branch, and `KINDS` and `Kind` gain `"bill"`.
- **Store:** `NotifyStore.prepareBill(listID, billID, actorID)`, rpc
  `clearlist_prepare_bill_notification({p_list, p_bill, p_actor})`. The result parses like `prepared()`
  (`:50-84`), plus `bill: {id, merchant: string|null, source: "scan"|"manual"}`, which must have `id === billID`.
- **Responses:** as now (`index.ts:20-24`):
  - forbidden → 403 (when the actor isn't the creator, the bill's list ≠ `listId`, or the actor is no
    longer on the list);
  - wait → 429 `retryAfter`;
  - nothing → `{sent:0}`;
  - send → one alert per device.
- **Who receives it:** the bill's member participants, except the actor, who are still on the list, have
  active accounts and haven't muted the list (`list_shares.alerts_muted`).
  - Guests and former members never receive it.
  - No notification preference applies: there's no "bills" toggle in M7 (decision D9).
- **Dedupe:** once per bill, through `bills.notified_at`, set atomically under a row lock. While no other
  member is on the bill the result is `nothing` and nothing is marked, so the app's later call can still
  announce it.
- **Throttle:** one bill announcement per (list, actor) per 60 s (`clearlist_list_notifications`, kind
  `bill`).
- **Payloads:**
  - APNs: `{aps:{alert, sound:"default", "thread-id": listID}, listID, billID}`.
  - FCM: `data: {listID, billID}`. `sendFcm` (`fcm.ts:54-55`) gains an optional
    `data: Record<string,string> = { listID }` argument, so the existing kinds' payloads stay byte-identical.

### 4.2 Wording (exact)

- **Title:** `${emoji} ${listName}`.trim(), as other kinds (`handler.ts:116`). For every kind the emoji, the
  list's name and the actor's display name go through `cleanText` first (step 2 below, then collapse and
  trim), and an actor with nothing left is "Someone" (M7 backend review, N13: a display name or list name
  with a bidi override or a line break reached the lock screen as it was).
- **Body:** M = `noticeMerchant(bill.merchant)`.

  | `source` | With M | Without M |
  |---|---|---|
  | `scan` | `Sam scanned a receipt at Dishoom — pick what you had` | `Sam scanned a receipt — pick what you had` |
  | `manual` | `Sam added a bill at Dishoom — pick what you had` | `Sam added a bill — pick what you had` |

  That is `${actor} scanned a receipt at ${M} — pick what you had`, and so on. The dash is U+2014 with
  spaces. The actor is the profile's display name, or "Someone".
- **`noticeMerchant(raw)` bounds the merchant:**
  1. Not a string → null.
  2. `cleanText` (`_shared/notice-text.ts`, written with `\u` escapes): line breaks become spaces, then remove
     - unpaired surrogates;
     - U+0000–001F and U+007F–009F;
     - the bidi marks U+061C, 200E, 200F, 202A–202E, 2066–2069;
     - the zero-width space U+200B, the word joiner U+2060, the invisible operators U+2061–2064, the
       deprecated format controls U+206A–206F and the byte order mark U+FEFF;
     - the soft hyphen U+00AD, the Mongolian vowel separator U+180E, the interlinear annotation characters
       U+FFF9–FFFB and the Hangul fillers U+115F, 1160, 3164, FFA0;
     - the tag characters U+E0000–E007F, except in an emoji tag sequence (U+1F3F4, tag letters or digits,
       U+E007F: the flags of England, Scotland and Wales), which stays whole;
     - ZWNJ U+200C and ZWJ U+200D at either end, beside a space or next to another joiner. Between two
       characters they stay: they join emoji sequences and spell Persian and Indic words (the first version
       removed them; review N12).
  3. Collapse `\s+` (with the `u` flag) to one space, then trim.
  4. Empty → null.
  5. More than **40 graphemes** (`Intl.Segmenter`) → the first 39, trimmed, + `…`.

  Vectors:
  - `"Dishoom Covent Garden"` → unchanged;
  - `"  Dishoom\n\tKing's Cross "` → `Dishoom King's Cross`;
  - 60 × `a` → 39 × `a` + `…`;
  - `"‮moordish"` → `moordish`;
  - `""` → null.

### 4.3 When the apps call it

- After a **shared** bill has been saved with ≥ 1 line and ≥ 1 other member participant, the outbox
  enqueues a `notify` op **after** the bill's inserts (§7.3). So it runs once they've reached the server,
  and it survives restarts.
- 429 → retry once after `retryAfter` (capped at 120 s).
- 403, 503 `push_unconfigured` and other errors → drop silently.
- Apps never call it for personal bills.

**Opening from the alert:**
- iOS: `ClearlistApp.swift:44-45` also stores `userInfo["billID"]` under `clearlist.openBillID`. The list
  opens through the existing `clearlist.openListID` path (`ContentView.swift:33,190-192`). `ListDetailView`
  then consumes `openBillID` once that list's bills are loaded, and presents the claim screen.
- Android: `SharedListPush.of` (`core/data`) reads `billID`. Its open link carries it the same way, and
  `ListDetailScreen` opens the bill.

---

## 5. iOS client and UI

### 5.1 Files

| New file | Contents |
|---|---|
| `UtilitiesBillMath.swift` | §2: `BillMath`, `BillSnapshot` (value types for every tier), `BillDraft`, the enum wrappers, `MinorUnits.parse(_:code:locale:)` (decimal text → minor units, locale separators, half-up, 0…10⁹; also in `UtilitiesCurrency.swift`'s `MinorUnits` if that suits better) |
| `UtilitiesBillText.swift` | `BillText.units`, `lineTitle`, `summary(_:result:names:)`, `cashLine` |
| `ModelsBill.swift` | §1.5, and `Bill.snapshot()` / `Bill.apply(_ snapshot:)` |
| `ServicesBillStore.swift` | `protocol BillStore` (`bills(listID:)`, `create(draft:people:payer:mode:)`, `setClaim`, `update(bill:)`, `addParticipant`, `removeParticipant`, `addLine`, `updateLine`, `removeLine`, `close`, `reopen`, `delete`), and `LocalBillStore` over SwiftData |
| `ServicesSharedBills.swift` | §7: `@MainActor @Observable final class SharedBills: BillStore`, its outbox, cache, realtime apply and availability probe |
| `ServicesBillScanService.swift` | `BillScanService.scan(image:) async -> BillScanOutcome {draft, aiFallbackMessage?}` (§5.3) |
| `ViewsBillsListView.swift` | the bills of a list, or personal bills |
| `ViewsBillEditorView.swift` | new and edit (the scan review, manual entry, managers' edits) |
| `ViewsBillClaimView.swift` | the claim screen |
| `ViewsComponentsBillLineRow.swift` | the claimable line row |
| `ViewsBillShareAmongSheet.swift` | Share Among |
| `ViewsBillTotalsSheet.swift` | Everyone's Totals, and the image share card `BillSummaryCard` |

Edits:
- `ServicesSupabaseManager.swift`:
  - `parseBill(imageBase64:currencyHint:)` and `billResponse(status:data:)`, mirroring `parseReceipt` and
    `receiptResponse` (`:731-750`);
  - the bill REST helpers (§7.2) through `sharingRequest` (`:1323-1353`) and `columnGroups` (`:1244`);
  - `notifyBill(listID:billID:)` beside `notifyList` (`:807-811`).
- `ServicesSharedListSyncEngine.swift`: the bindings (`:329-334`), `handleRemoteChange` (`:891-931`), and the
  reconnect refresh (`onReconnected`, API_CONTRACT §4.2).
- `ServicesSharedListItemMerge.swift`: §1.7.
- `ClearlistApp.swift`: the schema, `openBillID`.
- `ViewsReceiptScannerView.swift`: §5.3.
- `ViewsListDetailView.swift`: §5.2.
- `ViewsReceiptsHistoryView.swift`: §5.2.

### 5.2 Entry points

**List More menu** (`ViewsListDetailView.swift:1059-1170`). Add a new `Section` after the "Icon & Colour …
Budget" section (`:1088-1108`):
```swift
Section {
    if !isReadOnlyShare && !list.isTemplate && billsUsable {
        Button { showBillScanner = true } label: { Label("Scan Bill", systemImage: "person.2.crop.square.stack") }
            .accessibilityIdentifier("list-scan-bill")
    }
    if billCount > 0 {
        Button { showBills = true } label: { Label("Bills (\(billCount))", systemImage: "list.bullet.rectangle") }
            .accessibilityIdentifier("list-bills")
    }
}
```
- **`billsUsable`:** true on a personal list; on a shared list, `SharedBills.shared.isAvailable == true`
  (§7.1).
- **`billCount`:**
  - shared lists: `SharedBills.shared.bills(listID).count`;
  - personal lists: `@State personalBillCount`, refreshed in `.task(id: list.id)` and in each bill sheet's
    `onDismiss`, by `modelContext.fetchCount(FetchDescriptor<Bill>(predicate: #Predicate { $0.listID == id }))`.
- Viewers see "Bills" and can claim. Only owners and editors see "Scan Bill".
- **New state:** `@State showBillScanner`, `showBills`, and `openBill: BillRef?` (`struct BillRef:
  Identifiable { id: UUID; listID: UUID?; isShared: Bool }`). Add them to `isPresentingSomething`
  (`:108-116`).
- **Sheets:** add them to `collaborationModifiers` (`:287-355`), following its type-check comment (`:285-286`):
  - `.sheet(isPresented: $showBillScanner, onDismiss: openPendingBill) { ReceiptScannerView(targetList: list, purpose: .bill, onBillSaved: { pendingBill = $0 }) }`;
  - `.sheet(isPresented: $showBills) { BillsListView(scope: .list(list)) }`;
  - `.sheet(item: $openBill) { BillClaimView(ref: $0) }`.

**Pick banner:**
- **When it shows:** on a shared list, while it has an open bill where my participant exists and my claimed
  parts on every line are 0. It sits above the items, styled like the existing banners.
  - Text: `Pick what you had at \(merchant)`; with no merchant, `Pick what you had`.
  - Button `Pick`, which opens the claim screen. A close `xmark` button with
    `.accessibilityLabel("Dismiss")` hides the banner for that bill (stored in a `Set<UUID>` in
    `UserDefaults`, key `clearlist.dismissedBillBanners`).
- **Identifier:** `bill-pick-banner`.
- It shows the newest such bill only.

**Receipts screen** (`ViewsReceiptsHistoryView.swift:66-100`):
- **Toolbar:** a new `ToolbarItem(placement: .topBarTrailing)` before "Scan Receipt" (`:81-85`):
  `Button { showBillScanner = true } label: { BarIcon("Split a Bill", systemImage: "person.2") }.accessibilityIdentifier("receipts-split-bill")`.
  Its sheet is `ReceiptScannerView(purpose: .bill, onBillSaved:)` with no list, so it creates a personal
  bill. Add the matching `#else` item too.
- **Bills row:** while any personal bills exist, the first row of `receiptList` and of the empty state is
  `NavigationLink { BillsListView(scope: .personal) } label: { Label("Bills", systemImage: "person.2") + count }`,
  with `.accessibilityIdentifier("receipts-bills")`.
  - `.personal` lists every local `Bill`, whatever its `listID`.

### 5.3 Scanning (reusing the receipt camera)

`ReceiptScannerView` (`ViewsReceiptScannerView.swift:14-47`) gains:
- `var purpose: ScanPurpose = .groceries` (`enum ScanPurpose { case groceries, bill }`);
- `var onBillSaved: ((BillRef) -> Void)? = nil`;
- `@State var billDraft: BillDraft?`.

With `.bill`, the sources, camera, half-folded layout, PDF import and Live Activity (`:39`, `:97-108`,
`:356-423`) are reused as they are, and these change:
- **Title** (`:77`): `Scan Bill`.
- **Pick source** (`:113-124`):
  - title `Add Bill`;
  - message `Photograph the bill, or upload a photo or screenshot of it.`;
  - the same three buttons;
  - a fourth, `Enter Bill Manually` (systemImage `square.and.pencil`, id `scanner-bill-manual`), which sets
    an empty draft and goes to `.review`;
  - the allowance label (`:126-132`) unchanged: bill scans count.
- **Processing** (`:194-207`):
  - with AI, `Reading your bill…` / `Finding lines, service and tip`;
  - without, `Reading bill…` / `Extracting lines and prices`.
- **No items** (`:233-262`):
  - `No Lines Found` / `We couldn't read any lines on this bill. Try a sharper photo, or enter it by hand.`;
  - the buttons `Try Another Photo` and `Enter Bill Manually`.
- **`process(_:)`** (`:277-322`): with `.bill` it calls `BillScanService.scan(image:)` in place of the
  grocery branch. It sets `claudeError` from `aiFallbackMessage` and `billDraft`, then `.review`, or
  `.noItems` when the draft has no lines.
- **`.review`:** shows `BillEditorView(mode: .new(draft, list: targetList))` in place of `ReceiptReviewView`,
  in the same NavigationStack. Saving calls `onBillSaved(ref)` and dismisses. The grocery review is
  untouched.

**`BillScanService.scan(image:)`:**
1. When `SupabaseManager.shared.isAuthenticated`:
   - encode with `receiptUploadJPEG()` (`UtilitiesExtensions.swift:141`);
   - call `parseBill(imageBase64:currencyHint: CurrencyFormat.currencyCode)`;
   - record the allowance with `ScanAllowance.shared.record(_:)`;
   - map the reply to a `BillDraft`.
2. Failures:
   - `ScanLimitError` → its description;
   - `SupabaseError` → `.errorDescription`;
   - an old-server reply → `BillScanError.unavailable`, "Bill reading isn't available yet.".
   - Each becomes `aiFallbackMessage`, then on-device OCR follows:
     - `ReceiptScannerService.parse(lines: await ReceiptScannerService.recogniseText(in:))` (`:47`, `:73`);
     - items → lines: name, quantity clamped to 1…999, `totalMinor` from `NSDecimalNumber(value: totalPrice)`
       rounded half up at the ISO exponent;
     - currency = `CurrencyFormat.currencyCode`, `currencyFromReceipt = false`;
     - merchant = `storeName` unless it's `"Unknown Store"`;
     - `receiptTotalMinor` from `total`.
3. Signed out: OCR only, with no message.
4. Never the personal Anthropic key (decision D12).

### 5.4 Editor (`BillEditorView`)

The editor has a navigation title `New Bill` / `Edit Bill`, the toolbar buttons `Cancel` and `Save Bill`
(id `bill-save`, disabled while `problems` has `.tooLarge`, or there are no lines), and a `Form` with these
sections:

| Section | Content (ids) |
|---|---|
| `Where and When` | TextField `Restaurant or shop` (`bill-merchant`); DatePicker `Date` (`bill-date`, date only, optional; "Add Date" when nil); `Currency` → the existing `CurrencyPickerView` (`ViewsCurrencyPickerView.swift:53`) (`bill-currency`). When `currencyFromReceipt == false` after a scan: footnote `Check the currency: it wasn't printed on the bill.` |
| `Lines` | One row per line: TextField `Item` (`bill-line-name-\(i)`), a quantity Stepper (`Quantity`) with TextField `Qty` (`bill-line-quantity-\(i)`, read aloud as `Quantity`), TextField `Price` (the line total, `.decimalPad`, `bill-line-total-\(i)`); swipe to delete; `Add Line` (`bill-add-line`). Totals are parsed with `MinorUnits.parse`. |
| `Extras` | `Service`, `Tip`, `Tax Added`, `Discount` amount fields (`bill-service`, `bill-tip`, `bill-tax`, `bill-discount`). Each has a menu Picker `Split` with `By What They Had` / `Equally` (`bill-split-service`, …). When a scan reported included tax, footer `VAT of \(amount) is already in the prices.` |
| Totals (no header) | `Lines Total` · `Bill Total` (`bill-total`). With `.totalMismatch`: `The receipt says \(printed). Check the lines and extras.` in orange (`bill-total-mismatch`). With `.discountExceedsItems`: `The discount can't be more than the lines.` |
| `Who Was There?` | Shared: every list member (`membersByList`, `ServicesSharedListSyncEngine.swift:74`, plus the owner), as toggles, all on by default. My row reads `You`. Personal: `You` (locked) plus guests. Then guests, each with a `Guest` badge and swipe to remove. `Add Guest` (`bill-add-guest`) opens an alert `Add Guest` with TextField `Name` and buttons `Add` / `Cancel`; names are bounded at 60. Suggestions come from guest names on this list's other bills, and on personal bills from `HouseholdMember` names. |
| `Who's Paying?` | Segmented Picker (`bill-mode`): `One Person Paid` / `Everyone Pays at the Table`. With one person paying, a Picker `Paid By` (`bill-payer`) over the participants, defaulting to me. |

- **Saving** goes through `BillStore.create` (new) or the per-field updates (edit).
- **Edit mode** is for managers only, and only while the bill is open. Removing a participant who has claims
  asks `Remove \(name)? Their claims become unclaimed.`, with the destructive button `Remove`.

### 5.5 Claim screen (`BillClaimView`)

Layout, top to bottom:
1. **Header:**
   - merchant (or `Bill`), date and mode;
   - while closed, a capsule `This bill is closed.` (`bill-closed`);
   - the **compliance label**: `Calculated from the receipt; check before paying.` (`bill-compliance`), 13 pt,
     `theme.textSecondary`, with `Image(systemName: "info.circle")`.
2. **Progress:** `ProgressView(value:)` and the text `\(claimed) of \(total) claimed`, e.g. "£84.00 of
   £118.00 claimed" through `MinorUnits.text` (`bill-progress`). Accessibility label: the same text.
3. **Claiming For** (managers only): a horizontal row of chips, one per participant (`You` first), with ids
   `bill-claiming-for-\(name)`. It's the person that taps claim for. Non-managers always claim for
   themselves and see no chips.
4. **Lines** (`BillLineRow`), in step order:
   - **Title:**
     - q > 1 with a unit price U′ (`unitPriceMinor`, else total ÷ q when exact): `\(q) × \(name) · \(U′)`,
       e.g. "3 × Peroni · £5.50";
     - q > 1 without one: `\(q) × \(name)`;
     - q = 1: `\(name)`.
   - **Trailing:** the line total.
   - **Second line:** the claimers, as `\(name) \(units)` joined by ` · `, e.g. "You 2 · Sam 1". When
     unclaimed parts > 0: `\(units) unclaimed` in orange.
   - **Unclaimed highlight**, while the bill is open: `.background(Color.orange.opacity(0.12))` with a 3 pt
     orange leading bar, and the text above, so the cue isn't colour alone.
   - **Tap:** `nextTapParts` for the claiming-for person, plus a `.selection` haptic.
   - **Long press:** a `contextMenu` with:
     - `Claim All`;
     - `Claim Part` ▸ `Half` / `A Third` / `A Quarter`;
     - `Share Among…` (managers only);
     - `Unclaim` (when the person has a claim);
     - for managers, `Edit Line` (an inline sheet with the three fields) and `Delete Line` (destructive).
   - **Read-only:** on a closed bill, or for a non-manager claiming for nobody, taps do nothing, and the row
     is `.disabled` for its actions.
   - **Identifier:** `bill-line-\(name)`.
5. **Your total card**, pinned at the bottom with `safeAreaInset`:
   - For myself: `Your total \(amount)` (`bill-your-total`). For someone a manager is claiming for:
     `\(name)'s total \(amount)`.
   - Breakdown rows, shown only when non-zero (`bill-breakdown-items`, `-service`, `-tip`, `-tax`,
     `-discount`):
     - `Items`, `Service`, `Tip`, `Tax`;
     - `Discount`, shown as `−\(amount)`.
   - **`one_paid`:**
     - when I'm not the payer: `You owe \(payer) \(amount)` (`bill-owe`). For someone else:
       `\(name) owes \(payer) \(amount)`.
     - when I'm the payer: `Everyone else owes you \(Σ others)`.
   - **`pay_at_table`:** `Put in \(cash)` (`bill-put-in`), when it differs from the amount.
   - With unclaimed > 0: `\(amount) still unclaimed`.
6. **Toolbar `Menu`**, labelled `Bill Options` (`bill-menu`):
   - `Edit Bill`, for managers on open bills;
   - `Split the Rest Evenly` (`bill-split-rest`), for managers when unclaimed > 0. It confirms with the
     alert `Split the rest evenly?` / `The unclaimed \(amount) is shared equally by everyone on the bill.` /
     `Split Evenly`.
   - `Everyone's Totals` (`bill-people`);
   - `Share Summary` (`bill-share-summary`), personal bills only, a submenu with `Share as Text` /
     `Share as Image`;
   - `Close Bill` (`bill-close`) or `Reopen Bill` (`bill-reopen`), for managers. Closing with unclaimed > 0
     asks `Close this bill?` / `\(amount) is still unclaimed. Close it anyway?` / `Close Bill`.
   - `Delete Bill` (`bill-delete`, destructive, managers). It asks `Delete this bill?`, with the message
     `It's removed for everyone on the list.` (shared) or `This can't be undone.` (personal), and the
     button `Delete Bill`.
7. **Errors**, as a bottom toast, from the outbox (§7.3):
   - `Someone already claimed the rest of \(line).`;
   - `You can't change this bill.`;
   - `This bill is closed.`.

**Share Among sheet** (`ViewsBillShareAmongSheet.swift`):
- title `Share Among`;
- a list of the participants with checkmarks (`bill-share-among-\(name)`), the claiming-for person
  preselected;
- footer `Split evenly between the people you choose.`;
- the button `Share` (`bill-share-confirm`), disabled with nobody chosen.

**Everyone's Totals sheet:**
- title `Everyone's Totals`;
- one row per participant: name, total, and under `pay_at_table`, `Put in \(cash)`;
- then `Unclaimed`;
- footer `Rounded up for cash: \(amount) over the bill.` when that applies.
- Names: a member's name is the `list_shares.display_name` if present, else the participant's `name`. Then
  `Former member` for `former`, `You` for me and for `isMe`, and the guest name with a `Guest` badge.

**Summary text** (`BillText.summary`, exact; "Share as Text" uses `ShareLink(item:)`):
```
Dishoom · 7 Nov 2026
Total £118.00 · paid by Sam

Sam £31.20
You £28.40
Jo £24.10 (put in £24.50)
Unclaimed £34.30

Calculated from the receipt; check before paying.
```
- Line 1 is `\(merchant ?? "Bill") · \(date, .abbreviated)`, without ` · date` when there's no date.
- Line 2 is `Total \(total)` + ` · paid by \(payer)` in `one_paid`.
- People are in position order. `(put in …)` appears only under `pay_at_table` with a differing cash amount.
  The `Unclaimed` row appears only when it's non-zero.

**Share as Image:** `ImageRenderer(content: BillSummaryCard(...))` at `scale = 3`. That's the same content as
the text, on `theme.surface` with a 16 pt radius and 360 pt wide. It goes to
`ShareLink(item: Image(uiImage:), preview: SharePreview("Bill summary", image: …))` under
`#if canImport(UIKit)`. Views may use `ImageRenderer`, which is SwiftUI, with no `import UIKit`
(ios/CLAUDE.md). Guest names appear only in what the user chooses to share.

### 5.6 Bills list (`BillsListView(scope: .list(ClearList) | .personal)`)

- **Title:** `Bills`.
- **Toolbar:** `Scan Bill` (`bills-scan`, camera) and `Add Bill` (`bills-add`, plus; manual), hidden for
  viewers.
- **Rows** (`bill-row-\(merchant ?? "Bill")`):
  - title: merchant, or `Bill`;
  - subtitle: the date · total · my position. My position is `You owe \(payer) \(amount)`,
    `You're owed \(amount)`, `You're even`, or `\(amount) unclaimed`, plus `Closed` when it is.
  - Swipe to delete is for managers, with the same confirm as the claim screen.
- **Empty:** `ContentUnavailableView("No Bills Yet", systemImage: "person.2", description: Text("Scan a bill to split it with the people you were with."))`.

### 5.7 Accessibility

- **A line row is one element:**
  - `.accessibilityElement(children: .combine)`.
  - Label: `\(title), \(total)`.
  - Value:
    - claiming for me: `You have \(units) of \(q)`;
    - claiming for someone else: `\(name) has \(units) of \(q)`;
    - followed by `, \(units) unclaimed` when there are unclaimed parts.
  - Hint: `Double-tap to claim one more.`
- **`accessibilityAdjustableAction`:**
  - increment = up to the next whole unit (never cycling);
  - decrement = down to the previous whole unit, or 0;
  - VoiceOver announces the new value.
- **Named actions** (`.accessibilityAction(named:)`), the same as the context menu:
  - `Claim One More`;
  - `Claim All`;
  - `Unclaim`;
  - `Share Among…` (managers).
- **Charts and colour:** the unclaimed state is in the value text as well as the colour. The progress
  view's label is the progress text.
- **Dynamic Type:** every text uses `.font(.app(...))`, and the total card wraps. iOS UI tests run the
  claim screen at the largest accessibility size once (§8.2).

### 5.8 Strings and identifiers (iOS first; Android copies them verbatim)

Android module abbreviations: **b** = `feature/bills`, **ld** = `feature/listdetail`, **r** =
`feature/receipts`, **a** = `feature/analytics`.

| iOS text | Android name (module) |
|---|---|
| `Scan Bill` | `menu_scan_bill` (ld), `bills_scan` (b) |
| `Bills (%d)` → `Bills (%1$d)` | `menu_bills` (ld) |
| `Split a Bill` | `receipts_split_bill` (a) |
| `Bills` | `receipts_bills` (a), `bills_title` (b) |
| `Pick what you had at %@` / `Pick what you had` / `Pick` / `Dismiss` | `bill_pick_banner_at` / `bill_pick_banner` / `bill_pick` / `bill_pick_dismiss` (ld) |
| `Scan Bill` (title), `Add Bill`, `Photograph the bill, or upload a photo or screenshot of it.`, `Enter Bill Manually` | `scanner_bill_title`, `scanner_add_bill`, `scanner_add_bill_message`, `scanner_enter_bill_manually` (r) |
| `Reading your bill…`, `Finding lines, service and tip`, `Reading bill…`, `Extracting lines and prices` | `scanner_reading_bill`, `scanner_finding_lines`, `scanner_reading_bill_ocr`, `scanner_extracting_lines` (r) |
| `No Lines Found`, `We couldn't read any lines on this bill. Try a sharper photo, or enter it by hand.` | `scanner_no_lines`, `scanner_no_lines_message` (r) |
| `New Bill`, `Edit Bill`, `Save Bill`, `Where and When`, `Restaurant or shop`, `Date`, `Currency`, `Check the currency: it wasn't printed on the bill.` | `bill_new`, `bill_edit`, `bill_save`, `bill_section_where`, `bill_merchant_placeholder`, `bill_date`, `bill_currency`, `bill_currency_guessed` (b) |
| `Lines`, `Add Line`, `Item`, `Qty`, `Quantity` (the stepper's and the field's spoken name), `Price` | `bill_section_lines`, `bill_add_line`, `bill_line_name`, `bill_line_quantity`, `bill_line_quantity_label`, `bill_line_total` (b) |
| `Extras`, `Service`, `Tip`, `Tax Added`, `Discount`, `Split`, `By What They Had`, `Equally`, `VAT of %@ is already in the prices.` | `bill_section_extras`, `bill_service`, `bill_tip`, `bill_tax_added`, `bill_discount`, `bill_split`, `bill_split_pro_rata`, `bill_split_equal`, `bill_tax_included` (b) |
| `Lines Total`, `Bill Total`, `The receipt says %@. Check the lines and extras.`, `The discount can't be more than the lines.` | `bill_lines_total`, `bill_total`, `bill_total_mismatch`, `bill_discount_too_big` (b) |
| `Who Was There?`, `You`, `Add Guest`, `Name`, `Add`, `Guest`, `Former member`, `Remove %@? Their claims become unclaimed.`, `Remove` | `bill_section_people`, `bill_you`, `bill_add_guest`, `bill_guest_name`, `bill_guest_add`, `bill_guest`, `bill_former_member`, `bill_remove_person`, `bill_remove` (b) |
| `Who's Paying?`, `One Person Paid`, `Everyone Pays at the Table`, `Paid By` | `bill_section_paying`, `bill_mode_one_paid`, `bill_mode_pay_at_table`, `bill_paid_by` (b) |
| `Calculated from the receipt; check before paying.` | `bill_compliance` (b) |
| `%@ of %@ claimed` → `%1$s of %2$s claimed` | `bill_progress` (b) |
| `Claiming For`, `This bill is closed.`, `Bill` | `bill_claiming_for`, `bill_closed_banner`, `bill_untitled` (b) |
| `%d × %@ · %@`, `%d × %@`, `%@ unclaimed` | `bill_line_title`, `bill_line_title_no_price`, `bill_line_unclaimed` (b) |
| `Claim All`, `Claim Part`, `Half`, `A Third`, `A Quarter`, `Share Among…`, `Unclaim`, `Edit Line`, `Delete Line`, `Claim One More` | `bill_claim_all`, `bill_claim_part`, `bill_part_half`, `bill_part_third`, `bill_part_quarter`, `bill_share_among`, `bill_unclaim`, `bill_edit_line`, `bill_delete_line`, `bill_claim_one_more` (b) |
| `Double-tap to claim one more.` | `bill_line_hint` = `claim one more` (what follows TalkBack's own "Double-tap to", as `event_card_hint` = `show the event details`, `EventSourcesTest.kt:47-48`) |
| `You have %@ of %d`, `%@ has %@ of %d` | `bill_line_mine`, `bill_line_theirs` (b) |
| `Your total %@`, `%@'s total %@`, `Items`, `Tax` | `bill_your_total`, `bill_their_total`, `bill_items`, `bill_breakdown_tax` (b) |
| `You owe %@ %@`, `%@ owes %@ %@`, `Everyone else owes you %@`, `Put in %@`, `%@ still unclaimed` | `bill_you_owe`, `bill_owes`, `bill_owed_to_you`, `bill_put_in`, `bill_still_unclaimed` (b) |
| `Bill Options`, `Split the Rest Evenly`, `Everyone's Totals`, `Share Summary`, `Share as Text`, `Share as Image`, `Close Bill`, `Reopen Bill`, `Delete Bill` | `bill_options`, `bill_split_rest`, `bill_everyone`, `bill_share_summary`, `bill_share_text`, `bill_share_image`, `bill_close`, `bill_reopen`, `bill_delete` (b) |
| `Split the rest evenly?`, `The unclaimed %@ is shared equally by everyone on the bill.`, `Split Evenly`, `Close this bill?`, `%@ is still unclaimed. Close it anyway?`, `Delete this bill?`, `It's removed for everyone on the list.`, `This can't be undone.` | `bill_split_rest_title`, `bill_split_rest_message`, `bill_split_evenly`, `bill_close_title`, `bill_close_message`, `bill_delete_title`, `bill_delete_shared`, `bill_delete_personal` (b) |
| `Someone already claimed the rest of %@.`, `You can't change this bill.` | `bill_error_claimed`, `bill_error_forbidden` (b) |
| `%@ was removed from the bill.` (`This line` when the line can't be named; M7 review N1, `ServicesBillStore.swift:57`, `ServicesSharedBills.swift:1256`) | Kotlin text `BillStoreError.LineRemoved` (core/data), as the other outbox refusals (`Unclaim some of %@ first.` is `BillStoreError.UnclaimFirst`), pinned by `IosBillSourcesTest` |
| `Share Among`, `Split evenly between the people you choose.`, `Share` | `bill_share_among_title`, `bill_share_among_footer`, `bill_share_confirm` (b) |
| `Rounded up for cash: %@ over the bill.`, `Unclaimed` | `bill_cash_over`, `bill_unclaimed` (b) |
| `You owe %@ %@` (list row), `You're owed %@`, `You're even`, `Closed`, `No Bills Yet`, `Scan a bill to split it with the people you were with.`, `Add Bill` | `bills_row_owe`, `bills_row_owed`, `bills_row_even`, `bills_row_closed`, `bills_empty_title`, `bills_empty_message`, `bills_add` (b) |
| `Total %@`, `Total %@ · paid by %@`, `(put in %@)`, `Bill summary` | `bill_summary_total`, `bill_summary_total_paid_by`, `bill_summary_put_in`, `bill_summary_preview` (b) |

These are Kotlin error texts, as the existing scan errors are (`ScanAllowance.kt:84`), pinned by
`IosReceiptSourcesTest`: `Bill reading isn't available yet.` (core/data).

**Identifiers** (Android testTags are identical):
- `list-scan-bill`, `list-bills`, `bill-pick-banner`;
- `receipts-split-bill`, `receipts-bills`;
- `scanner-bill-manual`;
- `bills-scan`, `bills-add`, `bill-row-<merchant>`;
- `bill-merchant`, `bill-date`, `bill-currency`;
- `bill-line-name-<i>`, `bill-line-quantity-<i>`, `bill-line-total-<i>`, `bill-add-line`;
- `bill-service`, `bill-tip`, `bill-tax`, `bill-discount`, `bill-split-<extra>`;
- `bill-total`, `bill-total-mismatch`;
- `bill-add-guest`, `bill-mode`, `bill-payer`, `bill-save`;
- `bill-compliance`, `bill-progress`, `bill-claiming-for-<name>`, `bill-line-<name>`;
- `bill-your-total`, `bill-breakdown-<component>`, `bill-owe`, `bill-put-in`, `bill-closed`;
- `bill-menu`, `bill-split-rest`, `bill-people`, `bill-share-summary`, `bill-close`, `bill-reopen`,
  `bill-delete`;
- `bill-share-among-<name>`, `bill-share-confirm`.

---

## 6. Android port

| iOS | Android |
|---|---|
| `BillMath`, `BillSnapshot`, `BillDraft`, enums (`UtilitiesBillMath.swift`) | `core/features-logic` `BillMath.kt`, `Bills.kt`. `Long` money, `MessageDigest.getInstance("SHA-256")`, `java.lang.Long.compareUnsigned`. Explicit API. No regex. |
| `BillText` | `core/features-logic` `BillText.kt` (fraction glyphs; the decimal fallback through `CurrencyFormat`'s locale formatter, pinned on ART) |
| `MinorUnits.parse` | `core/common` `MinorUnits.kt` (M1 adds the file): `parse(text, code, locale): Long?` with BigDecimal, HALF_UP |
| `ServerBounds` bill constants | `core/common` `ServerBounds.kt` |
| SwiftData models, `LocalBillStore` | `core/database` entities, `BillDao`, `RoomBillStore`, `MIGRATION_5_6` (§1.6); `core/data` `interface BillStore` |
| `SharedBills` | `core/data` `SharedBills.kt` (pure JVM): `bills: StateFlow<Map<UUID, List<BillSnapshot>>>`, `isAvailable: StateFlow<Boolean?>`; the outbox `BillOutbox(file: File)`, JSON identical to iOS; the cache `BillCache(dir)`; `apply(change: RealtimePostgresChange, listId)` |
| REST helpers | `core/network` `BillRows.kt` (`@Serializable` rows, snake_case names) and `SupabaseRest` bill methods next to `upsertListItemRows` (`SupabaseRest.kt:87-95`), with `SupabaseRows.columnGroups` (M1) |
| `parseBill`, `billResponse` | `core/network` `SupabaseRpc.parseBill(imageBase64, currencyHint): BillResponse`, with `receiptResponse`'s status mapping (`SupabaseRpc.kt:219-234`); `BillResponse(bill: SupabaseBill, balance: ScanBalance?)` in `ScanAllowance.kt` |
| `notifyBill` | `SupabaseRpc.notifyBill(listId, billId): HttpResponse` (20 s, as `notifyList` at `:121-134`). `ListAlertKind` isn't changed. |
| Realtime bindings, dispatch | `core/network` `RealtimeClient.kt` `CoopChannel` (`:466-504`) gains the 5 bindings when `billsAvailable`; `SharedListSyncEngine.handleRemoteChange` (`core/data/…/SharedListSyncEngine.kt:977-1010`) forwards `bills`, `bill_lines`, `bill_participants`, `bill_claims` and `bill_settlements` to `SharedBills.apply` |
| `BillScanService` | `core/data` `BillScanner` (`ClaudeReceiptService` pattern, `ReceiptScanning.kt:125-246`): AI through `rpc.parseBill`, OCR fallback through `ReceiptParser.parse` (`ReceiptParser.kt:39`) and the injected `ReceiptTextRecognizer` |
| `ReceiptScannerView(purpose: .bill)` | `feature/receipts` `ReceiptScanner(…, purpose: ScanPurpose = GROCERIES, onBillDraft: ((BillDraft) -> Unit)? = null)` (`ReceiptScannerScreen.kt:110-132`); the `PickSource` (`:288-320`) and phase text switch on purpose; `ReceiptScannerViewModel.read()` (`:106-126`) branches to `BillScanner` |
| Bills list, editor, claim, Share Among, totals | New module **`:feature:bills`** (`clearlist.android.library` + compose + hilt; depends on `:core:designsystem`, `:core:features-logic`, `:core:data`, `:feature:receipts`, the way `:feature:listdetail` depends on `:feature:receipts`, `feature/listdetail/build.gradle.kts:29`). Add it to `settings.gradle.kts:50-88`. Screens: `BillsListScreen`, `BillEditorScreen`, `BillClaimScreen`, `ShareAmongSheet`, `BillTotalsSheet`. View models: `BillClaimViewModel` (`StateFlow` of `BillSnapshot` + `Result`), `BillEditorViewModel`. |
| More menu entries | `ListDetailScreen.kt` `MoreMenu` (`:867-1046`): after "Set / Edit Budget" (`:950-953`), `MenuEntry(menu_scan_bill)` when `content.offersScanBill`, and `MenuEntry(menu_bills)` when `billCount > 0`. `ListDetailContent` gains `offersScanBill = !isReadOnly && !list.isTemplate && billsUsable`, next to `offersScanReceipt` (`ListDetailContent.kt:133`). `MenuEntry` has no testTag field (`Menus.kt:40-56`): add `testTag: String? = null`, applied to the `DropdownMenuItem`. |
| List sheets, banner | `ListDetailScreen`'s slots (`:249-251` pattern) gain `billsSheet` and `billSheet(ref)`, with `rememberSaveable` state as `scanningReceiptFor` (`:277-292`); `BillPickBanner` above the items |
| Receipts toolbar and row | `feature/analytics` `ReceiptsScreen` (`ReceiptsScreen.kt:69-126`) gains `onSplitBill: (() -> Unit)?` (a `BarButton("person.2", R.string.receipts_split_bill)` with `testTag("receipts-split-bill")`) and `onOpenBills: (() -> Unit)?` (the first row); wired in `ClearlistShell.kt:215-240` |
| Push open | `core/data` `SharedListPush.of` and `openLink` carry `billID`; `ClearlistMessagingService.kt:37-40` is unchanged |
| Share as text / image | Text: `ACTION_SEND` as `ReceiptDetailScreen.kt:93-96`. Image: draw `BillSummaryCard` with `android.graphics.Canvas` (title, rows, footer, theme colours) into a 1080 px wide bitmap, write the PNG to `cacheDir/exports/bill-<id>.png`, and share through the existing provider (`${packageName}.exports`, `ExportFiles.kt:77-113`; `export_paths.xml` already allows `exports/`) |
| DI | `app/di/BillsModule.kt`: `@Singleton SharedBills` (`@ApplicationScope`, `filesDir/bill-outbox.json`, `cacheDir/bills`, `Clock`), `BillScanner`, `BillStore` → `RoomBillStore` (as `ReceiptScanModule.kt:34-87`) |

Rules:
- Comments cite the iOS `file:line` they port. `strings.xml` comments cite the Swift lines
  (StringResourcesTest, `app/src/test/…/StringResourcesTest.kt:26-35`).
- **Accessibility:** a line row has `Modifier.semantics(mergeDescendants = true)` with:
  - `contentDescription` = the iOS label;
  - `stateDescription` = the iOS value;
  - `onClick(label = "claim one more")`;
  - `customActions` = Claim All, Unclaim and Share Among…;
  - `progressBarRangeInfo` on the progress bar.

  TalkBack's adjust gesture maps to custom actions `Claim One More` / `Unclaim`.
- **Screenshots** (Roborazzi), new and deliberate:
  - claim screen, open and closed;
  - editor;
  - bills list;
  - the claim screen at font scale 2.0;
  - RTL for the claim screen.

  **The RTL screenshots are new and must pass.** The 5 known baseline failures are only the existing ones.
- **Gradle:** `:feature:bills` is new. Add it to `app/build.gradle.kts:201-221` and to
  `:feature:listdetail`'s dependencies.

---

## 7. Sync of shared-list bills

### 7.1 Availability, pull and cache

- **Availability probe.** Once per signed-in session,
  `GET /rest/v1/bills?select=id&id=eq.00000000-0000-0000-0000-000000000000`: one primary-key lookup that finds
  nothing. (It was `select=id&limit=1`, which for someone who sees no bill walks the whole table through the
  member-read policy's helpers, row by row, into the statement timeout; M7 backend review S2.
  `bills-rls.test.mjs` checks the plan.)
  - 200 (`[]`) → available;
  - 404 with `PGRST205`, or 400 `42P01` → unavailable;
  - other errors → unknown, retried at the next reconnect.

  Bill bindings are joined, and "Scan Bill" is offered on shared lists, only when the bills are available.
  So a new build against a server without the migration keeps its list channel healthy. (Subscribing to an
  unpublished table can make Realtime reject the join.)
- **Pull** `refresh(listID)` runs:
  - when the list's channel joins, after `reconcile` (`ServicesSharedListSyncEngine.swift:339-344`);
  - on every reconnect;
  - when a bill screen opens;
  - after any dropped outbox op.

  It makes five parallel GETs, each paged with `order=id.asc&limit=1000&id=gt.<last>`:
  - `bills?list_id=eq.L&deleted_at=is.null`;
  - `bill_lines?list_id=eq.L&deleted_at=is.null`;
  - `bill_participants?list_id=eq.L&deleted_at=is.null`;
  - `bill_claims?list_id=eq.L&parts=gt.0`;
  - `bill_settlements?list_id=eq.L&deleted_at=is.null`.

  The result is a **full replacement** of that list's snapshot. **The pending outbox ops are then
  re-applied on top**, so a refresh never undoes a claim still waiting to upload.
- **Cache.**
  - Path: `Library/Caches/bills/<listID>.json` on iOS, `cacheDir/bills/<listID>.json` on Android.
  - Format: `{"v":1,"scope":"<user id>","fetchedAt":<epoch s>,"rows":{"bills":[…],"bill_lines":[…],…}}`, the
    raw server rows.
  - It's read when a screen opens with no snapshot in memory, so you can look at a bill offline.
  - It's deleted, with the outbox, on sign-out or an account switch (the `SharedListSyncEngine` account
    lifecycle, SYNC_SPEC §2.12), because these are other people's financial details.

### 7.2 Wire rows (REST)

- **Every write asks for its stored row back** (`return=representation`; the M7 iOS client review's S2, fixed
  in iOS 97e26e6e: `send`, `ServicesSharedBills.swift:1067-1105`). The device keeps the server's stamp
  (`updated_at`) of what it wrote, which the echo rule (§7.4) orders later rows by. Each table's guard stamps
  `updated_at` with `clock_timestamp()` under the row lock, so one row's stamps follow commit order
  (`20261107160000_bills.sql:243-248`). An insert's reply carries the rows it stored; rows it ignored as
  duplicates aren't returned, and the device keeps them as it sent them.
- **Insert bill:** `POST /rest/v1/bills`, `Prefer: resolution=ignore-duplicates,return=representation`.
  - Body:
    `{id, list_id, source, mode, currency, service_minor, service_split, tip_minor, tip_split, tax_minor,
    tax_split, discount_minor, discount_split, status}`, plus `merchant`, `bill_date` (`"yyyy-MM-dd"`) and
    `receipt_total_minor` **only when set**.
  - It's idempotent and never overwrites. A retried insert after a lost reply does nothing.
- **Insert participants and lines:** `POST` arrays, `Prefer: resolution=ignore-duplicates,return=representation`,
  split by `columnGroups` (M1 §0); every group's returned rows are kept.
  - Members: `{id, bill_id, user_id, position}`. Guests: `{id, bill_id, name, position}`.
  - Lines: `{id, bill_id, name, quantity, total_minor, position}` + `unit_price_minor` when set.
  - `list_id` and `kind` are never sent, and neither is a member's `name`.
- **Payer:** `PATCH /rest/v1/bills?id=eq.B` `{payer_participant_id}`, after the participants. The server
  refuses a payer at insert (§1.3).
- **Edits:** `PATCH /rest/v1/<table>?id=eq.X`, `Prefer: return=representation`.
  - Only the changed fields are sent. Clearing a field sends an explicit `null` (merchant, bill_date,
    receipt_total_minor, payer_participant_id, unit_price_minor).
  - Soft delete sends `{"deleted_at":"<whole-second UTC Z>"}` (a tombstone).
  - An empty array reply means RLS refused the row, and is handled like a 403.
- **Claim:** `POST /rest/v1/bill_claims?on_conflict=line_id,participant_id`,
  `Prefer: resolution=merge-duplicates,return=representation`, body `{line_id, participant_id, parts}`.
  - **The upsert key is (`line_id`, `participant_id`)**, and the value is absolute: last writer wins for
    that one row.
  - Each claimer writes only their own row, so concurrent claimers never conflict. Only a manager and the
    claimer can write the same row.
- **Never sent:** `created_by`, `created_at`, `updated_at`, `last_modified_by`, `closed_at`, `closed_by`,
  `notified_at`, `kind`, the children's `list_id`, and `bill_id` on claims.
- **Close and reopen:** `PATCH {status:"closed"}` / `{status:"open"}`, each alone (the barrier rule, §7.3).
- **Settlement:** `POST /rest/v1/bill_settlements`, `Prefer: resolution=ignore-duplicates,return=representation`.

Field-level PATCHes mean two managers editing different fields don't clobber each other. Same-field edits
are last writer wins, like list metadata (SYNC_SPEC §5).

### 7.3 Outbox (offline)

- **Storage:** `Application Support/bill-outbox.json` (iOS), `filesDir/bill-outbox.json` (Android), as
  `{"v":1,"scope":"<user id>","ops":[{"id","kind","table","rowID","listID","billID","body"}]}`. Kinds:
  - `insert`;
  - `insertMany`;
  - `patch`;
  - `claim`;
  - `notify`.

  The file is written atomically after each change.
- **Optimistic:** every action changes the in-memory snapshot at once, then enqueues its op.
- **Coalescing:**
  - A `patch` merges into an earlier, unsent `patch` or `insert` of the same row (later keys win).
  - **The barrier rule** (M7 iOS client review S1; `isBarrier`, `ServicesSharedBills.swift:897-905`): a
    `patch` whose body has `status` or `deleted_at` (close, reopen, a delete, a restore) never merges into an
    earlier op, and nothing merges into it. `bills_guard` lets a closed bill change only in a write that
    reopens it, and the write that deletes a closed bill may change nothing else
    (`20261107160000_bills.sql:283-295`): coalesced, an offline Reopen → Edit → Close became one PATCH the
    guard refused, and the edit was lost.
  - A `claim` replaces an earlier, unsent `claim` for the same (line, participant) **in that op's
    position**, so ordering after its line and participant inserts is kept. Rapid taps send one request.
- **Sending:** FIFO, one at a time, while signed in and online.

  | Reply | Action |
  |---|---|
  | 2xx | remove the op; the returned rows go in by the echo rule (§7.4), and the op for what wasn't returned |
  | network error, timeout, 5xx, 429 | stop and back off (1, 2, 4, 8, 16, 30 s, then 30 s); also retry on reconnect and foreground |
  | 401 | refresh the session once, then as a network error |
  | 400 / 403 / 404 / 409, including `23514`, `42501`, `23505`, or an empty PATCH | **drop** the op, `refresh(listID)`, show the error |

  The error messages (iOS `refuse`, `ServicesSharedBills.swift:1219-1267`), told apart by PostgREST's `code`
  and the guard's `message`, with the line named as the user last saw it, before the pull:
  - `23514` on a claim with "The line was removed" (`20261107160000_bills.sql:536`), or whose line the
    pulled bill no longer has → `\(line) was removed from the bill.` (`This line` when it can't be named);
  - `23514` on a claim with "Someone already claimed the rest of this line" (`:542`), or without a message →
    `Someone already claimed the rest of \(line).`;
  - `23514` on a line edit with "More of this line is claimed than its quantity" (`:370`) →
    `Unclaim some of \(line) first.`;
  - a closed bill → `This bill is closed.`;
  - otherwise → `You can't change this bill.`.

  Nothing is shown when the account changed while the refusal's pull ran, and the flush stops (M7 review N5).
- **Participant 409 (`23505`, the same member added twice from two devices):**
  1. refetch the participants;
  2. remap the local id to the server's id for that `user_id`, in the snapshot and in later `claim` ops;
  3. a removed server place comes back with `PATCH {"deleted_at": null}` (a barrier);
  4. continue. **The pull comes after the re-join:** once the restore is accepted, the list is pulled, because
     `bill_participants_guard` trimmed the returning place's claims to what's left in that statement and
     those rows weren't returned. A remap that restored nothing pulls at once.
- **Leaving a list, or being removed from it:** `forget(listIDs:)` drops its bills, cache file and outbox
  ops; a send or pull under way for it brings nothing back (M7 review N8, `ServicesSharedBills.swift:1575-1591`).
  An account transition also forgets `clearlist.openBillID` (`ServicesSupabaseManager.swift:750-755`).
- **`notify` ops** run after everything queued before them, and follow §4.3.
- Personal bills don't use the outbox: SwiftData and Room write at once, and CloudKit syncs iOS devices.

### 7.4 Realtime

- **Bindings:** the list's channel (`realtime:coop:<id>`) gains, when `isAvailable`:
  ```json
  {"event":"*","schema":"public","table":"bills","filter":"list_id=eq.<id>"},
  {"event":"*","schema":"public","table":"bill_lines","filter":"list_id=eq.<id>"},
  {"event":"*","schema":"public","table":"bill_participants","filter":"list_id=eq.<id>"},
  {"event":"*","schema":"public","table":"bill_claims","filter":"list_id=eq.<id>"},
  {"event":"*","schema":"public","table":"bill_settlements","filter":"list_id=eq.<id>"}
  ```
  Realtime filters delivery by RLS with the joined JWT, so a viewer sees bills and a stranger sees nothing.
- **Apply:** decode the row and put it into the list's server rows by key: `id`, or (`line_id`,
  `participant_id`) for claims, by the echo rule. A row with `deleted_at` (or a claim with `parts = 0`) hides
  the entity, and is held so its stamp keeps ordering later rows. A key-only DELETE removes the row.
- **Echo rule** (M7 iOS client review S2; `BillWire.order`, `ServicesSharedBills.swift:219-253`; SYNC_SPEC
  §12.6): every row from the server (realtime, a pull's replay, a write's returned row) is judged by its
  `updated_at` against the row held from the server, whoever wrote it. Nothing held, or a later stamp:
  applied. An earlier stamp: ignored. The same stamp and values: nothing. The same stamp with other values,
  or a stamp missing on either side: applied, and the list pulled (once). Stamps compare as integer
  microseconds (`T` or a space, 1–6 fractional digits, `Z` or ±HH, ±HHMM, ±HH:MM). The unsent ops stay on
  top. This replaced "ignore a row this account last modified that the snapshot has", which hid the server's
  own corrections (a returning place's trimmed claims) and let a late, older event overwrite a newer write.
- **Pulls:** a pull replaces the list's rows, then replays over them, by the echo rule, what arrived while it
  ran: realtime rows, DELETEs, and accepted writes' rows. Opening a shared list pulls its bills once: the
  engine's channel catch-up and the screen's `open(listID:)` share a pull mark, and whichever starts second
  skips (M7 review N9, `ServicesSharedBills.swift:1338-1366`).
- **Live claims:** a claim from Sam arrives as one `bill_claims` UPDATE. The claim screen observes the
  snapshot, so Sam's chip and the totals move without a refresh.
- A bill arriving that matches the pick-banner rule (§5.2) shows the banner.
- **Errors in apply** (undecodable rows) are skipped and logged by table only. They're healed by the next
  refresh.

### 7.5 Conflict rules (summary)

| Conflict | Rule |
|---|---|
| Two people claim different lines, or the same line | different rows: no conflict |
| Two people take the last unit | the server's line lock queues them; the second gets `23514`, drops its op and refreshes |
| A manager and the claimer set the same claim | last writer wins, per row |
| Two managers edit one bill | field-level PATCH; per-field last writer wins |
| An edit arrives after close | refused (`23514` or RLS); the op is dropped; the banner shows "This bill is closed." |
| A line's quantity is cut below its claims | refused by `bill_lines_guard`; the editor prevents it first ("Unclaim first") |
| A participant is removed while others claim for them | their claims are ignored by the maths (unclaimed), and later claim ops for them fail RLS and are dropped |
| Offline claim, then someone took it | dropped at replay with the message above |

---

## 8. Tests

### 8.1 Backend (`supabase/tests`; PGlite and stubbed fetch)

**`bills.test.mjs`** (uses `sharedList()`, `scan-fixture.mjs:66-97`):
1. `non-members can't read bills; viewers read and claim but can't create`
2. `only the claimer or a bill manager writes a claim; guests are claimed by managers`
3. `members join a bill themselves; managers add members and guests; member names come from profiles`
4. `a line can't be over-claimed, and its quantity can't drop below its claims`
   - PGlite has one connection, so it proves the check and that the trigger locks the line:
     `pg_get_functiondef` contains `FOR UPDATE`.
5. `closed bills refuse edits and claims until reopened; closing stamps who and when`
6. `server-owned columns can't be forged: created_by, notified_at, list_id, kind, member names`
7. `the payer must be on the bill and can't be removed while paying; the payer manages the bill`
8. `settlements: parties or the owner record them; parties must be on the list; only settled_at and deleted_at change`
9. `deleted lists hide their bills; leaving a list ends access but keeps the place`
10. `every bill policy goes through clearlist_bill_list_role and clients can't probe it`
    - The policy text is read from `pg_policies`.
    - Both of these are refused for `authenticated`: `clearlist_bill_list_role` and
      `clearlist_bill_manager`.
11. `bills are too large past 1,000,000,000 or 300 lines or 50 people`

**`bill-notify.test.mjs`:**
1. `a bill is announced once, by its creator, to its other member participants`
2. `guests, former members, muted lists and inactive accounts hear nothing; one bill a minute per person and list`
3. `nothing is marked while nobody else is on the bill`
4. `wording: scanned or added, with or without a merchant; merchants are bounded` (§4.2 vectors)
5. `list-notify bill: billId is required, the bill must be the list's, and APNs and FCM payloads carry billID`
6. `other kinds' push payloads are unchanged`: snapshot the APNs payload object and FCM body for `collected`.

**`bill-parse.test.mjs`:** the §3.4 vectors, plus `the bill schema is closed and uses only supported keywords`
(the `walk` from `receipt-handler.test.mjs:142-151`).

**`receipt-handler.test.mjs`** (extended):
- `grocery requests and replies are byte-for-byte unchanged without a mode` (§3.2 snapshots)
- `unknown or null modes are refused before any reservation`
- `bill mode: one reservation, the bill prompt and schema, the reply in minor units`
- `bill mode: every failure gives the scan back` (each row of the §3.4 table)

**`scan-allowance.test.mjs`:** `bill scans and grocery scans share the month's four`. Run the real handler
against the SQL store (as `:160`): 2 grocery and 2 bill successes, then a 5th bill scan gets 402, and a failed
bill scan refunds.

**Account deletion:**
- `account-deletion.test.mjs`: the store order is now `signOut, removeStorage, handOverSharedItems,
  releaseBills, deleteUser`. `delete-account store: the ledger calls…` covers `releaseBills`'s rpc and error.
- `full-schema.test.mjs` lifecycle test (`:335-398`) gains:
  `deleting an account leaves former places on others' bills, keeps every split, and takes the bills of their own lists`.
  - Both the RPC path and the FK-only path are covered.
  - `clearlist_release_bills` is refused for clients and without a pending deletion.

**Other updates:**
- `full-schema.test.mjs:578-646`: insert, read and claim through each new table as owner, editor and
  viewer; service-role calls of both new RPCs.
- The rollout-order test needs the ROLLOUT entry.
- `bootstrap.test.mjs:35`: the publication count goes from 4 to **9** (add a comment naming the five
  tables).

### 8.2 iOS (Swift Testing, `@MainActor @Suite`)

`ClearlistTests/BillMathTests.swift`:
- `sharedVectorsSplitExactly` (`BillVectors.json`)
- `tieRanksMatchSHA256`
- `everyBucketSumsToTheBillTotal`
- `noNegativesWithoutAnEqualDiscount`
- `inputOrderNeverChangesTheResult`
- `eachStepIsWithinOneMinorUnitOfExact`
- `equalSplitsStayWithinOnePenny`
- `extraPenniesSpreadAcrossBills`
- `splitIsIdempotent`
- `problemsAreReportedInOrder`
- `tapCyclesThroughUnits` (§2.5)
- `claimPartShareAmongAndSplitTheRest`
- `cashSuggestionsRoundUpPerCurrency`
- `unitsShowAsFractions` (§2.6)
- `minorUnitsParseLocaleInput` (en_GB "12.50" → 1250; de_DE "12,50" → 1250; JPY "1,500" → 1500; "abc" → nil)

`ClearlistTests/BillModelTests.swift`:
- `personalBillsRoundTripThroughSnapshots`
- `unknownStoredValuesDecodeSafely` (status `"settled"` → closed/read-only)
- `duplicateClaimsKeepTheNewest`
- `orphanedClaimsAreIgnored`
- `deletingAListKeepsItsBills`

`ClearlistTests/SharedBillsTests.swift` (stub transport, temporary dirs):
- `insertsSendOnlySetColumnsAndNeverServerOwnedOnes`
- `editsPatchChangedFieldsAndClearWithNull`
- `claimsUpsertOnLineAndParticipant`
- `outboxCoalescesAndKeepsOrder`
- `refreshReappliesPendingOps`
- `aRefusedClaimIsDroppedRefreshedAndExplained`
- `aDuplicateMemberIsRemapped`
- `realtimeRowsApplyPerTableAndEchoesAreIgnored`
- `bindingsWaitForAvailability`
- `notifyRunsAfterTheInsertsAndRetriesOnce`
- `signOutClearsCacheAndOutbox`
- `offlineCacheRoundTrips`

`ClearlistTests/BillScanTests.swift`:
- `billRepliesDecodeToDrafts`
- `scanLimitAndRateLimitMapAsForReceipts`
- `anOldServerReplyFallsBackToOCR`
- `ocrLinesBecomeDraftLinesInMinorUnits`
- `requestsCarryTheModeAndCurrencyHint`

UI tests (`ClearlistUITests/BillsUITests.swift`, run signed out so they're deterministic, as personal bills):
- `testManualBillSplitsBetweenYouAndAGuest`:
  1. Analytics ▸ Receipts ▸ `receipts-split-bill` ▸ `scanner-bill-manual`.
  2. Add lines "Pasta" 12.00 and "Wine" q2 30.00; `bill-add-guest` "Sam"; `bill-save`.
  3. Tap `bill-line-Pasta` once.
  4. Assert `bill-your-total` reads "Your total £12.00", and that `bill-compliance` exists.
  5. Choose Claiming For `Sam`, then long-press Wine ▸ Claim All. `bill-progress` reads "£42.00 of £42.00
     claimed".
- `testClaimScreenAtLargestTextSize` (`-UIPreferredContentSizeCategoryName UICTContentSizeCategoryAccessibilityXXXL`):
  the total card and the first row are hittable.
- These bring the gate's UI tests up by 2.

### 8.3 Android (names follow iOS)

- **`core/features-logic` `BillMathTest`.** It also runs on ART through `:compat:device`, which proves
  `MessageDigest`, the unsigned compare and Long arithmetic there. Every §8.2 BillMathTests name, as a
  sentence: `shared vectors split exactly`, `tie ranks match SHA-256`, `every bucket sums to the bill total`, …
- **`core/common` `MinorUnitsTest`:** `minor units parse locale input` (pinned on ART).
- **`core/database`:**
  - `ClearlistMigrationsTest`: `a version 5 database migrates to version 6 with empty bill tables`;
  - `BillDaoTest`: `personal bills round trip`, `claims are keyed by line and participant`.
- **`core/data`:**
  - `SharedBillsTest` (fake `HttpTransport`, fake realtime, virtual time): each `SharedBillsTests` name;
  - `BillScannerTest`: each `BillScanTests` name;
  - `SharedListPushTest`: `bill alerts open the bill`.
- **`core/network`:**
  - `BillRowsTest`: `rows encode as the contract says` (golden JSON from API_CONTRACT §5.17);
  - `RealtimeClientTest`: `bill bindings join only when bills are available`.
- **`feature/bills`:**
  - `BillClaimViewModelTest`: tap, claim part, Share Among (managers only), Split the Rest Evenly,
    read-only when closed;
  - `BillEditorViewModelTest`: validation and the save order;
  - `BillSourcesTest` (in the style of `EventSourcesTest.kt`): the §5.8 strings and every identifier against
    `ViewsBillClaimView.swift`, `ViewsBillEditorView.swift`, `ViewsBillsListView.swift`,
    `ViewsComponentsBillLineRow.swift`, `ViewsBillShareAmongSheet.swift` and `ViewsBillTotalsSheet.swift`.
    Also logic pins: `"BillMath.partsPerUnit = 720_720"` and `"ServerBounds.text(trimmed, limit: ServerBounds.billGuestNameLength)"`.
- **`feature/listdetail` `EventSourcesTest` style:** the More-menu, banner strings and identifiers.
- **`feature/receipts`:** the scanner's bill strings, and `scanner-bill-manual`.
- **`feature/analytics`:** `receipts-split-bill`, `receipts-bills`.
- **`:app`:**
  - `BillVectorsSourcesTest`: the Kotlin JSON equals the iOS `BillVectors.json` byte for byte;
  - `StringResourcesTest` passes, because every new string cites its Swift line.
- **Screenshots** as in §6.

---

## 9. Docs to update, and owner notes

- **`android/docs/API_CONTRACT.md`:**
  - **§2:** new §2.11 Bills, a table per new table, from §1.3 (W/R, server-owned columns, bounds,
    migration).
  - **§2.9:** add `clearlist_prepare_bill_notification` and `clearlist_release_bills` (service only), and
    the internal helpers.
  - **§2.10:** the §1.7 bounds.
  - **§3.10:** the `mode: "bill"` request, reply and errors (§3).
  - **§3.12:** the `bill` kind, wording and payload (§4).
  - **§4.2 / §4.7:** the five bindings and the publication.
  - **§5:** new §5.17 Bills, the §7.2 patterns, with Prefer headers in §5.16.
  - **§7:** new §7.11 for `source`, `mode`, `*_split`, `status` and `kind` values.
  - **§10:** invariants:
    - claims are absolute upserts on (`line_id`, `participant_id`);
    - a payer is set after its participant;
    - the outbox drops refused ops;
    - bill bindings only after the probe.
- **`android/docs/SYNC_SPEC.md`:** a new §11 "Shared bills" (§7 here), and §9.15 listing
  `SharedBillsTests`. Then run `python3 tools/test_port_map.py` from `android/` to regenerate
  `docs/TEST_PORT_MAP.md`.
- **`supabase/ROLLOUT.md`:**
  - add `#   20261107160000_bills` to the step A list (`:98-119`) and fix the counts (`:65-70`);
  - a paragraph:
    > adds five tables and two RPCs, widens the notification kind check; older apps never read them; deploy
    > it, then `parse-receipt`, `list-notify` and `delete-account`, before either app ships bills; until
    > then new apps hide bills on shared lists (probe) and scan bills on-device.
  - smoke checks:
    - a bill scan reserves a scan and refunds a refusal;
    - a viewer can't insert into `bills`;
    - a claim past the quantity gives 400 `23514`;
    - the publication lists the five tables.
- **`supabase/BACKEND_REVIEW.md`:** a section "7 November: bills (local only, not deployed)" covering:
  - the threat model (financial personal data, member probing, forged attribution, over-claim races);
  - the helper design (caller-only versus internal);
  - triggers that stamp server-owned columns;
  - the line lock;
  - closed-bill immutability;
  - deletion anonymisation;
  - the notification dedupe;
  - the snapshot-pinned grocery path.
- **`web/src/pages/Legal.tsx`** (a draft for the owner):
  > Bills you split on a shared list — what was on the receipt, who was there, what each person had, and who
  > paid whom — are stored on our servers and visible to the list's members. Guests on a shared bill are
  > named by whoever adds them. Bills you split on your own are kept on your device and in your iCloud, and
  > the people on them never reach our servers. A photo of a bill you scan is sent to our AI receipt reader
  > and isn't kept. If you delete your account, your places on other people's bills stay without your name,
  > so their totals still add up; bills on your own lists are deleted.
- **`android/docs/PLAY_DATA_SAFETY.md`:**
  - **Financial info:** "Purchase history", bills and claims on shared lists, collected, shared with list
    members, deletable. Personal bills on Android are device-only.
  - **Photos:** a bill image is sent for processing and not stored.
  - **Owner:** review the Play **financial features declaration**. ClearList only calculates and never moves
    money (plan §9), so it should answer "no financial features".
- **App Store privacy label:**
  - **Purchases / Other Financial Info**, "linked to the user, app functionality", for shared bills;
  - check `PrivacyInfo.xcprivacy` (`NSPrivacyCollectedDataTypeOtherFinancialInfo`) — an owner decision.
- **`android/docs/IOS_FEATURE_INVENTORY.md`** §6 (identifiers), **`android/STATUS.md`** (a log line), and
  **`docs/IOS_RECOMMENDED_CHANGES.md`** (anything the port finds).

**Owner steps** (for the final report):
1. Deploy the CloudKit schema (`CD_Bill`, `CD_BillLine`, `CD_BillParticipant`, `CD_BillClaim`,
   `CD_BillSettlement`).
2. Deploy `20261107160000`, then `parse-receipt`, `list-notify` and `delete-account`.
3. Review the privacy, Data Safety and App Privacy drafts and the Play financial-features declaration.
4. Confirm that keeping former members' anonymised places on others' bills is acceptable under UK GDPR. The
   lawful basis is co-members' legitimate interest in an accurate shared record (decision D8).

---

## 10. Decisions

- **D1. Claims are integer parts (1 unit = 720,720 = lcm 1…16).**
  - It's one integer column, with exact sharing among up to 16 people and integer capacity checks
    everywhere.
  - Fraction pairs would overflow lcm sums and double the wire columns; milli-units can't hold a third.
- **D2. Rounding is per step:** each line, then service, tip, tax and discount, by largest remainder.
  - Every displayed component is an integer.
  - Per-line shares add up to "Items", components add up to the total, and everyone's total plus unclaimed
    equals the bill total exactly.
- **D3. Ties break by remainder, then burden, then a SHA-256 rank of (bill, participant), then the id.**
  - Burden rotates pennies within a bill: equal splits stay within 1p.
  - The rank, keyed by the bill, stops anyone being favoured across bills. The pinned counts make it
    testable on both platforms.
- **D4. Pro-rata extras use the rounded item allocations as weights, the unclaimed bucket included.**
  - So unclaimed service stays unclaimed (the plan's "shown, not spread").
  - Equal extras fall on the participants at once.
- **D5. Tax is an extra only when it's added on top.** Included VAT is reported for information and never
  split again.
- **D6. Shared bills are server rows with a read cache and an outbox, not SwiftData or Room mirrors.**
  - Other people's financial data stays out of the user's iCloud.
  - There's no CloudKit growth for it, and no three-way merge: claims are absolute per-row values.
  - Personal bills are SwiftData and CloudKit, or Room v6.
- **D7. Who may do what:**
  - every list member (viewers included) can read, join and claim for themselves;
  - owners and editors create bills;
  - managers (creator, member payer, list owner) do everything else.
  - "Share Among" and "Split the Rest Evenly" write others' claims, so they're managers' actions.
    Everyone else uses Claim, Claim Part (½ ⅓ ¼) and Unclaim. That keeps "only the claimer or the bill's
    owner edits a claim".
- **D8. Account deletion anonymises; it doesn't delete places on others' bills.** It leaves `former`, so
  co-members' splits stay correct. Bills on the user's own lists are deleted with them. There's an explicit
  RPC, with FK and trigger defence in depth. This is flagged for the owner.
- **D9. The `bill` notification:**
  - it goes to member participants only, once per bill, by its creator, with a 60 s throttle per person and
    list;
  - list mute applies, and there's no new preference toggle;
  - "scanned a receipt" / "added a bill" follows `source`;
  - the merchant is bounded to 40 graphemes, with bidi controls stripped.
- **D10. An equal discount may produce a credit (a negative total).** It's shown, not clamped. Pro-rata
  discounts never do.
- **D11. Cash rounding** rounds up to 0.50 for GBP, EUR and CHF, 100 for JPY, ISK and CLP, 1,000 for KRW,
  PYG and UGX, and 10,000 for VND; otherwise to one major unit. It's shown only when it differs.
- **D12. Bill scans use only the server path, then on-device OCR.**
  - The personal Anthropic key isn't used: that would mean a third copy of the prompt, pinned on both apps.
    It's a follow-up.
  - The grocery path is snapshot-pinned byte for byte. `scanBill` is a sibling of `scan`, not a refactor of
    it.
- **D13. A bills availability probe gates the realtime bindings and "Scan Bill" on shared lists.** A new
  build against a server without the migration can't break list sync.
- **D14. Personal bills outlive their list.** Sharing a list later doesn't upload them, and stopping sharing
  hides that list's server bills. These are known limitations.
- **D15. Summary sharing (text or image) is for personal bills only.** On shared bills everyone already sees
  it live, and exporting co-members' amounts isn't offered.
- **D16. One function maps a list to a role (`clearlist_bill_list_role`).** It's internal and has no probe
  surface. M5 replaces its body to make trips' child lists inherit the root's access, with no policy rewrite.
- **D17. There's no Receipts tab.** "Split a Bill" sits in the Receipts screen's toolbar (Analytics ▸
  Receipts), with a "Bills" row for personal bills.
- **D18. Settlements are created now (table, RLS, models, deletion) with no UI.**
  - Parties are member, guest name, or former.
  - `listID` is the list, or the trip root for trip-level settlements.
  - So M8 adds no table and changes no shape.

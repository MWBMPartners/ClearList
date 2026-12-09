# M9c design: Ideas board voting (M9.4) and the read-only trip page (M9.7)

> **M9.7 (part B, the read-only trip page) was dropped by the owner on 13 November.** M9c is Ideas board
> voting only: part A, its sections of §C and §D, and tasks T1, T3, T6–T8, T10–T12, T14 and T15 (their votes
> parts). Part B, its tests, its owner steps and smoke checks (W1–W8), its decisions (W1–W13) and tasks T2, T4,
> T5, T9 and T13 are kept below for the record only: nothing of them is built. `20261107190100_trip_web_links`
> and the `trip-page` function were removed before merging (the function's commits reverted). T7 and T11 no longer
> change `shareList` (`inviteRole: nil` existed only for the page).

Design for plan §6 M9 items 4 and 7 (`docs/plans/2026-11-holidays-itineraries-bills.md:602-604`, `:614-618`),
under the ground rules (`:12-62`), the model table (`:141-166`), the checks (`:657-679`, "website (if touched)"
`:660-661`), the compliance guardrails (`:681-708`) and the owner steps (`:710-721`). Builders implement this
without more design decisions. Order: backend and website first (in parallel), then iOS, then Android, then docs
(§F has the task list).

Citations are `file:line` on `feature/holiday-planning` at `0a161acf`. iOS paths are relative to `ios/Clearlist/`
unless they start with `ClearlistTests/` or `ClearlistUITests/`. Android paths are relative to `android/`, and
`…/` stands for `src/main/kotlin/com/mwbm/clearlist/<module path>/`. M8 (`20261107170000`) and the other M9
designs (`20261107180000`) land between this design and its build, so re-find each anchor by the symbol named
next to it.

**Numbering.**
- Two migration files, so the votes and the web page can ship apart:
  - **`20261107190000_plan_votes.sql`** (part A);
  - **`20261107190100_trip_web_links.sql`** (part B), as M4 used `…140000`/`…140100`.
- **No Room version and no CloudKit schema change.**
  - Votes are server rows with a cache file and an outbox, as shared bills are (M7 design D6,
    `docs/plans/designs/M7-bills.md:2331-2334`).
  - A link's token lives in the Keychain or encrypted storage.

**Builds on (built and committed):**
- **M5's trip tree** (`docs/plans/designs/M5-trips.md`, `supabase/migrations/20261107150000_trips.sql`):
  - `clearlist_tree_role` and `clearlist_list_role` (`:119-142`);
  - the policies rewritten through the root (`:146-168`);
  - the owner-only shape (`:190-255`);
  - stops deleted with their trip (`:262-276`);
  - memberships only on roots (`:284-301`);
  - one channel per tree with `in.(…)` filters (M5 §4.5);
  - Ideas = plans with no day, or with a day the stop no longer has (`ServicesTripPlanEdits.swift:35-40`).
- **M7's server-row pattern** (`supabase/migrations/20261107160000_bills.sql`):
  - `clearlist_bill_list_role` and `clearlist_bill_role` (`:163-196`, grants `:233-239`);
  - the `clock_timestamp()` stamp (`:243-248`);
  - "refuse a non-member before reading anything" (`:319-327`);
  - the RLS and grant loop (`:602-611`);
  - the guarded publication (`:655-664`);
  - the catalog test style (the `catalog` helper and first test of `supabase/tests/bills-schema.test.mjs`).
  - **Concurrent work, being written alongside this design:** `20261107160100_trip_bill_seams.sql` replaces
    `clearlist_bill_list_role`'s body, so every list above a list must be live, and votes inherit that. Its
    tree-guard refusal (`has_bills`) pins a list that holds bills in its tree. Votes take the opposite
    approach on purpose: a move drops them (D-A7), because no vote is worth blocking a move.
- **The M7 sync rules as fixed** (`android/docs/SYNC_SPEC.md` §12):
  - the echo rule, which orders rows by the server's `updated_at` (§12.6, `BillWire.order`,
    `ServicesSharedBills.swift:248`);
  - availability probes (§12.3, `BillWire.availability`, `:445`);
  - pulls with a replay and the pull mark (§12.4);
  - the outbox, its back-off and the barrier rule (§12.5);
  - every write returning its stored row (§12.5).
- **Invites:**
  - tokens kept only as a hash (`20260926090100_hash_only_invites_and_scan_quota.sql:21-47`);
  - expiry set from the server's clock (`20260927100400_server_invite_expiry.sql:11-33`);
  - 128-bit fallback entropy (`20261011120000_strengthen_invite_token_entropy.sql:14-15`);
  - the anonymous `preview_invite` with its "no longer shared" check
    (`20260927100300_accept_invite_requires_sharing_owner.sql:148-203`, `:187`);
  - the device-only raw token (`InviteTokenStore`, `ServicesSupabaseManager.swift:299-314`;
    Android `core/network/…/InviteTokenStore.kt:1-40`);
  - the static `web/public/invite.html`, which never fetches list contents (`web/public/site.mjs:3-31`);
  - the `join` redirect function with `verify_jwt = false` (`supabase/functions/join/index.ts:10-22`,
    `supabase/config.toml:56-57`).

**In scope:**
- Part A, votes: the `plan_votes` table, its RPC, clean-ups and realtime; `SharedVotes` (pull, realtime,
  outbox, cache) on both platforms; vote buttons and ordering by votes in a stop's Ideas.
- Part B, the read-only page (**dropped by the owner on 13 November**):
  - the `trip_web_links` table and its RPCs;
  - the anonymous `trip-page` Edge function;
  - the static `/trip` page on the website;
  - the Share sheet's "Share Read-Only Link" section on both platforms;
  - the three flags.

**Not in scope:**
- **Votes:** who voted (names), votes on scheduled plans or on the Day screen, and 👎.
- **The page:** weather, maps, Ideas and live updates; a separate "hide places" option.
- **The app flag:** turning `TripFeatures.webTripLinks` on. That's an owner step after the deploy (§D).

---

# Part A. Ideas board voting

## A0. The model in one paragraph

On a **shared** trip, every member (owner, editor or viewer) can 👍 any plan in a stop's Ideas, once. A vote is
a server row `(plan, member, voted)`. Taking a vote back sets `voted = false`; nothing a client does deletes a
row. The Ideas section then orders plans by:
1. votes, most first;
2. sort order;
3. id.

So every phone shows the same order. A vote stays on its plan when the plan is scheduled; it shows only while
the plan is in Ideas, and comes back if the plan returns there. The server deletes votes only in these cases:
- the voter leaves the trip, is removed, or the trip stops being shared;
- the plan's list leaves the trip;
- the plan or list is deleted for good;
- the voter's account is deleted.

Personal trips have no voting: one person can't vote anyone up. Votes sync like shared bills:
- server rows, a read cache and a small outbox;
- the trip's one realtime channel;
- every write returns its stored row, and rows are ordered by the server's `clock_timestamp()` stamp.

## A1. Rules (all tiers)

| Question | Rule | Why |
|---|---|---|
| Who can vote | Every member of the trip's root, **viewers included** (any `clearlist_bill_list_role`). Strangers, removed members, pending-deletion accounts and anon can't. | A vote is the voter's own opinion row, as an RSVP is (`20261019120000_collaboration_extras.sql:39-61`; viewers RSVP) and as a viewer's own bill claim is (M7 D7). Viewers can't edit plans; voting doesn't edit them. |
| How many | One row per (plan, member): `UNIQUE (item_id, user_id)`. Voting twice is the same row. | "One vote per member per plan". |
| Un-vote | `voted = false` on the same row (an UPDATE). | Realtime filters UPDATEs through RLS per subscriber. Supabase Realtime can't filter or authorise DELETE events (their old row holds only the key), so client-visible state never moves through a DELETE. This is M7's "unclaim is an update" (`20261107160000_bills.sql:116`, `:600-601`). |
| Whose row | Only the caller's: the RPC takes no user parameter and stamps `auth.uid()`. There are no table write grants. | Nobody can vote for anyone else. |
| Which plans | Server: any plan of a trip node (`layout = 'itinerary'`: trips and every stop, which M5's guard forces, `20261107150000_trips.sql:235-236`). Voting needs a live plan; taking a vote back works on any plan of the list. Apps: the button shows only on **Idea** cards of a shared trip. | The server can't judge "in Ideas": the app counts a day outside the stop's range as Ideas, and that needs the stop's zone. An offline un-vote of a plan deleted meanwhile must still land. |
| Scheduled out of Ideas | Its votes are **kept** and hidden. Moving it back to Ideas shows them again. Shrinking a stop's dates and undoing that keeps them. | Undo (M5 §7.4) and re-planning don't lose opinions, and no trigger is needed on `list_items`, a hot table. |
| Plan deleted | Soft delete (tombstone): the votes stay, hidden (the apps never show a tombstoned plan). Hard delete (list deleted for good, account cascade): `ON DELETE CASCADE`. | Tombstones are final (SYNC_SPEC §4.6). |
| Plan moved to another stop | M5 moves a plan as a copy with a new id, then deletes the original (`TripTreeEdits.movePlan`; M5 §4.6). Its votes stay on the tombstone, and the copy starts at 0. | `list_id` is immutable on the wire, which M5's routing relies on. Moving votes would need a server-side move RPC (a follow-up). Accepted and documented (D-A6). |
| Plan "moved to another trip" | Not possible in the apps ("Move to Stop…" lists only this trip's stops, `ViewsPlanCard.swift:171-176`). A **list** leaving its trip (owner "Move Out of Trip", or a root moving into another trip) drops its votes (trigger). | Those votes were cast by members of a trip that no longer contains the list. |
| Leaving or removal | The leaver's votes in every list of the tree are deleted (trigger on `list_shares` DELETE). Stop Sharing deletes every membership, so it deletes every vote. | As assignments are released (`20261107150000_trips.sql:331-342`) and RSVPs (`20261019120000:66-78`). This is data minimisation: votes of people no longer on the trip. |
| Account deletion | `user_id … ON DELETE CASCADE`: the person's votes go at the Auth delete, the existing last step of `delete-account`. No anonymised remainder. | Nobody else's data depends on a vote (unlike M7's splits, M7 D8). |
| Personal (unshared) trip | No vote UI. Ideas keep their sort order. Nothing is stored locally. When the trip is shared, voting appears. | Voting is a group feature. Local votes would never sync anywhere useful. |
| Order | Vote count, descending; then `sortOrder` ascending; then the id as a lowercase UUID string, ascending (bytewise). A crossed-out idea counts as 0 votes. The device's own unsent vote counts at once. | Deterministic on both platforms (§A3). A struck-through idea at the top of the board would read as a recommendation. |

## A2. Server: `supabase/migrations/20261107190000_plan_votes.sql` (complete)

House style as `20261107160000_bills.sql`: comments say why, `SET search_path = ''`, qualified names, grants
restated.

```sql
-- Ideas board voting (holiday plan M9.4, 12 November 2026). Members of a
-- shared trip vote for the plans in a stop's Ideas, and the board sorts by
-- votes (docs/plans/designs/M9c-votes-web-trip.md, part A).
--
-- A vote is one row per (plan, member) holding an absolute flag. Taking a
-- vote back sets the flag false, so realtime carries it as an UPDATE, which
-- RLS filters per subscriber. Rows are deleted only by the server's
-- clean-ups: a member leaving the trip (or Stop Sharing), a list leaving its
-- trip, a plan or list deleted for good, an account deleted.
--
-- Who may vote: every member of the trip, viewers included. A vote is the
-- voter's own row, as an RSVP is (20261019120000). Clients read the table
-- through RLS and write it only through clearlist_set_plan_vote, which
-- refuses a non-member before it reads the plan (the 20261107160000 rule).
--
-- Step A. Non-destructive: one table, one RPC, two trigger functions and the
-- realtime publication. Older apps never read the table.

-- ── Table ───────────────────────────────────────────────────────────────────

CREATE TABLE public.plan_votes (
  -- A random key the server makes. Realtime can't filter a DELETE event or
  -- check it against RLS, so a clean-up's DELETE may reach other trips'
  -- subscribers: with only this key, it names neither the plan nor the person.
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  item_id uuid NOT NULL REFERENCES public.list_items(id) ON DELETE CASCADE,
  -- The plan's list, which clearlist_set_plan_vote checks: RLS reads the role
  -- through it and the trip's channel filters on it. The apps never move a
  -- plan to another list (M5: a move is a copy and a delete).
  list_id uuid NOT NULL REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  voted boolean NOT NULL,
  -- clock_timestamp() under the row lock, so one row's stamps follow commit
  -- order; the apps order rows by it (SYNC_SPEC §12.6).
  updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  CONSTRAINT plan_votes_one_per_member UNIQUE (item_id, user_id)
);
-- Pulls and realtime (list_id) and the clean-ups (user_id). The unique
-- constraint's index serves a plan's votes.
CREATE INDEX plan_votes_list ON public.plan_votes (list_id);
CREATE INDEX plan_votes_user ON public.plan_votes (user_id);

-- ── Row-level security and grants ───────────────────────────────────────────

ALTER TABLE public.plan_votes ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.plan_votes FROM PUBLIC, anon, authenticated;
GRANT SELECT ON TABLE public.plan_votes TO authenticated;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.plan_votes TO service_role;
CREATE POLICY "clearlist: active account" ON public.plan_votes AS RESTRICTIVE FOR ALL TO authenticated
  USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()));
-- Every member of the trip reads every vote on its lists. clearlist_bill_role
-- (20261107160000) is the caller's role on a live list through its trip's
-- root: it's the bills' helper, but nothing in it is about bills.
CREATE POLICY "plan_votes: member read" ON public.plan_votes FOR SELECT TO authenticated
  USING (public.clearlist_bill_role(list_id) IS NOT NULL);

-- ── Voting ──────────────────────────────────────────────────────────────────

-- The caller's vote on p_item, a plan of p_list: p_voted true to vote, false
-- to take it back. Absolute and idempotent, so a retried or replayed call
-- lands the same row. Returns the stored row (the apps keep its stamp).
--
-- Order of checks: the caller must be an active member of p_list (any role)
-- before the plan is read, so a stranger learns nothing, not even whether
-- the plan exists (42501, one message). Then the plan must be p_list's
-- (P0002). A vote (not taking one back) needs a live plan on a trip node
-- (23514): taking a vote back always works, so an offline un-vote of a plan
-- deleted meanwhile still lands. Nothing locks the plan: a vote racing its
-- plan's deletion leaves a vote on a tombstone, which no app shows.
CREATE FUNCTION public.clearlist_set_plan_vote(p_list uuid, p_item uuid, p_voted boolean)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_plan record;
  v_row record;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_account_active()
     OR p_list IS NULL OR public.clearlist_bill_list_role(p_list, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501';
  END IF;
  IF p_item IS NULL OR p_voted IS NULL THEN
    RAISE EXCEPTION 'Invalid vote' USING ERRCODE = '22023';
  END IF;
  SELECT i.deleted_at, l.layout INTO v_plan
  FROM public.list_items i JOIN public.grocery_lists l ON l.id = i.list_id
  WHERE i.id = p_item AND i.list_id = p_list;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'No such plan on this list' USING ERRCODE = 'P0002';
  END IF;
  IF p_voted AND v_plan.layout IS DISTINCT FROM 'itinerary' THEN
    RAISE EXCEPTION 'Votes are for trips' USING ERRCODE = '23514';
  END IF;
  IF p_voted AND v_plan.deleted_at IS NOT NULL THEN
    RAISE EXCEPTION 'The plan was deleted' USING ERRCODE = '23514';
  END IF;
  -- ON CONFLICT locks the existing row before SET runs, so of two writers the
  -- second stamps after the first committed.
  INSERT INTO public.plan_votes AS v (item_id, list_id, user_id, voted, updated_at)
  VALUES (p_item, p_list, v_uid, p_voted, clock_timestamp())
  ON CONFLICT (item_id, user_id) DO UPDATE SET voted = EXCLUDED.voted, updated_at = clock_timestamp()
  RETURNING v.id, v.item_id, v.list_id, v.user_id, v.voted, v.updated_at INTO v_row;
  RETURN json_build_object('id', v_row.id, 'item_id', v_row.item_id, 'list_id', v_row.list_id,
                           'user_id', v_row.user_id, 'voted', v_row.voted, 'updated_at', v_row.updated_at);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_set_plan_vote(uuid, uuid, boolean) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_set_plan_vote(uuid, uuid, boolean) TO authenticated;

-- ── Clean-ups ───────────────────────────────────────────────────────────────

-- Leaving a trip (or being removed, or Stop Sharing, which deletes every
-- membership) takes the person's votes in every list of the tree, as
-- list_shares_release_assignments (20261107150000) releases their plans.
-- Memberships exist only on roots, so OLD.list_id is the trip. Skipped when
-- the list itself is going (its votes go with it by cascade).
CREATE FUNCTION public.list_shares_release_votes() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = OLD.list_id) THEN
    DELETE FROM public.plan_votes v
    WHERE v.user_id = OLD.user_id
      AND v.list_id IN (SELECT l.id FROM public.grocery_lists l WHERE l.id = OLD.list_id OR l.root_list_id = OLD.list_id);
  END IF;
  RETURN OLD;
END;
$$;
REVOKE ALL ON FUNCTION public.list_shares_release_votes() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER list_shares_release_votes AFTER DELETE ON public.list_shares
  FOR EACH ROW EXECUTE FUNCTION public.list_shares_release_votes();

-- A list that leaves its trip (or a trip that moves into another) drops its
-- votes: they were cast by members of a trip that no longer holds it. The
-- trigger also lists parent_list_id because a move always sets it, while
-- root_list_id may be set only by grocery_lists_tree_guard, and a
-- column-specific trigger ignores a change a BEFORE trigger makes. WHEN
-- compares the stored roots.
CREATE FUNCTION public.grocery_lists_release_votes() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  DELETE FROM public.plan_votes WHERE list_id = NEW.id;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.grocery_lists_release_votes() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER grocery_lists_release_votes AFTER UPDATE OF parent_list_id, root_list_id ON public.grocery_lists
  FOR EACH ROW WHEN (OLD.root_list_id IS DISTINCT FROM NEW.root_list_id)
  EXECUTE FUNCTION public.grocery_lists_release_votes();

-- ── Realtime ────────────────────────────────────────────────────────────────

-- Every column (the binding filters on list_id; the apps read voted and
-- updated_at). Default replica identity: a DELETE carries only id. Guarded,
-- because the test databases have no publication (bootstrap.py creates it).
DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM pg_publication WHERE pubname = 'supabase_realtime') THEN
    BEGIN
      ALTER PUBLICATION supabase_realtime ADD TABLE public.plan_votes;
    EXCEPTION WHEN duplicate_object THEN NULL;
    END;
  END IF;
END $$;
```

**Notes for the builder:**
- **`ON CONFLICT … DO UPDATE … RETURNING … INTO`:** standard plpgsql. The builder's tests exercise it.
- **The move trigger** (checked in a scratch PGlite run, as is the next note): `AFTER UPDATE OF root_list_id` alone does **not** fire when only a BEFORE trigger changed
  `root_list_id`, but `OF parent_list_id, root_list_id` with the `WHEN` does.
- **Stamps:** `now()` is constant within a transaction, and `clock_timestamp()` isn't (the stamp test relies on
  this).
- **EXECUTE on the trigger functions:** `service_role` keeps it through the snapshot's default privileges, as the
  bill guards do (the `exec:` assertion in `bills-schema.test.mjs`). The RPC revokes it from `service_role`, as `clearlist_set_rsvp`
  does (`20261019120000:63-64`).

## A3. Access matrix (what the RLS tests prove)

| Actor | Read the tree's votes | Vote, un-vote (own) | Write someone else's | Table INSERT/UPDATE/DELETE |
|---|---|---|---|---|
| Owner, editor or viewer of the trip's root | ✓ (root, stops, sub-stops) | ✓ | ✗ (no parameter) | ✗ (no grant) |
| Member, on a plain shared list's item | ✓ (no rows exist) | vote 23514, un-vote ✓ | ✗ | ✗ |
| Member, plan of another list (`p_list` ≠ the plan's) | — | P0002 | ✗ | ✗ |
| Removed member, after Stop Sharing, or the list left the trip | ✗, and their votes there are deleted | 42501 | ✗ | ✗ |
| Stranger, another trip's owner | ✗ | 42501 (whether or not the plan exists) | ✗ | ✗ |
| Account pending deletion | ✗ (restrictive policy) | 42501 | ✗ | ✗ |
| `anon` | ✗ (no grant) | permission denied (no EXECUTE) | ✗ | ✗ |
| `service_role` | ✓ | no EXECUTE (it doesn't vote) | — | ✓ |
| Trip deleted (soft) | ✗ (`clearlist_bill_list_role` is NULL for a deleted list or root) | 42501 | ✗ | ✗ |

## A4. Sync (iOS `SharedVotes`; Android ports it line for line)

The new store is **`SharedVotes`** (iOS `ServicesSharedVotes.swift`, `@MainActor`; Android `core/data/…/SharedVotes.kt`).
It's a much smaller sibling of `SharedBills` (`ServicesSharedBills.swift:471`, Android `SharedBills.kt:850`):
- one table and one op kind;
- no refusal texts;
- the same wire helpers: `BillWire.stamp` (`:163`), `BillWire.order` (`:248`) and `BillWire.availability`
  (`:445`), which are generic over `[String: Any]` rows. On Android: `BillWire` in `SharedBills.kt`.

The engine holds it as it holds `bills` (`engine.votes`).

### A4.1 Availability
- **Probe:** `GET /rest/v1/plan_votes?select=id&id=eq.00000000-0000-0000-0000-000000000000`. It's a primary-key
  lookup that matches nothing, sent once per signed-in session (`probeIfNeeded`, as `SharedBills.probeIfNeeded`
  `:1317`).
  - **Answers:** `BillWire.availability`. 2xx means available; 404 `PGRST205` or 400 `42P01` means unavailable
    for the session; anything else means unknown, asked again on reconnect and when a stop screen opens.
  - **When it says available:** `votesBecameAvailable()` re-joins open trip channels with the vote binding (as
    `billsBecameAvailable`, `ServicesSharedListSyncEngine.swift:478`) and pulls their votes.
- **The vote UI shows** when `isAvailable == true`, or when it's unknown and the list has a votes cache file (a
  launch offline). Ops made while it's unknown wait for the probe.

### A4.2 What's held and what's shown
- **Rows from the server,** per list, keyed `"<item_id>|<user_id>"` (lowercase):
  - every column of the row, including `voted = false` rows;
  - held so their stamps keep ordering later rows (a deliberate improvement on bills, whose pull skips
    `parts = 0`: §A4.3).
- **Pending ops:** at most one per plan, all the device's own.
- **`tallies(listID) -> [UUID: VoteTally]`:**
  - `VoteTally { count: Int; mine: Bool }`;
  - `count` = held rows with `voted == true`, with this account's row replaced by its pending op when there is
    one;
  - `mine` = this account's effective value.
  - Recomputed after every change (`@Published`, or a `StateFlow` on Android).

### A4.3 Pull
- **Request:**
  - `GET /rest/v1/plan_votes?list_id=in.(<the unit's live list ids, lowercase, sorted>)&select=id,item_id,list_id,user_id,voted,updated_at&order=id.asc&limit=500`;
  - then `&id=gt.<last id>` until a short page;
  - `eq.` instead of `in.(…)` for one list.
- **The result replaces** each pulled list's held rows (`voted = false` rows included).
- **Then a replay,** by the echo rule (§A4.4), of everything that arrived while the pull ran: realtime rows, DELETE
  keys and the rows of RPC replies accepted mid-pull. That's SYNC_SPEC §12.4, as `SharedBills.refresh`
  (`:1372`).
- **Then the cache is written:**
  - `Library/Caches/votes/<listID>.json` (iOS), `cacheDir/votes/<listID>.json` (Android);
  - `{"v":1,"scope":"<user id>","fetchedAt":<epoch s>,"rows":[…raw rows…]}`.
- **The pull mark** (`pullMark()`, `refresh(listIDs:unlessPulledAfter:)`) works as bills' (`:1356`): the engine
  takes a mark before it joins a trip's channel, and the stop screen's `open(listIDs:)` takes one when called, so
  opening a stop pulls once. A list being pulled is pulled once more afterwards, never concurrently.
- **When it runs:** after the trip channel's `reconcileUnit` (`refreshVotes(of:)`, beside `refreshBills`,
  `ServicesSharedListSyncEngine.swift:463`); on a rebind's join acknowledgement (`channel.onJoined`, `:410`); on
  every reconnect (`catchUpVotes`, as `catchUpBills` `:470`); when a stop screen opens; and after any dropped
  op.

### A4.4 Realtime and the echo rule
- **Binding** (`VoteWire.bindings(listIDs:)`; Android `CoopChannel.voteBindings`, beside `billBindings` in
  `RealtimeClient.kt:501`):
  - `{"event":"*","schema":"public","table":"plan_votes","filter":"list_id=in.(<ids>)"}`, or `list_id=eq.<id>`
    for one list. The ids are the same set as the bills' (`ids + [root]`, lowercase, sorted, once each).
  - `treeBindings` (`ServicesSharedListSyncEngine.swift:452`; Android `SharedListSyncEngine.kt:1623`) adds it
    only when the channel's root is a trip (`isItinerary` or `isTreeRoot`) **and** `votes.isAvailable == true`.
    Plain lists never bind it.
  - A trip channel then has 5 (tree) + 5 (bills) + 1 = 11 bindings; smoke check V3.
- **Apply** (`SharedVotes.apply(change)`, routed by `handleRemoteChange`, `:1388`, on `table == "plan_votes"`):
  - An INSERT or UPDATE row goes through `BillWire.order(incoming, over: held)`:
    - `newer` → applied;
    - `older` → ignored;
    - `same` → nothing;
    - `tied` or `unordered` → applied, then that list is pulled (once: `requestPull`).
  - A DELETE carries only `{id}` (§A2). It removes the held row with that `id`, in any list.
  - Unknown ids are ignored: it's another trip's clean-up, which Realtime can't filter.
  - Undecodable rows are skipped (DEBUG logs the table name only).
- **The RPC's reply row** goes through the same rule. Who wrote a row isn't read; that was M7's old rule, which
  the M7 fix removed.

### A4.5 Outbox (offline)
- **File:** `Application Support/vote-outbox.json` (iOS), `filesDir/vote-outbox.json` (Android), written
  atomically after each change: `{"v":1,"scope":"<user id>","ops":[{"id":"<uuid>","listID":"…","itemID":"…","voted":true}]}`.
  - Decode with `decodeIfPresent`/defaults. A file with another `scope`, or a `v` other than 1, is discarded.
- **`setVote(_ voted: Bool, itemID:, listID:)`:**
  1. If a **waiting** (not in-flight) op exists for `itemID`, its `voted` is replaced in place. Otherwise an op is
     appended.
  2. If the op's value now equals the held server value for (item, me) — the held `voted`, or `false` when nothing
     is held — and no op for that item is in flight, the op is removed: there's nothing to send. A tap and an undo
     made offline send nothing.
  3. Persist, recompute the tallies, `flush()`.
- **Sending** (`flush()`, FIFO, one at a time, while signed in, available and not cancelled):
  - It skips ops whose plan isn't on the server yet. The engine passes `isItemOnServer(itemID)`: the item has a
    server baseline (`serverFields[itemID] != nil`, `ServicesSharedListSyncEngine.swift:205`; Android the same
    map).
  - `flushQueues()` (`:2116`) ends with `votes.flush()`, so a vote cast on a plan that was still uploading goes
    right after the plan.
  - The request is `POST /rest/v1/rpc/clearlist_set_plan_vote` with body
    `{"p_list":"<list>","p_item":"<item>","p_voted":true}` (lowercase UUIDs; no timestamps, no user id), through
    `billRequest` (iOS `ServicesSupabaseManager.swift:1705`, Android `SupabaseRest.kt:76`: status and body
    whatever the status; a 401 refreshes the session once).
- **Replies:**

  | Reply | Action |
  |---|---|
  | 2xx | Apply the returned row by the echo rule. Remove the op if its value is still what was sent; one changed while in flight stays, and is sent next. |
  | Network error, 408, 425, 429, 5xx | Stop. Back off 1, 2, 4, 8, 16, 30 s, then 30 s. Also retried on reconnect and foreground. |
  | 401 after the refresh | As a network error. |
  | 400/403/404/409 with `42501`, `P0002`, `23514`, `22023` or anything else | **Drop** the op and pull that list. **No message**: the plan was deleted, the person was removed (revocation handles that), or the trip stopped being a trip. |
  | Any reply under an account lease that's gone | Neither applied nor retried (as bills). |
- **The barrier rule** (SYNC_SPEC §12.5) **doesn't apply**: there's no `status` or `deleted_at` in a vote. Each
  op is an absolute value for its own row, so ops for different plans never depend on each other.

### A4.6 Lifecycle

| Event | What happens |
|---|---|
| Engine `configure` (signed in) | After the first reconcile, `votes.probeIfNeeded()`. |
| A trip's channel opens | Mark, join (with the binding if available), `reconcileUnit`, `refreshVotes(of: root, unlessPulledAfter: mark)` next to `refreshBills`. |
| A stop screen opens | `votes.open(listIDs: [node.id])`: the cache shows at once if nothing's in memory; probe, pull unless one started since, flush. |
| Reconnect | `catchUpVotes()`: probe if unknown, pull every open trip channel's votes, flush. |
| Foreground | `votes.flush()`. |
| Revocation, leaving, a stop removed | `votes.forget(listIDs:)` for the unit's or subtree's lists: memory, cache files and outbox ops go, and a pull or send under way for them brings nothing back (as `SharedBills.forget`, `:1578`; engine call sites beside the bills' `forget`). |
| Stop Sharing (owner) | The server deletes every vote (trigger). The owner's copy is re-identified (M5 §4.7), so `forget(listIDs:)` for the old ids. |
| Sign-out, account switch | `resetForAccountTransition()`: cache directory and outbox file deleted, memory cleared, availability forgotten (as `:1563`). |
| Account deletion | `removeDeletedAccountData(scope:)` (as `:1594`). |

### A4.7 Conflicts

| Case | Rule |
|---|---|
| Two members vote on one plan | Different rows: no conflict. |
| One member, two devices, opposite taps | One row. The later commit's stamp wins on every device (the echo rule). The other device's pending op, if still waiting, is sent after and wins in turn: the person's last tap, as for a claim. |
| A vote while the member is being removed | Either the vote commits first and the removal's trigger deletes it, or the removal commits first and the RPC refuses with 42501. |
| A vote on a plan another member is scheduling | Both land. The vote is hidden until the plan comes back to Ideas. |

## A5. Ideas order and text (pure; both platforms)

**New file `UtilitiesPlanVotes.swift`** (nonisolated). Android: `core/features-logic/…/PlanVotes.kt`, same names.

```swift
nonisolated struct VoteTally: Equatable { var count: Int; var mine: Bool }

nonisolated struct IdeaSlot: Equatable { var id: String /* lowercase uuid */; var sortOrder: Int; var crossedOut: Bool }

nonisolated enum IdeaOrder {
    /// Ideas in board order. `tallies == nil` (a personal trip, or votes unavailable): (sortOrder, id), exactly
    /// today's `TripPlanEdits.ideas` order. Otherwise: weight descending, then sortOrder, then id (bytewise,
    /// lowercase). The weight is 0 for a crossed-out idea, else its count.
    static func sorted(_ ideas: [IdeaSlot], tallies: [String: VoteTally]?) -> [String]
}

nonisolated enum VoteTallies {
    /// Server rows (item, user, voted) plus this account's pending values -> tallies per item id (lowercase).
    static func make(rows: [(item: String, user: String, voted: Bool)], pending: [String: Bool], me: String) -> [String: VoteTally]
}

nonisolated enum VoteText {
    /// The vote button's accessibility value: "No votes", "Your vote", "1 vote", "3 votes, including yours".
    static func value(_ tally: VoteTally) -> String
}
```

- **`TripPlanEdits.ideas(of:days:)`** (`ServicesTripPlanEdits.swift:35-40`) gains `tallies: [UUID: VoteTally]? = nil`.
  It keeps its filter (no day, or a day the stop doesn't have) and sorts through `IdeaOrder.sorted`.
  - iOS sorts by `uuidString` (upper case) today and Android by `id.toString()` (lower case,
    `core/features-logic/…/TripPlanEdits.kt:34-43`). Both give the same order: hex letters change case together,
    and digits sort below either case.
  - `IdeaOrder` pins the lowercase form explicitly.
- **Shared vectors** `IdeaOrderVectors.json` live in `ClearlistTests/` and
  `core/features-logic/src/test/resources/`, identical byte for byte. Ids are `id(n)` =
  `00000000-0000-4000-8000-<n, 12 digits>`.

  | Case | Ideas (id: sortOrder, crossed) | Tallies (count) | Expected |
  |---|---|---|---|
  | `personal trips keep sort order` | 1: 2; 2: 0; 3: 0 | `null` | 2, 3, 1 |
  | `most votes first` | 1: 0; 2: 1; 3: 2 | 1→1, 2→3, 3→0 | 2, 1, 3 |
  | `ties go by sort order, then id` | 4: 5; 3: 5; 2: 1; 1: 9 | all 1 | 2, 3, 4, 1 |
  | `crossed out counts as no votes` | 1: 0 crossed; 2: 1; 3: 2 | 1→5, 2→0, 3→1 | 3, 1, 2 |
  | `no votes reads as sort order` | 1: 1; 2: 0 | `{}` | 2, 1 |
- **`VoteTallies` vectors** (me = `id(9)`):
  - rows (a, `id(7)`, true), (a, `id(8)`, true), (a, `id(6)`, false), (b, me, true), with pending `{b: false}` →
    a: 2/false, b: 0/false;
  - the same rows with pending `{a: true}` → a: 3/true, b: 1/true.
- **`VoteText` vectors:** (0, false) "No votes"; (1, true) "Your vote"; (1, false) "1 vote"; (2, false) "2 votes";
  (3, true) "3 votes, including yours".

## A6. UI (iOS reference)

**Where:** only the Idea cards of a `StopAgendaView` (`ViewsStopAgendaView.swift:192-208`, `card(_:idea:)`
`:270-275`), when all of these hold:
- the trip is shared (`root.isSharedRemotely`);
- the role isn't `"revoked"`;
- the screen isn't read-only (`TripAccess` from `readOnly`, `ViewsTripRootView.swift:216`);
- votes are shown (§A4.1).

Viewers see the button too (`TripAccess.canEdit` doesn't gate it).

**Not shown on:**
- scheduled cards or the Day screen (`TripDayView`);
- "Not in a Stop" cards on the overview;
- personal trips;
- archived or revoked trips;
- crossed-out ideas (they keep their votes, and §A5 weighs them as 0).

**`PlanCard`** (`ViewsPlanCard.swift:31-95`) gains `var vote: PlanVote? = nil`, where
`struct PlanVote { var tally: VoteTally; var toggle: () -> Void }`.
- **Layout:** when it's set (and only for `isIdea`), the card's `HStack` ends with a `PlanVoteButton`, top-aligned
  with the name. At accessibility type sizes (`typeSize.isAccessibilitySize`), the button moves under the card's
  text, leading-aligned, so the name keeps its width.
- **`PlanVoteButton`** (new, in `ViewsPlanCard.swift`):
  - `Button` with `HStack(spacing: 4) { Image(systemName: mine ? "hand.thumbsup.fill" : "hand.thumbsup"); if count > 0 { Text("\(count)").monospacedDigit() } }`;
  - `.appFont(size: 15, weight: .semibold)` (scaled); foreground `accent` when mine, else `theme.textSecondary`;
  - padding 10 horizontal and 6 vertical, background `Capsule().fill(mine ? accent.opacity(0.15) : theme.field)`;
  - `.frame(minWidth: 44, minHeight: 44)` with `.contentShape(Rectangle())`;
  - `.buttonStyle(.plain)`.
- **Action:** `toggle()`, which calls `SharedVotes.setVote(!mine, …)`. Inside `#if canImport(UIKit)`,
  `HapticFeedback.impact(.light)` (`UtilitiesExtensions.swift:179-182`).
- **Accessibility:**
  - one element;
  - label **"Vote"**;
  - value `VoteText.value(tally)`;
  - traits `.isButton`, plus `.isSelected` when mine;
  - identifier `plan-vote-<uuid lowercase>`.

  VoiceOver reads "Vote, 3 votes, including yours, selected, button". Voice Control says "Tap Vote".
- **The card's context menu** (`:135-151`) gains an entry right after "View Details", **outside** the `canEdit`
  block (viewers vote): `Button { vote.toggle() } label: { Label(mine ? "Remove Vote" : "Vote", systemImage: mine ? "hand.thumbsup.fill" : "hand.thumbsup") }`.
- **No VoiceOver action is added to the card:** the button is its own element.

**Order:** `StopAgendaView` computes `ideas` through `TripPlanEdits.ideas(of:days:tallies:)` with
`tallies = votes.tallies(listID: node.id)` when votes are shown, else `nil`.
- The `ForEach` keeps `id: \.id`, so a re-sort moves cards, and VoiceOver focus stays on the tapped button.
- The move animates with `.animation(reduceMotion ? nil : .snappy, value: ideas.map(\.id))`.

**The Ideas header** (`ideasHeader(count:)`, `:277-294`) gains `byVotes: Bool`: votes are shown and at least
one live idea has a vote.
- Then a trailing `Text("Most votes first")` (13 pt, secondary, id `stop-ideas-sorted`) appears.
- The header's label becomes "Ideas, \(count), most votes first".

**Observing the store:** `StopAgendaView` observes `SharedVotes` as the bill screens observe `SharedBills`. On
appear (`.task(id: node.id)`) it calls `votes.open(listIDs: [node.id])`.

**Strings and identifiers** (iOS first; Android copies them verbatim; module `feature/trip`):

| iOS text | Android name |
|---|---|
| `Vote` (button label, menu) | `plan_vote` |
| `Remove Vote` (menu) | `plan_vote_remove` |
| `No votes` | `plan_votes_none` |
| `Your vote` | `plan_votes_only_yours` |
| `\(n) vote` / `\(n) votes` | plurals `plan_votes_count` (`%1$d vote` / `%1$d votes`) |
| `\(n) votes, including yours` | plurals `plan_votes_with_yours` (one: `%1$d vote, including yours`, never shown; other: `%1$d votes, including yours`) |
| `Most votes first` | `stop_ideas_by_votes` |
| `Ideas, \(count), most votes first` | `stop_ideas_label_by_votes` = `Ideas, %1$d, most votes first` |

Identifiers (Android testTags identical): `plan-vote-<uuid>`, `stop-ideas-sorted`.

**Android port** (`feature/trip`):
- `PlanCard` (`…/PlanCard.kt:92`) gains `vote: PlanVoteUi? = null`, where
  `data class PlanVoteUi(val count: Int, val mine: Boolean, val toggle: () -> Unit)`. The button:
  - is a `Row` of `Symbol(if (mine) "hand.thumbsup.fill" else "hand.thumbsup", 15f, tint)` and the count;
  - has `Modifier.sizeIn(minWidth = 44.dp, minHeight = 44.dp).clip(CircleShape).background(…).clickable(role = Role.Button) { toggle() }`;
  - carries `.semantics(mergeDescendants = true) { contentDescription = vote; stateDescription = value; selected = mine }`
    and `.testTag("plan-vote-$uuid")`;
  - uses the app's light tap haptic (`core/designsystem/haptics`, as the check button).
- `planMenu` (`:228-237`) gains the Vote / Remove Vote entry outside the editor-only entries.
- `StopAgendaScreen` (`…/StopAgendaScreen.kt:153-160`) sorts `ideas` through `TripPlanEdits.ideas(items, days, tallies)`.
- `IdeasHeader` (`:432-460`) gains `byVotes`.
- `TripState`/`TripViewModel` collect `SharedVotes.talliesByList`.
- `core/designsystem/…/icon/SfSymbolDrawables.kt` maps `"hand.thumbsup"` → `R.drawable.ic_sym_thumb_up` and
  `"hand.thumbsup.fill"` → `R.drawable.ic_sym_thumb_up_fill`. These are new vector drawables from the same icon
  set and style as the file's existing entries (e.g. `:157` `lightbulb`).
- Font scale ≥ 1.5 puts the button under the text, as iOS does at accessibility sizes.

## A7. Old clients and older servers

- **Older apps** (both platforms) never read `plan_votes`, so their Ideas keep sort order. Their Stop Sharing,
  leave and member removal still clean up votes: the triggers run server-side for every app version. Their plan
  deletes leave the votes hidden.
- **A new app on a server without the migration:** the probe says unavailable, so there's no binding (the
  channel stays healthy, M7 D13), no buttons, and Ideas keep sort order.
- **No CloudKit or Room change,** so nothing for older iPhones to decode.

## A8. Tests

### A8.1 Backend (`supabase/tests`; PGlite)

**The `catalog` helper:** each new schema test keeps its own copy of `catalog(db)`, copied from
`bills-schema.test.mjs`. That's the existing pattern: `cross-out.test.mjs:233`, `list-places.test.mjs:302`,
`trips-structure.test.mjs:509` and `full-schema.test.mjs:497` each have one. No shared file is refactored.

**`plan-votes.test.mjs`** (fixture `tripFixture`, `trips-fixture.mjs:22-62`: Olive owns trip R with stops S1, S2
and sub-stop T1, shared with Eddie (editor), Vera (viewer) and Pat (pending deletion); Xavi owns XR/XS; Sam is on
nothing. Plus `L`, a plain shared list with one item, and a `vote(uid, list, item, voted)` helper calling the
RPC):
1. `members of the trip vote on its plans, viewers included` — owner, editor and viewer vote on pR, p1 and pT;
   each gets its row back with `voted`, `user_id` = caller, `list_id` = the plan's list.
2. `one vote per member per plan, and taking it back updates the same row` — vote twice gives one row and the
   same `id`; `false` keeps the `id` and sets `voted` false; `true` again flips it back; counts per plan are right.
3. `stamps follow the row lock` — in one transaction (`BEGIN`; vote; `SELECT pg_sleep(0.002)`; un-vote; `COMMIT`)
   the second `updated_at` is later than the first. `pg_get_functiondef` contains `clock_timestamp()` and no
   `now()`.
4. `a non-member is refused before the plan is read` — Sam with p1, with a random UUID as the item and with a
   random UUID as the list all get 42501 with the identical message `Not a member of this list`; so do Xavi on
   R's plans and anon (permission denied).
5. `a member's plan must be on the list they name` — Eddie with (S1, pT) and with (S1, random) gets P0002.
6. `votes are for live plans of trips; taking one back always works` — on `L`'s item, `true` → 23514
   `Votes are for trips`, `false` → ok; on a tombstoned p2, `true` → 23514 `The plan was deleted`, `false` → ok;
   on a deleted stop's plan → 42501.
7. `members read every vote in the tree and nothing outside it` — visibility matrix of §A3 by SELECT: editor and
   viewer see the votes on R, S1 and T1; Sam and Xavi see 0; Xavi's votes on XS are invisible to Olive's members.
8. `nobody writes the table directly` — authenticated INSERT, UPDATE and DELETE fail with `42501` (permission
   denied); there's no RPC parameter for another user (`pg_get_function_arguments` is exactly
   `p_list uuid, p_item uuid, p_voted boolean`).
9. `leaving or being removed from the trip takes your votes in every stop; Stop Sharing takes everyone's` —
   Eddie votes in R, S1 and T1, and on XS (the test shares XR with him first). The owner deletes Eddie's `list_shares` row on
   R: Eddie's R, S1 and T1 votes are gone, his XS vote and Vera's votes stay. Then the owner deletes every
   `list_shares` row of R: no votes are left in the tree. The trigger runs as the owner, who has no DELETE
   grant.
10. `a list that leaves its trip drops its votes` — votes on T1's plan; the owner moves T1 to the top level
    (PATCH of `parent_list_id` alone, so the guard sets `root_list_id`) → T1's votes are gone, S1's stay.
    Re-sending the same parent drops nothing.
11. `deleting a plan or a list for good deletes its votes` — DELETE of R as the owner cascades.
12. `deleting an account deletes its votes and nobody else's` — delete Eddie's `auth.users` row: his votes are
    gone, Vera's stay.
13. `pending accounts can't vote or read votes` — Pat: the RPC gives 42501 and SELECT returns 0.
14. `the availability probe is a primary-key lookup` — `EXPLAIN` of the probe's query as Eddie shows an index
    scan on `plan_votes_pkey` (as `bills-rls.test.mjs` does for the bills probe).

**`plan-votes-schema.test.mjs`:**
- `the file adds only its table, RPC, triggers, policies and grants` — `catalog()` before and after
  `patch("20261107190000")`. Nothing is removed. Added:
  - `rel:r:plan_votes`;
  - constraints: the pkey, three FKs and `plan_votes_one_per_member`;
  - indexes: the pkey, the unique, `plan_votes_list` and `plan_votes_user`;
  - the two policies, with their exact expressions;
  - two triggers, `list_shares_release_votes` (AFTER DELETE on `list_shares`) and `grocery_lists_release_votes`
    (AFTER UPDATE OF `parent_list_id`, `root_list_id`, with the WHEN);
  - three functions, all `true:search_path=""`;
  - exec: `clearlist_set_plan_vote` for `authenticated` only, and the two trigger functions for `service_role`
    only;
  - grants: `authenticated` SELECT only, `service_role` SELECT, INSERT, UPDATE and DELETE among its privileges;
    anon nothing;
  - no other object's grant, policy or function changed.
- `realtime publishes plan_votes with every column when the publication exists` — as `bills-schema.test.mjs`'s
  "realtime publishes the five tables…"; `relreplident = 'd'`; re-running the step is harmless.

**Edits:**
- `bootstrap.test.mjs:35-37`: publication count 9 → **10**, and the comment names `plan_votes`.
- `full-schema.test.mjs`:
  - the rollout-order test (`:175-185`) needs the ROLLOUT line;
  - the app-surface test (`:578`) gains a vote and un-vote as owner, editor and viewer;
  - the pending-account test (`:400-451`) gains Pat's refused vote.

### A8.2 iOS (Swift Testing, `@MainActor @Suite`)

`ClearlistTests/PlanVotesTests.swift` (pure):
- `ideasSortByVotesThenSortOrderThenID` (`IdeaOrderVectors.json`)
- `personalTripsKeepTheirIdeasOrder` (`TripPlanEdits.ideas` with `tallies: nil` equals the M5 order on the M5
  fixtures)
- `tallyCountsServerRowsAndMyPendingVote`
- `voteTextReadsCountAndMine`

`ClearlistTests/SharedVotesTests.swift` (stub transport, temporary directories, as `SharedBillsTests`):
- `votesSendTheRPCWithAbsoluteValues` (path, exact body keys, lowercase, no user id or timestamps)
- `aTapAndUndoOfflineSendNothing`
- `aChangeWhileInFlightIsSentNext`
- `opsWaitForTheirPlanToReachTheServer`
- `repliesAndRealtimeRowsFollowTheEchoRule` (older ignored, same stamp and value is nothing, tied pulls,
  unordered pulls)
- `deletesRemoveTheHeldRowByID` (an unknown id is ignored)
- `pullsReplaceAndReplayWhatArrivedMeanwhile`
- `pullsHoldUnvotedRowsSoALateOlderVoteIsIgnored`
- `refusalsAreDroppedSilentlyAndPulled`
- `networkErrorsBackOffAndRetry`
- `bindingsWaitForAvailabilityAndAreForTripsOnly`
- `openingAStopPullsOnce` (the pull mark)
- `forgettingAListDropsItsVotesCacheAndOps`
- `signOutClearsVotesCacheAndOutbox`
- `outboxRoundTripsAndForeignScopesAreDiscarded`
- `offlineCacheShowsVotesBeforeTheProbe`

`ClearlistTests/TripSyncTests.swift` (existing) gains `treeChannelsBindVotesWhenAvailable`: the exact binding,
after the bills'.

`ClearlistUITests/TripVotesUITests.swift`:
- `testIdeasSortByVotesAndTheVoteButtonToggles`. Launch arguments `-clearlist.uiTestSeedTrip YES -clearlist.uiTestSeedVotes YES`.
  - The second is DEBUG-only (`ServicesTripSeed.swift`). It marks the seeded trip's votes as shown and seeds
    `SharedVotes` in memory: transport disabled, availability true, 2 votes on the third idea.
  - Steps (the seeded stop's ideas are I1, I2, I3 by sort order):
    1. Assert the order is I3 (2 votes), I1, I2.
    2. Tap `plan-vote-<I2>`. Assert its value reads "Your vote" and the order is I3, I2, I1 (1 vote beats 0).
    3. Tap it again. Assert the value reads "No votes" and the order is I3, I1, I2.
- Plus `testVoteButtonAtLargestTextSize` (`UICTContentSizeCategoryAccessibilityXXXL`): the button is hittable and
  the name isn't truncated to one line.

These bring the gate's UI tests up by 2.

### A8.3 Android (names follow iOS)

- **`core/features-logic` `PlanVotesTest`:** each `PlanVotesTests` name as a sentence, over the same JSON; also
  on ART through `:compat:device` (string compare of UUIDs).
- **`:app` `PlanVoteVectorsSourcesTest`:** the Kotlin resource equals `ClearlistTests/IdeaOrderVectors.json`
  byte for byte, as `BillVectorsSourcesTest`.
- **`core/data` `SharedVotesTest`:** each `SharedVotesTests` name (fake `HttpTransport`, fake realtime, virtual
  time).
- **`core/data` `SharedListSyncEngineTreeTest`:** `tree channels bind votes when available`.
- **`core/network` `RealtimeClientTest`:** `vote bindings are one list_id filter over the trip's lists`.
- **`feature/trip`:**
  - `TripScreenTest`: `ideas sort by votes and the vote button toggles`, and `viewers can vote but not drag`;
  - `TripSourcesTest`: pins the §A6 strings and identifiers against `ViewsPlanCard.swift` and
    `ViewsStopAgendaView.swift`, and `"IdeaOrder.sorted"` in `ServicesTripPlanEdits.swift`;
  - `TripScreenshotTest`: `stop agenda with votes` (light, dark, font scale 2.0).

### A8.4 Mutation targets (each must fail a test above)

| Mutation | Caught by |
|---|---|
| Membership check moved after the plan read, or dropped | backend 4 |
| `clearlist_bill_list_role` replaced by `clearlist_list_role` (ignores deleted lists) | backend 6 (deleted stop) |
| The layout check dropped | backend 6 |
| The deleted check applied to un-votes too | backend 6 |
| `clock_timestamp()` replaced by `now()` in the RPC | backend 3 |
| INSERT/UPDATE granted to `authenticated` | schema test, backend 8 |
| The SELECT policy through `is_list_member(list_id, …)` (not tree-aware) | backend 7 (S1/T1 invisible) |
| Leave trigger without the user filter, or without the tree filter | backend 9 |
| Leave trigger `SECURITY INVOKER` | backend 9 (owner removes a member) |
| Move trigger `OF root_list_id` only | backend 10 |
| `user_id … ON DELETE SET NULL` | backend 12 (`NOT NULL` violation) |
| Restrictive policy missing | backend 13 |
| Composite primary key `(item_id, user_id)` instead of a surrogate `id` | schema test |
| Tie-breaks swapped, or crossed-out weighted | iOS/Android vectors |
| The pending vote not counted | tally vectors |
| An op sent before its plan is on the server | `opsWaitForTheirPlanToReachTheServer` |
| The echo rule replaced by "ignore my own rows" | `repliesAndRealtimeRowsFollowTheEchoRule` |
| The pull skipping `voted = false` rows | `pullsHoldUnvotedRowsSoALateOlderVoteIsIgnored` |
| The binding added for plain lists | `bindingsWaitForAvailabilityAndAreForTripsOnly` |
| The button shown on personal trips or scheduled cards | `personalTripsKeepTheirIdeasOrder`, UI tests |

---

# Part B. Read-only trip page on the website

> **Dropped by the owner on 13 November.** Not built; kept for the record.

## B0. The model in one paragraph

**The link.** A trip's owner turns on **one secret link** per trip, `https://clearl1st.mwbm.io/trip#<token>`. The
token:
- is 32 random bytes the server makes, as 43 base64url characters;
- reaches the owner once and is kept only as a SHA-256 hash on the server;
- sits in the URL **fragment**, which browsers never send to the website, to link-preview fetchers or in a
  `Referer`.

**Viewing it.** The static page `/trip` POSTs the token to a new anonymous Edge function, `trip-page`. The
function hashes it and asks one service-role RPC for the trip. Anyone with the link sees the trip's stops,
dates, times, scheduled plan names and place names, and nothing else: no people, money, notes, booking
references, links, addresses, coordinates, Ideas, votes or progress.

**When it stops working:**
- the owner turns it off or makes a new one;
- 30 days after the trip's last day, and at most a year after it was made;
- the trip is deleted, unshared, turned back into a list or put inside another trip;
- the owner's account is being deleted.

**The flags.** Three flags keep it dark until the owner has deployed and tested it: the apps' compile-time
`TripFeatures.webTripLinks`, the function's `TRIP_PAGES` secret (the kill switch) and the website's
`VITE_TRIP_PAGES` build setting.

## B1. What the page shows, and what it never shows

| Shown | Never shown (and never leaves the server) |
|---|---|
| The trip's name and emoji; its span ("Mon 1 – Tue 9 Jun"). | Any person: member, owner or inviter names, emails, user ids, avatars, presence, roles, RSVPs ("who's coming"), assignees, `added_by`, `checked_by`, `crossed_out_by`, activity. |
| Each stop and sub-stop, in the app's order: its name, emoji, date span and place **name**. | Bills, lines, claims, participants, settlements, balances, payment links (M8), costs (`cost_minor`/`currency`), prices. |
| Each day ("Day 2 · Tue 2 Jun") with its scheduled plans, in the app's order (DayOrder, M5 §7.1): time ("10:30–12:00", "10:30 · 1 h 30 min", "10:30", or none), name, place **name**. | Booking references (a reference plus a surname can manage a booking), notes (door codes, phone numbers), item links (booking URLs carry tokens), photos, receipts. |
| "Nothing planned" for an empty day of a stop; "No dates yet" for a stop without dates. | Addresses (`place_address`), coordinates, Apple Maps ids. Where the family sleeps shouldn't be a street address on a public URL; the place name is what an itinerary is for. |
| Which zone the times are in. | Ideas (unscheduled plans, and plans on a day outside the stop's dates), votes, crossed-out plans, whether a plan is done (it would show their progress live). |
|  | List and item UUIDs (the page gets none), weather (Apple's attribution and quota), maps. |

The Share sheet tells the owner exactly this before the link exists (§B8).

## B2. Links

- **Token:** made by the server, `rtrim(translate(encode(extensions.gen_random_bytes(32), 'base64'), '+/', '-_'), '=')`.
  - That's 256 bits as 43 base64url characters (checked: always 43, and `^[A-Za-z0-9_-]{43}$`).
  - At rest it's `encode(extensions.digest(token, 'sha256'), 'hex')`, which equals Node's and Deno's SHA-256 hex
    of the UTF-8 token (checked).
  - The raw token is in one RPC reply only. It never reaches logs or the database, and the Edge function receives
    it and hashes it before calling the RPC, so the database never sees it.
- **Where the raw token lives:**
  - the creating device's Keychain (iOS `TripLinkTokenStore`, account `tripLinkToken.<link id lowercase>`, as
    `InviteTokenStore`);
  - Android's encrypted secret store (`TripLinkTokenStore` in `core/network`, bound in `app/…/di/StorageModule.kt`
    beside `inviteTokenStore`, `:185`).

  Other devices of the owner see "On · made on another device" and can make a new link (§B8).
- **One per trip:** `UNIQUE (list_id)`. Making a new link replaces the row (new `id`, new hash) in one upsert, so
  the old token dies in the same statement. Turning the link off deletes the row.
- **Owner only:** the caller must own the trip root, which must be live, `layout = 'itinerary'`, top-level and
  **shared** (the owner's `list_shares` row exists).
  - Sharing guarantees the server holds the live tree. A personal trip's server copy is at best a backup, and
    may be stale or absent (M5 §4.10).
  - A personal trip gets the link through "Share Read-Only Link", which first shares the trip **without an
    invite** (§B8).
- **Expiry:** read at every view (`clearlist_trip_link_expiry`):
  `least(created_at + 1 year, max(COALESCE(event_end_at, event_at)) over the trip's live lists + 30 days)`.
  - A trip without dates lasts a year.
  - Moving the trip's dates moves the expiry.
  - A link made after a trip ended works for 30 days after its end, so "share the memories" still works a little
    while.
- **Dead links:** besides expiry, revocation and replacement, these delete the row by trigger, so revocation is
  permanent:
  - Stop Sharing (the owner's `list_shares` row deleted), from any app version;
  - the root turned back into a list (`layout` away from `itinerary`);
  - the root put under a parent;
  - the root soft-deleted.

  A hard delete or account deletion cascades. On top of that, the serving RPC re-checks every condition: live,
  root, itinerary, owner membership, owner active, expiry.

## B3. Server: `supabase/migrations/20261107190100_trip_web_links.sql` (complete)

```sql
-- Read-only trip pages (holiday plan M9.7, 12 November 2026). A trip's owner
-- turns on a secret link, https://clearl1st.mwbm.io/trip#<token>, and anyone
-- with it can see the trip's itinerary in a browser without an account
-- (docs/plans/designs/M9c-votes-web-trip.md, part B). It shows stops, dates,
-- times, plan names and places; never people, money, notes, booking
-- references, links, addresses, coordinates, Ideas or votes.
--
-- The token is 32 random bytes the server makes, returned to the owner once
-- and stored only as its SHA-256, as invites are (20260926090100). The
-- website posts it to the trip-page Edge function, which hashes it and asks
-- clearlist_trip_page as the service role. Clients can't read this table and
-- anonymous callers never reach the database: the page's only door is the
-- function.
--
-- One link per trip; making a new one replaces it. A link stops working when
-- its owner turns it off or replaces it; 30 days after the trip's last day,
-- and at most a year after it was made; when the trip is deleted, unshared,
-- turned back into a list or put in another trip; when the owner's account
-- is being deleted.
--
-- Step A. Non-destructive: one table, six functions, two triggers. Older
-- apps never call them.

-- ── Table ───────────────────────────────────────────────────────────────────

CREATE TABLE public.trip_web_links (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  -- The trip's root: one link per trip.
  list_id uuid NOT NULL UNIQUE REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  created_by uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  token_hash text NOT NULL UNIQUE CONSTRAINT trip_web_links_token_hash_format CHECK (token_hash ~ '^[0-9a-f]{64}$'),
  created_at timestamptz NOT NULL DEFAULT now(),
  -- The page's views in the current hour (clearlist_trip_page's limit).
  window_start timestamptz NOT NULL DEFAULT now(),
  window_views integer NOT NULL DEFAULT 0 CONSTRAINT trip_web_links_window_views_range CHECK (window_views >= 0)
);
CREATE INDEX trip_web_links_created_by ON public.trip_web_links (created_by);

ALTER TABLE public.trip_web_links ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.trip_web_links FROM PUBLIC, anon, authenticated;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.trip_web_links TO service_role;
-- No policies: only the definer functions below and the service role reach it.

-- ── Helpers (internal) ──────────────────────────────────────────────────────

-- Whether the caller owns p_list, a live trip root that's shared (its owner
-- membership exists, so the server holds the live tree).
CREATE FUNCTION public.clearlist_owns_shared_trip(p_list uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT EXISTS (SELECT 1 FROM public.grocery_lists l
    WHERE l.id = p_list AND l.user_id = (SELECT auth.uid()) AND l.deleted_at IS NULL
      AND l.parent_list_id IS NULL AND l.layout = 'itinerary'
      AND EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = l.id AND s.user_id = l.user_id AND s.role = 'owner'));
$$;

-- When a link made at p_created on trip p_root stops working: 30 days after
-- the trip's last day (the latest end, else start, of its live lists), and
-- at most a year after it was made. Read at every view, so moving the trip's
-- dates moves it. LEAST ignores the NULL of a trip without dates.
CREATE FUNCTION public.clearlist_trip_link_expiry(p_root uuid, p_created timestamptz) RETURNS timestamptz
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT least(p_created + interval '1 year', max(COALESCE(l.event_end_at, l.event_at)) + interval '30 days')
  FROM public.grocery_lists l
  WHERE (l.id = p_root OR l.root_list_id = p_root) AND l.deleted_at IS NULL;
$$;

DO $$ DECLARE fn text; BEGIN
  FOREACH fn IN ARRAY ARRAY['clearlist_owns_shared_trip(uuid)', 'clearlist_trip_link_expiry(uuid, timestamptz)'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%s FROM PUBLIC, anon, authenticated', fn);
    EXECUTE format('GRANT EXECUTE ON FUNCTION public.%s TO service_role', fn);
  END LOOP;
END $$;

-- ── The owner's calls ───────────────────────────────────────────────────────

-- Turns on the trip's link, or replaces it: the old token stops working in
-- this statement. Returns {id, token, created_at, expires_at}; the raw token
-- leaves the database only in this reply. One refusal for every list the
-- caller can't do this on (not theirs, a stop, not a trip, not shared,
-- deleted), so it tells nobody anything.
CREATE FUNCTION public.clearlist_create_trip_link(p_list uuid) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_token text;
  v_row record;
BEGIN
  IF auth.uid() IS NULL OR NOT public.clearlist_account_active()
     OR p_list IS NULL OR NOT public.clearlist_owns_shared_trip(p_list) THEN
    RAISE EXCEPTION 'Only the trip''s owner can share a read-only link' USING ERRCODE = '42501';
  END IF;
  v_token := rtrim(translate(encode(extensions.gen_random_bytes(32), 'base64'), '+/', '-_'), '=');
  INSERT INTO public.trip_web_links AS k (list_id, created_by, token_hash)
  VALUES (p_list, auth.uid(), encode(extensions.digest(v_token, 'sha256'), 'hex'))
  ON CONFLICT (list_id) DO UPDATE SET id = gen_random_uuid(), created_by = EXCLUDED.created_by,
    token_hash = EXCLUDED.token_hash, created_at = now(), window_start = now(), window_views = 0
  RETURNING k.id, k.created_at INTO v_row;
  RETURN json_build_object('id', v_row.id, 'token', v_token, 'created_at', v_row.created_at,
                           'expires_at', public.clearlist_trip_link_expiry(p_list, v_row.created_at));
END;
$$;

-- The trip's link as its owner sees it: {"status":"on","id","created_at",
-- "expires_at"} while it works, else {"status":"none"}. Anyone else, and any
-- other list, gets "none" too, so the apps call it as their availability
-- probe and it tells nobody anything.
CREATE FUNCTION public.clearlist_trip_link_status(p_list uuid) RETURNS json
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT COALESCE(
    (SELECT json_build_object('status', 'on', 'id', k.id, 'created_at', k.created_at,
                              'expires_at', public.clearlist_trip_link_expiry(k.list_id, k.created_at))
     FROM public.trip_web_links k
     WHERE k.list_id = p_list AND public.clearlist_account_active() AND public.clearlist_owns_shared_trip(p_list)
       AND now() < public.clearlist_trip_link_expiry(k.list_id, k.created_at)),
    json_build_object('status', 'none'));
$$;

-- Turns the trip's link off (deletes it). The list's owner, whatever state
-- the trip is in; doing it twice is harmless.
CREATE FUNCTION public.clearlist_revoke_trip_link(p_list uuid) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF auth.uid() IS NULL OR NOT public.clearlist_account_active() OR p_list IS NULL
     OR NOT EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = p_list AND l.user_id = auth.uid()) THEN
    RAISE EXCEPTION 'Only the trip''s owner can turn off its link' USING ERRCODE = '42501';
  END IF;
  DELETE FROM public.trip_web_links WHERE list_id = p_list;
  RETURN json_build_object('status', 'none');
END;
$$;

DO $$ DECLARE fn text; BEGIN
  FOREACH fn IN ARRAY ARRAY['clearlist_create_trip_link(uuid)', 'clearlist_trip_link_status(uuid)',
                             'clearlist_revoke_trip_link(uuid)'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%s FROM PUBLIC, anon, service_role', fn);
    EXECUTE format('GRANT EXECUTE ON FUNCTION public.%s TO authenticated', fn);
  END LOOP;
END $$;

-- ── The page ────────────────────────────────────────────────────────────────

-- The trip behind a token's hash, for the trip-page Edge function (service
-- role only). Every answer the page doesn't get is the same
-- {"status":"not_found"}: unknown, malformed, replaced, turned off, expired,
-- the trip deleted, unshared, no longer a trip or a root, its owner leaving.
--
-- A view is counted under the link's row lock (views of one link queue): more
-- than 600 in an hour gives {"status":"busy","retry_after":<s>}, so a link
-- posted somewhere public can't drive unbounded tree reads.
--
-- What it returns is the itinerary and nothing else (design §B1): the trip
-- and its live stops in the app's order, each with its scheduled live plans
-- (Ideas, with no day, never leave). Plans are ordered as the app orders a
-- day (DayOrder.normalize, M5 §7.1) with crossed-out plans holding their
-- places, then without them, so they never leave either. No ids. At most
-- 1000 plans. The Edge function computes each stop's days in its zone and
-- drops plans on any other day.
CREATE FUNCTION public.clearlist_trip_page(p_token_hash text) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_link record;
  v_page json;
BEGIN
  IF p_token_hash IS NULL OR p_token_hash !~ '^[0-9a-f]{64}$' THEN
    RETURN json_build_object('status', 'not_found');
  END IF;
  UPDATE public.trip_web_links k
  SET window_start = CASE WHEN k.window_start <= now() - interval '1 hour' THEN now() ELSE k.window_start END,
      window_views = CASE WHEN k.window_start <= now() - interval '1 hour' THEN 1 ELSE k.window_views + 1 END
  WHERE k.token_hash = p_token_hash
  RETURNING k.list_id, k.created_by, k.created_at, k.window_start, k.window_views INTO v_link;
  IF NOT FOUND THEN
    RETURN json_build_object('status', 'not_found');
  END IF;
  IF NOT EXISTS (SELECT 1 FROM public.grocery_lists l
       WHERE l.id = v_link.list_id AND l.user_id = v_link.created_by AND l.deleted_at IS NULL
         AND l.parent_list_id IS NULL AND l.layout = 'itinerary'
         AND EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = l.id AND s.user_id = l.user_id AND s.role = 'owner')) THEN
    RETURN json_build_object('status', 'not_found');
  END IF;
  IF NOT public.clearlist_user_active(v_link.created_by)
     OR now() >= public.clearlist_trip_link_expiry(v_link.list_id, v_link.created_at) THEN
    RETURN json_build_object('status', 'not_found');
  END IF;
  IF v_link.window_views > 600 THEN
    RETURN json_build_object('status', 'busy',
      'retry_after', greatest(1, ceil(extract(epoch FROM v_link.window_start + interval '1 hour' - now())))::int);
  END IF;

  WITH nodes AS (
    SELECT l.id, l.parent_list_id, l.name, l.emoji, l.event_at, l.event_end_at, l.place_name, l.place_tz,
           COALESCE(l.sort_order_in_parent, 0) AS so,
           CASE WHEN l.id = v_link.list_id THEN 1 WHEN l.parent_list_id = v_link.list_id THEN 2 ELSE 3 END AS depth
    FROM public.grocery_lists l
    WHERE (l.id = v_link.list_id OR l.root_list_id = v_link.list_id) AND l.deleted_at IS NULL
  ), ordered AS (
    -- Pre-order: the trip, then each stop followed by its sub-stops; siblings
    -- as TripTree.children sorts them (order, start, id).
    SELECT n.*, row_number() OVER (ORDER BY n.depth > 1, s.so, s.event_at NULLS LAST, s.id,
                                            n.depth = 3, n.so, n.event_at NULLS LAST, n.id) AS ord
    FROM nodes n JOIN nodes s ON s.id = CASE WHEN n.depth = 3 THEN n.parent_list_id ELSE n.id END
  ), plans AS (
    SELECT i.id, i.list_id, i.name, i.start_at, i.end_at, i.duration_minutes, i.day_date, i.place_name,
           i.sort_order, i.crossed_out_at IS NOT NULL AS crossed,
           row_number() OVER (PARTITION BY i.list_id, i.day_date ORDER BY i.sort_order, i.id) AS pos
    FROM public.list_items i JOIN ordered o ON o.id = i.list_id
    WHERE i.deleted_at IS NULL AND i.day_date IS NOT NULL
  ), slots AS (
    SELECT p.list_id, p.day_date, p.pos, row_number() OVER (PARTITION BY p.list_id, p.day_date ORDER BY p.pos) AS k
    FROM plans p WHERE p.start_at IS NOT NULL
  ), chrono AS (
    SELECT p.id, p.list_id, p.day_date,
           row_number() OVER (PARTITION BY p.list_id, p.day_date ORDER BY p.start_at, p.sort_order, p.id) AS k
    FROM plans p WHERE p.start_at IS NOT NULL
  ), shown AS (
    -- The k-th plan by time takes the k-th timed position; untimed plans keep
    -- theirs. Positions count crossed-out plans; the result doesn't.
    SELECT p.*, row_number() OVER (ORDER BY o.ord, p.day_date, COALESCE(s.pos, p.pos)) AS seq
    FROM plans p JOIN ordered o ON o.id = p.list_id
    LEFT JOIN chrono c ON c.id = p.id
    LEFT JOIN slots s ON s.list_id = c.list_id AND s.day_date = c.day_date AND s.k = c.k
    WHERE NOT p.crossed
  )
  SELECT json_build_object(
    'status', 'ok',
    'nodes', (SELECT json_agg(json_build_object(
                'depth', o.depth, 'name', o.name, 'emoji', o.emoji, 'place', o.place_name, 'tz', o.place_tz,
                'start', to_char(o.event_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"'),
                'end', to_char(o.event_end_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"'),
                'plans', COALESCE((SELECT json_agg(json_build_object(
                    'day', to_char(p.day_date, 'YYYY-MM-DD'),
                    'start', to_char(p.start_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"'),
                    'end', to_char(p.end_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"'),
                    'minutes', p.duration_minutes, 'name', p.name, 'place', p.place_name) ORDER BY p.seq)
                  FROM shown p WHERE p.list_id = o.id AND p.seq <= 1000), '[]'::json))
              ORDER BY o.ord) FROM ordered o),
    'truncated', (SELECT count(*) > 1000 FROM shown))
  INTO v_page;
  RETURN v_page;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_page(text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_page(text) TO service_role;

-- ── Revocation that sticks ──────────────────────────────────────────────────

-- Stop Sharing (from any app version) deletes the owner's membership: the
-- link goes, so sharing the trip again never revives it. Memberships exist
-- only on roots.
CREATE FUNCTION public.list_shares_drop_trip_link() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  DELETE FROM public.trip_web_links WHERE list_id = OLD.list_id;
  RETURN OLD;
END;
$$;
REVOKE ALL ON FUNCTION public.list_shares_drop_trip_link() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER list_shares_drop_trip_link AFTER DELETE ON public.list_shares
  FOR EACH ROW WHEN (OLD.role = 'owner') EXECUTE FUNCTION public.list_shares_drop_trip_link();

-- So does turning the trip back into a list, putting it in another trip, or
-- deleting it: making it a trip again, or undeleting it, never revives a link.
-- Each change is in the UPDATE's SET list (grocery_lists_tree_guard only ever
-- sets layout to 'itinerary'), so the column-specific trigger sees it.
CREATE FUNCTION public.grocery_lists_drop_trip_link() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  DELETE FROM public.trip_web_links WHERE list_id = NEW.id;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.grocery_lists_drop_trip_link() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER grocery_lists_drop_trip_link AFTER UPDATE OF layout, parent_list_id, deleted_at ON public.grocery_lists
  FOR EACH ROW WHEN ((OLD.layout = 'itinerary' AND NEW.layout IS DISTINCT FROM 'itinerary')
                     OR (OLD.parent_list_id IS NULL AND NEW.parent_list_id IS NOT NULL)
                     OR (OLD.deleted_at IS NULL AND NEW.deleted_at IS NOT NULL))
  EXECUTE FUNCTION public.grocery_lists_drop_trip_link();
```

**Checked in scratch PGlite:**
- the token length;
- the hash against Node's `createHash("sha256")`;
- the upsert that replaces the primary key;
- the DayOrder CTEs. Plans by (sort, id) are A 10:00, U, X(crossed) 09:00, D 08:00, E. The CTEs give
  D, U, X, A, E, so the page shows D, U, A, E.

**Comparisons in SQL and the apps:**
- PostgreSQL compares UUIDs bytewise, which equals the apps' string order.
- `row_number() OVER (ORDER BY … boolean …)` sorts `false` first.

## B4. Access matrix (what the tests prove)

| Actor | Create / replace | Status | Turn off | The page |
|---|---|---|---|---|
| Owner of a live, shared trip root | ✓ | `on` with `id`, `created_at`, `expires_at` (or `none`) | ✓ | with the token |
| Owner: a stop, a plain list, an unshared trip, a deleted trip | 42501 | `none` | ✓ (any list they own) | — |
| Editor or viewer of the trip | 42501 | `none` | 42501 | with the token only |
| Stranger | 42501 | `none` | 42501 | with the token only |
| Account pending deletion (owner included) | 42501 | `none` | 42501 | `not_found` for the owner's links |
| `anon` through PostgREST | no EXECUTE | no EXECUTE | no EXECUTE | only through `trip-page` |
| `authenticated` on `trip_web_links` | — | — | — | no SELECT, INSERT, UPDATE or DELETE |
| `service_role` | — | — | — | `clearlist_trip_page` only |

## B5. Edge function `trip-page` (anonymous)

**Files:**
- `supabase/functions/trip-page/handler.ts` (SDK-free, so the node tests import it);
- `days.ts` (pure days and zones);
- `index.ts` (wires `serviceClient`, `_shared/supabase.ts:6-8`).

**Config** (`supabase/config.toml`, after `[functions.join]` `:56-57`):
```toml
# Read-only trip pages: anonymous by design (the website's /trip page posts
# the link's token). The token in the body is the capability; no JWT is read.
[functions.trip-page]
verify_jwt = false
```

**Contract:**
- **Request:**
  - `POST /functions/v1/trip-page`, `Content-Type: application/json`, body `{"token":"<43 chars>"}`;
  - read with `readJson(req, 512)` (`_shared/http.ts:49-70`);
  - no `Authorization` or `apikey` needed.
- **Every reply:**
  - `Content-Type: application/json; charset=utf-8`;
  - `Cache-Control: no-store`, so a turned-off link dies at once and no shared cache keeps a trip;
  - `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`, `X-Robots-Tag: noindex, nofollow`,
    `Vary: Origin`.
- **CORS:** only for an `Origin` in the allow-list (secret `TRIP_PAGE_ORIGINS`, comma-separated, default
  `https://clearl1st.mwbm.io`). That reply gets `Access-Control-Allow-Origin: <that origin>`,
  `Access-Control-Allow-Methods: POST, OPTIONS`, `Access-Control-Allow-Headers: content-type` and
  `Access-Control-Max-Age: 600`.
  - It never uses the shared wildcard `corsHeaders` (`_shared/http.ts:3-8`), because this endpoint isn't
    bearer-token-gated.
  - `OPTIONS` gets 204; any other method, 405 `{"code":"method"}`.
- **Status mapping:**

  | Case | Status | Body |
  |---|---|---|
  | `TRIP_PAGES` isn't `on` (read per request, so a secret change applies without a redeploy) | 404 | `{"code":"not_found"}` (the store isn't called and the body isn't read) |
  | Unreadable, oversized or non-object body, a missing token, or a token not matching `^[A-Za-z0-9_-]{43}$` | 404 | `{"code":"not_found"}` (the store isn't called) |
  | RPC `not_found` | 404 | `{"code":"not_found"}` |
  | RPC `busy` | 429 | `{"code":"busy","retryAfter":n}`, plus `Retry-After: n` |
  | RPC error, or a reply `shapePage` rejects | 503 | `{"code":"unavailable"}`, plus `Retry-After: 30` |
  | `ok` | 200 | the page (below) |

  One body and one set of headers for everything the function doesn't serve, so there's no enumeration oracle;
  the 256-bit token makes guessing hopeless anyway. A 503 is a server fault, not an answer about the token.
- **Hashing:** `tokenHash(token)` = `crypto.subtle.digest("SHA-256", utf8(token))` as lowercase hex. The store gets
  only the hash: `rpc("clearlist_trip_page", {p_token_hash})`.
- **Logging:** never the token, the hash, the Origin or the IP. Only `console.error("trip-page: store failed")` or
  `"trip-page: bad reply"` with the error's name, as `postHandler` does (`_shared/http.ts:28-39`). There's no
  rate limit by IP, and IPs are never processed.
- **Shaping** (`shapePage(raw)`, a whitelist). It builds new objects from known keys only, so any other column
  the RPC ever returned can't pass:
  - **Nodes:**
    - at most 50, the first one at `depth` 1, every `depth` in 1…3;
    - `name` through `cleanText`, then `cutCodePoints(…, 200)` (`_shared/notice-text.ts:20-43`; removes controls,
      bidi overrides and invisibles); empty → "Untitled trip" (depth 1) or "Untitled stop";
    - `emoji` cleaned and cut to 16 code points, empty → null;
    - `place` cleaned and cut to 200, empty → null.
  - **Zones:**
    - a `tz` is valid when it matches M5's format (`20261107150000_trips.sql:67-69`), is at most 64 characters,
      and `new Intl.DateTimeFormat("en-US", {timeZone})` doesn't throw;
    - a node's zone is its own valid `tz`, else its parent's (the last node at depth − 1 before it in
      pre-order), else the root's, else none (`TripTree.zone`, M5 §5; "a trip without any place reads in the
      device's zone");
    - it's emitted as `tz` (string or null).
  - **Days** (`nodeDays(start, end, zone)`, M4's `EventRange.days` with `limit: 92`):
    - no valid `start` → `[]`;
    - otherwise every local date from `localDate(start, zone)` to `localDate(end ?? start, zone)`, inclusive,
      at most 92;
    - for a node without a zone, the dates are computed in UTC. Stop dates are stored at local noon (M5 §5), so
      UTC gives the same dates for offsets −11 h…+12 h;
    - `localDate` uses `formatToParts` (year, month, day) of an `Intl.DateTimeFormat("en-US", {timeZone, year: "numeric", month: "2-digit", day: "2-digit"})`,
      never a locale's whole string.
  - **Plans:**
    - kept only when `day` is one of the node's days (a day outside the stop's dates is Ideas in the app, so it
      never reaches a browser) and the name isn't empty after cleaning;
    - `start`/`end` must match `^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$`, else null;
    - `end` is null without a `start`; `minutes` is an integer 1…10080 and null when `end` is set;
    - `place` is cleaned and cut to 200;
    - at most 1000 overall.
- **Reply (`v` 1):**
  ```json
  {"v":1,
   "nodes":[{"depth":1,"name":"Italy","emoji":"🧭","place":"Italy","tz":"Europe/Rome","days":[],"plans":[]},
            {"depth":2,"name":"Rome","emoji":"🧭","place":"Rome","tz":"Europe/Rome",
             "days":["2026-06-01","2026-06-02","2026-06-03","2026-06-04"],
             "plans":[{"day":"2026-06-02","start":"2026-06-02T08:30:00Z","end":null,"minutes":90,"name":"Colosseum","place":"Colosseum"}]}],
   "truncated":false}
  ```
- **`index.ts`:**
  ```ts
  Deno.serve(createTripPageHandler(
    { page: async hash => { const { data, error } = await serviceClient.rpc("clearlist_trip_page", { p_token_hash: hash });
                            if (error) throw new Error("rpc"); return data; } },
    { enabled: () => Deno.env.get("TRIP_PAGES") === "on",
      origins: () => (Deno.env.get("TRIP_PAGE_ORIGINS") ?? "https://clearl1st.mwbm.io").split(",").map(s => s.trim()).filter(Boolean) }));
  ```

## B6. The website

**New files in `web/public/`:**
- `trip.html`: a static page, as `invite.html` is (`web/public/invite.html:2-3`);
- `trip-page.mjs`: the page's controller, pure functions plus DOM building;
- `trip-page.css`: the page's own layout, which is left-aligned. `public-site.css` stays for the header, footer
  and colours, including dark mode.

**Routes and headers:**
- **`.htaccess`** (`web/public/.htaccess`; the old `_redirects` file is gone): add `/trip` and `/trip/` as their own routes. Unknown paths are 404, so there is no catch-all.
- **`.htaccess`** (`:11-13`, `:27-31`):
  - `RewriteRule ^trip/?$ trip.html [L]`;
  - a `<Files "trip.html">` block: `Header always set Content-Security-Policy "…"` (the policy below),
    `X-Robots-Tag "noindex, nofollow"`, `Cache-Control "no-cache"`;
  - `<IfModule mod_mime.c> AddType text/javascript .mjs </IfModule>`. Apache may not know `.mjs`, and a module
    script served as `application/octet-stream` is refused. This also protects `site.mjs`. Smoke check W4.
- **`_headers`** (`:1-11`): blocks for `/trip`, `/trip/` and `/trip.html` with the CSP, `X-Robots-Tag` and
  `Cache-Control: no-cache` (the HTML holds no data; this keeps deploys fresh).
- **`vite.config.ts`:**
  - `staticPages` (`:8-10`) gains `["/trip", "/trip.html"], ["/trip/", "/trip.html"]`;
  - `release-config.js` (`:23`) gains `tripPages` and `tripPageEndpoint` from `tripPageConfig(env)`, which can
    throw: a build error.
- **`robots.txt`:** `Disallow: /trip`.
- **`sitemap.xml`:** unchanged; `/trip` stays out.
- **`App.tsx:22`:** the comment names `/trip` with `/join` and `/get`. The React app never routes it.

**`release.mjs`** (`web/public/release.mjs`) gains:
```js
export const DEFAULT_SUPABASE_URL = "https://awflqeelefizohkgcopn.supabase.co";
/** The only origin trip.html's Content-Security-Policy lets the page connect to. */
export const TRIP_PAGE_CONNECT = "https://awflqeelefizohkgcopn.supabase.co";
/** {tripPages, tripPageEndpoint} for release-config.js: on only with VITE_TRIP_PAGES=1 (any other value but unset
 *  or "" throws); the endpoint is <VITE_SUPABASE_URL or the default>/functions/v1/trip-page and must be on
 *  TRIP_PAGE_CONNECT, else the build fails ("Update trip.html's Content-Security-Policy connect-src"). */
export function tripPageConfig(env) { … }
/** The token in "#<43 base64url characters>", else null. Never from the query. */
export function tripToken(hash) { return typeof hash === "string" && /^#[A-Za-z0-9_-]{43}$/.test(hash) ? hash.slice(1) : null; }
```

**`trip.html`** (structure; one line in the file, as `invite.html`):
```html
<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; connect-src https://awflqeelefizohkgcopn.supabase.co; base-uri 'none'; form-action 'none'; require-trusted-types-for 'script'; trusted-types 'none'">
<meta name="referrer" content="no-referrer"><meta name="robots" content="noindex,nofollow"><title>ClearList — Trip plan</title>
<link rel="icon" href="/favicon.svg" type="image/svg+xml"><link rel="stylesheet" href="/public-site.css"><link rel="stylesheet" href="/trip-page.css">
<script src="/release-config.js" defer></script><script type="module" src="/trip-page.mjs"></script></head>
<body data-page="trip"><header><a class="brand" href="/"><span aria-hidden="true">✓</span> ClearList</a><a href="/get">Get the app</a></header>
<main id="trip" aria-busy="true"><p class="eyebrow">A trip plan, shared with you</p><h1 id="trip-title">Loading the trip…</h1>
<p id="trip-dates"></p><p id="trip-status" role="status"></p><div id="trip-nodes"></div>
<button class="button secondary" id="trip-retry" type="button" hidden>Try Again</button>
<p class="small" id="trip-note" hidden>Read-only. This is the plan as it is now.</p>
<noscript><p>Turn on JavaScript to see this trip plan.</p></noscript></main>
<footer><span>Made with ClearList</span><nav><a href="/privacy">Privacy</a><a href="/support">Support</a></nav></footer></body></html>
```

**About the headers and the title:**
- `frame-ancestors` can't be set in a meta tag. The global `X-Frame-Options: DENY` header already covers framing
  (`_headers:8-11`, `.htaccess:27-31`).
- The **title stays static.** A link-preview fetcher or the browser's history then never shows the trip's name;
  link previews of `/trip#…` show only "ClearList — Trip plan", because the fragment never reaches them.

**`trip-page.mjs`** (ES module, no dependencies; every function pure except the last two):

| Export | Rule |
|---|---|
| `pageEndpoint(config)` | `config.tripPages === true` and `tripPageEndpoint` matching exactly `^https://[a-z0-9]{20}\.supabase\.co/functions/v1/trip-page$` → the endpoint; else null (fail closed, as `site.mjs:19-26` does for release URLs). |
| `loadTrip(fetchImpl, endpoint, token)` | `fetchImpl(endpoint, {method: "POST", headers: {"Content-Type": "application/json"}, body: JSON.stringify({token}), credentials: "omit", referrerPolicy: "no-referrer", cache: "no-store", mode: "cors"})`. 200 with `v === 1` and an array `nodes` → `{state: "ok", page}`; 404 → `{state: "unavailable"}`; 429 → `{state: "busy", retryAfter}`; any other status, malformed JSON or a thrown fetch → `{state: "failed"}`. The URL never carries the token. |
| `layoutTrip(page, {locale, viewerZone})` | The view model: `title` (the root's name), `emoji`, `dates` (`dayRange` of the first and last of the union of every node's days, empty when none), and `sections`, one per shown node in order. **Heading levels:** a trip without stops is one section with no heading of its own, and its days are `h2`. With stops, the root gets a section only when it has days with plans, titled "Not in a stop" (`h2`, its days `h3`). A stop (depth 2) is `h2` with days `h3`; a sub-stop (depth 3) is `h3` with days `h4`. Each section has `level`, `title`, `emoji`, `meta` (its `dayRange` and place, joined with " · "; "No dates yet" without days), `zoneNote` ("Times are local (Europe/Rome)", or "Times are in your time zone" when `tz` is null) and `days`. A leaf shows every day ("Nothing planned" when empty); a node with stops shows only its days with plans. Each day has `title` ("Day n · Tue 2 Jun", where n counts from the union's first day by ISO date arithmetic, as `TripTime.dayNumber`) and `plans`, each with `time` (as `TripText.planTime`, `UtilitiesTripText.swift:126-132`: "10:30–12:00", "10:30 · 1 h 30 min", "10:30" or null, through `Intl.DateTimeFormat(locale, {hour: "numeric", minute: "2-digit", timeZone: tz ?? viewerZone})`), `datetime` (the start instant), `name` and `place`. Durations follow `TripText.duration` (`:88-93`): "1 h 30 min", "45 min", "2 h". Dates are English and built from `formatToParts` in UTC: `headerDate` gives "Tue 2 Jun" (`:37-39`) and `dayRange` gives "Mon 1 – Thu 4 Jun", "Sat 30 May – Tue 2 Jun" or "Wed 30 Dec 2026 – Fri 1 Jan 2027" (`:63-77`). `truncated` → `note: "Some plans aren't shown."` |
| `renderTrip(document, model)` | Builds the DOM with `createElement`, `textContent`, `setAttribute` (`datetime`, `dir="auto"` on every user text, `aria-labelledby`, `class`) and `append`. **Never** `innerHTML`, `outerHTML`, `insertAdjacentHTML`, `document.write`, `eval`, `Function`, `setAttribute("on…")` or `href` built from data. The emoji is a separate `aria-hidden="true"` span. Sections are `<section aria-labelledby>`, days `<hN>` plus an `<ol>`, and each plan an `<li>` holding `<time datetime>`, a name `<span dir="auto">` and a place `<span dir="auto">`. |
| `startTripPage(document, location, config, fetchImpl)` | No endpoint → state `off`, and **no fetch**. No token (`tripToken(location.hash)`) → state `unavailable`, and no fetch. Otherwise it shows `loading`, then `loadTrip`, then renders. Try Again (`#trip-retry`) reloads once per tap. It sets `aria-busy` while loading. Runs at import when `document` exists, with `window.fetch.bind(window)`, `navigator.language \|\| "en-GB"` and `Intl.DateTimeFormat().resolvedOptions().timeZone`. |

**Page states** (`#trip-title` / `#trip-status`):

| State | Title | Status text | Retry |
|---|---|---|---|
| `loading` | Loading the trip… | — | hidden |
| `off` | Trip pages aren't available yet | Ask whoever sent this link to share the trip with you in ClearList. | hidden |
| `unavailable` | This trip link isn't available | It may have been turned off or have expired. Ask whoever sent it for a new link. | hidden |
| `busy` | This trip is busy right now | Lots of people opened this link in the last hour. Try again later. | hidden |
| `failed` | Couldn't load the trip | Check your connection and try again. | shown |
| `ok` | the trip's name (`dir="auto"`) | — | hidden; `#trip-note` shown |

**Safety, in summary:**
- The page makes exactly one request, the POST, beyond same-origin assets. There are no third-party fonts,
  analytics or images, and no cookies (`credentials: "omit"`).
- The CSP plus Trusted Types block injected scripts and DOM sinks even if a builder slipped. `script-src 'self'`
  rules out inline scripts and `eval`.
- `dir="auto"` isolates right-to-left names, and the server's `cleanText` has already stripped bidi overrides.
- The token stays in the address bar, so bookmarking works. It's never written to storage or logs, and never put
  in a query or `Referer`.

## B7. Flags (default off everywhere)

| Tier | Flag | Default | Effect when off | Who flips it |
|---|---|---|---|---|
| Apps | iOS `TripFeatures.webTripLinks` (`UtilitiesTripText.swift:344-348`, beside `dayMap`); Android `TripFeatures.WEB_TRIP_LINKS` (`core/features-logic/…/TripText.kt:445-448`) | `false` | No section in the Share sheet; nothing calls the link RPCs. | A later app release, after §D's smoke checks (one PR flips both). |
| Edge (kill switch) | Supabase secret `TRIP_PAGES` | unset | Every request gets 404 `not_found`; the database isn't touched. | The owner, any time (`supabase secrets set/unset`), with no redeploy. |
| Website | Build env `VITE_TRIP_PAGES=1` (workflow variable `CLEARLIST_TRIP_PAGES`) | unset | `/trip` shows "Trip pages aren't available yet." and makes no request. | The owner, on deploy. |

- **iOS testing switch:** `static var webTripLinks: Bool` is the compile-time constant `false`, except in DEBUG
  builds, where `UserDefaults.standard.bool(forKey: "clearlist.feature.webTripLinks")` (a launch argument
  `-clearlist.feature.webTripLinks YES`) turns it on for testing.
- **Android testing switch:** the `ShareListViewModel` takes `webTripLinksEnabled: Boolean` from Hilt
  (`TripFeatures.WEB_TRIP_LINKS`, or `BuildConfig.DEBUG && <a debug-settings toggle>` if one exists; otherwise
  tests inject `true`).

## B8. App side (iOS reference; Android ports it)

**New `ServicesTripLinks.swift`** (Android `core/data/…/TripLinks.kt`):
```swift
nonisolated struct TripLinkStatus: Equatable { var id: String; var createdAt: Date; var expiresAt: Date }
enum TripLinkTokenStore {            // Keychain account "tripLinkToken.<id lowercased>", as InviteTokenStore
    static func save(_ token: String, forLink id: String); static func token(forLink id: String) -> String?; static func remove(forLink id: String)
}
@MainActor final class TripLinks {
    /// nil = unknown; false = the server has no link RPCs (404 PGRST202 on the probe or a status call).
    private(set) var isAvailable: Bool?
    func status(of rootID: UUID) async throws -> TripLinkStatus?   // rpc clearlist_trip_link_status; "none" → nil
    func create(for rootID: UUID) async throws -> (TripLinkStatus, link: String)  // saves the token; removes the replaced link's
    func turnOff(_ rootID: UUID, link id: String?) async throws    // rpc clearlist_revoke_trip_link; removes the token
}
```

- **Wire calls.** Through `sharingRequest`, as `clearlist_set_rsvp` (`ServicesSupabaseManager.swift:1084`):
  - `POST /rest/v1/rpc/clearlist_trip_link_status` `{"p_list":"<root>"}` → `{"status":"none"}` or
    `{"status":"on","id","created_at","expires_at"}`;
  - `POST /rest/v1/rpc/clearlist_create_trip_link` `{"p_list"}` → `{"id","token","created_at","expires_at"}`;
  - `POST /rest/v1/rpc/clearlist_revoke_trip_link` `{"p_list"}` → `{"status":"none"}`.

  Lowercase UUIDs. The reply timestamps are Postgres JSON (`…+00:00` with microseconds), parsed by
  `SupabaseTimestamp`/`BillWire.stamp` rules.
- **The probe** is a status call on the zero UUID, once per session when the sheet first needs it: `none` →
  available; 404 `PGRST202` → unavailable; anything else → unknown, asked again next time.
- **The link:** `ShareLinks.tripPage(token:)` = `"\(ShareLinks.origin)/trip#\(token)"`
  (`ServicesSupabaseManager.swift:318-325`). Android: `TripLinkSharing.link(token)` beside `InviteSharing`
  (`core/data/…/InviteSharing.kt`), with the same share-text composition as invites.

**The Share sheet** (`ViewsShareListSheet.swift`, states `:7-14`). The section appears only when all of these hold:
- the list is a trip root (`list.isItinerary && list.parentListID == nil`; the sheet is always the root's, M5 §6.3);
- `isOwner` (`:50`);
- signed in;
- `TripFeatures.webTripLinks`;
- `tripLinks.isAvailable != false`.

1. **Shared trip** (`sharedManagement`, `:237-255`): a new `webLinkSection` after `inviteSection`. It's
   `Section` id `trip-web-link` with header "Read-Only Web Page" and footer
   "Anyone with the link can see this trip's stops, days, times, plan names and places in a web browser, but not
   notes, costs, booking references, addresses, ideas or who's going. It stops working 30 days after the trip, or
   when you turn it off." Its rows are a pure state, `WebLinkState.make(status:tokenHere:loading:failed:)`:

   | State | Rows |
   |---|---|
   | loading | "Checking the link…" (secondary). |
   | failed | "Couldn't check the read-only link." with a "Try Again" button (id `trip-web-link-retry`). |
   | off | `Button { Label("Share Read-Only Link", systemImage: "globe") }` (id `trip-web-link-create`): create, then `OutgoingShare.present(urlString: link, message: "Here's the plan for \(list.name):")` (`UtilitiesOutgoingShare.swift:38`). |
   | on, token here | A row (id `trip-web-link-status`): `globe` icon, "Read-only link", detail "On · works until \(expiresAt, .dateTime.day().month(.abbreviated).year())"; trailing send button (`square.and.arrow.up`, 44×44, label "Send read-only link", id `trip-web-link-send`); context menu "Copy Link" (`OutgoingShare.copy`, `:52`). Then `Button(role: .destructive) { Label("Turn Off Link", systemImage: "xmark.circle") }` (id `trip-web-link-revoke`). |
   | on, made elsewhere | The status row with detail "On · made on another device"; `Button("Make a New Link")` (id `trip-web-link-replace`); "Turn Off Link". |

   - **"Turn Off Link" confirms:** title "Turn off the read-only link?", message "The page stops working for
     everyone who has the link.", buttons "Turn Off" (destructive) and "Cancel".
   - **"Make a New Link" confirms:** title "Make a new link?", message "The link you sent before stops working.",
     buttons "Make New Link" and "Cancel". Then create and present.
   - **Errors** use the sheet's existing alert (`:95-102`):
     - "Couldn't make the link. Check your connection and try again.";
     - "Couldn't turn off the link, so it may still work. \(error.localizedDescription)", as the invite revoke
       text (`:349`).
   - **Status loads** in `loadSharedState()` (`:121-138`) for an eligible sheet, after the invites.
2. **Personal trip** (`notSharedYet`, `:171-215`): when eligible, a second `Section` with the same
   "Share Read-Only Link" button (id `trip-web-link-share-first`) and footer
   "Uploads \(list.name) to your ClearList account so the page can show it. Nobody can join unless you send an
   invite link."
   - It runs through `NameGatedAction` as Share does, then `engine.shareList(list, inviteRole: nil)`. **No invite
     is minted.** Then it creates the link, presents the share sheet, and the sheet is in state 3 ("on, token
     here").
   - The engine change: `shareList(_:inviteRole:)` (`ServicesSharedListSyncEngine.swift:551`) and `shareTree`
     (`:2480`) take `inviteRole: String?` and return `ShareInvite?`. With `nil`, the final
     `createShareInvite(root)` is skipped; everything else is the M5 bootstrap. Android:
     `SharedListSyncEngine.shareList(listId, inviteRole: InviteRole? = InviteRole.EDITOR): ShareInvite?` (`:1072`).
   - The sheet's existing caller (`shareNow`, `:217-233`) becomes `invites = invite.map { [$0] } ?? []`.
3. **Stop Sharing** (`dangerSection`, `:519-574`): while the link is on, the confirmation message gains the line
   "The read-only web page stops working too." The server deletes the link by trigger.

Turning the trip back into a list, deleting it, or (owner) moving it into another trip kills the link
server-side. The sheet's next status call shows "off". No other screen changes.

**Strings and identifiers** (iOS first; Android `feature/sharing` `strings.xml`, copied verbatim):

| iOS text | Android name |
|---|---|
| `Read-Only Web Page` | `share_web_link_header` |
| `Anyone with the link can see this trip's stops, days, times, plan names and places in a web browser, but not notes, costs, booking references, addresses, ideas or who's going. It stops working 30 days after the trip, or when you turn it off.` | `share_web_link_footer` |
| `Uploads \(name) to your ClearList account so the page can show it. Nobody can join unless you send an invite link.` | `share_web_link_first_footer` = `Uploads %1$s to …` |
| `Share Read-Only Link` | `share_web_link_create` |
| `Checking the link…` / `Couldn't check the read-only link.` / `Try Again` | `share_web_link_loading` / `share_web_link_status_failed` / the existing retry string |
| `Read-only link` | `share_web_link_row` |
| `On · works until \(date)` / `On · made on another device` | `share_web_link_until` = `On · works until %1$s` / `share_web_link_elsewhere` |
| `Send read-only link` (label) | `share_web_link_send` |
| `Copy Link` | the existing invite string |
| `Turn Off Link` / `Turn off the read-only link?` / `The page stops working for everyone who has the link.` / `Turn Off` | `share_web_link_revoke` / `share_web_link_revoke_title` / `share_web_link_revoke_message` / `share_web_link_revoke_confirm` |
| `Make a New Link` / `Make a new link?` / `The link you sent before stops working.` / `Make New Link` | `share_web_link_replace` / `share_web_link_replace_title` / `share_web_link_replace_message` / `share_web_link_replace_confirm` |
| `Here's the plan for \(name):` | `share_web_link_message` = `Here's the plan for %1$s:` |
| `Couldn't make the link. Check your connection and try again.` | `share_web_link_create_failed` |
| `Couldn't turn off the link, so it may still work. \(error)` | `share_web_link_revoke_failed` = `… %1$s` |
| `The read-only web page stops working too.` | `share_stop_sharing_web_link` |

Identifiers (testTags identical): `trip-web-link`, `trip-web-link-create`, `trip-web-link-share-first`,
`trip-web-link-status`, `trip-web-link-send`, `trip-web-link-revoke`, `trip-web-link-replace`, `trip-web-link-retry`.

**Accessibility:**
- The status row is one element: label "Read-only web link", value its detail, as the invite rows
  (`:312-314`).
- The send button is labelled.
- Destructive actions confirm.
- At Dynamic Type and font scale 2.0, the rows wrap. Screenshots on Android (`ShareListScreenshotTest`: off, on
  here, on elsewhere).

**Android:**
- `feature/sharing`:
  - new `TripWebLinkSection.kt`, rendered from `ShareListSheet.kt`'s `SharedManagement` (`:540`) and
    `NotSharedYet` (`:429`);
  - `ShareListViewModel` (`ShareListState`, `:68`) gains `webLink: WebLinkState` and the actions `createWebLink`,
    `replaceWebLink`, `revokeWebLink`, `sendWebLink` and `copyWebLink`.
- `core/data/…/TripLinks.kt` (status, create and turn-off, with `TripLinkTokenStore`).
- `core/network/…/SupabaseRest.kt`: `tripLinkStatus`, `createTripLink`, `revokeTripLink`.
- `core/network/…/TripLinkTokenStore.kt` (interface and in-memory store, as `InviteTokenStore.kt`), with an
  encrypted implementation in `core/datastore` beside `EncryptedInviteTokenStore`.
- `/trip` links open the browser on both platforms. They aren't in the AASA (`web/public/.well-known/apple-app-site-association`)
  or in Android's App Link paths (`app/src/main/AndroidManifest.xml:64-67`), which is intended.

## B9. Old clients and older servers

- **Older apps** never see links. Their Stop Sharing, trip deletion or "Turn Back into a List" kills a link
  through the triggers and the serving checks. Their edits to the trip show on the page at the next load.
- **A new app (flag on) against a server without the migration:** the status probe gets 404 `PGRST202`, so the
  section is hidden.
- **The website deployed before the function:** the POST fails, so the page shows "Couldn't load the trip".
  Deployed after: unchanged pages; `/trip` is new.
- **A link sent before the website has `/trip`:** the React app's `*` route sends it to `/` (`App.tsx:27`). That's
  why §D deploys the website before the app flag turns on.

## B10. Tests

### B10.1 Backend: `supabase/tests/trip-links.test.mjs` (PGlite; `tripFixture` plus a plain list `L` and a personal trip `P` of Olive's with no shares)
1. `only the trip's owner turns on, reads and turns off its link`:
   - Olive's `create(R)` gives 43 base64url characters, a UUID `id`, `expires_at`; the table's `token_hash` equals
     Node's SHA-256 hex of the token, and no column holds the token;
   - Eddie, Vera, Sam and Xavi get 42501 on create and revoke and `none` on status;
   - anon gets permission denied on all three.
2. `links are for a shared trip's root`: Olive's create on S1, T1, `L`, `P` and a deleted trip each gives 42501
   with the one message.
3. `fifty links are fifty different tokens`: 50 creates on R give 50 distinct tokens and one row at the end.
4. `a new link replaces the old one at once`: create, then create again, gives one row with a new `id`; the first
   token's hash gives `not_found`, the second's `ok`.
5. `clients can't touch the table`: SELECT, INSERT, UPDATE and DELETE as `authenticated` and `anon` → permission
   denied; `relrowsecurity` is true; there are no policies.
6. `the page shows the itinerary and nothing else`:
   - **Fixture:**
     - R's place and zone Europe/Rome; S1 (1–4 Jun 2026, Rome);
     - on 2 Jun, the five plans of the B3 vector, with X crossed out;
     - on 3 Jun, three plans by (sort, id): A' 10:00, U' untimed, X' 09:00 crossed out. Ordering with X' in
       place gives X', U', A', so U', A' are shown. Filtering first would give A', U';
     - a done plan;
     - a plan with notes, link, booking ref, cost, address, coordinates, an assignee and `added_by`;
     - an Idea (no day); a tombstoned plan;
     - T1 under S1; S2 ordered before S1 by `sort_order_in_parent`.
   - **Exact JSON:**
     - `nodes` in pre-order R, S2, S1, T1;
     - each node's key set is exactly `depth,name,emoji,place,tz,start,end,plans`, and each plan's is exactly
       `day,start,end,minutes,name,place`;
     - S1's plans: on 2 Jun D, U, A, E (X absent); on 3 Jun U', A';
     - the done plan present with no done field; the Idea and the tombstone absent;
     - no value anywhere equals a UUID of the fixture, a user's name or email, the notes, the link, the ref or
       the address.
7. `every link that isn't served answers the same`: these all give a `deepEqual`
   `{"status":"not_found"}`:
   - an unknown hash, an uppercase hash, a short hash, `null`;
   - turned off, replaced;
   - R soft-deleted;
   - R's `layout` cleared;
   - Stop Sharing (all `list_shares` of R deleted);
   - Olive pending deletion;
   - expired.
8. `stop sharing, turning back into a list, nesting and deleting the trip delete the link`: the row is gone after
   each of Stop Sharing, clearing `layout` and the soft delete. Sharing again and making R a trip again don't
   revive the old hash.
   - Nesting is defence in depth: M5's guard refuses to nest a shared list (`20261107150000_trips.sql:238-240`),
     so a root with a link can't gain a parent while shared.
   - The test proves the trigger anyway. The service role inserts a link row for Olive's unshared trip R2, the
     owner moves R2 under R, and the row is gone.
9. `expiry follows the trip's end, at most a year after the link`. Status `expires_at` for:
   - a trip ending 4 Jun 2026 at noon → 4 Jul 2026 at noon;
   - no dates → created + 1 year;
   - an end two years out → created + 1 year;
   - S1's dates moved to end 10 Jun → 10 Jul.

   Then the page answers `not_found` when `now()` is past the expiry: the link's `created_at` is set back by the
   service role.
10. `views are limited per link per hour`: 600 views give `ok` and the 601st gives `busy` with
    `1 ≤ retry_after ≤ 3600`; with `window_start` set back 61 minutes, `ok` again; another link is unaffected.
11. `deleting the owner's account removes the links`: delete Olive's `auth.users` row → no rows.
12. `the page is the service role's only`: `authenticated` and `anon` can't EXECUTE `clearlist_trip_page`.

**`trip-links-schema.test.mjs`:** `the file adds only its table, functions, triggers and grants`, with `catalog()`:
- `rel:r:trip_web_links`;
- its constraints (pkey, two FKs, two uniques, two CHECKs) and indexes;
- **no policies**;
- two triggers with their exact definitions;
- eight functions, all definer with `search_path=""`;
- exec:
  - the three owner RPCs for `authenticated` only;
  - `clearlist_trip_page`, `clearlist_owns_shared_trip` and `clearlist_trip_link_expiry` for `service_role`
    only;
  - the two trigger functions for `service_role` (default privileges);
- grants: none for anon or authenticated; nothing else changed; no publication entry.

**Edits:**
- `full-schema.test.mjs`: app surface (`:578`) gains status, create and revoke as the owner; the pending-account
  test (`:400`) gains Pat's refused create.
- ROLLOUT line.

### B10.2 Edge: `supabase/tests/trip-page-handler.test.mjs` (the real handler, a recording store; no network)
1. `the switch off answers not found without reading the body or the store`
2. `only a 43-character token reaches the store, as its SHA-256` — missing, empty, 42, 44 characters, `+/=`,
   `<script>`, non-JSON, an array, a 513-byte body → 404 `{"code":"not_found"}` with no store call. A valid token
   → the store saw the hex hash, never the token.
3. `unknown links and every other refusal look the same` — byte-equal bodies and equal header sets for
   not-found, a bad token, the switch off.
4. `busy carries Retry-After`
5. `a store failure is a 503 and logs nothing about the request` — `console.error` captured: no token, hash or
   origin in any output.
6. `replies are never cached, sniffed, indexed or referred` — every status carries `no-store`, `nosniff`,
   `no-referrer`, `noindex, nofollow` and `Vary: Origin`.
7. `CORS only for the configured origins` — the allowed origin is echoed; `https://evil.test` and none get no
   `Access-Control-Allow-Origin`; `OPTIONS` → 204; `GET` → 405.
8. `the page is a whitelist` — the store returns extra keys (`notes`, `booking_ref`, `user_id`, `id`, `cost_minor`,
   `address`, `lat`) on nodes and plans → absent from the reply.
9. `names are cleaned and bounded` — bidi overrides, C0/C1, zero-width characters and a 250-code-point name →
   cleaned and cut at a grapheme; an empty plan name drops the plan; an empty stop name → "Untitled stop".
10. `days follow each stop's zone` — the M5 §5 vectors:
    - London noon 1–4 Jun → 4 days;
    - 28–30 Mar and 24–26 Oct 2026 (DST) → 3 days each;
    - `2026-05-31T23:30:00Z` → London `2026-06-01`, New York `2026-05-31`;
    - no start → `[]`;
    - a 100-day stop → 92;
    - Pacific/Auckland noon on 15 Jan 2026 (`2026-01-14T23:00:00Z`) → `2026-01-15`.
11. `zones are inherited and an invalid one is ignored` — a sub-stop without `tz` takes its stop's; `Mars/Olympus`
    takes the parent's; no zone anywhere → `tz: null` and UTC days.
12. `plans on a day the stop doesn't have never leave` — a plan on 5 Jun in a 1–4 Jun stop is absent.
13. `the handler serves the real RPC's page` — PGlite with every pending migration, as `scan-allowance.test.mjs`
    runs a handler against SQL (`:160`). A `page` adapter calls `clearlist_trip_page` as the service role.
    Olive's link → 200 with R's nodes; after revoke → 404.

`deno check */index.ts` covers `trip-page/index.ts`.

### B10.3 Website: `web/src/lib/trip-page.test.ts` (vitest, node environment, a fake DOM)
The fake DOM's `innerHTML`, `outerHTML` and `insertAdjacentHTML` setters **throw**.
1. `the token comes only from the fragment` — `#` + 43 → token; `?token=`, `#t=…`, 42/44 characters, `+`, `%2B`,
   empty → null.
2. `nothing is fetched when trip pages are off or the endpoint is wrong` — `tripPages` false, a missing endpoint,
   `http:`, another host, a different path → state `off` and zero fetch calls.
3. `the token is posted, never put in a URL, with no credentials or referrer` — exact `fetch` arguments.
4. `replies map to states` — 200 v1 → ok; 404 → unavailable; 429 → busy; 500, malformed JSON, `v` 2, a thrown
   fetch → failed; Try Again fetches again.
5. `times read in each stop's zone and the reader's clock` — en-GB `10:30–12:00` and en-US `10:30 AM–12:00 PM` for
   Europe/Rome `08:30Z–10:00Z`; `10:30 · 1 h 30 min`; `tz: null` uses the viewer's zone and says
   "Times are in your time zone".
6. `dates read as the app writes them` — "Tue 2 Jun"; ranges in one month, across months and across years; Day
   numbers across stops.
7. `stops nest and leaves show every day` — section levels; "Nothing planned"; "No dates yet"; "Not in a stop" only
   when the root has stops and plans; the truncated note.
8. `plan text is only ever text` — names `<img src=x onerror=alert(1)>`, `</script><script>alert(1)</script>`,
   `javascript:alert(1)`, a right-to-left override → each is exactly an element's `textContent`, `dir="auto"` is
   set, and no attribute but `datetime`/`dir`/`class`/`id`/`aria-*` is ever set.
9. `the page's source uses no HTML sinks` — `trip-page.mjs` doesn't match
   `/innerHTML|outerHTML|insertAdjacentHTML|document\.write|eval\(|new Function|\.on[a-z]+\s*=/`.
10. `trip.html carries the exact policy and no inline code` — the CSP meta equals the §B6 string; its
    `connect-src` equals `TRIP_PAGE_CONNECT`, which equals `new URL(supabaseUrl).origin` from `config.ts:12-13`;
    no inline `<script>` body, `style=` or `on…=`; `noindex,nofollow`; the static title.
11. `the build refuses a Supabase URL the policy doesn't allow` — `tripPageConfig({VITE_TRIP_PAGES: "1", VITE_SUPABASE_URL: "https://other.supabase.co"})`
    throws; `"1"` and the default → the endpoint; unset → off; `"yes"` throws.

`public-pages.test.ts` (extended):
- `has an honest unavailable state…` (`:43-56`) gains `/trip` in `.htaccess` (the rewrite, the `<Files>` CSP,
  `AddType text/javascript .mjs`), `.htaccess` (`/trip` as its own route; there is no `/*` fallback), `_headers` (the `/trip`
  block) and `robots.txt` (`Disallow: /trip`);
- the sitemap doesn't list `/trip`;
- `dev and preview servers…` (`:111-137`): `production` gains `trip`, `trip/` →
  `200 data-page="trip"`, and `trip/abc` stays the app.

`npm test --prefix web && npm run build --prefix web` must pass. The build runs with and without
`VITE_TRIP_PAGES=1`; the second asserts `dist/release-config.js` contains `"tripPages":true`.

### B10.4 iOS

`ClearlistTests/TripLinksTests.swift` (stub transport, as `SharedBillsTests`):
- `statusDecodesOnAndNone`
- `aMissingFunctionHidesTheSection` (404 `PGRST202` → unavailable; 500 → unknown)
- `createdLinksKeepTheirTokenOnThisDeviceOnly` (Keychain account name; `ShareLinks.tripPage` is
  `https://clearl1st.mwbm.io/trip#<token>`)
- `replacingAndTurningOffForgetTheOldToken`
- `webLinkStatesFollowTheTable` (the pure `WebLinkState.make` for every §B8 row, and hidden for non-owners, stops,
  plain lists, the flag off, signed out)
- `stopSharingMentionsTheWebPageOnlyWhileItsOn`

`ClearlistTests/TripSyncTests.swift` gains `sharingATripWithoutAnInviteMintsNone`: with `inviteRole: nil`, the
stub sees the tree upsert and the owner membership, and no `share_invites` POST.

There's no UI test (the section needs a server); the gate's count is unchanged by part B.

### B10.5 Android
- **`core/data`:** `TripLinksTest` (each iOS name); `SharedListSyncEngineTreeTest` gains
  `sharing a trip without an invite mints none`; `TripLinkSharingTest` (link and share text).
- **`core/network`:** `SupabaseRestTest` gains the three RPC bodies (golden JSON).
- **`feature/sharing`:**
  - `ShareListViewModelTest`: the web link states and actions;
  - `ShareListSheetTest`: section visibility and confirmations;
  - `ShareListSourcesTest` (in the style of `EventSourcesTest`): pins §B8's strings and identifiers against
    `ViewsShareListSheet.swift`, and `TripFeatures.webTripLinks` against `UtilitiesTripText.swift`;
  - `ShareListScreenshotTest`: off, on here and on elsewhere, at font scale 1.0 and 2.0.

### B10.6 Mutation targets

| Mutation | Caught by |
|---|---|
| The raw token stored, or the hash taken in the Edge function and the token also sent | backend 1, Edge 2 |
| Token from 16 bytes | backend 1 (length 43), backend 3 |
| Status reveals a non-owner's link | backend 1 |
| Create allowed on a stop, a plain list or an unshared trip | backend 2 |
| Create's upsert keeps the old `id` or hash | backend 4 |
| A SELECT grant on `trip_web_links` | backend 5, schema test |
| One of the serve checks dropped (deleted, root, layout, owner membership, owner active, expiry) | backend 7 (each case) |
| Distinguishable refusals (`revoked`, `expired`) | backend 7 (`deepEqual`), Edge 3 |
| Either trigger dropped, or the `WHEN` reversed | backend 8 |
| Expiry from `created_at` only, or from the root only | backend 9 |
| The rate limit off by one, or missing | backend 10 |
| Crossed-out filtered before ordering, Ideas or tombstones included, a column added to the JSON | backend 6 |
| `clearlist_trip_page` granted to `anon` | backend 12, schema test |
| Edge whitelist replaced by passthrough | Edge 8 |
| Wildcard CORS | Edge 7 |
| `Cache-Control` other than `no-store` | Edge 6 |
| Token logged | Edge 5 |
| Days in UTC for zoned stops | Edge 10 |
| Out-of-range plans kept | Edge 12 |
| `innerHTML` anywhere | web 8, 9 |
| Token read from the query | web 1 |
| CSP loosened | web 10 |
| `credentials: "include"` | web 3 |
| Flag off still fetches | web 2 |
| `shareList(inviteRole: nil)` still minting | iOS/Android `sharingATripWithoutAnInviteMintsNone` |

---

# C. Docs to update (in the same commits as the code)

- **`android/docs/API_CONTRACT.md`:**
  - **§2:**
    - new **§2.12 `plan_votes`** (columns, read-only for clients, server-owned `id`/`updated_at`, the clean-ups,
      the migration);
    - **§2.9 Server-only tables** gains `trip_web_links`.
  - **§3:**
    - **§3.17 `clearlist_set_plan_vote(p_list, p_item, p_voted) → json`** (checks, codes, the row);
    - **§3.18 trip link RPCs** (create, status, revoke; the status-as-probe rule);
    - **§3.19 Edge function `trip-page`** (§B5: request, every reply, headers, CORS, switch, limits, the v1
      shape).
  - **§4:** §4.2 gains the vote binding (trip channels only, after the probe); §4.7 publication gains
    `plan_votes`.
  - **§5:**
    - **§5.21 Plan votes** (probe, pull, RPC body, the outbox's rules);
    - **§5.22 Trip links** (the three RPC calls, the link format, the token store);
    - **§5.16** Prefer summary: votes and links are RPCs (no Prefer header).
  - **§1.6** Account deletion: votes and links go by FK cascade at the Auth delete.
  - **§10:** invariants:
    - votes are absolute per (plan, me), never deleted by clients;
    - vote ops wait for their plan;
    - the vote binding only on trips and after the probe;
    - a link's token never leaves the device that made it, and never goes in a query string.
- **`android/docs/SYNC_SPEC.md`:**
  - new **§13 Plan votes** (§A4 here: model, availability, pull with held `voted = false` rows, realtime and the
    echo rule, outbox, lifecycle, conflicts, Android);
  - **§9.18** lists `PlanVotesTests`, `SharedVotesTests` and `TripLinksTests` with their names;
  - run `python3 tools/test_port_map.py` from `android/` to regenerate `docs/TEST_PORT_MAP.md`.
- **`supabase/ROLLOUT.md`:**
  - add `#   20261107190000_plan_votes` and `#   20261107190100_trip_web_links` to the step A list in version
    order. The list is in "### Step A", ending at `20261107160000_bills` on `0a161acf`, `:125`; concurrent work is
    adding `…160100` and `…200000`/`…200100`. Then fix the file counts and the list of files sorting after the
    drop ("Review and apply the migration plan"). **The SQL tasks add the two list lines themselves**, or the
    rollout-order test (`full-schema.test.mjs:175-185`) fails;
  - a "Plan votes" paragraph and a "Read-only trip pages" section with §D's order, secrets, the Apache notes and
    the smoke checks.
- **`supabase/BACKEND_REVIEW.md`:** two sections in the existing style ("12 November: plan votes (local only, not
  deployed)", "12 November: read-only trip pages (local only, not deployed)"):
  - threat models: member probing, forged votes, DELETE fan-out, token theft, enumeration, scraping, XSS, PII
    leakage;
  - the RPC-only writes;
  - the surrogate key;
  - the clean-up triggers and the `UPDATE OF` note;
  - hash-only tokens;
  - the uniform `not_found`;
  - the view limit;
  - the whitelist in two layers (SQL, Edge);
  - the CSP and Trusted Types.
- **`supabase/functions/delete-account/README.md`:** one line saying votes and trip links go by cascade at the
  Auth delete (no handler change).
- **`web/README.md`:**
  - the first paragraph (`:3-11`) now says the website shows a trip's itinerary **only** through a read-only link
    its owner turned on;
  - a "Read-only trip pages" section: `/trip#<token>`, the function, `VITE_TRIP_PAGES` / `CLEARLIST_TRIP_PAGES`,
    the CSP and its `connect-src` rule, the route files, `.mjs` on Apache, and that nothing is fetched while
    off.
- **`web/src/pages/Legal.tsx`** (a draft for the owner; the website's tests and build rerun):
  - after `:8`, a new paragraph:
    > "If you turn on a read-only web link for a trip, anyone you give the link to can see the trip's stops,
    > dates, times, plan names and places in a web browser, without an account. It never shows notes, costs,
    > booking references, addresses, ideas or the people on the trip. You can turn the link off at any time, and
    > it stops working 30 days after the trip. We don't record who opens it."
  - plus:
    > "On a shared trip, members can vote for ideas. Your votes are visible to the trip's members and are deleted
    > when you leave the trip or delete your account."
  - also amend `:8`'s "Public invitation pages do not display list contents." to add "…; a trip's read-only page
    shows only what its owner chose to share".
- **`android/docs/PLAY_DATA_SAFETY.md`:**
  - votes are "App activity › Other user-generated content", collected, shared with list members only (not with
    third parties), deletable;
  - the web link is a user-initiated transfer, which Play's definition doesn't count as "sharing". Flag it for the
    owner.
- **App Store privacy label:** "Other User Content", linked, app functionality (an owner check).
- **`android/docs/IOS_FEATURE_INVENTORY.md` §6:** the identifiers of §A6 and §B8.
- **`android/STATUS.md`:** a dated log line per Android commit that finishes a part.
- **`docs/plans/2026-11-overnight-report.md`:** decisions (§E), deviations, owner steps.

# D. Owner steps (for the final report)

**Order** (votes and the page are independent; the page's steps 3–7 can wait):
1. **Apply both migrations** with step A (ROLLOUT's staged push). Both are non-destructive. Votes are
   probe-gated, so app builds before or after are safe.
2. **Deploy `trip-page` with `TRIP_PAGES` unset** (`supabase functions deploy trip-page`; `config.toml` sets
   `verify_jwt = false`). It answers 404 to everything.
3. **Deploy the website with the repository variable `CLEARLIST_TRIP_PAGES=1`** to the **dev** docroot first. The
   deploy workflow passes `VITE_TRIP_PAGES: ${{ vars.CLEARLIST_TRIP_PAGES }}`, next to `VITE_RELEASE_URL`
   (`.github/workflows/deploy-website.yml:23-24`). Then do beta and live.
4. **Set the secrets:** `supabase secrets set TRIP_PAGES=on TRIP_PAGE_ORIGINS=https://clearl1st.mwbm.io` (add the
   dev and beta origins while testing there, then remove them).
5. **Smoke-test with a debug build:** iOS `-clearlist.feature.webTripLinks YES`; Android with the injected flag.
6. **Turn on `TripFeatures.webTripLinks`** on both platforms in a later release.
7. **Kill switch, at any time:** `supabase secrets unset TRIP_PAGES`. Every link answers "not available" at once;
   links come back when it's set again, unless turned off.
8. **Review** the privacy text, Data Safety and App Privacy drafts (§C).

**Smoke checks: votes**
- V1: two devices on a staging trip, one a viewer. A vote appears on the other within a few seconds, and the
  board re-sorts on both.
- V2: removing a member deletes their votes live. In the Realtime inspector, a subscriber of **another** trip
  receives at most a DELETE carrying only `id`.
- V3: a trip channel with the 11 bindings joins (no `CHANNEL_ERROR`). The probe returns 200 `[]`.
- V4: a stranger's RPC call gets 403/`42501` `Not a member of this list`.
- V5: a vote made offline lands on reconnect. A vote on a plan added offline lands after the plan.

**Smoke checks: the page**
- W1: make a link on a staging trip; open it on a desktop browser and a phone. Check:
  - the content matches §B1;
  - view-source and the network tab show one POST, and the reply has no notes, refs, costs, addresses, ids or
    names of people.
- W2: turn it off, then reload → "This trip link isn't available". Make a new one → the old link is unavailable.
  Stop Sharing → unavailable. Turn the trip back into a list → unavailable.
- W3: the response headers carry `Cache-Control: no-store`, `X-Robots-Tag` and CORS for the site's origin only.
  An unauthenticated POST works (`verify_jwt = false`).
- W4: Apache:
  - `/trip` rewrites to `trip.html`;
  - `trip-page.mjs` is served as `text/javascript`, and `site.mjs` too;
  - the CSP header is on `/trip`;
  - the browser console shows no CSP or Trusted Types violations.
- W5: script 601 POSTs → the 601st gets 429 with `Retry-After`.
- W6: the function's logs contain no token or hash.
- W7: paste the link into iMessage and WhatsApp. The preview shows only "ClearList — Trip plan", with no trip name.
- W8: a stop in Pacific/Auckland and a no-place trip show the same days as the app.

# E. Decisions

| # | Decision | Rejected | Why |
|---|---|---|---|
| A1 | **Every member votes, viewers included.** | Owners and editors only | Voting edits no plan. A vote is the voter's own row, as RSVPs and bill self-claims are. |
| A2 | One row per (plan, member), absolute `voted`; un-voting is an UPDATE. | Delete on un-vote | Realtime can't filter or authorise DELETEs; an UPDATE goes through RLS per subscriber (M7's "unclaim is an update"). |
| A3 | **Writes only through `clearlist_set_plan_vote`**, which takes `p_list` and refuses a non-member before reading the plan; no table write grants. | Table INSERT/UPDATE with a guard trigger | A smaller surface: no policies to mis-state, no forged `user_id`, and one place for the checks (the RSVP pattern, `20261019120000:39-64`). |
| A4 | **Surrogate random `id` primary key.** | `(item_id, user_id)` key | A clean-up's DELETE event may reach every subscriber of the table; with a random key it names nobody. |
| A5 | **Votes survive scheduling** and show only in Ideas; the server doesn't judge "Ideas". | Clear votes when a plan gets a day | Undo and re-planning keep opinions; "Ideas" needs the stop's zone; no trigger on `list_items`. |
| A6 | **Moving a plan to another stop resets its votes** (copy + delete). | A server move RPC | M5's moves are client copies with immutable `list_id`. A move RPC is a follow-up. |
| A7 | Leaving, removal and Stop Sharing delete the leaver's votes in the tree; a list leaving its trip drops its votes; account deletion cascades. | Anonymise like bills | No one else's data depends on a vote. This is data minimisation (plan §9). |
| A8 | **Order: votes desc, sortOrder, lowercase id; a crossed-out idea weighs 0; my pending vote counts at once.** | Sort by recent votes; crossed-out at the top | Deterministic everywhere, pinned by shared vectors; a struck-through idea isn't a recommendation. |
| A9 | **No voting on personal trips.** | Local votes | One person; nothing to sync. |
| A10 | `SharedVotes`: server rows, a cache and an outbox, the echo rule, ops waiting for their plan, silent drops. Pulls **hold `voted = false` rows**. | Mirror into SwiftData/Room; skip false rows like bills | Bills' D6 reasons; holding false rows keeps their stamps ordering late events. |
| A11 | No voter names in M9. | A "liked by" list | The plan asks only for votes and order; names are a follow-up. |
| A12 | The vote button appears only on Idea cards; viewers get it; there's a context-menu equivalent. | Votes on every card | The plan's "Ideas board". |
| W1 | **Server-made 256-bit token, base64url, SHA-256 at rest, the raw token returned once and kept on the creating device.** | Client-made tokens (as invites) | Entropy guaranteed by the server; hash-only as invites (`20260926090100`). |
| W2 | **The token in the URL fragment, POSTed to the function.** | `?token=` (as `/join`) | Fragments never reach the web server's logs, link-preview fetchers or `Referer`, and POST bodies never reach function URL logs. `/join` needs the query for App Links; `/trip` doesn't. |
| W3 | **One link per trip.** Replace = new token at once; turning it off deletes the row. | Many links, revoked rows kept | One thing to explain and manage; no tokens accumulate. |
| W4 | **Owner only, on a shared trip root.** A personal trip shares first **without an invite**. | Editors too; serving personal backups | A public link is the owner's call. Only a shared tree is live on the server. |
| W5 | **Expiry: 30 days after the trip's last day, at most a year after making it,** read at each view. | A fixed 7 days (invites) | Trips are planned months ahead; the link should outlive the trip a little, not forever. |
| W6 | Dead on Stop Sharing, turning the trip back into a list, nesting it or deleting it: **triggers delete the row** (so nothing revives it), and the RPC re-checks everything. | Serve-time checks only | Re-sharing or re-making a trip mustn't bring back a link the owner thought dead. |
| W7 | **Shown: names, dates, places by name, scheduled plans and times. Never: people, money, booking refs, notes, links, addresses, coordinates, Ideas, votes, done or crossed-out states.** | Showing addresses or done state | Addresses and live progress say where an absent family is; refs and links can manage bookings. |
| W8 | **Ordering in SQL, days in the Edge function, formatting on the page.** Crossed-out plans, Ideas and out-of-range plans never reach a browser. No ids leave. | Send everything and filter in the browser | Order needs crossed-out plans (they hold places); days need zones, which Deno's Intl validates. Nothing private reaches the client. |
| W9 | **Anonymous Edge function `trip-page`,** with the RPC for the service role only. | An anon-granted RPC through PostgREST | One door; headers and CORS controlled; the switch is in front of the database. |
| W10 | **One `not_found` for everything not served;** a per-link limit of 600 views an hour; no IP processing; `no-store`. | IP rate limits, distinguishable errors | No enumeration oracle; no personal data about viewers; turning a link off is instant. |
| W11 | **Flags:** app compile-time (default off), Edge secret (kill switch, default off), website build env (default off). | One runtime flag | Each tier stays dark until the next is deployed; the secret turns everything off without a release. |
| W12 | **Static page, `textContent` only, strict CSP plus Trusted Types, `dir="auto"`, static title, `noindex`, `Disallow: /trip`.** | The React app; `innerHTML` templating | Matches `invite.html`'s model; XSS is blocked twice; previews and history stay generic. |
| W13 | English page; times by the browser's locale in each stop's zone (the viewer's zone when the trip has none). | Pick the owner's locale | The website is English; a no-place trip reads in the reader's zone, as on any phone (M5 §5). |
| N1 | Two migration files, `…190000` and `…190100`. | One file | The features ship and roll back independently. |

# F. Task breakdown (dependency order)

Models follow plan §4 (`:141-166`):
- SQL and RLS: `opus`;
- the shared-list sync engine on each platform: `opus` (plan §4, "Shared-list sync engine changes");
- Edge, web, iOS and Android implementation and tests: `sonnet`;
- docs: `haiku`;
- reviews: `opus`.

Never run Gradle and iOS UI tests at once (plan §4). Each task commits with its platform scope.

| # | Task | Model | Depends on | Runs in parallel with | Files |
|---|---|---|---|---|---|
| T1 | Votes migration and its tests | opus | — | T2–T5 | `supabase/migrations/20261107190000_plan_votes.sql`; `supabase/tests/plan-votes.test.mjs`, `plan-votes-schema.test.mjs`; `full-schema.test.mjs`, `bootstrap.test.mjs`; `supabase/ROLLOUT.md` (the one step A list line, in version order: after `20261107160100_trip_bill_seams` and any `…170000`/`…180000` file, before `20261107200000_bill_extras`) |
| T2 | ~~Trip links migration and its tests~~ **Dropped by the owner on 13 November.** | opus | — (merges after T1: both append to `full-schema.test.mjs` and the ROLLOUT list) | T1, T3–T5 | `supabase/migrations/20261107190100_trip_web_links.sql`; `supabase/tests/trip-links.test.mjs`, `trip-links-schema.test.mjs`; `full-schema.test.mjs`; `supabase/ROLLOUT.md` (one list line, right after T1's) |
| T3 | iOS pure votes logic and vectors | sonnet | — | T1, T2, T4, T5 | `ios/Clearlist/UtilitiesPlanVotes.swift`; `ios/ClearlistTests/PlanVotesTests.swift`, `IdeaOrderVectors.json`; `ServicesTripPlanEdits.swift` (`ideas(of:days:tallies:)`) |
| T4 | ~~Edge function `trip-page` (stubbed store), then the real-RPC test~~ **Dropped by the owner on 13 November.** | sonnet | design only; the last test (B10.2 #13) after T2 | T1–T3, T5 | `supabase/functions/trip-page/{handler.ts,days.ts,index.ts}`; `supabase/config.toml`; `supabase/tests/trip-page-handler.test.mjs` |
| T5 | ~~Website `/trip` page, flag and routes~~ **Dropped by the owner on 13 November.** | sonnet | design only (B5's v1 reply) | T1–T4 | `web/public/{trip.html,trip-page.mjs,trip-page.css,release.mjs,_headers,.htaccess,robots.txt}`; `web/vite.config.ts`; `web/src/App.tsx` (comment); `web/src/lib/trip-page.test.ts`, `public-pages.test.ts`; `.github/workflows/deploy-website.yml` |
| T6 | Backend and web security review (T1, T2, T4, T5 diffs): RLS, grants, enumeration, leakage, CSP, XSS | opus | T1, T2, T4, T5 | T7, T10 | review only; fixes go back to the owning task's files |
| T7 | iOS `SharedVotes` and engine glue, `shareList(inviteRole: nil)` | opus | T1, T3 | T6, T10 | `ios/Clearlist/ServicesSharedVotes.swift`; `ServicesSharedListSyncEngine.swift` (bindings, `refreshVotes`, `catchUpVotes`, `votesBecameAvailable`, `handleRemoteChange`, `forget`, account lifecycle, `isItemOnServer`, `flushQueues`, `shareList`/`shareTree`); `ServicesSupabaseManager.swift` (the vote RPC through `billRequest`, the probe, the pull); `ios/ClearlistTests/SharedVotesTests.swift`, `TripSyncTests.swift` |
| T8 | iOS votes UI and UI tests | sonnet | T3, T7 | T9, T11 | `ViewsPlanCard.swift`, `ViewsStopAgendaView.swift`, `ServicesTripSeed.swift`; `ios/ClearlistUITests/TripVotesUITests.swift` |
| T9 | ~~iOS trip links (store, sheet section, personal-trip path, flag)~~ **Dropped by the owner on 13 November.** | sonnet | T2, T7 (`shareList` API, `ServicesSupabaseManager.swift`) | T8, T11 | `ios/Clearlist/ServicesTripLinks.swift`; `ServicesSupabaseManager.swift` (`ShareLinks.tripPage`, the three RPCs); `ViewsShareListSheet.swift`; `UtilitiesTripText.swift` (`TripFeatures.webTripLinks`); `ios/ClearlistTests/TripLinksTests.swift` |
| T10 | Android pure votes logic and vectors | sonnet | T3 | T6, T7 | `android/core/features-logic/…/PlanVotes.kt`, `TripPlanEdits.kt`; its tests and `src/test/resources/IdeaOrderVectors.json`; `android/app/src/test/…/PlanVoteVectorsSourcesTest.kt` |
| T11 | Android `SharedVotes`, engine glue, REST, bindings, `shareList(inviteRole = null)` | opus | T7, T10 | T8, T9 | `android/core/data/…/SharedVotes.kt`, `SharedListSyncEngine.kt`; `core/network/…/SupabaseRest.kt`, `RealtimeClient.kt` (`voteBindings`), `VoteRows.kt`; `app/…/di/SyncModule.kt`; tests `SharedVotesTest`, `SharedListSyncEngineTreeTest`, `RealtimeClientTest` |
| T12 | Android votes UI | sonnet | T8, T10, T11 | T13 (code only; run Gradle one at a time) | `android/feature/trip/…/{PlanCard.kt,StopAgendaScreen.kt,TripState.kt,TripViewModel.kt}`, `res/values/strings.xml`; `core/designsystem/…/icon/SfSymbolDrawables.kt`, `res/drawable/ic_sym_thumb_up*.xml`; `TripScreenTest`, `TripSourcesTest`, `TripScreenshotTest` and baselines |
| T13 | ~~Android trip links~~ **Dropped by the owner on 13 November.** | sonnet | T9, T11 (`SupabaseRest.kt`, `shareList`) | T12 (code only) | `android/core/data/…/TripLinks.kt`, `TripLinkSharing.kt`; `core/network/…/TripLinkTokenStore.kt`, `SupabaseRest.kt`; `core/datastore/…/EncryptedTripLinkTokenStore.kt`; `app/…/di/StorageModule.kt`; `core/features-logic/…/TripText.kt` (`WEB_TRIP_LINKS`); `feature/sharing/…/{TripWebLinkSection.kt,ShareListSheet.kt,ShareListViewModel.kt}`, `res/values/strings.xml`; their tests and screenshots |
| T14 | Client adversarial review: wire rules, sync (echo, waits, forget), iOS/Android parity, accessibility, tests that would pass on broken code | opus | T8, T9, T12, T13 | T15a | review only |
| T15a | Backend and web docs | haiku | T6 | T14 | `android/docs/API_CONTRACT.md` (§2.9, §2.12, §3.17–§3.19, §4.2, §4.7, §5.21, §5.22, §5.16, §1.6, §10); `supabase/ROLLOUT.md` (prose, counts, smoke checks); `supabase/BACKEND_REVIEW.md`; `supabase/functions/delete-account/README.md`; `web/README.md`; `web/src/pages/Legal.tsx` (draft; rerun the website's tests and build) |
| T15b | Client docs | haiku | T14 | — | `android/docs/SYNC_SPEC.md` (§13, §9.18; regenerate `docs/TEST_PORT_MAP.md`); `android/docs/IOS_FEATURE_INVENTORY.md` §6; `android/docs/PLAY_DATA_SAFETY.md`; `android/STATUS.md`; `docs/plans/2026-11-overnight-report.md` |

**Gates** (plan §8, `:657-679`):
1. Backend: `node --test --test-concurrency=1 supabase/tests/*.test.mjs` and `cd supabase/functions && deno check */index.ts`,
   after T1/T2/T4. Run the backend after the other gates, because of the load-sensitive link test
   (`docs/plans/2026-11-overnight-report.md:384-386`).
2. Website: `npm test --prefix web && npm run build --prefix web`, after T5 and T15a.
3. iOS: unit tests after T3/T7/T9; `bash ios/scripts/check.sh` with Gradle idle, after T8 (+2 UI tests).
4. Android: `./gradlew check --console=plain --continue`, after T10–T13.
5. The `opus` reviews T6 and T14, with fixes re-gated.

**Commits:**
- `feat(supabase): plan votes and read-only trip links`;
- `feat(web): read-only trip page behind a flag`;
- `feat(ios): …`, `feat(android): …`;
- `docs: …`.

Every commit message ends with the `Co-Authored-By` line.

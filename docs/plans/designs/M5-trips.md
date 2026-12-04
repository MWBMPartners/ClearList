# M5 design: trips and itineraries (nested lists, with days you can open)

Design for plan §6 M5 (`docs/plans/2026-11-holidays-itineraries-bills.md:355-453`), with §1 "older app
versions must keep working" (`:52-59`), §5 Time (`:198-200`) and the parts of M6 and M9 that build on
it (`:455-475`, `:585-634`). Builders implement this without more design decisions. Order: backend and
iOS model/sync in parallel, then iOS screens, then Android, then docs.

Citations are `file:line` at `52a342c8`. M1's backend and iOS are in that commit; M2, M3 and M4 are
designed (`docs/plans/designs/M2-cross-out.md`, `M4-places-weather.md`) but not committed. Rebase onto
them, then re-find each anchor by the symbol named next to it. iOS paths are relative to
`ios/Clearlist/` unless they start with `ClearlistTests/`; Android paths are relative to `android/`, and
`…/` is `src/main/kotlin/com/mwbm/clearlist/<module path>/`.

**Numbering.** Migration **`20261107150000_trips.sql`** (one file), Room **version 5**
(`MIGRATION_4_5`). M7 takes `20261107160000`/Room 6.

**Reused, not redefined:** M4's `Place`, `ServerBounds.place`/`coordinate`, `SyncedPlace`, the `place_*`
CHECKs, `eventEndDate`/`effectiveEventEnd`, `effectivePlace`, `EventRange.days`, `WeatherRequest.trip`,
`WeatherStore`, `WeatherConditions`, `TemperatureText`, `PlaceSearchView`/`PlaceSearchPage`; M1's
`link`, `columnGroups`, `MinorUnits`; M2's `crossedOutAt`/`crossedOutBy`, `isOpen` and the cross-out
gesture; M3's flip-clock view (called `FlipClock` below; use whatever name M3 ships).

**In scope:** the trip tree (layout, parent, root, order), plan fields on items, nested sharing and its
RLS, the sync engine for trees, derived days, the Trip overview, Stop and Day screens, the plan add-bar
parser (on-device), re-flow, the Plan section of Item Details, and the M6 column `travel_mode_to_next`
(column, field and sync only).

**Not in scope:** travel gaps and "leave by" (M6, which gets an empty `TravelGapSlot` hook), the day
map, Live Activities, booking import, votes, optimise, `.ics`, the web page (M9), and trips on the
Watch, widgets, Siri and share-out text.

---

## 0. The model in one paragraph

A **trip** is an ordinary list whose new optional `layout` is `"itinerary"` (`listType` is untouched,
and no enum gains a case). It can hold **stops**: lists whose `parentListID` is the trip, and **sub-stops**
whose parent is a stop. Every list below the top carries `rootListID` (the trip) and
`sortOrderInParent`. A tree is at most 3 deep, all of it has **one owner**, and only that owner shapes
it. Every stop is stored with `isArchived = true` ("filed under the trip"), so every list surface of old
and new builds that doesn't know about trips (Home, widgets, Watch, Siri, pickers, reminders, recurring
resets, backup) skips it, and older iPhones show stops only in their Archive (§3.3). Items in trips are
**plans**: an optional local day (`dayDate`, `"yyyy-MM-dd"`, nil = Ideas), an optional start instant
with an end or a duration, a Place, a booking reference, a cost in minor units with a currency, and
M6's travel mode. Days are derived from each stop's date range in the stop's time zone and are never
stored. Sharing a trip shares the whole tree: membership rows exist **only on the root**, and every
policy on list content asks one helper, `clearlist_tree_role(list)`, which resolves a list to its root.
Old member clients enumerate shared lists through their own membership rows, so they see the trip and
its own items, never its stops.

---

## 1. Data model

### 1.1 List fields (all three tiers)

| Field | Swift (`ClearList`) | Kotlin (`ClearList` / entity) | Column (`grocery_lists`) | Rule |
|---|---|---|---|---|
| layout | `layout: String? = nil` | `layout: String?` | `layout text` CHECK `^[a-z]{1,32}$` | `"itinerary"` = trip or stop. Any other value reads as nil (an ordinary list) on new clients; the CHECK keeps the column open for later layouts. |
| parent | `parentListID: UUID? = nil` | `parentListId: UUID?` | `parent_list_id uuid` FK `grocery_lists(id)` ON DELETE CASCADE | nil = top level |
| root | `rootListID: UUID? = nil` | `rootListId: UUID?` | `root_list_id uuid` FK `grocery_lists(id)` ON DELETE CASCADE | nil exactly when parent is nil; otherwise the parent's root, or the parent when the parent is a root. The server computes it (§1.5). |
| order | `sortOrderInParent: Int? = nil` | `sortOrderInParent: Int?` | `sort_order_in_parent integer` CHECK −1 000 000…1 000 000 | among siblings; nil reads as 0; nil at the top level |

Derived (iOS `ModelsTrip.swift`, Android `core/features-logic` `TripTree.kt`):
- `isItinerary` = `layout == "itinerary"`.
- `isTripNode` = `isItinerary || parentListID != nil` (a child with an unknown layout is still a stop).
- `isStop` = `parentListID != nil`.
- `treeRootID` = `rootListID ?? id`.

**Invariants** (the server enforces 1-6, the apps keep 7-8):
1. A child's parent is a trip node owned by the **same user** (`user_id`).
2. Depth ≤ 3: a root (1), its stops (2), their sub-stops (3).
3. `root_list_id` is consistent: NULL for a top-level list, else the parent's root (or the parent).
4. Only a list **without children** can change parent (in, out or across). So there are no cycles,
   ancestors never move under their descendants, and no subtree ever needs its root rewritten.
5. A list with `list_shares` rows (a shared list) can't move into a tree. A stop can never have
   `list_shares` rows or invites.
6. A tree has at most 50 live lists (the root plus 49), so a realtime `in` filter fits (§4.5).
7. A child is stored with `isArchived = true` and `archiveReason = "In a trip"`. New builds never read
   a child's `isArchived` or `archiveReason`: the trip's archive state is the root's.
8. A child's `layout` is `"itinerary"` (the server forces it, §1.5).

Parent delete: soft-deleting a list (owner-only `deleted_at`) soft-deletes its live children and
tombstones their items, on the server, by trigger (§1.5). A hard delete (owner `DELETE`, or the owner's
account deletion through `user_id`'s cascade) cascades through both FKs.

### 1.2 Plan fields on items (all three tiers)

| Group | Swift (`ListItem`) | Kotlin (`ListItem`) | Column (`list_items`) | Rule (`ServerBounds`, §1.6) |
|---|---|---|---|---|
| **times** | `startAt: Date? = nil` | `startAt: Instant?` | `start_at timestamptz` | whole seconds (`epochSeconds`) |
| | `endAt: Date? = nil` | `endAt: Instant?` | `end_at timestamptz` | nil without a start, before it, or more than 7 days after it |
| | `durationMinutes: Int? = nil` | `durationMinutes: Int?` | `duration_minutes integer` CHECK 1…10080 | outside 1…10080 → nil; nil whenever `endAt` is set |
| | `dayDate: String? = nil` | `dayDate: String?` | `day_date date` | a real date `yyyy-MM-dd`, years 1970…9999, else nil (the plan goes to Ideas) |
| **place** | `placeName`, `placeAddress`, `placeLatitude`, `placeLongitude`, `placeMapsID`, `placeTimeZoneID` (all `String?`/`Double?` `= nil`); accessor `place: Place?` | `place: Place?` (entity: six flat columns, as M4 §1.3) | `place_name`, `place_address`, `place_lat`, `place_lng`, `place_maps_id`, `place_tz` | M4 §1.1 exactly (`ServerBounds.place`). No `event_place` rule: items have no legacy text. |
| **cost** | `costMinor: Int? = nil` (64-bit) | `costMinor: Long?` | `cost_minor bigint` CHECK 0…1 000 000 000 | M7's `maxMinor`; outside → the pair is nil |
| | `currency: String? = nil` | `currency: String?` | `currency text` CHECK `^[A-Z]{3}$` | uppercased ASCII letters, else the pair is nil; pair CHECK `(cost_minor IS NULL) = (currency IS NULL)` |
| booking | `bookingRef: String? = nil` | `bookingRef: String?` | `booking_ref text` CHECK 1…200, no C0/C1 controls | trimmed; runs of whitespace and line breaks become one space; controls removed; cut to 200 scalars at a grapheme; empty → nil |
| travel (M6) | `travelModeToNext: String? = nil` | `travelModeToNext: String?` | `travel_mode_to_next text` CHECK `^[a-z]{1,16}$` | 1…16 ASCII lowercase, else nil. Known: `walk`, `drive`, `transit`; others read as "the trip's default" (M6) |

**Decision: `travelModeToNext` is added now.** It's one nullable column, one field and one wire key,
and adding it in M5 saves M6 a migration, a Room version and a CloudKit schema deploy. M5 has no UI
for it; M6 builds the gap row.

**Plan invariants** (apps; the server keeps only the time rules):
- A plan sits in Ideas when `dayDate == nil`, else under that day.
- When `dayDate` and `startAt` are both set, writers keep `TripTime.localDate(startAt, zone) == dayDate`
  (§5). A plan moved to Ideas keeps its times, so its time of day survives a later drop on a day.
- The quantity, unit, category and price of a plan are untouched (they still sync; the Plan UI hides them).

### 1.3 iOS (SwiftData, CloudKit-mirrored)

`ModelsList.swift`, after `reminderDate` (`:137`):

```swift
/// How the list is shown: nil for a plain list, "itinerary" for a trip or a stop (`TripLayout`).
/// Unknown values read as a plain list. Optional, no enum: older builds keep decoding.
var layout: String? = nil
/// The trip or stop this list sits in; nil at the top level. A plain id, not a relationship:
/// CloudKit can deliver a stop before its trip, and older builds must be able to delete either alone.
var parentListID: UUID? = nil
/// The trip at the top of this list's tree; nil at the top level.
var rootListID: UUID? = nil
/// Order among the parent's stops (nil reads as 0).
var sortOrderInParent: Int? = nil
```

`ModelsListItem.swift`, after `link` (`:39`): the fields of §1.2 in that order, each
`var … : T? = nil` with a one-line doc comment, none added to `init`.

- All optional with nil defaults, no enum, no relationship, no `init` parameter: an additive CloudKit
  change. Older builds ignore the new keys.
- **Owner step:** deploy the CloudKit schema to Production before a build with them ships. New keys:
  `CD_ClearList`: `CD_layout`, `CD_parentListID`, `CD_rootListID`, `CD_sortOrderInParent`;
  `CD_ListItem`: `CD_startAt`, `CD_endAt`, `CD_durationMinutes`, `CD_dayDate`, `CD_placeName`,
  `CD_placeAddress`, `CD_placeLatitude`, `CD_placeLongitude`, `CD_placeMapsID`, `CD_placeTimeZoneID`,
  `CD_bookingRef`, `CD_costMinor`, `CD_currency`, `CD_travelModeToNext`.

New file **`ModelsTrip.swift`** (nonisolated value helpers plus `@MainActor` edits):

```swift
enum TripLayout { static let itinerary = "itinerary"; static let filedReason = "In a trip"; static let maxDepth = 3; static let maxLists = 50 }

extension ClearList {
    var isItinerary: Bool { layout == TripLayout.itinerary }
    var isTripNode: Bool { isItinerary || parentListID != nil }
    var isStop: Bool { parentListID != nil }
    var treeRootID: UUID { rootListID ?? id }
    /// Files a list under its trip (invariant 7), writing only what changes.
    func fileUnderTrip() { if !isArchived { isArchived = true }; if archiveReason != TripLayout.filedReason { archiveReason = TripLayout.filedReason } }
}

extension ListItem {
    /// The plan's place (raw): nil unless name and both coordinates are set. The setter writes only what changes.
    var place: Place? { get set }
    var isPlan: Bool { list?.isTripNode == true }
    /// The plan's end: `endAt`, else start + duration, else start (M6 uses the same rule).
    var planEnd: Date? { … }
}

/// Pure queries over a fetched array of lists (no SwiftData fetches inside, so tests pass arrays).
nonisolated enum TripTree {
    static func children(of id: UUID, in lists: [ClearList]) -> [ClearList]   // live (not deleted locally), by (sortOrderInParent ?? 0, eventDate ?? .distantFuture, id.uuidString)
    static func descendants(of id: UUID, in lists: [ClearList]) -> [ClearList] // breadth-first: depth 2 before depth 3
    static func depth(of list: ClearList, in lists: [ClearList]) -> Int       // 1, 2 or 3 (a missing parent counts as a root above)
    static func tree(rootID: UUID, in lists: [ClearList]) -> [ClearList]      // root first, then descendants by depth
    /// Lists whose root (or parent) isn't on this device: CloudKit not there yet, or deleted by an older build.
    static func orphans(in lists: [ClearList]) -> [ClearList]
    static func canAddChild(to parent: ClearList, in lists: [ClearList]) -> Bool // depth(parent) < 3 && tree count < 50
}

@MainActor enum TripTreeEdits {
    static func makeTrip(_ list: ClearList)                                   // layout = itinerary; markAsUpdated
    static func turnBackIntoList(_ list: ClearList, in lists: [ClearList]) -> Bool // only without live children; layout = nil
    /// A new stop under `parent`: name, place (both eventPlace and place, M4 §4.1), first and last day at local noon (§5),
    /// layout itinerary, parent/root ids, sortOrderInParent = max(siblings) + 1, filed, backupAccountScope and the sharing
    /// fields (isSharedRemotely, sharedAccountScope, shareRole "owner", shareOwnerId) copied from the root.
    static func addStop(named: String, place: Place?, firstDay: String, lastDay: String, under parent: ClearList,
                        lists: [ClearList], in context: ModelContext) -> ClearList
    /// Moves an existing top-level, unshared, childless list of the same owner into a tree (invariant 4/5).
    static func moveIntoTrip(_ list: ClearList, under parent: ClearList, lists: [ClearList]) -> Bool
    /// The leaf goes to the top level: parent/root/order nil, isArchived false, archiveReason nil.
    static func moveOutOfTrip(_ list: ClearList, lists: [ClearList]) -> Bool
    /// The list and every descendant, deepest first (what a delete removes).
    static func subtree(of list: ClearList, in lists: [ClearList]) -> [ClearList]
    /// New ids for a whole tree and its items, with parent/root rewritten through the same map (Stop Sharing, §4.7).
    static func reidentify(_ tree: [ClearList]) -> [UUID: UUID]
    /// Plans move between stops as a copy plus a delete (list_id is immutable on the wire, §4.8).
    static func movePlan(_ item: ListItem, to stop: ClearList, day: String?, in context: ModelContext) -> ListItem
}
```

`ListTemplates.copy(of:)` (`ModelsList.swift:545`) also copies the §1.2 fields (used by `movePlan`;
other callers copy plain lists, where they are nil). Trips are not offered "Save Copy as Template",
"Start List from Template", Permanent, recurrence, reminders or "Scan Receipt" (§6.2).

`SharedCopyDeduplicator.adopt` (`ServicesSharedListSyncEngine.swift:1899`) also copies the four
structure fields and `layout` from `current` to the survivor.

### 1.4 Android (Room version 5)

- **Domain** (`core/model`): `ClearList` gains `layout`, `parentListId: UUID?`, `rootListId: UUID?`,
  `sortOrderInParent: Int?` (after M4's `place`); `ListItem` gains the §1.2 fields with
  `place: Place?` and `dayDate: String?` (kept as the wire string, so iOS and Android compare the same
  value), after `link`.
- **Entities** (`core/database/…/entity/ListEntities.kt`): `ClearListEntity` (`:42`) gains the four
  columns and `indices = [Index("id"), Index("accountScope", "rootListId"), Index("accountScope", "parentListId")]`;
  `ListItemEntity` (`:105`) gains `startAt: Instant?`, `endAt: Instant?`, `durationMinutes: Int?`,
  `dayDate: String?`, the six place columns (as M4 §1.3, flat), `bookingRef`, `costMinor: Long?`,
  `currency`, `travelModeToNext`. Both `toDomain`/`toEntity` map them. No Room FK between lists (a
  subtree is deleted in one transaction by `SharedListStore.deleteSubtree`, §8).
- **Version:** `ClearlistDatabase.VERSION` (`ClearlistDatabase.kt:119`) becomes **5**; export
  `schemas/…ClearlistDatabase/5.json`.
- **Migration** (`ClearlistMigrations.kt`, after `MIGRATION_3_4`; add it to `all`):

```kotlin
/** M5: trips (iOS ClearList.layout/parentListID/rootListID/sortOrderInParent) and plan fields on items (ModelsListItem.swift). */
internal val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(connection: SQLiteConnection) {
        for (column in listOf("layout TEXT", "parentListId TEXT", "rootListId TEXT", "sortOrderInParent INTEGER")) {
            connection.execSQL("ALTER TABLE lists ADD COLUMN $column")
        }
        for (column in listOf("startAt TEXT", "endAt TEXT", "durationMinutes INTEGER", "dayDate TEXT", "placeName TEXT",
                              "placeAddress TEXT", "placeLatitude REAL", "placeLongitude REAL", "placeMapsId TEXT",
                              "placeTimeZoneId TEXT", "bookingRef TEXT", "costMinor INTEGER", "currency TEXT", "travelModeToNext TEXT")) {
            connection.execSQL("ALTER TABLE list_items ADD COLUMN $column")
        }
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_lists_accountScope_rootListId` ON `lists` (`accountScope`, `rootListId`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_lists_accountScope_parentListId` ON `lists` (`accountScope`, `parentListId`)")
    }
}
```
  The column types must match the existing converters (`Instant` and `UUID` are stored as they are for
  `eventDate` and `id`; check the v4 schema JSON and use the same affinity).

### 1.5 Server: migration `20261107150000_trips.sql`

The complete file. House style as `20261107120000_item_links.sql` and M4 §1.4: comments say why,
`SET search_path = ''`, qualified names, grants restated.

```sql
-- Trips and itineraries (holiday plan M5, 7 November 2026). A list can be a
-- trip (layout 'itinerary') holding stops, and stops can hold sub-stops: at
-- most three levels, one owner for the whole tree. Items gain plan fields: a
-- local day, times, a place, a booking reference, a cost and the travel mode
-- to the next plan (M6).
--
-- Sharing a trip shares the whole tree. Memberships (list_shares) and invites
-- exist only on the root, and every policy on list content resolves a list to
-- its root (clearlist_tree_role). Older apps enumerate shared lists through
-- their own list_shares rows, so they see the trip and its own items, never
-- its stops. Only the owner shapes a tree; a non-owner's write keeps the old
-- shape, as grocery_lists_guard_owner_columns does for pin/archive/delete.
--
-- Step A. Non-destructive: nullable columns with CHECKs, three trigger
-- functions, two helpers, rewritten policy expressions with the same meaning
-- for every existing list (root_list_id is NULL everywhere until a client
-- makes a tree), and three function bodies that now resolve the root. Apps
-- send the new columns only once a list or item uses them; older apps never
-- send them. Realtime publishes both tables without a column list, so the new
-- columns reach subscribers with no publication change.

-- ── Tree columns ────────────────────────────────────────────────────────────

ALTER TABLE public.grocery_lists
  ADD COLUMN layout text CONSTRAINT grocery_lists_layout_format CHECK (layout ~ '^[a-z]{1,32}$'),
  ADD COLUMN parent_list_id uuid
    CONSTRAINT grocery_lists_parent_fk REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  ADD COLUMN root_list_id uuid
    CONSTRAINT grocery_lists_root_fk REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  ADD COLUMN sort_order_in_parent integer
    CONSTRAINT grocery_lists_sort_order_in_parent_range CHECK (sort_order_in_parent BETWEEN -1000000 AND 1000000),
  -- A root has neither; a child has both, and neither is itself.
  ADD CONSTRAINT grocery_lists_tree_shape CHECK (
    (parent_list_id IS NULL) = (root_list_id IS NULL)
    AND (parent_list_id IS NOT NULL OR sort_order_in_parent IS NULL)
    AND parent_list_id IS DISTINCT FROM id
    AND root_list_id IS DISTINCT FROM id);

-- Tree pulls (root_list_id=eq.<root>), size checks and the FK cascades.
CREATE INDEX idx_grocery_lists_root ON public.grocery_lists (root_list_id) WHERE root_list_id IS NOT NULL;
CREATE INDEX idx_grocery_lists_parent ON public.grocery_lists (parent_list_id) WHERE parent_list_id IS NOT NULL;

-- ── Plan columns ────────────────────────────────────────────────────────────

ALTER TABLE public.list_items
  ADD COLUMN start_at timestamptz,
  ADD COLUMN end_at timestamptz,
  ADD COLUMN duration_minutes integer
    CONSTRAINT list_items_duration_range CHECK (duration_minutes BETWEEN 1 AND 10080),
  ADD COLUMN day_date date
    CONSTRAINT list_items_day_date_range CHECK (day_date BETWEEN DATE '1970-01-01' AND DATE '9999-12-31'),
  ADD COLUMN place_name text
    CONSTRAINT list_items_place_name_length CHECK (char_length(place_name) BETWEEN 1 AND 200),
  ADD COLUMN place_address text
    CONSTRAINT list_items_place_address_length CHECK (char_length(place_address) BETWEEN 1 AND 500),
  ADD COLUMN place_lat double precision
    CONSTRAINT list_items_place_lat_range CHECK (place_lat BETWEEN -90 AND 90),
  ADD COLUMN place_lng double precision
    CONSTRAINT list_items_place_lng_range CHECK (place_lng BETWEEN -180 AND 180),
  ADD COLUMN place_maps_id text
    CONSTRAINT list_items_place_maps_id_format CHECK (place_maps_id ~ '^[!-~]{1,200}$'),
  ADD COLUMN place_tz text
    CONSTRAINT list_items_place_tz_format
    CHECK (char_length(place_tz) <= 64 AND place_tz ~ '^[A-Za-z][A-Za-z0-9_+-]*(/[A-Za-z0-9_+-]+){0,2}$'),
  ADD COLUMN booking_ref text
    CONSTRAINT list_items_booking_ref_format
    CHECK (char_length(booking_ref) BETWEEN 1 AND 200 AND booking_ref !~ '[\u0001-\u001f\u007f-\u009f]'),
  ADD COLUMN cost_minor bigint
    CONSTRAINT list_items_cost_range CHECK (cost_minor BETWEEN 0 AND 1000000000),
  ADD COLUMN currency text
    CONSTRAINT list_items_currency_format CHECK (currency ~ '^[A-Z]{3}$'),
  ADD COLUMN travel_mode_to_next text
    CONSTRAINT list_items_travel_mode_format CHECK (travel_mode_to_next ~ '^[a-z]{1,16}$'),
  -- As grocery_lists_place_complete (20261107140000): a name and both coordinates, or nothing.
  ADD CONSTRAINT list_items_place_complete CHECK (
    (place_name IS NULL) = (place_lat IS NULL)
    AND (place_lat IS NULL) = (place_lng IS NULL)
    AND (place_name IS NOT NULL OR (place_address IS NULL AND place_maps_id IS NULL AND place_tz IS NULL))),
  ADD CONSTRAINT list_items_cost_pair CHECK ((cost_minor IS NULL) = (currency IS NULL));

-- An end needs a start and can't precede it or run past a week; with an end,
-- a duration is redundant. Dropped rather than refused, so a stale offline
-- edit from any app version can't fail on every retry (M4 decision 3). The
-- apps apply the same rule first (ServerBounds.planTimes).
CREATE FUNCTION public.list_items_plan_times() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  IF NEW.end_at IS NOT NULL AND (NEW.start_at IS NULL OR NEW.end_at < NEW.start_at
                                 OR NEW.end_at > NEW.start_at + interval '7 days') THEN
    NEW.end_at := NULL;
  END IF;
  IF NEW.end_at IS NOT NULL AND NEW.duration_minutes IS NOT NULL THEN
    NEW.duration_minutes := NULL;
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.list_items_plan_times() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER list_items_plan_times BEFORE INSERT OR UPDATE OF start_at, end_at, duration_minutes
  ON public.list_items FOR EACH ROW EXECUTE FUNCTION public.list_items_plan_times();

-- ── Who may reach a list: its tree's root decides ───────────────────────────

-- The caller's role on the tree p_list belongs to: 'owner' for the owner (the
-- whole tree has one owner), else their list_shares role on the root, else
-- NULL. Policies call it per row: one primary-key lookup and one unique-index
-- lookup, as is_list_owner + is_list_member cost before. It answers only for
-- auth.uid(), so it can't probe anyone else's membership.
CREATE FUNCTION public.clearlist_tree_role(p_list uuid) RETURNS text
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT CASE WHEN l.user_id = (SELECT auth.uid()) THEN 'owner'
              ELSE (SELECT s.role FROM public.list_shares s
                    WHERE s.list_id = COALESCE(l.root_list_id, l.id) AND s.user_id = (SELECT auth.uid())) END
  FROM public.grocery_lists l
  WHERE l.id = p_list AND (SELECT auth.uid()) IS NOT NULL;
$$;
REVOKE ALL ON FUNCTION public.clearlist_tree_role(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.clearlist_tree_role(uuid) TO authenticated, service_role;

-- The same for any user. Internal: only definer code calls it (triggers,
-- list-notify, M7's bills), so clients can't probe others' memberships.
CREATE FUNCTION public.clearlist_list_role(p_list uuid, p_user uuid) RETURNS text
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT CASE WHEN l.user_id = p_user THEN 'owner'
              ELSE (SELECT s.role FROM public.list_shares s
                    WHERE s.list_id = COALESCE(l.root_list_id, l.id) AND s.user_id = p_user) END
  FROM public.grocery_lists l
  WHERE l.id = p_list AND p_user IS NOT NULL;
$$;
REVOKE ALL ON FUNCTION public.clearlist_list_role(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_list_role(uuid, uuid) TO service_role;

-- Same names, same roles, same answers for every list that isn't in a tree.
-- grocery_lists uses the row's own root, so it needs no extra lookup.
ALTER POLICY "grocery_lists: read" ON public.grocery_lists
  USING (user_id = (SELECT auth.uid())
         OR public.is_list_member(COALESCE(root_list_id, id), (SELECT auth.uid())));
ALTER POLICY "grocery_lists: update" ON public.grocery_lists
  USING (user_id = (SELECT auth.uid())
         OR public.has_list_role(COALESCE(root_list_id, id), (SELECT auth.uid()), ARRAY['owner', 'editor']))
  WITH CHECK (user_id = (SELECT auth.uid())
         OR public.has_list_role(COALESCE(root_list_id, id), (SELECT auth.uid()), ARRAY['owner', 'editor']));
-- "grocery_lists: owner insert" (user_id = auth.uid()) and "owner delete" are
-- unchanged: only the owner creates lists, stops included.
ALTER POLICY "list_items: read" ON public.list_items
  USING (public.clearlist_tree_role(list_id) IS NOT NULL);
ALTER POLICY "list_items: insert" ON public.list_items
  WITH CHECK (user_id = (SELECT auth.uid()) AND public.clearlist_tree_role(list_id) IN ('owner', 'editor'));
ALTER POLICY "list_items: update" ON public.list_items
  USING (public.clearlist_tree_role(list_id) IN ('owner', 'editor'))
  WITH CHECK (public.clearlist_tree_role(list_id) IN ('owner', 'editor'));
ALTER POLICY "list_items: delete" ON public.list_items
  USING (public.clearlist_tree_role(list_id) IN ('owner', 'editor'));
ALTER POLICY "list_activity: member read" ON public.list_activity
  USING (public.clearlist_tree_role(list_id) IS NOT NULL);
ALTER POLICY "list_activity: member insert" ON public.list_activity
  WITH CHECK (user_id = (SELECT auth.uid()) AND public.clearlist_tree_role(list_id) IS NOT NULL);
-- list_shares, share_invites and list_rsvps keep their policies: their rows
-- exist only on roots (list_shares_tree_root below), and RSVPs are the trip's.

-- ── Only the owner shapes a tree ────────────────────────────────────────────

-- Runs for writes of the four tree columns. A non-owner's write keeps the old
-- values (no app sends them, but a stale full row could). For the owner:
-- roots get no root, order or (with live stops) a cleared layout; a child's
-- parent must be a trip node of the same owner, at most two deep, and the
-- child gets the parent's root, the itinerary layout and, under a deleted
-- parent, the parent's deletion. Moving is for lists without children only,
-- which rules out cycles and subtree rewrites; a shared list can't move in.
-- The parent row is locked FOR SHARE, so a concurrent move of that parent
-- (which takes a row lock) waits, and the depth check reads committed shape.
-- Violations raise 23514 'clearlist_tree: …' with a HINT the apps read (§4.6).
CREATE FUNCTION public.grocery_lists_tree_guard() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_parent record;
  v_moved boolean;
BEGIN
  IF TG_OP = 'UPDATE' AND v_uid IS NOT NULL AND OLD.user_id IS DISTINCT FROM v_uid THEN
    NEW.layout := OLD.layout; NEW.parent_list_id := OLD.parent_list_id;
    NEW.root_list_id := OLD.root_list_id; NEW.sort_order_in_parent := OLD.sort_order_in_parent;
    RETURN NEW;
  END IF;
  v_moved := TG_OP = 'INSERT' OR NEW.parent_list_id IS DISTINCT FROM OLD.parent_list_id;
  IF TG_OP = 'UPDATE' AND v_moved
     AND EXISTS (SELECT 1 FROM public.grocery_lists c WHERE c.parent_list_id = NEW.id) THEN
    RAISE EXCEPTION 'clearlist_tree: only a list without stops can move' USING ERRCODE = '23514', HINT = 'has_children';
  END IF;

  IF NEW.parent_list_id IS NULL THEN
    NEW.root_list_id := NULL;
    NEW.sort_order_in_parent := NULL;
    IF NEW.layout IS DISTINCT FROM 'itinerary' AND TG_OP = 'UPDATE'
       AND EXISTS (SELECT 1 FROM public.grocery_lists c WHERE c.parent_list_id = NEW.id AND c.deleted_at IS NULL) THEN
      NEW.layout := 'itinerary';
    END IF;
    RETURN NEW;
  END IF;

  SELECT l.id, l.user_id, l.layout, l.parent_list_id, l.root_list_id, l.deleted_at INTO v_parent
  FROM public.grocery_lists l WHERE l.id = NEW.parent_list_id FOR SHARE;
  IF NOT FOUND OR (v_moved AND TG_OP = 'UPDATE' AND v_parent.deleted_at IS NOT NULL) THEN
    RAISE EXCEPTION 'clearlist_tree: the trip or stop is gone' USING ERRCODE = '23514', HINT = 'parent_missing';
  END IF;
  IF v_parent.user_id IS DISTINCT FROM NEW.user_id THEN
    RAISE EXCEPTION 'clearlist_tree: a stop belongs to its trip''s owner' USING ERRCODE = '23514', HINT = 'other_owner';
  END IF;
  IF v_parent.layout IS DISTINCT FROM 'itinerary' THEN
    RAISE EXCEPTION 'clearlist_tree: stops go in trips' USING ERRCODE = '23514', HINT = 'not_a_trip';
  END IF;
  -- The parent is a root (child at depth 2), a stop of the root (depth 3), or deeper (refused).
  IF v_parent.parent_list_id IS NOT NULL AND v_parent.parent_list_id IS DISTINCT FROM v_parent.root_list_id THEN
    RAISE EXCEPTION 'clearlist_tree: trips go three levels deep' USING ERRCODE = '23514', HINT = 'too_deep';
  END IF;
  NEW.root_list_id := COALESCE(v_parent.root_list_id, v_parent.id);
  NEW.layout := 'itinerary';
  IF v_moved THEN
    IF EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = NEW.id) THEN
      RAISE EXCEPTION 'clearlist_tree: a shared list can''t become a stop' USING ERRCODE = '23514', HINT = 'shared';
    END IF;
    IF (SELECT count(*) FROM public.grocery_lists c
        WHERE c.root_list_id = NEW.root_list_id AND c.deleted_at IS NULL AND c.id <> NEW.id) >= 49 THEN
      RAISE EXCEPTION 'clearlist_tree: a trip holds at most 50 lists' USING ERRCODE = '23514', HINT = 'too_many';
    END IF;
    IF TG_OP = 'INSERT' AND v_parent.deleted_at IS NOT NULL THEN
      NEW.deleted_at := COALESCE(NEW.deleted_at, v_parent.deleted_at);
    END IF;
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.grocery_lists_tree_guard() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER grocery_lists_tree_guard
  BEFORE INSERT OR UPDATE OF layout, parent_list_id, root_list_id, sort_order_in_parent
  ON public.grocery_lists FOR EACH ROW EXECUTE FUNCTION public.grocery_lists_tree_guard();

-- Deleting a trip or stop (owner-only deleted_at) deletes its live stops, and
-- a deleted stop's plans are tombstoned for every member. A top-level list's
-- own items are left to the client, as before (API_CONTRACT §5.10). Runs with
-- the caller's rights: the owner may update the whole tree; the recursion
-- stops at depth 3.
CREATE FUNCTION public.grocery_lists_tree_delete() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  UPDATE public.grocery_lists SET deleted_at = NEW.deleted_at
  WHERE parent_list_id = NEW.id AND deleted_at IS NULL;
  IF NEW.parent_list_id IS NOT NULL THEN
    UPDATE public.list_items SET deleted_at = NEW.deleted_at WHERE list_id = NEW.id AND deleted_at IS NULL;
  END IF;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.grocery_lists_tree_delete() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER grocery_lists_tree_delete AFTER UPDATE OF deleted_at ON public.grocery_lists
  FOR EACH ROW WHEN (OLD.deleted_at IS NULL AND NEW.deleted_at IS NOT NULL)
  EXECUTE FUNCTION public.grocery_lists_tree_delete();

-- A stop is shared with its trip: no membership or invite of its own. An
-- older app that tries (sharing a stop it shows as a plain list) gets this
-- message. Refused, not dropped: dropping would report a share that never
-- happened.
CREATE FUNCTION public.list_shares_tree_root() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = NEW.list_id AND l.parent_list_id IS NOT NULL) THEN
    RAISE EXCEPTION 'Share the whole trip instead.' USING ERRCODE = '42501', HINT = 'share_root';
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.list_shares_tree_root() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER list_shares_tree_root BEFORE INSERT OR UPDATE OF list_id ON public.list_shares
  FOR EACH ROW EXECUTE FUNCTION public.list_shares_tree_root();
CREATE TRIGGER share_invites_tree_root BEFORE INSERT OR UPDATE OF list_id ON public.share_invites
  FOR EACH ROW EXECUTE FUNCTION public.list_shares_tree_root();

-- ── Bodies that now resolve the root ────────────────────────────────────────

-- As in 20261017120000, with membership read through the tree's root.
CREATE OR REPLACE FUNCTION public.list_items_assignee() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_name text;
BEGIN
  IF TG_OP = 'UPDATE' AND NEW.assignee_id IS NOT DISTINCT FROM OLD.assignee_id
     AND NEW.assignee_name IS NOT DISTINCT FROM OLD.assignee_name THEN
    RETURN NEW;
  END IF;
  NEW.assignee_name := left(NULLIF(trim(NEW.assignee_name), ''), 200);
  IF NEW.assignee_id IS NOT NULL THEN
    IF public.clearlist_list_role(NEW.list_id, NEW.assignee_id) IS NOT NULL THEN
      SELECT left(NULLIF(trim(p.display_name), ''), 200) INTO v_name
      FROM public.clearlist_profiles p WHERE p.id = NEW.assignee_id;
      NEW.assignee_name := COALESCE(v_name, NEW.assignee_name, 'Member');
    ELSE
      NEW.assignee_id := NULL;
    END IF;
  END IF;
  RETURN NEW;
END;
$$;

-- As in 20261017120000: leaving a trip releases the leaver's plans in every stop.
CREATE OR REPLACE FUNCTION public.list_shares_release_assignments() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = OLD.list_id) THEN
    UPDATE public.list_items SET assignee_id = NULL, assignee_name = NULL
    WHERE assignee_id = OLD.user_id
      AND list_id IN (SELECT l.id FROM public.grocery_lists l WHERE l.id = OLD.list_id OR l.root_list_id = OLD.list_id);
  END IF;
  RETURN OLD;
END;
$$;
```

Then **`clearlist_prepare_list_notification`**: `CREATE OR REPLACE` with the body of
`20261106120000_indexed_push_audience_and_scan_window.sql:50-140` copied verbatim, changed in exactly
these places:
- `DECLARE` gains `v_root uuid;`.
- The list `SELECT` (`:66-67`) becomes `SELECT l.id, l.name, l.emoji, l.list_type, l.user_id, COALESCE(l.root_list_id, l.id) AS root INTO v_list …`, followed by `v_root := v_list.root;`.
- Every `s.list_id = p_list` on `public.list_shares` (`:69`, `:90`, `:91`, `:122`) becomes `s.list_id = v_root`.
- Items queries keep `li.list_id = p_list`; the rate-limit key and `clearlist_list_notifications` rows keep `p_list`.

The header comment: "As in 20261106120000, with the actor's role, the audience and mutes read on the trip's root."
Restate `REVOKE ALL … FROM PUBLIC, anon, authenticated; GRANT EXECUTE … TO service_role;` after it, and
after `list_items_assignee` and `list_shares_release_assignments` restate
`REVOKE ALL ON FUNCTION … FROM PUBLIC, anon, authenticated;`.

**How this fits the existing schema:**
- **Trigger order** on `grocery_lists` (alphabetical, BEFORE): `grocery_lists_event_consistency` (M4),
  `grocery_lists_guard_owner_columns`, `grocery_lists_tree_guard`, `trg_grocery_lists_stamp`,
  `trg_grocery_lists_updated_at`. The guard runs after the owner-column guard, touches none of its
  columns, and runs before CHECKs, so the shape it writes passes `grocery_lists_tree_shape`.
- **Upserts** (`INSERT … ON CONFLICT DO UPDATE SET <payload columns>`): the BEFORE INSERT pass validates
  the proposed row, and the UPDATE pass fires only for payload columns. An older app's full row has no
  tree columns, so it never touches a tree.
- **FKs and RLS:** FK checks bypass RLS, so the guard (definer) checks the parent's owner itself.
  `NOT DEFERRABLE` FK checks run at the end of each statement, so one bulk POST can carry a child and its
  parent in any order; separate POSTs must be parents first (§1.7, `listBatches`).
- **`accept_invite`/`preview_invite`** need no change: an invite can't exist on a stop, and a list with
  invites (an owner `list_shares` row) can't move into a tree.
- **`clearlist_handover_shared_items`** (`20260926182918:126-140`) needs no change: a stop's `user_id`
  is the trip owner's, so a deleted member's plans go to the owner.
- **`delete-account`** needs no change: the owner's trees go through `user_id`'s cascade (and the tree
  FKs); a member's rows go through `list_shares`' cascade and its AFTER DELETE triggers.
- **Realtime** authorizes each `postgres_changes` event by running the table's SELECT policy as the
  subscriber, so the root-resolving policies apply to it with no change (`is_list_member` already runs
  there today).
- **Grants:** the table grants cover the new columns; the two helpers are granted above.
- **Gateway, Edge functions:** none.

### 1.6 ServerBounds (both platforms)

Add to `ServerBounds` (iOS `ServicesSharedListItemMerge.swift:16-90`; Android `core/common/…/ServerBounds.kt`):

| Member | Value / behaviour |
|---|---|
| `bookingRefLength` / `BOOKING_REF_LENGTH` | 200 |
| `maxMinor` / `MAX_MINOR` | 1 000 000 000 (M7's; share the constant if M7 lands first) |
| `maxDurationMinutes` | 10 080 |
| `bookingRef(_:)` | §1.2: trim (`.whitespacesAndNewlines` / `SwiftText.trimmed`), collapse every run of Unicode White_Space or line breaks to one U+0020, drop C0 (U+0001…U+001F) and C1 (U+007F…U+009F) scalars, `text(_, limit: 200)`, empty → nil |
| `cost(_ minor: Int?, _ currency: String?) -> (Int, String)?` | nil unless both are set, `0 ≤ minor ≤ maxMinor`, and `currency` is exactly 3 ASCII letters (uppercased first). Never cut. |
| `duration(_:)` | nil outside 1…10080 |
| `dayDate(_:)` | nil unless `^\d{4}-\d{2}-\d{2}$` in ASCII digits, a real Gregorian date (round-trips through a POSIX UTC formatter), year 1970…9999 |
| `planTimes(start:end:duration:) -> (Int?, Int?, Int?)` | whole seconds; end nil unless start set and `start ≤ end ≤ start + 604800`; duration through `duration(_:)`, then nil when end is set |
| `layout(_:)` | nil unless 1…32 ASCII lowercase letters |
| `travelMode(_:)` | nil unless 1…16 ASCII lowercase letters |

Vectors (both platforms): `bookingRef("  AB C\n123\u{7}  ")` → `"AB C 123"`; a 250-scalar ref → 200;
`cost(1250, "gbp")` → `(1250, "GBP")`; `cost(1250, "GB")`, `cost(-1, "GBP")`, `cost(nil, "GBP")` → nil;
`dayDate("2026-02-29")` → nil; `dayDate("2028-02-29")` → kept; `dayDate("٢٠٢٦-٠٦-٠٢")` → nil;
`planTimes(100, 50, 30)` → `(100, nil, 30)`; `planTimes(100, 200, 30)` → `(100, 200, nil)`;
`planTimes(nil, 200, 30)` → `(nil, nil, 30)`.

`ListItem.fitServerBounds()` (`:72-84`) gains, writing only what changes: the place
(`ServerBounds.place`), `bookingRef`, the cost pair, the times triple (`planTimes`), `dayDate`,
`travelModeToNext`. `ClearList.fitServerBounds()` gains `layout`. Android's `ServerBoundsFitting.kt`
the same.

### 1.7 Wire: groups, full rows, patches

**Item groups** (`SyncedItemFields`, iOS `ServicesSharedListItemMerge.swift:99-260`, Android
`core/sync/…/SyncedItemFields.kt`). New stored fields, all optional (synthesized `Decodable` uses
`decodeIfPresent`, so older journals decode with nil; Android `= null` defaults):

```swift
var startAt: Int? = nil          // whole seconds
var endAt: Int? = nil
var durationMinutes: Int? = nil
var dayDate: String? = nil       // yyyy-MM-dd
var place: Place? = nil          // within ServerBounds.place
var bookingRef: String? = nil
var costMinor: Int? = nil
var currency: String? = nil
var travelModeToNext: String? = nil
```

| Group | Columns | Merge | Full row (insert, backup) | PATCH |
|---|---|---|---|---|
| times | `start_at`, `end_at`, `duration_minutes`, `day_date` | as a whole: any local change since the base keeps all four local values | all four (values or `null`) when any is set; none otherwise | all four when the group differs from the base |
| place | the six `place_*` | as a whole | all six when set | all six when it differs |
| cost | `cost_minor`, `currency` | as a whole | both when set | both when it differs |
| booking | `booking_ref` | alone | when set | when it differs (`null` when cleared) |
| travel | `travel_mode_to_next` | alone | when set | when it differs |

- A group that differs always has a value on one side, so a list that never used plan fields never
  sends their keys: older servers keep accepting every other item.
- `init(_ item:)`: each through its `ServerBounds` rule. `init(_ remote:fallback:)`: the same rules on the
  remote values (re-bounded so another writer's value can't look like a local edit, as M4 §1.6).
- `apply(to:)`: each field only when it differs (`startAt`/`endAt` compared in whole seconds, as
  `checkedAt`).
- Timestamps go out as `SupabaseTimestamp.string(from:)`; `day_date` as the string; `cost_minor` as a
  JSON integer.
- `RemoteListItem` (`ServicesSupabaseManager.swift:310-354`) gains `startAt: String?`, `endAt: String?`,
  `durationMinutes: Int?`, `dayDate: String?`, `placeName`, `placeAddress`, `placeLat: Double?`,
  `placeLng: Double?`, `placeMapsID`, `placeTz`, `bookingRef`, `costMinor: Int?` (decode a JSON number;
  PostgREST returns `bigint` as a number), `currency`, `travelModeToNext`, each `= nil`, with snake-case
  `CodingKeys`. Android `RemoteListItem.kt` the same with `@SerialName`.
- **Echo hash** (`ServicesSharedListSyncEngine.swift:1667-1683` `contentHash`): combine every new field.

**List structure group** (`SyncedListMetadata`, iOS `ServicesListMetadataJournal.swift:3-82`, Android
`SyncedListMetadata.kt`). New fields, all optional with nil defaults in the memberwise `init`:

```swift
var layout: String? = nil
var parentListID: String? = nil      // lowercased uuid
var rootListID: String? = nil
var sortOrderInParent: Int? = nil
```

| Member | Change |
|---|---|
| `init(_ list:)` / `init(_ remote:)` | from the model / `RemoteList` (`layout` through `ServerBounds.layout`; ids lowercased) |
| `structureFields` (new) | for full rows: all four (`layout`, `parent_list_id`, `root_list_id`, `sort_order_in_parent`, values or `NSNull`) when any is non-nil; else empty |
| `merging(local:baseline:)` | the structure group as a whole, like M4's dates and place groups |
| `changes(since:includeStructure:)` | new parameter, default `true`. When `false`, structure columns are never in the patch. When `true` and the group differs from the baseline, all four. |
| `apply(to:)` | each structure field only when it differs |
| `adoptingStructure(of remote:) -> Self` (new) | a copy with the remote's four structure fields |

- `SupabaseRows.list` (`ServicesSupabaseManager.swift:393-409`) adds `structureFields` **inside** the
  existing `shareRole == nil || "owner"` branch: only the owner's or a personal copy ever writes shape.
- `RemoteList` (`:358-385`) gains `layout`, `parentListID` (`parent_list_id`), `rootListID`
  (`root_list_id`), `sortOrderInParent` (`sort_order_in_parent`), each `= nil`. Android `RemoteList.kt` the same.
- Unknown `list_type` values still decode as `.general` (`ListType(rawValue:) ?? .general`,
  `ServicesSharedListSyncEngine.swift:1114`; Android `ListType.fromRaw`). Unknown `layout` values read as
  nil (an ordinary list) through `ServerBounds.layout` → `isItinerary` false.

**Row batches.** `SupabaseManager.upsertListRows` (`ServicesSupabaseManager.swift:1219-1228`) sends
`SupabaseRows.listBatches(bodies)` instead of `columnGroups(bodies)`:

```swift
/// Rows in layers by their parents within this batch (a row whose parent isn't here goes in layer 0),
/// then each layer split by key set (`columnGroups`). One POST per element, in order: a parent is always
/// written before a child in another POST. Rows keep their order within a group.
nonisolated static func listBatches(_ rows: [[String: Any]]) -> [[[String: Any]]]
```
Layers: layer 0 = rows with no `parent_list_id`, or whose parent id (compared lowercased) isn't in the
batch; layer k = rows whose parent is in layer k−1 (at most 3 layers; a row in a parent cycle, which
can't happen, goes last). Android `SupabaseRows.listBatches` in `core/sync`, used by
`SupabaseRest.upsertListRows` (`SupabaseRest.kt:87-89`). Item rows keep `columnGroups`.

Vector: rows `[C(parent B, +event_at), A(root), B(parent A), D(parent A, +event_at)]` →
`[[A], [B], [D], [C]]`: layer 0 `[A]`; layer 1 `[B, D]` split by key set into `[B]`, `[D]`; layer 2 `[C]`.

**Wire examples** (for API_CONTRACT §5):

```json
// a stop's full row (owner)
{"id":"…","name":"Rome","emoji":"🧭","list_type":"general","accent_color_hex":"#2DD4BF","is_permanent":false,
 "budget":null,"is_pinned":false,"is_archived":true,
 "event_at":"2026-06-01T10:00:00Z","event_end_at":"2026-06-04T10:00:00Z","event_place":"Rome",
 "place_name":"Rome","place_lat":41.893,"place_lng":12.483,"place_address":"Lazio, Italy","place_maps_id":null,"place_tz":"Europe/Rome",
 "layout":"itinerary","parent_list_id":"<trip>","root_list_id":"<trip>","sort_order_in_parent":0,"user_id":"<me>"}
// a plan's times group as a PATCH (moved to 3 June, keeps 10:30 Rome time)
{"start_at":"2026-06-03T08:30:00Z","end_at":null,"duration_minutes":90,"day_date":"2026-06-03"}
```

---

## 2. Sharing and RLS

### 2.1 Decision: one helper function, membership on the root only

**Chosen:** `clearlist_tree_role(list)` (§1.5), with `list_shares` and `share_invites` rows only on roots.
**Rejected:** denormalised share rows (copying each root membership onto every stop).

| Concern | Helper function | Denormalised rows |
|---|---|---|
| `list_items` RLS cost per row | one PK lookup (`grocery_lists`) + one unique-index lookup (`list_shares (list_id, user_id)`), the same two lookups as `is_list_owner` + `is_list_member` today | one lookup, but… |
| Writes to keep in step | none | every join, leave, role change, removal, Stop Sharing and re-parent rewrites N rows per member; every new stop copies M rows; triggers must never miss one, or access leaks or vanishes |
| Unsharing the root | one `DELETE list_shares?list_id=eq.<root>` (what every app version already sends) cuts the whole tree in the same statement | needs a cascade; an older app's Stop Sharing on the root wouldn't remove stop rows unless a trigger did |
| Old clients | enumerate shared lists through `list_shares?user_id=eq.me` (iOS `ServicesSupabaseManager.swift:1010-1017`, Android `SupabaseRest.kt:166-167`), so they see only the root: no orphan stops | every stop would appear in old clients as a separate shared list: exactly the orphans to avoid |
| Members UI, realtime `list_shares` events, list-notify audience | unchanged (one membership per person) | duplicated per stop |
| Realtime authorization | the SELECT policy runs per event as the subscriber; the helper works there as `is_list_member` does today | works |

So the helper wins on every axis but a few microseconds per row. A list's root is denormalised only
as `root_list_id` on `grocery_lists` (one column, written by the server's guard), which makes the root
lookup one hop instead of a recursive walk.

### 2.2 Access rules

| Who | Root | Stops and sub-stops | Plans in any list of the tree |
|---|---|---|---|
| Owner | everything | everything (create, shape, rename, delete) | everything |
| Editor (root role) | edit metadata | edit metadata (name, emoji, colour, dates, place); can't create, move, reorder or delete stops (structure is owner-only) | read, add, edit, check, cross out, delete |
| Viewer (root role) | read | read | read |
| Removed member, or after Stop Sharing | nothing | nothing | nothing |
| Stranger | nothing | nothing | nothing |

- **Structure is owner-only:** creating a stop (INSERT requires `user_id = auth.uid()`, and the guard
  requires the parent's owner to match), moving, reordering (`sort_order_in_parent`), `layout`, and
  deleting (`deleted_at` is owner-only through `grocery_lists_guard_owner_columns`). This is the plan's
  "re-parenting is owner-only", extended to the rest of the shape so the tree can never hold two owners.
  The editor UI says "Only the trip's owner can add stops." Editors' plans are where group trips
  collaborate.
- **Invites and memberships on a stop are impossible** (`list_shares_tree_root`). A "Share" button on a
  stop opens the **trip's** share sheet; there is no redirect on the server, because an old client
  sharing what it thinks is a plain list should be told, not silently enrolled into a bigger tree.
- **Moving a shared list into a tree is refused** (`shared`), and so is a list of another owner
  (`other_owner`): a list can only ever join a tree of the same owner that has no members of its own.
- **Moving out of a tree** is allowed for the owner (leaf only). On a shared trip, members lose the
  list at once (RLS on its own row now), which the apps treat as the stop being removed (§4.7).

### 2.3 PGlite tests: `supabase/tests/trips.test.mjs`

Fixture (`baseDb()`, `id(n)`): owner, editor, viewer, stranger; trip R (layout itinerary) with
`list_shares` owner/editor/viewer; stops S1, S2 under R; sub-stop T1 under S1; one plan in each of R,
S1, T1; a second owner's trip X with one stop. Every test closes the db in `finally`.

| Test | Asserts |
|---|---|
| `a member of the root reaches every list and plan in the tree with their root role` | editor SELECTs R, S1, S2, T1 and all plans; editor PATCHes S1's name and T1's plan, INSERTs a plan into T1; viewer SELECTs all, UPDATE returns 0 rows and INSERT rejects on S1 and T1 |
| `a non-member reaches nothing in the tree` | stranger and X's owner: 0 lists, 0 plans; UPDATE 0 rows; INSERT into T1 rejects |
| `stop sharing the root cuts off the whole tree in one statement` | as owner `DELETE FROM list_shares WHERE list_id = R` → editor and viewer see 0 of R, S1, S2, T1 and their plans, and UPDATE matches 0 |
| `removing one member cuts only them off and releases their plans in every stop` | editor assigned to plans in S1 and T1; owner removes editor → editor sees nothing, viewer still sees all, both plans' `assignee_id`/`assignee_name` are NULL |
| `assignees on stops must be members of the trip` | assign editor on a T1 plan → id kept, name from profile; assign stranger → id NULL, name kept |
| `only the owner shapes the tree` | editor's PATCH of S1's `parent_list_id`, `root_list_id`, `sort_order_in_parent` and `layout` leaves all four unchanged; editor's INSERT of a stop under R rejects (RLS); owner reorders S1/S2 |
| `re-parenting refuses non-leaves, depth beyond three, other owners, shared lists and plain parents` | owner moves S1 (has T1) → 23514 `has_children`; inserts under T1 → `too_deep`; moves own list L under X's stop → `other_owner`; L with an owner `list_shares` row into R → `shared`; under a list without layout → `not_a_trip`; `parent_list_id = id` → CHECK violation |
| `a trip holds at most fifty lists` | 48 more stops succeed, the next raises `too_many`; a deleted stop frees a slot |
| `the server keeps root, layout and order consistent whatever a client sends` | insert a stop with a wrong `root_list_id` → corrected; with `layout` NULL → `itinerary`; moving T1 to the top level → root and order NULL; clearing R's layout while S1 lives → kept `itinerary`; after deleting all stops → cleared |
| `stops can't be shared or invited to on their own` | owner INSERT `list_shares (S1, owner, 'owner')` → 42501 "Share the whole trip instead."; INSERT `share_invites` for S1 → 42501; for R → works |
| `deleting a stop deletes its sub-stops and their plans for everyone` | owner sets S1.`deleted_at` → T1 deleted with the same instant; S1's and T1's plans tombstoned; R's and S2's untouched; editor's SELECT still returns the tombstones |
| `a stop added under a deleted stop arrives deleted` | INSERT under deleted S1 → row with S1's `deleted_at` |
| `hard deletes cascade through the tree` | owner DELETE R → no rows of R, S1, S2, T1 or their plans; deleting the owner's `auth.users` row (account deletion) removes the tree |
| `older apps keep working` | (a) a merge-duplicates upsert of S1 without tree columns (an older owner app) keeps parent, root, order and layout; (b) `list_shares?user_id=eq.<editor>` lists only R; (c) an older app's item PATCH of a plan's `name` keeps every plan column; (d) an older editor's full item upsert on R keeps the plan columns; (e) an ordinary list with no tree columns behaves exactly as before (read/write matrix of `full-schema.test.mjs:21-46` re-run on it) |
| `plan columns: checks and the times rule` | place CHECKs as M4's `list-places.test.mjs` on items; cost without currency, `currency 'gbp'`, cost −1 and 1 000 000 001 refused; duration 0 and 10 081 refused; a 201-scalar or tab-containing `booking_ref` refused; `travel_mode_to_next 'Walk'` refused; end before start, end without start, and end 8 days later → end NULL; end with duration → duration NULL; viewers can't set any |
| `list-notify resolves stops through the trip` | `clearlist_prepare_list_notification(T1, editor, 'given', [plan])` with the plan given to viewer → `send` to viewer's devices; viewer muted on R → `nothing`; stranger actor → `forbidden` |
| `account deletion hands a member's plans in stops to the trip's owner` | editor's plan in T1; `clearlist_handover_shared_items(editor)` (with the deletion row) → `user_id` = owner |
| `tree helpers answer only for the caller` | `clearlist_tree_role(T1)` is `editor` for editor, `viewer` for viewer, `owner` for owner, NULL for stranger and for anon; authenticated can't EXECUTE `clearlist_list_role` |

`full-schema.test.mjs`: "every RPC the app uses" (`:578-646`) needs no addition (no new client RPC);
"clients cannot attach triggers…" (`:453`) must pass; the rollout-order test (`:175-185`) needs the
ROLLOUT entry (§9.4).

---

## 3. Old clients

### 3.1 What each older build sees

| Older build | Personal trip | Shared trip, as owner | Shared trip, as member |
|---|---|---|---|
| iPhone, same iCloud | the trip as a plain list; its **stops in Archive only** ("Rome · 4 items · In a trip"), opening read-only (`ViewsArchivedListDetailView.swift`) | the same: stops are shared copies filed in Archive; its engine keeps syncing them (they're in `rebuildSharedListCache`, `ServicesSharedListSyncEngine.swift:1556-1575`) | the trip as a plain shared list with the trip's own plans; **no stops at all** |
| Android | (no iCloud; Android trips stay on that device) | the trip only (it imports through `list_shares`) | the trip only |
| Widgets, Watch, Siri, reminders, recurring resets, combine shopping, receipt pickers | stops skipped: they filter `!isArchived` (`ContentView.swift:342`, `ViewsHomeView.swift:19-25`, `ServicesNotificationService.swift:52,75,124,182`, `ViewsCombineShoppingSheet.swift:18`, `ViewsReceiptDetailView.swift:28`) | same | — |
| Personal backup | stops skipped (`ServicesSupabaseService.swift:65` filters `isArchived == false`) | — | — |

Plans' new fields are invisible to older builds; their edits never send them, and the server keeps them
(merge-duplicates and field PATCHes touch only payload columns).

### 3.2 A capability header: evaluated and rejected

PostgREST exposes request headers to SQL (`current_setting('request.headers', true)::json ->> 'x-clearlist-caps'`),
so RLS could hide child rows from requests without a capability header. Rejected:
- **Not needed for members:** older apps never learn a stop's id. They list shared lists through their
  own `list_shares` rows and fetch lists by id (§2.1), and memberships exist only on roots.
- **Realtime has no request headers.** A policy keyed on the header would hide stops from realtime for
  new apps too, unless it also detected "not PostgREST" (`request.headers` unset), which turns the
  policy into a client-controlled switch for the same data.
- **It's not a security boundary** (any client can send the header), and it adds a second meaning to
  every policy.
- **It can't help the owner's own older iPhones,** whose copies come through iCloud, not the server.

### 3.3 Decision: stops are filed under the trip (`isArchived = true`)

Personal lists sync through CloudKit, so an older iPhone receives every stop as a `ClearList` and,
without help, shows it as a top-level list on Home, in widgets, Siri, the Watch, reminders and pickers.
The server can't prevent that. Options:
1. **Accept it:** stops appear as loose lists on older iPhones. Simple, but also exposes every stop to
   every unaudited list surface in **new** builds (about 15 predicates, plus the widget and Watch
   snapshots).
2. **Mark stops as shared copies of an unknown account** (`isSharedRemotely` with a foreign scope, which
   `isVisible(in:)` hides, `ModelsList.swift:79-81`). Rejected: the engine and account migrations act
   on such copies (`ServicesAccountLifecycle.swift:85-87`, `ServicesSharedListSyncEngine.swift:147,1839`);
   that risks deleting or re-scoping real data.
3. **Mark stops as templates.** Rejected: they'd show in the New List sheet.
4. **File stops as archived (chosen).** Every existing surface already treats `isArchived` as "not an
   everyday list", in every build. Older iPhones show stops only in Archive, with the reason
   "In a trip" (`ViewsArchivedListsView.swift` prints `archiveReason`), read-only, restorable and
   deletable. New builds never read a child's archive flags (invariant 7).

Consequences, all deliberate:
- New builds filter children out explicitly where an archived list is shown: the Archive view and its
  count (`ViewsHomeView.swift:97-100`, `:368`) use `storedArchivedLists.filter { isShown($0) && $0.parentListID == nil } + orphans`.
  Home's predicates (`ViewsHomeView.swift:19-25`) and the widget snapshot (`ContentView.swift:342`) also add
  `parentListID == nil`, in case an older iPhone restored a stop. The one check is
  `ClearList.isEverydayList` (`!isArchived && parentListID == nil`; in a SwiftData predicate, both terms):
  `ContentView.activeLists` (widgets, Watch, Siri, AI export, Live Activity countdowns), reminders and
  resets (`ServicesNotificationService.swift`), combine shopping and the receipt pickers use it.
- **Orphans** (a stop whose root isn't on the device: iCloud hasn't delivered it, or an older build
  deleted the trip) appear in the new Archive as ordinary archived lists, so they can be restored (which
  `moveOutOfTrip`s them) or deleted. Nothing deletes them automatically.
- A stop restored on an older iPhone (`isArchived = false`) is left alone by new builds; they don't
  "repair" it (that would fight the user on the older device).
- `activateSharedCopy` (`ServicesSharedListSyncEngine.swift:1132-1146`) un-archives a list it activates:
  for children it calls `fileUnderTrip()` after, so a stop never lands on Home.
- Android files stops the same way, for parity of stored and wire values and the same safe default for
  its widgets and pickers.

### 3.4 Older apps editing or deleting a stop

| Action on an older build | Result |
|---|---|
| Edit a plan in the trip root (member or owner) | normal; new fields kept |
| Restore a stop from Archive and edit it (owner's iPhone) | syncs as a shared list (owner passes RLS); structure untouched |
| Delete a stop from Archive (owner's iPhone) | `deleteList` → `stopSharing` (deletes no rows: stops have none) → re-id locally → `softDeleteList(old id)` → the server deletes its sub-stops and plans; members' new apps remove the stop |
| Delete the trip from Home (owner's iPhone) | Stop Sharing on the root (cuts the tree for members) → soft delete of the root → the server deletes every stop; iCloud deletes the root locally; the stops on the owner's devices become orphans in Archive until the owner deletes them (new builds offer "Delete" there) |
| Share a stop (restored on an older iPhone, personal tree) | the list row upserts as a top-level list (no tree columns) if the server lacked it, and the share works: it's now a separate shared list. New builds see a shared list whose server row has no parent: **server shape wins for shared lists**, so it leaves the trip on new builds too. If the server already had it as a stop (backed up or shared), the owner bootstrap is refused with "Share the whole trip instead." |
| Old member, any action | can't reach stops |

### 3.5 Older servers

A new app sending tree or plan columns to a server without `20261107150000` gets `PGRST204`, but only
for lists and items that use them. ROLLOUT pushes the migration before either app ships trips (§9.4).

---

## 4. Sync engine (iOS first; Android ports it line for line)

The engine stays list-centred (cursors, journals and baselines are per list), and gains a **tree
layer**: one channel per tree, one structure pull per tree, and tree-wide lifecycle (share, join, leave,
revoke, role, Stop Sharing). The decisions that matter are pure functions in a new file
**`ServicesTripTreeSync.swift`** (Android `core/sync/…/TripTreeSync.kt`), so they're unit-tested
without SwiftData or a server.

### 4.1 Which lists the engine treats as trees

- `treeRootID(of: list)` is `list.rootListID ?? list.id`. A **tree root** is a shared list with
  `isItinerary` or with any local child.
- `rebuildSharedListCache` (`:1556-1575`) also builds `treeOf: [UUID: UUID]` (list → root) for every
  shared list, and `sharedRootIDs` (shared lists with no parent, plus the roots of shared orphans).
- `reconcileAllShared` (`:1048-1062`) loops over `sharedRootIDs`, not `sharedListIDs`: a tree is
  reconciled once, through its root (§4.4). Lists outside trees behave exactly as today.
- Every per-item and per-list guard keeps working for stops: a stop in a shared trip has
  `isSharedRemotely = true`, the root's `sharedAccountScope`, `shareRole` and `shareOwnerId`.

### 4.2 Sharing a tree (bootstrap upload, owner)

`shareList(_ list:)` (`:370-438`) on a trip node always shares the **root** (`TripTree.tree(rootID:)`;
the UI passes the root). Order:
1. Load the display name. Bound the whole tree and every item (`fitServerBounds`), save.
2. `upsertListRows(tree.map { SupabaseRows.list($0, userID:) })`: `listBatches` sends the root, then
   depth 2, then depth 3, each split by key set (FKs need parents first across POSTs, §1.7).
3. `bootstrapOwnerMembership(root)` (root only; a stop would be refused). Then the **clean-up** of live
   rows under the root that aren't in the local tree (`fetchTree(root, knownIDs: [])`,
   `TripTreeSync.shareCleanup`; the personal backup never deletes): a personal list of this account on the
   device (moved out since its backup) → its sole-writer row with its own shape; a shared copy on the
   device in another of the owner's trips (moved there, upload pending) → its upload there, now
   (intended, §4.4); anything no list on the device has (deleted while the trip was personal) →
   tombstoned. A list that's on the device is never tombstoned; a stop iCloud hasn't brought yet is
   re-adopted when it arrives (§4.4 step 3).
4. `upsertListItemRows` for the items of **every** list in the tree (any order: all lists exist), via
   `ItemAttribution.firstPushRow`, journal `remember` per item, as today.
5. For every list in the tree: `isSharedRemotely = true`, `sharedAccountScope`, `shareRole = "owner"`,
   `shareOwnerId`, `listMetadataJournal.receive(sent, local:)` (as `:393`), `sharedListIDs.insert`.
   The failure path (`:423-436`) does the same for every list.
6. `openChannel(for: root)` (§4.5), then `createShareInvite(root)`.

Android: `SharedListSyncEngine.shareList` (`:638-691`) the same, with `SharedListStore.moveTreeToScope`
(the tree's lists, items, photos and recipes move to the account scope in one transaction, as
`ClearListDao.moveToScope` does for one list).

### 4.3 Join

`joinList` (`:457-500`) is unchanged: `accept_invite` returns the root (invites exist only there). The
first `reconcile` of the root (§4.4) creates the stops. Members' stops are created by
`TripTreeSync.adoptRemote` (§4.4), never by `joinList`.

### 4.4 Reconcile a tree (pull)

`reconcile(listID:)` (`:1159-1219`) is split:
- `reconcileList(listID)`: today's metadata fetch and revocation check (`:1169-1181`), then
  `pullItems(list)`.
- `pullItems(list)`: today's item delta pull, cursor and first-pull push (`:1183-1213`), unchanged.
- **`reconcileTree(rootID)`** (new), used for tree roots:
  1. `reconcileList(root)`'s metadata part: `fetchRemoteList(root)`. Nil (RLS hides it) on a non-owner
     copy → `handleTreeRevocation(root)` (§4.7), return. A `deleted_at` → the same.
  2. `fetchTree(rootID, knownIDs:)` (new, §4.9): every **live** row with `root_list_id = root`, plus the
     tombstones of the tree's lists on this device (`knownIDs`), one page of 100. Deleted stops pile up
     without bound (`too_many` counts only live rows), so tombstones are never fetched wholesale; a full
     page is **incomplete** (`TripTreeSync.isCompletePull`), and absence then decides nothing. A network
     failure stops here (realtime, reconnect and foreground retry). The fetch's start is a **generation**
     (`beginTreePull`); lists the device confirmed, adopted, added or removed after it are newer than the
     snapshot (`changedDuringPull`).
  3. Owner only: personal lists of this account under the shared root (`TripTreeSync.readoptCandidates`:
     stops another owner device made while the trip was personal there, brought by iCloud after the share)
     are asked about in the same fetch and **re-adopted** (`TripTreeSync.readopt`): the root's sharing, and
     new ids (`readoptedID`, the same on every device) for those whose rows are tombstoned (the share's
     clean-up, §4.7, tombstoned what the sharing device didn't have). They're then uploads.
  4. `let plan = TripTreeSync.plan(rootID:, remote: rows, local: unitLists(root), hasBaseline: { listMetadataJournal.hasServerBaseline($0) }, isOwner: root.shareRole == "owner", complete:, changedDuringPull:)`.
  5. Apply the plan (below), save, `rebindTreeChannelIfNeeded(root)`.
  6. `pullItems` for every live list of the tree, root first, then by depth.

```swift
/// What one complete tree pull means for this device's copy of the tree.
nonisolated struct TreePlan: Equatable {
    var create: [RemoteList]            // live remote stops missing here, parents before children
    var update: [(local: UUID, remote: RemoteList)]  // live on both sides: merge metadata and structure
    var remove: [UUID]                  // local stops to delete with their subtrees (no tombstones sent)
    var upload: [UUID]                  // owner only: local live stops the server lacks and never acknowledged
}
nonisolated enum TripTreeSync {
    static func plan(rootID: UUID, remote: [RemoteList], local: [ClearList], hasBaseline: (UUID) -> Bool, isOwner: Bool,
                     complete: Bool = true, changedDuringPull: Set<UUID> = []) -> TreePlan
}
```

Rules of `plan`, each pinned by a test (§4.10):

| Local | Remote (in this pull) | Outcome |
|---|---|---|
| — | live | `create` |
| live | live | `update` |
| live | tombstoned (`deleted_at`) | `remove` (even when changed during the pull: a tombstone is final) |
| live, has a server baseline | absent (moved out of the tree, or hard-deleted) | member: `remove`; owner: `detach` (a personal top-level list with new ids; iCloud would mirror a delete to the device whose moved-out copy it is) |
| live, no server baseline (a seeded one counts as none) | absent | owner: `upload`; member: `remove` (iCloud mirrors a member's copies to their other iPhone, and a demotion wipes baselines: a member keeps only what the server has) |
| live, no baseline | live | `update` with "server wins" (the stop reached this device through iCloud: adopt, never upload a stale full row over members' edits, as `seedMissingBaseline`'s comment warns, `ServicesListMetadataJournal.swift:110-115`) |
| changed during the pull | live or absent | nothing (the snapshot is older than what the device knows) |
| — | tombstoned | nothing |
| live, its parent tombstoned in the pull | — | `remove` |
| live, its parent neither here nor in the pull | — | member: `remove`; owner: **nothing** (iCloud hasn't delivered the parent; a delete here would be mirrored to the device that made it, and an upload would be refused) |
| below a removed list | — | `remove` |

Only complete pulls decide by absence; a realtime row (`complete: false`) and a full page act only on the
rows they name.

Applying it:
- **create** → `TripTreeSync.adoptRemote(remote, under root)`: a new `ClearList(id: remote.id, …)` with
  the remote metadata (`SyncedListMetadata(remote).apply`), structure, `fileUnderTrip()`, and the
  root's sharing fields; `listMetadataJournal.adopt`; `sharedListIDs.insert`; `seedMissingBaselines`;
  `pullCursor.restart`. On iOS also `AccountDataMigration`'s scope rules: `backupAccountScope` stays nil
  (shared copies are never backed up).
- **update** → `applyRemoteList(remote, to: list)` (`:1019-1032`), now tree-aware: for non-owners the
  merged metadata takes the remote structure (`adoptingStructure(of:)`), always. For the owner, the
  structure group merges like any group. After applying: a list whose structure became top-level
  (parent nil) is un-filed (`isArchived = false`, `archiveReason = nil`) and leaves the tree's caches; a
  list whose structure gained a parent is filed.
- **remove** → `deleteLocalSubtree(id)`: `forgetList` for each list of the subtree, then
  `context.delete` deepest first. No server writes (the server already has it).
- **upload** → `uploadTreeLists(ids)`: first `fetchListRows(ids)` (§4.9) and `TripTreeSync.uploadChecks`
  for each list against its row, and whether this device put it in the tree (**intended**:
  `pendingTreeUploads`, persisted at `clearlist.coopQueue.<scope>.treeUploads` from `treeListAdded` or a
  re-adoption until the upload lands):

  | Row | Intended here | Otherwise |
  |---|---|---|
  | none | upload | upload |
  | tombstoned under this root | remove locally (deletion wins) | remove locally |
  | tombstoned elsewhere | new ids (`readoptedID`), then upload | wait |
  | live under this root | upload | adopt the server's row (another device uploaded it after this pull's snapshot) |
  | live elsewhere (another trip, top level) | upload (it moves) | wait (iCloud's copy of a stop another device moved out, or of a move it hasn't sent yet) |

  A list whose parent in the batch waits, waits; one whose parent is removed goes with it. Then bound,
  `upsertTreeListRows` (sole-writer rows, batched, `return=representation`): a row that comes back with
  `deleted_at` met a tombstone (merge-duplicates keeps it) and is removed locally, not accepted. For each
  accepted list `listMetadataJournal.adopt(SyncedListMetadata(list))`, `sharedListIDs.insert`,
  `pullCursor.restart`, then its items as sole-writer first-push rows (failed, the first `pullItems`
  pushes them). A refusal (HTTP 400 with `code` `23514` and a `clearlist_tree:` message) → `detachRefusedStop(id)`:
  the stop becomes a personal top-level list (`moveOutOfTrip`, then Stop Sharing's local detach: new ids,
  sharing fields cleared). No data is lost and the upload isn't retried forever. This can't happen
  through the UI; it guards against a race with another owner device.

**Orphaned shared stops** (root missing locally, e.g. iCloud delivered a stop first): their root id is
in `sharedRootIDs`; `reconcileTree(rootID)` fetches it; if visible and the device has no copy,
`importRemoteSharedLists`' create path (`:1110-1119`) makes the root first, then the plan adopts the rest.

### 4.5 Realtime: one channel per tree

`subscribe(to:)`/`unsubscribe(from:)` (`:284-294`) count presenters by **tree root**
(`subscriberCounts.add(treeRootID(of: list))`). A stop screen holds its trip's channel. The topic stays
`realtime:coop:<root lowercase>`, so presence (who's online, M9's "who's here") is per trip.

`TripTreeSync.bindings(rootID:, listIDs:)` (pure) returns the join's `postgres_changes`, replacing
`:328-334` for tree roots:

| event | table | filter |
|---|---|---|
| `*` | `list_items` | `list_id=in.(<every live list id of the tree, lowercase, sorted>)` |
| `*` | `grocery_lists` | `id=eq.<root>` |
| `*` | `grocery_lists` | `root_list_id=eq.<root>` |
| `INSERT` | `list_activity` | `list_id=in.(<same ids>)` |
| `*` | `list_shares` | `list_id=eq.<root>` |

- At most 50 ids (invariant 6); Supabase Realtime's `in` filter takes up to 100 values.
- A plain list (not a trip, no stops) uses the single-list bindings, exactly as today. A **trip without
  stops** uses the tree bindings (`bindings(rootID:listIDs:isTree:)` with `isTree`), so its first stop's
  row reaches members live.
- `rebindTreeChannelIfNeeded(root)`: when the bindings change (a stop created, adopted or removed; a list
  turned into a trip or back), and the channel is joined, join again with the new bindings (superseding
  the old join), keeping the subscriber count. A re-join isn't a reconnect (`RealtimeClient` reports no
  missed changes), so the channel **owes a tree pull once the new join is acknowledged**
  (`TreeCatchUps`, `RealtimeChannel.onJoined`): events on any list during the switch are only in a pull.
  Run after `reconcileUnit`, `reconcileTree`, a local stop add/delete, an upload, a layout PATCH and a
  realtime row (the root's or a stop's).
- A realtime row that **creates** a stop pulls its items at once (`TripTreeSync.itemPulls`): its plans'
  events were filtered out by the old `in.(…)` until the rebind.
- `handleRemoteChange(change, listID: root)` (`:891-931`) routes by row, not by channel:
  - `list_items`: `fetchList(remote.listId)`; apply only if `treeRootID(of:)` is this root (else drop).
  - `grocery_lists` with `id == root`: today's path. With `root_list_id == root`: through
    `TripTreeSync.plan` with the single row (create, update or remove), then rebind.
  - `list_activity`: into `activityByList[row.list_id]` and the root's tree feed (§6.3 Activity).
  - `list_shares`: unchanged (root rows only).
- Echo suppression is unchanged (`last_modified_by == me`). The owner's other iPhones get the owner's
  stops through iCloud and the next tree pull; Android's through the pull.
- **Older realtime servers** without `in` support would refuse the join. Smoke check 4 (§10).

### 4.6 Outbound

- **A new stop** (`TripTreeEdits.addStop`, then `syncEngine.treeListAdded(stop)`): when the root is
  shared, `uploadTreeLists([stop.id])` at once, then rebind. Offline or failed: the next
  `reconcileTree` uploads it (absent remotely, no baseline).
- **Metadata and structure** (name, dates, place, layout, order, parent) go through the save observer
  and `ListMetadataJournal` (`:818-825`, `:766-797`), unchanged except:
  - `sendListMetadata` builds `entry.fields.changes(since: entry.baseline, includeStructure: list.shareRole == "owner")`.
  - `patchListMetadataRow` (`ServicesSupabaseManager.swift:1199-1213`) asks for
    `select=id,layout,parent_list_id,root_list_id,sort_order_in_parent` when the patch has structure
    columns, and returns the row. If the returned structure differs from what was sent (the server
    corrected a root, kept a layout, or kept an editor's shape), the engine applies the returned
    structure locally and `acknowledge`s it as the baseline: **the server's shape snaps back**.
  - A **refusal** (HTTP 400, `code` `23514`, message starting `clearlist_tree:`) drops only the
    structure part: the pending entry's structure is reset to its baseline's, the rest is re-sent, and a
    `reconcileTree` is scheduled. Any other error keeps today's behaviour (keep the entry, retry later).
- **Deleting a stop** (owner; `syncEngine.treeListsWillBeDeleted(stop)` before the local delete):
  enqueue `QueuedListDelete(listID: stop.id)`, always (`TripTreeSync.stopDelete`: a device's journal
  says nothing about whether another of the owner's devices uploaded it; a missing row answers 204) (persisted under
  `clearlist.coopQueue.<scope>.listDeletes`, decoded with `decodeIfPresent` → empty for older queues),
  then delete the subtree locally (no item tombstones: `handleDidSave`'s whole-list rule,
  `:833-843`, already skips them). Sending: `PATCH grocery_lists?id=eq.<stop>` `{"deleted_at":"<now Z>"}`
  (`Prefer: return=minimal`); the server deletes the sub-stops and tombstones their plans. Any 2xx
  acknowledges it (a row already gone matches nothing and still answers 204); 401, 408, 409, 429, 5xx
  and offline keep it queued; any other 4xx drops it (the stop is no longer ours to delete). `flushQueues` (`:1366-1407`) order: metadata, **list
  deletes**, item deletes, upserts.
- **Plans** use the item paths unchanged (`pushItem`, `itemWillBeDeleted`, the journal): their list id is
  the stop's.
- **Moving a plan to another stop** is `TripTreeEdits.movePlan`: insert the copy (a new id, every field
  including the plan groups) into the target stop, then `itemWillBeDeleted` + delete the original.
  `list_id` stays immutable on the wire, which the engine's item routing relies on.
- **List alerts:** `ListAlerts.itemCollected` (`ServicesListAlerts.swift:178`) and the shopping alert
  are not raised for trip nodes (a ticked plan isn't "collected"); `given` and `noted` are.

### 4.7 Tree lifecycle

| Action | iOS change (Android ports it in `SharedListSyncEngine.kt`) |
|---|---|
| **Stop Sharing** (owner) | `stopSharing(root)` (`:522-550`): `unshareList(root)` (invites, then memberships: one statement cuts the tree), then for the **whole tree** `forgetList`, clear the sharing fields, and `TripTreeEdits.reidentify(tree)`: new ids for every list and item, parent/root rewritten through the map. The server rows stay orphaned, as today. Android: `SharedListStore.rekeyTree` plus `moveTreeToScope(PERSONAL_SCOPE)` in one transaction. |
| **Delete trip** (owner) | `deleteList(root)` (`:556-574`): Stop Sharing, then `softDeleteList(oldRootID)` (the server deletes every stop and their plans), then `PATCH list_items?list_id=eq.<old root>&deleted_at=is.null` as today, then delete the local tree. |
| **Leave** (member) | `leaveSharedList(root)`, then `forgetList` and delete every list of the tree. |
| **Revocation** | `handleTreeRevocation(root)`: `handleRevocation` (`:1036-1042`) for every list of the tree (`shareRole = "revoked"`, root archived; stops stay filed). The Archive shows the trip, which opens read-only as a trip (§6.3). |
| **Role change** | `setShareRole` (`:1151-1156`) on the root, then the same role for every list of the tree (a demotion resets each list's sync state). |
| **A stop removed by the owner** (members, owner's other devices) | the plan's `remove`: the subtree is deleted locally, no archived copy (it's the owner removing a stop, not access being lost). |
| **Moving a stop out of a shared trip** (owner) | online only (spinner, like Stop Sharing). `PATCH` its structure to top level; on success the owner's copy becomes a personal top-level list through the local detach (new ids). Members lose it at the next pull (`remove`). Offline: the menu item is disabled with "Connect to the internet to move a stop out of a shared trip." |
| **Moving a list into a shared trip** (owner) | allowed for a personal, childless list: `moveIntoTrip`, then its sharing fields from the root, then `uploadTreeLists([id])` and its items through the first pull. |
| **Account deletion** | unchanged: `removeDeletedAccountData` (`:144-163`) deletes every shared copy in scope, stops included. |
| **CloudKit duplicates** | `SharedCopyDeduplicator` merges duplicate stops like lists (with the structure fields, §1.3). |

### 4.8 Conflict rules

- **Plan groups:** a group merges as a whole (§1.7). Two members moving the same plan to different days
  → the PATCH that reaches the server last wins, for the whole times group (never one member's day with
  another's time).
- **Structure:** owner-only. Members always take the server's. The owner's devices merge the group as a
  whole against the baseline; two owner devices reordering concurrently → the last PATCH wins per list.
  Siblings with equal `sortOrderInParent` sort by `eventDate`, then id, everywhere (`TripTree.children`).
- **Re-parenting races** are resolved by the server (leaf-only moves, parent lock, §1.5); a refused move
  snaps back (§4.6).
- **Reorder of stops** writes `sortOrderInParent = 0…n−1` for the moved sibling set (only values that
  change). Reorder of plans writes `sort_order` as today.
- **Deletion wins:** a stop tombstoned remotely is removed even with unsent local edits to it or its
  plans (as an item tombstone wins today, `:959-973`); its queued item edits are dropped.

### 4.9 REST additions

| Call | iOS (`ServicesSupabaseManager.swift`) / Android (`SupabaseRest.kt`) |
|---|---|
| `fetchTree(rootID, knownIDs)` | `GET /rest/v1/grocery_lists?root_list_id=eq.<root>&or=(deleted_at.is.null,id.in.(<known ids, lowercase, sorted, no root>))&select=*&order=id.asc&limit=100` (no known ids: `deleted_at=is.null` instead of the `or`) → `([RemoteList], complete: rows < 100)` (`TripTreeSync.treePath`, `isCompletePull`). Live rows (at most 50) plus the tombstones of lists this device has: tombstones are unbounded. |
| `fetchListRows(ids)` | `GET /rest/v1/grocery_lists?id=in.(<ids, lowercase, sorted>)&select=*` → `[RemoteList]`, live or tombstoned, wherever they live (an upload's check, §4.4) |
| `upsertTreeListRows(rows)` | `upsertListRows`' batches as `POST /rest/v1/grocery_lists?select=*` with `Prefer: resolution=merge-duplicates,return=representation` → the stored rows (a tombstone shows `deleted_at`) |
| `softDeleteListOnly(id)` | `PATCH /rest/v1/grocery_lists?id=eq.<id>` `{"deleted_at":"<now Z>"}`, `Prefer: return=minimal` (a stop: the server handles its plans) |
| `patchListMetadataRow(id, fields)` | as today, with the structure `select` and the returned row (§4.6) |
| `fetchActivity(listIDs:)` | `GET /rest/v1/list_activity?list_id=in.(<ids>)&order=created_at.desc&limit=50&select=*` |

`SupabaseError` gains `isTreeRefusal` (iOS: `httpError(400, body)` whose JSON `code == "23514"` and
`message` has prefix `clearlist_tree:`; Android `SupabaseError.TreeRefused(hint)` decoded in
`SupabaseRest.request`), with the `hint` kept for logs.

### 4.10 Personal backup

`SupabaseSyncService.syncAll` (`ServicesSupabaseService.swift:58-79`) selects eligible **roots** as now
(not archived, not a template, `parentListID == nil`, eligible), then adds every live descendant of each
eligible root (`TripTree.descendants`, regardless of the stops' archive flag). Stops of an ineligible
root are never backed up. Snapshots keep one fingerprint per list; `upsertListRows` batches by depth.
Backup rows are sole-writer rows, except the four structure columns, which go **only once set**
(`SupabaseRows.list(backup: true)`): a device that hasn't yet received a move of a list into a shared trip
must not move it back out (the guard allows the owner). A list moved out of a personal trip keeps its old
row shape until the trip is shared (the share's clean-up reshapes it) or the list is (its first share sends
all four, null when unset).
A stop whose parent row failed is retried alone, as today (`:93-103`). Android `PersonalBackup.kt` the same.

### 4.11 iOS sync tests and their Android ports

New file `ClearlistTests/TripSyncTests.swift` (`@MainActor @Suite`); Android tests in `core/sync`
(`TripTreeSyncTest`, `SyncedItemFieldsPlanTest`, `ListMetadataStructureTest`, `SupabaseRowsTest`) and
`core/data` (`SharedListSyncEngineTreeTest`, `PersonalBackupTest`), named after the iOS tests.

| iOS test | Pins |
|---|---|
| `planFieldsSyncAsGroupsOnlyOnceSet` | full row has no plan keys when unset; any times field set → all four keys with nulls; place → six; cost → two; booking and travel alone |
| `planGroupsMergeAsWholes` | local day move vs remote time edit → all four local; remote place edit applies beside a local booking edit |
| `clearingAPlanGroupSendsExplicitNulls` | clearing the cost → `{cost_minor: null, currency: null}` and nothing else |
| `remotePlanRowsAreBoundedSoTheyDontEcho` | 7-decimal coordinates and a 250-scalar booking ref come back bounded; the merge sees no local change |
| `journalEntriesWithoutPlanFieldsStillDecode` | an M4-era `OfflineItemJournal` JSON decodes with nil plan fields |
| `olderServersSendNoPlanOrTreeFields` | `RemoteListItem`/`RemoteList` decode without the keys |
| `unknownLayoutsReadAsPlainLists` | `layout: "board"` → not itinerary; unknown `list_type` still `.general` |
| `structureIsOwnerOnlyAndMembersTakeTheServers` | `changes(includeStructure: false)` has no structure keys; a member's merge takes remote structure even with a local difference |
| `listJournalEntriesWithoutStructureStillDecode` | a `ListMetadataJournal` JSON from M4 decodes |
| `listRowsGoParentsFirstThenByColumns` | the §1.7 `listBatches` vector, plus a parent outside the batch → layer 0 |
| `aTreePullCreatesUpdatesRemovesAndUploads` | every row of the §4.4 table (a member removes anything absent; the owner's sub-stop whose parent is nowhere waits) |
| `aStopThatArrivedThroughICloudIsAdoptedNotUploaded` | no baseline + live remote → update, server wins; nothing uploaded |
| `membersNeverUploadStops` | `isOwner: false` → `upload` empty; absent stops removed, baseline or not |
| `newStopsAreFiledAndInheritTheTripsSharing` | `addStop`: filed, layout, parent/root, order = max + 1, sharing fields from the root |
| `deletingAStopRemovesItsSubtreeAndQueuesOneTombstone` | `stopDelete` over the unit: subtree deepest first; one `QueuedListDelete` for the top, always |
| `listDeletesPersistAndOlderQueuesDecode` | the queue round-trips; a queue JSON without `listDeletes` decodes empty |
| `stopSharingReidentifiesTheWholeTreeAndKeepsItsShape` | every list and item gets a new id; parent/root rewritten; shape equal under the map |
| `revocationOfTheRootRevokesEveryStop` and `roleChangesOnTheRootReachEveryStop` | the lifecycle table |
| `treeChannelsBindEveryLiveList` | the exact bindings for a 3-list tree (lowercase, sorted `in.(…)`); a root-only tree gets today's four bindings |
| `treeChannelEventsRouteToTheirList` | a `list_items` row for a stop applies to the stop; one for another tree is dropped; a `grocery_lists` insert with this root creates the stop |
| `aRefusedStructureEditSnapsBackAndSendsTheRest` | a refusal resets only structure; name still sent; a returned corrected root becomes the baseline |
| `aRefusedStopUploadDetachesItInsteadOfRetrying` | `detachRefusedStop`: personal, top level, new ids |
| `backupSendsStopsOfEligibleTripsParentsFirst` | selection and order |
| `orphanedStopsShowInTheArchive` | `TripTree.orphans`; the Archive filter |
| `activatedStopsStayFiled` | `activateSharedCopy` on a stop leaves it archived |
| `collectedAlertsSkipTrips` | `itemCollected` not called for a plan |

`ClearlistTests/TripTreeSyncScenarioTests.swift` pins the engine's tree glue, one scenario per sync-review
finding (each failed on the f54b12b6 behaviour):

| iOS test | Pins |
|---|---|
| `aSubStopWaitsForAParentICloudHasntDelivered` | owner: a sub-stop whose parent is nowhere is neither removed, uploaded nor detached; with the parent, both upload; the parent's tombstone removes it; a member's goes |
| `aTruncatedPullDecidesNothingByAbsence` | `treePath` (live rows + known tombstones); a full page is incomplete and the plan removes, detaches and uploads nothing |
| `sharingATripKeepsListsThatLiveOnThisDevice` | `shareCleanup`: personal → reshape, shared copy elsewhere → upload there, absent → tombstone |
| `aStopICloudBringsAfterTheShareIsAdoptedWithNewIDs` | `readoptCandidates`, `readopt` (deterministic `readoptedID` for tombstoned rows, children follow, the root's sharing), then uploaded parents first; the `readoptedID` vector |
| `uploadsNeverLandOnATombstone` | `uploadCheck` for tombstones (here → remove; elsewhere → reidentify if intended, else wait) and for an upsert's reply |
| `aPullOlderThanAnUploadDoesntDetachIt` | `changedDuringPull`: no detach, remove, create or update from an older snapshot; a tombstone still removes |
| `newStopsReachMembersWithTheirPlans` | a trip root alone binds the tree; `needsRebind`; a realtime create's `itemPulls`; `TreeCatchUps` once per acknowledged re-join |
| `membersDropStopsTheServerNoLongerHas` | a member's unbaselined stops go on a complete pull, not on a single row |
| `anUploadNeverPullsAMovedOutStopBackIn` | `uploadCheck` for live rows (elsewhere → wait unless intended; here → adopt unless intended); `uploadChecks` cascades to children |
| `adoptedStopsTakeTheServersCopyAndTheTripsSharing` | `adoptRemote` (new and reused copies), `updateAction` |
| `aRefusedBulkUploadIsRetriedRowByRow` | `uploadRows`: bulk, then row by row on a refusal; tombstoned replies; offline stops the run |

The existing tests must pass unchanged (`SYNC_SPEC` §9), in particular `Cycle1RealtimeTests` (single
lists keep their bindings) and `SharedCopyDeduplicator` (`Cycle1SyncEngineTests.swift:302-400`).

---

## 5. Days and time

New file **`UtilitiesTripTime.swift`** (nonisolated; Android `core/features-logic/…/TripTime.kt` with
`java.time`, available natively at minSdk 26). All calendar arithmetic uses the Gregorian calendar and
the POSIX locale; only display uses the reader's locale.

**The stop's zone:** `TripTree.zone(of node, in lists) -> TimeZone`: the node's own zone
(`TripTree.ownZone`: its **stored** place's `timeZoneID`, bounded) when set, else its parent's, up to the
root, else `TimeZone.current`. The stored place, not `effectivePlace`: an older build that edits the
place's text leaves the place fields behind, and the node's noons and plan times were written in that
zone, so its days and times don't shift under it. On a shared trip the server clears the place fields at
that edit (`20261107140000`), so the node then inherits its parent's zone (a known limit). A trip without
any place reads in the device's zone (documented; M9's "your time" hint covers the rest). `ownZone` also
tells which sub-stops inherit a changed zone (the Stop Details sheet rezones those in the same save).
Making a list a trip (`TripTreeEdits.makeTrip`) stores its event dates again at local noon of the days
they read as.

**Stored values:**
- A stop's range is **dates**, stored as `eventDate`/`eventEndDate` at **local noon** of the first and
  last day in the stop's zone (`TripTime.noon(day:zone:)`). Noon survives a zone error of up to ±11 h
  without changing the date, so a stop reads as the same days on every phone.
- A plan's time is an instant (`startAt`, UTC) plus `dayDate`; durations are real minutes.
- Times display in the stop's zone: `TripText.time(instant, zone:)` uses
  `Date.FormatStyle.dateTime.hour().minute()` with `timeZone = zone` (12/24 h from the locale).

**Functions** (same names on Android):

| Function | Rule |
|---|---|
| `localDate(_ instant, zone) -> String` | `yyyy-MM-dd` of the instant in the zone |
| `minuteOfDay(_ instant, zone) -> Int` | 0…1439 |
| `instant(day:minute:zone:) -> Date` | the instant of local `day` at `minute`. `naive` = the wall time read as UTC; `offA` = the zone's offset at `naive − 86400`, `offB` at `naive + 86400`; candidates `c1 = naive − offA`, `c2 = naive − offB`; a candidate is valid when the zone's offset at it equals the offset used. Both valid and different (a repeated hour) → the earlier; one valid → it; none (a skipped hour) → `c1`, which lands after the gap, shifted forward by its length. This equals `ZonedDateTime.of(…)`'s rule; iOS implements it by hand (no `Calendar.date(from:)`, whose gap handling isn't specified). |
| `noon(day:zone:)` | `instant(day: day, minute: 720, zone:)` |
| `days(of node, in lists) -> [String]` | M4's `EventRange.days(start: eventDate, end: effectiveEventEnd ?? eventDate, in: zone, limit: 92)`; no start → `[]` |
| `tripDays(root, in lists) -> [String]` | the sorted union of every node's days (a trip without stops: the root's) |
| `dayNumber(_ day, trip) -> Int` | days from the first of `tripDays` to `day`, plus 1, by ISO date arithmetic on the strings (UTC calendar), so DST never shifts it |
| `moveTime(_ instant, from zone, toDay:, in zone2) -> Date` | keeps the local time of day: `instant(day: toDay, minute: minuteOfDay(instant, zone), zone: zone2)` |
| `rezone(stop, from:, to:)` | when a stop's zone changes (its place is replaced), keeps local dates and wall-clock times: the range's noons and every timed plan of the stop and of sub-stops that inherit its zone are recomputed with `instant(day:minute:zone:)` in the new zone; `dayDate` unchanged. Run by the Stop Details sheet's save, in the same save. |

**A trip without stops behaves like a single stop:** the root is the only node; its range, place and
zone are the stop's (§6.2).

**Vectors** (`ClearlistTests/TripDaysTests.swift`; Android `TripTimeTest`, also on ART through
`:compat:device`, per `android/CLAUDE.md`):

| Case | Input | Output |
|---|---|---|
| days | Europe/London, noon 2026-06-01 … noon 2026-06-04 | `2026-06-01` … `2026-06-04` (4) |
| spring forward | Europe/London, 2026-03-28 … 2026-03-30 (a 23-hour day) | 3 days |
| fall back | Europe/London, 2026-10-24 … 2026-10-26 (25 hours) | 3 days |
| zone of a place | instant `2026-05-31T23:30:00Z`: London / New York | `2026-06-01` / `2026-05-31` |
| gap | `instant("2026-03-29", 90, Europe/London)` (01:30 doesn't exist) | `2026-03-29T01:30:00Z` (02:30 BST) |
| repeat | `instant("2026-10-25", 90, Europe/London)` (01:30 twice) | `2026-10-25T00:30:00Z` (the first, BST) |
| half-hour DST | `instant("2026-10-04", 135, Australia/Lord_Howe)` (02:15 is in the 02:00→02:30 gap) | `2026-10-03T15:45:00Z` (02:45 +11:00, moved forward by the 30-minute gap; equals `ZonedDateTime.of`) |
| noon | `noon("2026-06-02", Asia/Tokyo)` | `2026-06-02T03:00:00Z` |
| day number | trip days `2026-06-01…06-09`; `2026-06-02` | 2 |
| move keeps the time | 10:30 Rome on 2 Jun → 4 Jun | `2026-06-04T08:30:00Z` |
| rezone keeps wall time | a stop London → Tokyo; plan 10:30 London on 2 Jun | 10:30 Tokyo on 2 Jun (`2026-06-02T01:30:00Z`); range noons move to Tokyo noon |
| no start | a stop without dates | `[]` (Ideas only) |
| limit | a 100-day stop | 92 days |

---

## 6. UX (iOS reference)

### 6.1 New files (folder-synced; `project.pbxproj` isn't touched)

| File | Contents |
|---|---|
| `ModelsTrip.swift` | §1.3 |
| `UtilitiesTripTime.swift` | §5: `TripTime`, `TripDays`, `TripText` (formatting), `TripCountdown`, `TripNowNext` |
| `UtilitiesTripReflow.swift` | §7: `DayOrder`, `Reflow`, `StopRange` (shrink/undo) |
| `UtilitiesPlanTextParser.swift` | §6.6: `PlanTextParser`, `PlanDraft`, `PlanTextInterpreting`, `OnDevicePlanInterpreter` |
| `ServicesTripTreeSync.swift` | §4: `TreePlan`, `TripTreeSync` |
| `ServicesPlanPlaceResolver.swift` | resolves a parsed `@ place` with `MKLocalSearch` (`import MapKit`, never UIKit) |
| `ServicesTripSeed.swift` | `-clearlist.uiTestSeedTrip YES` seeds the UI-test trip, as `ServicesReceiptMaintenance.swift:87-90` seeds receipts |
| `ViewsTripRootView.swift` | `TripRootView`, `TripRoute`, routing |
| `ViewsTripOverviewView.swift` | `TripOverviewView`, `TripHeader`, `StopCard`, the timeline |
| `ViewsStopAgendaView.swift` | `StopAgendaView`, `DayStrip`, `DayChip`, `DayHeader`, the Ideas section, drag and drop |
| `ViewsTripDayView.swift` | `TripDayView`, `DayPage`, `PlanRailRow`, `FreeTimeRow`, `NowNextBanner`, `DayQuickAddBar`, `TravelGapSlot` (M6 hook: `EmptyView` now) |
| `ViewsPlanCard.swift` | `PlanCard` (shared by agenda and day) |
| `ViewsStopDetailsSheet.swift` | add and edit a stop, or the trip's details |
| `ViewsPlanDetailsSection.swift` | Item Details' Plan section |

Views follow `ios/CLAUDE.md`: no UIKit imports, no `Color(.systemX)`, `#if canImport(UIKit)` guards for
iOS-only modifiers (`.tabViewStyle(.page)`, `.navigationBarTitleDisplayMode`, toolbar placements).
Fonts via `.app(...)`; colours from `Theme.current`; all five styles.

### 6.2 Creating a trip, and turning a list into one

- **New List ▸ Type ▸ "Trip"** (decision: a kind, not a separate button). `ListKind.all`
  (`ViewsComponentsListKinds.swift:31-104`) gains, after `camping`:
  `.init(id: "trip", name: "Trip", symbol: "signpost.right.and.left", emoji: "🧭", type: .general, colorHex: "#2DD4BF", keywords: ["itinerary", "road trip", "city break", "interrail", "tour"])`.
  `.general` keeps shopping, packing suggestions and purchase history off. `createList`
  (`ViewsNewListSheet.swift:376-400`) sets `newList.layout = TripLayout.itinerary` when the chosen kind
  is `trip`. Older builds see a 🧭 General list.
- **List ▸ More ▸ "Make This a Trip"** (`moreMenu`, `ViewsListDetailView.swift:1059-1169`), symbol
  `signpost.right.and.left`, id `list-make-trip`: shown for personal lists and the owner's shared lists
  that aren't templates, archived, permanent or recurring. It calls `TripTreeEdits.makeTrip`; the list's
  items become Ideas (no `dayDate`). It's an edit of `layout` (owner-only on the server).
- **Trip ▸ More ▸ "Turn Back into a List"** (id `trip-turn-back`): only with no live stops; clears
  `layout`. Plans keep their fields (invisible in a plain list).
- **List ▸ More ▸ "Add to Trip…"** (id `list-add-to-trip`), personal childless lists only, when a trip
  exists: a picker of trips and stops at depth < 3 (title "Add to Trip"), then `moveIntoTrip`.
- **Stop ▸ More ▸ "Move Out of Trip"** (id `trip-move-out`), owner, leaf stops: `moveOutOfTrip` (and on
  a shared trip the online detach of §4.7).
- Hidden for trip nodes in their More menus: Sort By, Reorder Items, Import Recipe, Scan Receipt,
  Share Out Items, Take Turns, Start/Save Template, Start Shopping, Permanent, recurrence and reminders.

### 6.3 Navigation and screens

`HomeView.openListColumn` (`ViewsHomeView.swift:220-229`): `list.isTripNode ? TripRootView(rootID: list.id) : ListDetailView(list: list)`, both `.id(list.id)`.

**`TripRootView`** owns a `NavigationStack(path: $path)` with
`enum TripRoute: Hashable { case node(UUID), day(stop: UUID, day: String) }`; a `@Query` of the tree
(`#Predicate { $0.id == rootID || $0.rootListID == rootID }`); `syncEngine.subscribe(to: root)` on
appear and `unsubscribe` on disappear. A node with live children shows `TripOverviewView(node:)`; one
without shows `StopAgendaView(node:)`. So a trip without stops behaves like a single stop, and a stop
with sub-stops shows its own overview.

**Trip overview** (`TripOverviewView`, id `trip-overview`):
1. **Header** (`TripHeader`, id `trip-header`): the node's name (large title), its span
   (`TripText.dayRange(first, last)`: "Mon 1 – Tue 9 Jun"), then:
   - before departure: M3's `FlipClock(target: TripCountdown.target(root))` with the label
     "until the trip" (id `trip-countdown`). The target is the earliest timed plan on the trip's first
     day, else local midnight of the first day in the first node's zone; no days → no clock;
   - during the trip: `Text("Day \(n) of \(total)")` (id `trip-progress`);
   - after it: nothing;
   - the weather summary: M4's `WeatherStrip` for the node's own place and range
     (`WeatherRequest.trip(place:start:end:)`, id `trip-weather`), hidden as M4 hides it.
2. **Timeline:** a `LazyVStack` of `StopCard`s for the children (`TripTree.children`), joined by a
   2 pt vertical rule in `accentColor.opacity(0.3)` with a 10 pt dot per card. Sub-stops show as smaller
   cards, indented 24 pt, under their stop.
   - `StopCard` (id `stop-card-<uuid lowercase>`): name (17 pt semibold); dates (`TripText.dayRange`,
     15 pt secondary, "Mon 1 – Thu 4 Jun"); up to 4 weather symbols with highs from
     `WeatherStore.shared.forecast(WeatherRequest.trip(…))` (loaded in the card's `.task(id:)` only for
     stops in progress or starting within 14 days); "12 plans" / "1 plan" / "No plans yet"; "2 stops" when
     it has sub-stops. Tap pushes `.node(stop.id)`.
   - Context menu (owner): "Edit Stop" (`pencil`), "Add Sub-stop" (`plus`, depth < 3),
     "Move Up"/"Move Down" (`arrow.up`/`arrow.down`), "Move Out of Trip", "Delete Stop" (`trash`,
     destructive). Delete confirms: title "Delete \(name)?", message "Its plans and sub-stops are deleted
     for everyone on the trip." (shared) or "Its plans and sub-stops are deleted." (personal), buttons
     "Delete Stop" / "Cancel".
   - Reorder: More ▸ "Reorder Stops" turns on `EditMode` with `.onMove` on top-level stops; sub-stops
     reorder in their stop's overview. Writes `sortOrderInParent` (§4.8).
3. **"Add Stop"** (`Label("Add Stop", systemImage: "plus.circle.fill")`, id `trip-add-stop`), owner
   and personal only, opens `StopDetailsSheet(.add(parent: node))`. Editors and viewers see the footnote
   "Only the trip's owner can add stops." (id `trip-owner-only`).
4. **"Not in a Stop"** (id `trip-not-in-stop`), only when the node has its own live plans: their
   `PlanCard`s, each with "Move to Stop" (a menu of children) in its context menu.
5. **First stop:** adding the first stop to a node that has plans asks once
   ("Move the trip's plans into \(name)?", buttons "Move Plans" / "Keep Them in the Trip"). Move uses
   `movePlan` with each plan's day kept when it's inside the stop's days, else Ideas.

Empty trip (no stops, no dates, no place, no plans): the agenda's Ideas section is preceded by a card
(id `trip-empty`): "Where and when?" (headline), "Add the trip's place and dates, then plan by day or
add stops." (subheadline), buttons "Add Dates and Place" (`trip-add-details`) and "Add Stop".

Toolbar: the share button (existing `ShareListSheet` on the **root**; on any node it shares the trip),
and More: "Trip Details" (root) or "Stop Details" (stops), "Reorder Stops", "Shift Later Plans"
(toggle), "Activity" (the tree's feed via `fetchActivity(listIDs:)`, each entry with its stop's name as
the second line), "Turn Back into a List", "Move Out of Trip", "Delete Stop".

**Stop screen** (`StopAgendaView`, id `stop-agenda`):
- **Day strip** (`DayStrip`, id `day-strip`), pinned above the agenda: a horizontal `ScrollView` of
  `DayChip`s for `TripDays.days(of: node)`, 8 pt apart, 16 pt side padding, scrolling to keep the
  selected chip visible. `DayChip` (id `day-chip-<yyyy-MM-dd>`): weekday ("Sun", 12 pt semibold
  secondary), day number ("2", 20 pt semibold, `.monospacedDigit()`), the weather symbol
  (`WeatherConditions.symbol`, multicolour, 16 pt) or a clear spacer; `.fixedSize()`; selected =
  `accentColor` fill with white text. Tap scrolls the agenda to the day's header
  (`proxy.scrollTo(day, anchor: .top)`); long press (0.4 s) pushes `.day(stop, day)`. Accessibility:
  one element, label "Sunday 2 June, Sunny, high 22°" (`TripText.dayLabel`; weather part only when
  known), hint "Scrolls to the day", the `.isButton` trait (`.isSelected` when selected), custom action
  "Open Day".
- **Agenda:** `ScrollViewReader { ScrollView { LazyVStack(alignment: .leading, spacing: 8, pinnedViews: [.sectionHeaders]) { … } } }`:
  1. **Ideas first** (id `stop-ideas`): header "Ideas" with its count; rows are `PlanCard`s ordered by
     `sortOrder`; empty: "Ideas without a day go here. Drag one onto a day to plan it." (footnote,
     secondary). The Ideas header is a drop target ("Move to Ideas").
  2. One `Section` per day with a **sticky** `DayHeader` (id `day-header-<date>`):
     `Text("Day \(n) · \(TripText.headerDate(day))")` ("Day 2 · Sun 2 Jun", 15 pt semibold), then, when
     the forecast has the day, `· ` + the condition symbol + `TemperatureText.degrees(high)` ("☀️ 22°"),
     then a trailing open button (`Image(systemName: "chevron.right.circle")`, 44×44 hit area, id
     `day-open-<date>`, label "Open Day \(n)") pushing `.day(stop, day)`. The header has
     `.accessibilityAddTraits(.isHeader)` and the label "Day 2, Sunday 2 June, Sunny, high 22°". Its
     background is the theme's surface, so rows scroll under it.
  3. Under each header, the day's plans in `DayOrder` (§7), with `TravelGapSlot(from:to:)` between
     consecutive plans that both have places (M6 fills it), and "Nothing planned" (id
     `day-empty-<date>`) for an empty day.
  - The selected chip follows the topmost visible header (`onScrollTargetVisibilityChange`).
- **Drag to schedule:** each `PlanCard` is `.draggable(PlanDrag.payload(item.id))`, where the payload is
  the `String` `"clearlist-plan:<uuid lowercase>"` (no custom UTType, so Info.plist doesn't change).
  `DayHeader`, `DayChip` and the Ideas header are `.dropDestination(for: String.self)`: each payload
  naming a plan of this stop moves it (`TripPlanEdits.move(plan, toDay:)`, §7), highlighting while
  targeted. Viewers get no drag. Accessibility and keyboard users get the same moves as actions on every
  card: "Move to Day…" (a menu of the stop's days), "Move to Ideas", "Move to Stop…".
- **Add bar** (the list add bar's style, `ViewsListDetailView.swift:2552`), id `add-plan`, placeholder
  "Add a plan to \(TripText.shortDate(day))…" for the selected day, or "Add an idea…" while Ideas is at
  the top or the stop has no days. Submitting runs the parser (§6.6) and inserts the plan into that day
  (or Ideas) through `itemAdded`.
- **No dates:** above Ideas, a card "Add dates to plan by day" with "Add Dates" (id `stop-add-dates`).

**Day screen** (`TripDayView`, id `trip-day`), pushed from a header's open button or a chip's long press:
- Pages per day: `TabView(selection: $day) { ForEach(days) { DayPage(day: $0).tag($0) } }` with
  `.tabViewStyle(.page(indexDisplayMode: .never))` inside `#if canImport(UIKit)`; elsewhere a single
  `DayPage`. Toolbar "Previous Day"/"Next Day" (`chevron.left`/`chevron.right`, mirrored in RTL, ids
  `day-previous`/`day-next`) on every platform, disabled at the ends. Title
  "Day \(n) · \(TripText.headerDate(day))".
- `DayPage` is a plain `List`:
  - **Now and next** (`NowNextBanner`, id `day-now-next`), only when `day` is today in the stop's zone:
    `TimelineView(.everyMinute)` over `TripNowNext.compute(plans, now)`: "Now · \(name) · until \(end)"
    for a timed plan with `start ≤ now < planEnd` (zero-length plans are never "now"), and
    "Next · \(name) · \(start)" for the first later start; hidden when neither exists.
  - **Rows** (`PlanRailRow`, id `plan-<uuid>`): a time rail on the leading side
    (`@ScaledMetric(relativeTo: .caption) var railWidth = 56`) with the start (15 pt semibold,
    `.monospacedDigit()`) and the end under it (13 pt secondary), a 10 pt dot and a 2 pt rule joining
    rows; untimed plans get a hollow dot and no time. Then the `PlanCard`. A card whose start is before
    the previous timed plan's end shows "Overlaps \(previous name)" in orange (id `plan-overlap-<uuid>`).
  - **Free time** (`FreeTimeRow`, id `day-free-<uuid of the earlier plan>`) between consecutive timed
    plans when the gap is ≥ 15 min: "1 h 30 min free" (`TripText.duration` + " free"), 13 pt secondary,
    then `TravelGapSlot`.
  - `.onMove` on the plan rows (long-press drag; no Edit button): the re-flow of §7.3.
  - Swipe: trailing "Delete" (destructive) and "Move to Ideas"; leading "Done"/"Not Done" (check).
  - **Quick add** (`DayQuickAddBar`, `safeAreaInset(edge: .bottom)`): a `TextField("Add a plan…")`
    (id `day-add-plan`) and a time button (id `day-add-time`) showing "Any time" or the chosen time,
    which opens a popover with `DatePicker("Time", selection:, displayedComponents: .hourAndMinute)` in
    the stop's zone (`.environment(\.timeZone, zone)`), plus "Any Time" to clear. A time parsed from the
    text wins over the picker. The new plan goes on this day, then §7.2 re-flow.
  - **Map** (M9): a toolbar "Map" button (`map`, id `day-map`) behind `TripFeatures.dayMap = false`;
    hidden in M5.
- It behaves like a list: plans check and cross out exactly as items do (below).

**`PlanCard`** (id `plan-<uuid lowercase>`), used by the agenda and the day:
- Leading check button (id `plan-check-<uuid>`, label "Done" / "Not done"): `toggleChecked(by:)` and
  `syncEngine.itemToggled` (`ServicesSharedListSyncEngine.swift:632-639`), as list rows do. A checked
  plan stays in place with a filled check and secondary text (no Collected section in trips).
- Body: the time ("10:30–12:00", "10:30 · 1 h 30 min", or "10:30"; omitted when untimed, and in Ideas a
  remembered time shows muted), the name (17 pt), then one secondary line joining place name, the booking
  reference ("Ref ABC123") and the cost (`MinorUnits` formatting in the plan's currency) with " · ", and
  M1's link chip. Crossed out (M2): struck through at 45% opacity, in place.
- Tap opens Item Details. With M2's "Double tap" setting, double tap crosses out (single tap waits for
  the window); with "Long-press menu", it's in the context menu. The context menu always has Cross Out /
  Restore, Move to Day…, Move to Ideas, Move to Stop…, Delete.
- Accessibility: one element, label `TripText.planLabel`: "10:30 to 12:00, British Museum, Great Russell
  Street, booking ABC123, £24.00" + ", done" or M2's crossed-out wording; actions as the context menu.

**Item Details for a plan** (`ViewsItemDetailSheet.swift:93-108`): when `item.isPlan`,
`PlanDetailsSection` replaces `quickDetailsSection` (`:99`) and `purchaseIntelligenceSection` is skipped:
- "Day" (`Picker`, id `plan-day`): "Ideas" plus each day of the stop ("Sun 2 Jun").
- "Time" toggle (id `plan-time-toggle`); when on: "Starts" (`DatePicker` hour and minute in the stop's
  zone, id `plan-starts`), "Length" (`Picker`, id `plan-length`: "No End", "Ends At", "Duration"), then
  "Ends" (id `plan-ends`, ≥ start, same day) or "Duration" (a `Stepper` in 15-minute steps, 15 min …
  24 h, id `plan-duration`, showing `TripText.duration`).
- "Place": M4's place rows (`event-place` styling) with ids `plan-place`, `plan-place-search`,
  `plan-place-remove`, reusing `PlaceSearchView` (prefilled with the `📍` line of §6.6 when present).
- "Booking reference" (`TextField`, id `plan-booking-ref`).
- "Cost" (`TextField` with `.decimalPad`, parsed by `MinorUnits.parse`, id `plan-cost`) and "Currency"
  (the existing `CurrencyPickerView`, `ViewsCurrencyPickerView.swift:53`, id `plan-currency`), defaulting
  to the last currency used in the trip, else the app's currency.
- Saving a change of day or time runs the §7 re-flow for the affected days.

**Stop Details sheet** (`StopDetailsSheet`, id `stop-details-sheet`), modes `.add(parent:)` and
`.edit(node:)`; title "Add Stop", "Stop Details" or "Trip Details":
- "Name" (`TextField`, id `stop-name`; defaults to the picked place's name when empty);
- "Place" (M4's place row and `PlaceSearchView`, id `stop-place`);
- "First Day" and "Last Day" (`DatePicker(displayedComponents: .date)`, ids `stop-first-day`,
  `stop-last-day`, last ≥ first, in the place's zone); a stop can have no dates ("Add Dates" toggle,
  id `stop-dates-toggle`). Superseded by F2 §4.3 (docs/plans/designs/F2-fewer-taps-itineraries.md): one range
  calendar (`range-calendar`, `range-day-<yyyy-MM-dd>`) replaces the two pickers, and Add Stop opens on Find a Place;
- toolbar "Cancel" and "Add"/"Done" (id `stop-save`).
- Add defaults: first day = the previous sibling's last day, else the parent's first day, else today in
  the zone; last day = first + 2, clamped to the parent's last day when that's ≥ the first.
- Save writes the range at local noons, `eventPlace` and `place` together (M4), runs
  `TripTime.rezone` when the zone changed, and `StopRange.shrink` (§7.4) with its undo toast on the
  presenting screen.

**Settings ▸ Lists:** "Shift Later Plans" (`Toggle`, id `settings-shift-later`, key
`clearlist.trip.shiftLaterPlans`, default `true`), footer "When a plan moves or runs longer, later plans
that day move with it if they'd overlap." The More menu toggle binds the same `@AppStorage`. Stored
like every setting (M2 design §4).

**Archive:** a revoked or archived trip opens in `ArchivedListDetailView` as a read-only
`TripRootView(rootID:, readOnly: true)` (no add bar, drag, check, menus).

### 6.4 Strings and identifiers (verbatim; Android copies them)

Module `feature/trip` unless noted; plurals use `<plurals>` on Android.

| iOS text | Android name |
|---|---|
| `Trip` (kind) | literal in `core/catalog` `ListKind.kt`, as the other kinds |
| `Make This a Trip` / `Turn Back into a List` | `list_make_trip` (listdetail) / `trip_turn_back` |
| `Add to Trip…` / `Add to Trip` | `list_add_to_trip` / `list_add_to_trip_title` (listdetail) |
| `Move Out of Trip` | `trip_move_out` |
| `Connect to the internet to move a stop out of a shared trip.` | `trip_move_out_offline` |
| `Couldn't add the stop to the shared trip, so it's now a list of its own.` | `trip_stop_detached` |
| `until the trip` | `trip_countdown_label` |
| `Day \(n) of \(total)` | `trip_progress` = `Day %1$d of %2$d` |
| `Add Stop` / `Add Sub-stop` / `Edit Stop` / `Delete Stop` | `trip_add_stop` / `trip_add_substop` / `trip_edit_stop` / `trip_delete_stop` |
| `Delete \(name)?` | `trip_delete_stop_title` = `Delete %1$s?` |
| `Its plans and sub-stops are deleted for everyone on the trip.` / `Its plans and sub-stops are deleted.` | `trip_delete_stop_shared` / `trip_delete_stop_personal` |
| `Move Up` / `Move Down` / `Reorder Stops` | `trip_move_up` / `trip_move_down` / `trip_reorder_stops` |
| `Trip Details` / `Stop Details` / `Add Stop` (sheet title) | `trip_details` / `stop_details` / `trip_add_stop` |
| `Only the trip's owner can add stops.` | `trip_owner_only` |
| `Where and when?` / `Add the trip's place and dates, then plan by day or add stops.` / `Add Dates and Place` | `trip_empty_title` / `trip_empty_message` / `trip_add_details` |
| `Not in a Stop` / `Move to Stop` | `trip_not_in_stop` / `plan_move_to_stop` |
| `Move the trip's plans into \(name)?` / `Move Plans` / `Keep Them in the Trip` | `trip_first_stop_title` = `…into %1$s?` / `trip_first_stop_move` / `trip_first_stop_keep` |
| `\(n) plan` / `\(n) plans` / `No plans yet` | plurals `stop_plan_count` / `stop_no_plans` |
| `\(n) stop` / `\(n) stops` | plurals `stop_substop_count` |
| `Opens the stop` (hint) | `stop_card_hint` = `open the stop` (the `event_card_hint` precedent) |
| `Ideas` / `Ideas without a day go here. Drag one onto a day to plan it.` | `stop_ideas` / `stop_ideas_empty` |
| `Day \(n) · \(date)` | `day_header` = `Day %1$d · %2$s` |
| `Day \(n), \(long date)` (header and chip labels, then `, ` + weather) | `day_label` = `Day %1$d, %2$s` |
| `Open Day \(n)` / `Open Day` (action) | `day_open` = `Open Day %1$d` / `day_open_action` |
| `Scrolls to the day` (hint) | `day_chip_hint` = `scroll to the day` |
| `Nothing planned` | `day_empty` |
| `Add dates to plan by day` / `Add Dates` | `stop_no_dates` / `stop_add_dates` |
| `Add a plan to \(date)…` / `Add an idea…` / `Add a plan…` | `add_plan_to_day` = `Add a plan to %1$s…` / `add_idea` / `day_add_plan` |
| `Move to Day…` / `Move to Ideas` | `plan_move_to_day` / `plan_move_to_ideas` |
| `Moved \(n) plan to Ideas` / `Moved \(n) plans to Ideas` | plurals `stop_moved_to_ideas` |
| `Previous Day` / `Next Day` | `day_previous` / `day_next` |
| `Now · \(name) · until \(time)` / `Next · \(name) · \(time)` | `day_now` = `Now · %1$s · until %2$s` / `day_next_plan` = `Next · %1$s · %2$s` |
| `\(h) h \(m) min` / `\(m) min` / `\(h) h` | `duration_hours_minutes` = `%1$d h %2$d min` / `duration_minutes` = `%1$d min` / `duration_hours` = `%1$d h` |
| `\(duration) free` | `day_free_time` = `%1$s free` |
| `Overlaps \(name)` | `plan_overlaps` = `Overlaps %1$s` |
| `Any time` / `Any Time` (button) / `Time` | `plan_any_time` / `plan_any_time_button` / `plan_time` |
| `Done` / `Not done` (check labels) | `plan_done` / `plan_not_done` |
| `Ref \(ref)` / `booking \(ref)` (label part) | `plan_ref` = `Ref %1$s` / `plan_booking_label` = `booking %1$s` |
| `Plan` / `Day` / `Starts` / `Length` / `No End` / `Ends At` / `Duration` / `Ends` | `plan_section` / `plan_day` / `plan_starts` / `plan_length` / `plan_length_none` / `plan_length_end` / `plan_length_duration` / `plan_ends` (itemdetail) |
| `Booking reference` / `Cost` / `Currency` | `plan_booking_ref` / `plan_cost` / `plan_currency` (itemdetail) |
| `Name` / `Place` / `First Day` / `Last Day` / `Add` | `stop_name` / `stop_place` / `stop_first_day` / `stop_last_day` / `stop_add` |
| `Shift Later Plans` / `When a plan moves or runs longer, later plans that day move with it if they'd overlap.` | `settings_shift_later` / `settings_shift_later_footer` (settings) |
| `In a trip` (archive reason) | not translatable: `TripLayout.filedReason`, a data literal (`core/model`), like `Completed` (API_CONTRACT §7.10) |
| `Share the whole trip instead.` | server text; no resource |

Identifiers (Android testTags identical): `list-make-trip`, `list-add-to-trip`, `trip-turn-back`,
`trip-move-out`, `trip-overview`, `trip-header`, `trip-countdown`, `trip-progress`, `trip-weather`,
`stop-card-<uuid>`, `trip-add-stop`, `trip-owner-only`, `trip-empty`, `trip-add-details`,
`trip-not-in-stop`, `stop-agenda`, `day-strip`, `day-chip-<date>`, `stop-ideas`, `day-header-<date>`,
`day-open-<date>`, `day-empty-<date>`, `add-plan`, `stop-add-dates`, `trip-day`, `day-previous`,
`day-next`, `day-now-next`, `day-free-<uuid>`, `day-add-plan`, `day-add-time`, `day-map`, `plan-<uuid>`,
`plan-check-<uuid>`, `plan-overlap-<uuid>`, `plan-day`, `plan-time-toggle`, `plan-starts`,
`plan-length`, `plan-ends`, `plan-duration`, `plan-place`, `plan-place-search`, `plan-place-remove`,
`plan-booking-ref`, `plan-cost`, `plan-currency`, `stop-details-sheet`, `stop-name`, `stop-place`,
`stop-dates-toggle`, `stop-first-day`, `stop-last-day` (both replaced by F2's `range-calendar`), `stop-save`,
`settings-shift-later`. The Trip
kind uses the kind picker's existing per-kind identifier with id `trip`. UUIDs in identifiers are
lowercase; dates are `yyyy-MM-dd`.

### 6.5 VoiceOver, TalkBack and Dynamic Type

- Every drag has an action equivalent (§6.3); every icon-only button has a label.
- Day headers are headers (`.isHeader` / `heading()`), so the rotor jumps by day.
- Chips, cards and headers are single elements with full labels (dates in words through
  `weekday(.wide).day().month(.wide)` in the reader's locale; times in the stop's zone).
- Dynamic Type: chips and the rail width scale (`.fixedSize()`, `@ScaledMetric`); at accessibility
  sizes the day header uses `ViewThatFits` to put the weather on a second line, and stop cards stack the
  weather under the dates. Nothing truncates the plan name to one line below accessibility sizes
  (2 lines, then the full text in Item Details).
- Reduce Motion: scroll-to-day without animation; the flip clock follows M3.

### 6.6 The add-bar parser (on-device)

`PlanTextParser.parse(_ text: String, locale: Locale) -> PlanDraft?` (pure; Android
`core/features-logic/…/PlanTextParser.kt` with the same rules, no regex with `\d`/`\s`, per
`android/CLAUDE.md`):

```swift
nonisolated struct PlanDraft: Equatable { var name: String; var startMinute: Int?; var durationMinutes: Int?; var placeQuery: String? }
```

Rules, applied to the trimmed text after mapping every Unicode decimal digit (`Nd`) to ASCII:
1. **Optional leading word** `at` (any case) followed by whitespace, only when a time follows.
2. **Time** at the start, then at least one whitespace and a non-empty rest; otherwise no time and the
   whole text is the name. Forms (case-insensitive):
   - 24-hour: `H:MM`, `HH:MM`, `H.MM`, `HH.MM`, `HhMM`, `Hh` (French), each optionally followed by
     ` Uhr`; and `H Uhr` (German). Hours 0–23, minutes exactly two digits 00–59.
   - 12-hour: `H`, `H:MM` or `H.MM`, then optional space, then `am`, `pm`, `a.m.`, `p.m.`, or the locale's
     `amSymbol`/`pmSymbol` (Calendar). Hours 1–12; `12am` = 0:00, `12pm` = 12:00.
   - A **range**: time, optional spaces, one of `-`, `–`, `—`, `to`, optional spaces, time. A side
     without am/pm takes the other side's. `durationMinutes = (end − start) mod 1440`; 0 → nil.
   - Never 4-digit `HHMM`, and never a bare number (`10 museums` is a name).
3. **Place:** the **last** `@` that is preceded by whitespace and followed by at least one
   non-whitespace character splits the rest into name and place query (both trimmed). An `@` inside a
   word (an email) never splits. If the name would be empty, the name is the place query.
4. Empty name → `nil` (the add bar does nothing).

| Input (en_GB) | Draft |
|---|---|
| `10:30 British Museum @ Great Russell St` | name `British Museum`, start 630, place `Great Russell St` |
| `9.15 Breakfast` | `Breakfast`, 555 |
| `7pm Dinner at Dishoom` | `Dinner at Dishoom`, 1140 |
| `10:30-12:00 Tower of London` | 630, duration 90 |
| `10–11am Coffee` | 600, 60 |
| `22:00-01:00 Club` | 1320, 180 |
| `12am Night bus` / `12pm Lunch` | 0 / 720 |
| `at 14:00 Check in` | `Check in`, 840 |
| `10h30 Musée d'Orsay` | 630 |
| `10 Uhr Frühstück` | 600 |
| `١٠:٣٠ المتحف` | `المتحف`, 630 |
| `10.30 p.m. Show` | 1350 |
| `10:30am Brunch` | 630 |
| `Email bob@example.com` | whole text, no place |
| `10:30` / `25:00 Thing` / `1030 Thing` / `10 museums` | the whole text, no time |
| `10:30 @ Big Ben` | name `Big Ben`, 630, place `Big Ben` |
| `Gelato @ ` | `Gelato @` |

(Pinned for en_GB and en_US; locale am/pm symbols are accepted on top but not pinned, because ICU and
the JDK differ.)

**Creating the plan:** the target day (or Ideas), `startAt = TripTime.instant(day:minute:zone:)` when a
start and a day exist (in Ideas the time of day is remembered by storing the instant on the stop's
first day, or today in the stop's zone when it has no days; a later move keeps that time, §7.2),
`durationMinutes`. The place query resolves on the device:
`PlanPlaceResolver.resolve(query, near: node's place)`: iOS `MKLocalSearch` (natural-language query,
region 50 km around the stop's place when it has one), first map item → M4's
`PlaceSearch.place(from:title:subtitle:)` → `ServerBounds.place`; Android `places` `autocomplete`
`{q, near}` then the first suggestion's `place`, else `geocode {completion}` (M4 §2.2; costs quota, one
call per plan). If nothing resolves within 5 s, the query is kept as the first line of the plan's notes,
`📍 <query>`, and the Place row's "Find on Map" opens prefilled with it.

**AI hook (off):** `protocol PlanTextInterpreting { func interpret(_ text: String, context: PlanContext) async -> PlanDraft? }`,
with `OnDevicePlanInterpreter` (wraps the parser) as the only implementation, and
`PlanParsing.aiEnabled = false` (a constant, no setting). An AI implementation would call
`parse-natural-language` with a scan reservation; it isn't built, because the owner hasn't enabled it.

---

## 7. Re-flow rules

Pure functions in `UtilitiesTripReflow.swift` (Android `core/features-logic/…/Reflow.kt`), operating on
value snapshots `PlanSlot { id, sortOrder, start: Int? (epoch s), end: Int?, duration: Int?, crossedOut: Bool }`;
the caller writes back only the fields that change (each plan's times group once).

### 7.1 Order within a day (`DayOrder.normalize`)

1. Sort the day's plans by `(sortOrder, id)`.
2. Note the positions of the timed plans (`start != nil`).
3. Sort the timed plans by `(start, sortOrder, id)` and put them back into those positions in that order.
4. Untimed plans keep their positions. Write `sortOrder = position` where it changed.

So timed plans always read chronologically and **untimed plans keep their position in the order**.

`planEnd(P) = end ?? start + duration × 60 ?? start`. Crossed-out plans (M2) never shift and never cause
a shift; checked plans take part.

### 7.2 After a change (`Reflow.apply(day:changed:before:enabled:)`)

`before` is the changed plan's `(start, planEnd)` on this day before the change, or nil when the plan
has just arrived (new, from Ideas, from another day, or a reorder, §7.3).

1. If `enabled` is false ("Shift Later Plans" off), the plan is untimed or crossed out, or the shift
   amount below is ≤ 0: only `normalize`.
2. `later` = the other timed, not crossed-out plans with `start ≥ P.start`, ordered by
   `(start, sortOrder, id)`; plans with `start == P.start` count as later than P.
3. The shift amount `s`:
   - **P kept its start and ends later** (its end or duration grew): `s = newEnd − oldEnd` ("by the change");
   - **anything else** (a new start, an arrival, a reorder): `s = planEnd(P) − later[0].start`, the
     overlap with the first later plan.
4. `cursor = planEnd(P)`. For each `Q` in `later`: if `Q.start < cursor`, shift Q by `s` (start, and
   end when set; duration kept) and set `cursor = planEnd(Q)`; otherwise stop.
5. A shift that would move Q's start onto another local date stops the walk before Q: Q and later plans
   keep their times, and Q shows the overlap note.
6. `normalize`.

**Moving a plan to another day keeps its start time:** `TripPlanEdits.move(plan, toDay:)` sets
`dayDate`, and when timed, `startAt = TripTime.moveTime(startAt, from: zone, toDay:, in: zone)` and
`endAt` by the same offset; then `apply(day: target, changed: plan, before: nil, …)`. The source day only
normalizes (nothing shifts earlier, ever). Moving to Ideas clears `dayDate` only.

### 7.3 Reorder on the Day screen (`Reflow.reorder(day:moving:to:enabled:)`)

- **Untimed P:** new order by position, then `normalize` (timed order is unchanged).
- **Timed P:** in the new order, `prev` = the last timed, not crossed-out plan before P; `next` = the
  first after it. `P.start = planEnd(prev)` when `prev` exists, else the earliest start among the day's
  other timed plans (P's own start when there are none). With re-flow off, `P.start = min(that, next.start)`
  when `next` exists. P keeps its length. Then `apply(…, before: nil, enabled:)` and `normalize`, with P's
  `sortOrder` placed just before `next`'s so ties read in drop order.

### 7.4 Shrinking a date range (`StopRange.shrink`)

`removed = oldDays − newDays`. Every plan with `dayDate ∈ removed` gets `dayDate = nil` (times kept), in
the same save as the new range. If any moved, the presenting screen shows the undo toast
"Moved \(n) plans to Ideas" with "Undo" for 5 s (the `UndoToast` style, `ViewsListDetailView.swift:2787-2809`);
Undo restores the old range and those plans' days in one save. Moving a range (1–3 Jun → 2–4 Jun)
removes 1 Jun, so its plans go to Ideas the same way. Growing a range moves nothing.

### 7.5 Test vectors (both platforms; Europe/London, 2 June 2026 unless noted; times local)

`ReflowTests.swift` (iOS) and `ReflowTest.kt` (Android, also on ART) use these tables verbatim.

| # | Day before | Change | Day after |
|---|---|---|---|
| R1 | A 10:00–12:00, B 12:30 (60 min), C 14:00 (120) | A's end → 13:00 | A 10:00–13:00, B 13:30 (60), C 15:00 (120) |
| R2 | A 10:00–12:00, B 13:00 (60) | A's end → 12:45 | unchanged B |
| R3 | A 10:00–12:00, B 12:30 (60) | A's end → 11:00 | unchanged B |
| R4 | R1, re-flow off | A's end → 13:00 | only A changes |
| R5 | X 09:00–10:00, Y 11:00 (60), Z 12:15 (30) | P (10:30, 60) arrives from 1 Jun | X, P 10:30–11:30, Y 11:30 (60), Z 12:45 (30) |
| R6 | X 09:00–10:00, Y 10:00 (60) | P (10:30, 60) arrives | P 10:30–11:30; X and Y unchanged (Y starts before P, so it never shifts; the overlap stays) |
| R7 | U1 (untimed, sort 0), A 10:00 (sort 1), U2 (untimed, sort 2), B 09:00 (sort 3) | normalize | U1, B, U2, A |
| R8 | A 10:00 (60), B 11:00 (60), C 12:00 (60) | reorder C to the top | C 10:00, A 11:00, B 12:00 |
| R9 | A 10:00 (60), B 11:00 (60), C 12:00 (60) | reorder A after B | B 11:00, A 12:00, C 13:00 |
| R10 | R8, re-flow off | reorder C to the top | C 10:00 (60), A 10:00, B 11:00; order C, A, B |
| R11 | A 10:00, B 10:00 (no lengths) | P (10:00, 30) arrives | P 10:00–10:30, A 10:30, B 10:30 |
| R12 | A 22:30 (60), B 23:30 (30) | A's duration → 120 (ends 00:30 on 3 Jun; s = 60) | B would start 00:30 on 3 Jun: the walk stops; B unchanged, with "Overlaps A" |
| R13 | A 10:00 (60), B 10:30 crossed out, C 11:00 (60) | A's duration → 90 (s = 30) | B unchanged; C 11:30 |
| R14 | Europe/London, 29 Mar 2026: A 00:30 GMT (60) = 00:30Z…01:30Z, B 02:15 BST = 01:15Z (30) | A's duration → 90 (s = 30) | B 01:45Z (02:45 BST); A displays 00:30–03:00 |
| R15 | plan at 10:30 Rome on 2 Jun | move to 4 Jun | `2026-06-04T08:30:00Z`, `dayDate` `2026-06-04` |
| R16 | stop 1–4 Jun; plans on 1 (2), 2 (1), 4 (1) Jun | range → 2–3 Jun | three plans to Ideas, toast "Moved 3 plans to Ideas"; Undo restores range and days |
| R17 | stop 1–3 Jun; one plan on 1 Jun | range → 2–4 Jun | that plan to Ideas |
| R18 | stop 1–3 Jun | range → 1–5 Jun | nothing moves, no toast |

Overlap notes ("Overlaps Y" on P in R6, "Overlaps A" in R12) are pinned in the view-model test
`planOverlapNotesNameThePreviousPlan`, not in the re-flow tests.

---

## 8. Android port

| iOS | Android |
|---|---|
| list and item fields, `TripLayout`, `isTripNode` | `core/model` (`ClearList.kt`, `ListItem.kt`, `TripLayout.kt`) |
| `TripTree`, `TripTime`, `TripDays`, `TripText`, `TripCountdown`, `TripNowNext`, `DayOrder`, `Reflow`, `StopRange`, `PlanTextParser` | `core/features-logic` (`TripTree.kt`, `TripTime.kt`, `TripText.kt`, `Reflow.kt`, `PlanTextParser.kt`); `java.time` for zones; `NumberFormat`/`DateTimeFormatter` in the reader's locale for display only |
| `ServerBounds` additions | `core/common` `ServerBounds.kt` (code-point checks, no regex) |
| `SyncedItemFields`, `SyncedListMetadata`, `RemoteList(Item)`, `SupabaseRows.listBatches`, `TripTreeSync` | `core/sync` |
| `fetchTree`, `softDeleteListOnly`, `fetchActivity(listIDs)`, structure `select`, `TreeRefused` | `core/network` `SupabaseRest.kt`, `SupabaseError.kt` |
| engine tree layer (§4) | `core/data` `SharedListSyncEngine.kt` (`reconcile` `:1159` split as on iOS; `openChannel` `:929` with `TripTreeSync.bindings`; `handleRemoteChange` `:977` routing; `shareList` `:638`, `stopSharing` `:784`, `deleteList` `:824`, `leaveList` `:769`, `handleRevocation` `:1299`, `setShareRole` `:1141` tree-wide); `SharedListStore` gains `listsInTree(scope, rootId)`, `deleteSubtree(scope, ids)`, `rekeyTree(scope, map)`, `moveTreeToScope(ids, from, to)` (Room `RoomSharedListStore.kt`, one transaction each) |
| `TripTreeEdits`, `TripPlanEdits` | `core/data` `TripRepository.kt` (next to `ListRepository`), writing through `SharedListStore` and calling the engine's hooks |
| personal backup | `core/data` `PersonalBackup.kt` (§4.10) |
| `ListKind` Trip | `core/catalog` `ListKind.kt` (after `camping`, `:159`); `feature/newlist` sets `layout` |
| "Make This a Trip", "Add to Trip…" | `feature/listdetail` More menu |
| `TripRootView`, overview, agenda, day, `PlanCard`, `StopDetailsSheet` | new module **`feature/trip`**: `TripRoute.kt` (navigation `trip/{rootId}`, `trip/{rootId}/node/{id}`, `trip/{rootId}/day/{stopId}/{date}`), `TripOverviewScreen.kt`, `StopAgendaScreen.kt` (`LazyColumn` with `stickyHeader` per day; `LazyRow` day strip; drag via `Modifier.dragAndDropSource`/`dragAndDropTarget` with the same `clearlist-plan:<uuid>` text payload, plus the accessibility actions as `customActions`), `TripDayScreen.kt` (`HorizontalPager` across days; a `LazyColumn` rail; long-press reorder with a reorderable-list helper in `core/designsystem` if none exists, else up/down actions), `PlanCard.kt`, `StopDetailsSheet.kt`, `TripViewModel.kt` |
| Plan section | `feature/itemdetail` `PlanDetailsSection.kt` in `ItemDetailSheet.kt` |
| Home routing and filters | `feature/home`: open `trip/{id}` for trip nodes; children filtered out (`parentListId == null`) and filed |
| Archive | `feature/home` archive: roots and orphans only |
| flip clock, weather strip, place search | M3's Compose flip clock; M4's `WeatherStrip`, `PlaceSearchPage` |
| settings | `AppSettings.SHIFT_LATER_PLANS` (`choice`/boolean as M2's, key `clearlist.trip.shiftLaterPlans`, default true); `IosSettingsSourcesTest`'s `@AppStorage` count + 1 |
| icons | `signpost.right.and.left`, `chevron.right.circle`, `map`, `arrow.up`, `arrow.down` added to `tools/generate_icons.py` `SYMBOLS`, regenerated (M4 §5 note) |

Rules: comments cite iOS `file:line`; `strings.xml` comments cite the Swift lines; DI in
`app/di/TripModule.kt` (the parser's resolver wraps `PlaceSearch`).

**Parity tests:** `feature/trip` `TripSourcesTest` (in the style of `EventSourcesTest.kt`): every §6.4
string and identifier against the iOS view files; the Trip kind against `ViewsComponentsListKinds.swift`;
the parser vectors parsed from `ClearlistTests/PlanTextParserTests.swift`; the re-flow tables parsed
from `ClearlistTests/ReflowTests.swift` (so the two tables can't drift).

**Screenshots** (Roborazzi, as the existing screenshot tests): trip overview (with countdown, three stops,
one sub-stop), stop agenda (Ideas + three days, one weather), day screen (now and next, free time, an
overlap), Stop Details sheet, Item Details Plan section, empty trip. Each in native style light and
dark, and at **font scale 2.0**; overview and agenda also in **RTL** (`RightToLeftScreensTest`). New RTL
goldens are recorded under the same JDK as the five known baseline failures (§2 of the plan), and
STATUS.md says so.

---

## 9. Tests per tier, and docs

### 9.1 iOS (Swift Testing, `@MainActor @Suite`)

- `ClearlistTests/TripTreeTests.swift`: `childrenSortByOrderThenDateThenID`, `depthAndTreeAreDerivedFromIDs`,
  `newStopsAreFiledAndInheritTheTripsSharing`, `turningBackIntoAListNeedsNoStops`,
  `movingInNeedsAPersonalChildlessListOfTheSameOwner`, `movingOutUnfilesTheList`,
  `reidentifyRewritesParentsAndRoots`, `movingAPlanCopiesEveryFieldAndDeletesTheOriginal`,
  `orphansAreStopsWhoseTripIsMissing`, `homeAndArchiveSkipStops`, `copiesKeepPlanFields`,
  `placeAccessorOnItemsWritesOnlyWhatChanges`, `makingATripStoresItsDatesAtNoon`,
  `zonesReadTheStoredPlaceAndInheritFromParents`, `everydayListsSkipStops`.
- `ClearlistTests/TripDaysTests.swift`: the §5 vectors (`daysComeFromTheStopsRangeInItsZone`,
  `dstDaysAreStillOneDayEach`, `localTimesThatDontExistMoveForward`, `repeatedLocalTimesTakeTheFirst`,
  `halfHourDSTZones`, `rangesAreStoredAtLocalNoon`, `dayNumbersCountFromTheTripsFirstDay`,
  `movingKeepsTheTimeOfDay`, `rezoningKeepsWallClockTimes`, `stopsWithoutDatesHaveNoDays`,
  `daysAreCappedAt92`), plus `countdownTargetsTheFirstPlanOrMidnight` and `nowAndNextReadTheDay`.
- `ClearlistTests/ReflowTests.swift`: R1–R18 (one test per row, named after the rule, e.g.
  `laterPlansShiftByTheChangeOnlyWhenTheyOverlap`, `untimedPlansKeepTheirPositions`,
  `reorderTakesTheSlotAndPushesLaterPlans`, `shiftsNeverCrossMidnight`, `crossedOutPlansNeverShift`,
  `shrinkingARangeMovesPlansToIdeasWithUndo`).
- `ClearlistTests/PlanTextParserTests.swift`: the §6.6 table, plus `aiInterpretationIsOff`.
- `ClearlistTests/TripSyncTests.swift` and `ClearlistTests/TripTreeSyncScenarioTests.swift`: §4.11.
- `ClearlistTests/PlanBoundsTests.swift`: the §1.6 vectors (`bookingRefsAreOneTrimmedLine`,
  `costsNeedBothPartsWithinRange`, `dayDatesMustBeRealDates`, `planTimesDropAnEndWithoutAStart`,
  `layoutsAndTravelModesAreLowercaseWords`, `fitServerBoundsCoversPlanFields`).
- `ClearlistTests/TripViewModelTests.swift` (pure view logic): `dayHeadersReadDayDateAndWeather`,
  `chipLabelsReadTheWholeDay`, `planLabelsJoinTimePlaceBookingAndCost`, `planOverlapNotesNameThePreviousPlan`,
  `addBarTargetsTheSelectedDayOrIdeas`, `freeTimeShowsFromFifteenMinutes`, `ownerOnlyControlsHideForMembers`.
- **UI tests** `ClearlistUITests/TripUITests.swift` (launch `-clearlist.skippedAuth YES -clearlist.uiTestSeedTrip YES`;
  no network): `testStopAgendaShowsIdeasThenDays` (Ideas, three headers, chips scroll the agenda),
  `testOpeningADayFromItsHeaderAndSwipingToTheNext`, `testDraggingAnIdeaOntoADayHeader`
  (`press(forDuration:thenDragTo:)` onto `day-header-…`; asserts the card moved),
  `testShrinkingTheDatesMovesPlansToIdeasWithUndo`, `testCreatingATripFromNewList`. If
  `ios/scripts/check.sh` lists UI tests by name, add these five.

### 9.2 Android (names follow iOS)

- `core/common` `ServerBoundsTest`: the plan bounds (also on ART via `:compat:device`).
- `core/features-logic`: `TripTreeTest`, `TripTimeTest` (§5 vectors, on ART), `ReflowTest` (R1–R18),
  `PlanTextParserTest` (on ART: digits and case folding), `TripViewModelLogicTest`.
- `core/sync`: `TripTreeSyncTest`, `SyncedItemFieldsPlanTest`, `ListMetadataStructureTest`,
  `SupabaseRowsTest` (`list rows go parents first then by columns`), `OfflineItemJournalTest`
  (`journal entries without plan fields still decode`), `ListMetadataJournalTest` (`… without structure …`).
- `core/network`: `SupabaseRestTreeTest` (MockWebServer: `fetchTree` URL, structure `select`, a 23514
  body → `TreeRefused`).
- `core/data`: `SharedListSyncEngineTreeTest` (the engine rows of §4.11 driven through `TestServer` and
  the fake realtime socket: share uploads parents first, a tree pull adopts and removes stops, a refused
  structure edit snaps back, list deletes replay after restart, tree channel bindings and rebind,
  revocation and roles reach every stop), `PersonalBackupTest` (`backup sends stops of eligible trips
  parents first`), `TripRepositoryTest`.
- `core/database`: `ClearlistMigrationsTest` (`a version 4 database migrates to version 5 with no trips`),
  `ListDaoTest` (`a tree and its plans round-trip`), `RoomSharedListStoreTest` (`subtree deletes, tree
  rekeys and scope moves are one transaction each`).
- `feature/trip`: `TripSourcesTest`, `TripOverviewScreenTest`, `StopAgendaScreenTest` (`dragging an idea
  onto a day header schedules it`, via the accessibility action and the drag), `TripDayScreenTest`
  (`reordering re-flows the times`), screenshots (§8).
- `feature/itemdetail` `PlanDetailsSectionTest`; `feature/newlist` `NewListFormTest` (`the trip kind
  makes an itinerary`); `feature/home` `HomeTripsTest` (`stops never show on home or in the archive`).

### 9.3 Backend

`supabase/tests/trips.test.mjs` (§2.3); `full-schema.test.mjs` as §2.3 says; `account-deletion.test.mjs`
gains `an owner's deletion removes their trips and a member's plans in stops go to the owner`.

### 9.4 Docs (in the same commits)

**`android/docs/API_CONTRACT.md`:**
- Deployment status line (`:5`): add `20261107150000_trips`.
- §2.1: four rows (`layout`, `parent_list_id`, `root_list_id`, `sort_order_in_parent`) with CHECKs and
  FKs; the shape CHECK; triggers `grocery_lists_tree_guard` and `grocery_lists_tree_delete`; the RLS
  table rewritten ("owner, or a member of the list's root"); a paragraph on trees (invariants 1-8).
- §2.2: fourteen plan rows; trigger `list_items_plan_times`; `list_items_assignee` now reads the root;
  the RLS table ("the caller's role on the list's root", `clearlist_tree_role`).
- §2.3/§2.4: rows only on roots; `list_shares_tree_root`/`share_invites_tree_root` (42501 "Share the
  whole trip instead.").
- §2.5: activity policies by root. §2.9: `clearlist_list_role` (service only).
- §2.10: rows for `bookingRef` (200), `cost` (0…10⁹ + ISO code), `duration` (1…10080), `dayDate`,
  `planTimes`, `layout`, `travelMode`.
- §3.12 list-notify: roles, audience and mutes read on the root.
- §4.2: one channel per tree, the bindings table (§4.5); §4.3: routing by row.
- §5.1: the stop row example; `listBatches`. §5.2: plan keys "only when set, by group". §5.3: the five
  groups. §5.4: structure columns, owner only, the `select` and snap-back, the 23514 refusal.
- New §5.17 "Tree pull" (`fetchTree`) and §5.18 "Stop delete" (`softDeleteListOnly` and what the server
  does).
- §5.8: the item groups and the list structure group. §5.10/§5.12: Stop Sharing, delete, leave and
  revocation are tree-wide.
- §7.10: `In a trip` (filed reason). §8: backup of trees (roots' eligibility, parents first).
- §9: tree versions of Share, Join and Launch.
- §10 new invariants: 17 "memberships and invites only on roots; stops follow the root's role";
  18 "only the owner writes `layout`, `parent_list_id`, `root_list_id`, `sort_order_in_parent`; send them
  as one group"; 19 "stops are stored filed (`is_archived` true); never read a stop's archive flags";
  20 "list rows go parents first across POSTs (`listBatches`)"; 21 "`list_id` of an item never changes;
  moving a plan is insert + delete". Invariant 15's optional keys gain the plan groups and the
  structure group.

**`android/docs/SYNC_SPEC.md`:** §1.1 (trees), §2.4 (tree bootstrap), §2.6 (tree channels), §2.10
(tree reconcile and `TreePlan`), §4.1 (plan groups), §5.1 (structure group), §6.3–6.5 (tree-wide
lifecycle), §7.3 (tree refusals), §9 (the new tests, §4.11).

**`supabase/ROLLOUT.md`:** step A list: `#   20261107150000_trips` after M4's `20261107140000` line
(the rollout test needs it), fix the file counts; a paragraph: what it adds, that RLS changes apply at
once with the same answers for every existing list, that it must be pushed **before** either app ships
trips, and that older apps are unaffected. "Verify locally" unchanged (no Edge function).

**`supabase/BACKEND_REVIEW.md`:** "7 November: trips and nested sharing (local only, not deployed)":
the helper and why not denormalised rows; policies rewritten with identical meaning for existing
lists; owner-only shape (guard, leaf-only moves, parent lock); no invites or memberships on stops; the
50-list cap; soft-delete cascade; the root-resolving bodies (assignee, release, list-notify);
`clearlist_list_role` not executable by clients; FKs bypass RLS, so the guard checks owners itself.

**Other:** `android/docs/IOS_FEATURE_INVENTORY.md` §6 (identifiers); `android/docs/TEST_PORT_MAP.md`
(§9.1 ↔ §9.2); `android/STATUS.md` (a `## Log` line, and the RTL note); `docs/IOS_RECOMMENDED_CHANGES.md`
if Android finds anything better; `VERIFICATION.md` (the CloudKit schema deploy step);
`android/docs/PLAY_DATA_SAFETY.md` and `web/src/pages/Legal.tsx` (drafts flagged for the owner):
"Trips you plan (places, times, booking references and costs) are saved with the list, and shared with
its members if you share the trip."

---

## 10. Decisions, risks and smoke tests

### 10.1 Decisions made here

1. **`layout = "itinerary"`** (open-ended text, unknown → plain list); no `ListType` case; trips are
   `.general` with the 🧭 Trip kind.
2. **Plain id fields for the tree** (no SwiftData relationship), `sortOrderInParent` optional.
3. **One owner per tree; structure is owner-only** (create, move, reorder, layout, delete). Editors edit
   stop details and plans. "Only the trip's owner can add stops."
4. **Leaf-only re-parenting**, 3 levels, 50 lists per tree: no cycle checks or subtree rewrites needed.
5. **RLS through one helper on the root** (`clearlist_tree_role`), memberships and invites only on
   roots; no denormalised rows (§2.1). Internal `clearlist_list_role` for definer code and M7.
6. **No capability header** (§3.2). Old members never see stops because they enumerate through their
   own memberships.
7. **Stops are filed as archived** ("In a trip") on every platform, which hides them from older
   iPhones' everyday surfaces and from unaudited surfaces in new builds; orphans surface in the new
   Archive (§3.3).
8. **Server-side soft-delete cascade** for stops and their plans; refusals (`23514 clearlist_tree:`) for
   impossible shapes, snap-back for corrected ones, detach for a refused upload.
9. **One realtime channel per tree** (same topic as the root's), with `in.(…)` filters and rebinds.
10. **Plan field groups:** times (start, end, duration, day), place, cost, booking, travel; each sent
    and merged whole, only once set. `travelModeToNext` ships now (no UI).
11. **Stop ranges are dates stored at local noon**; times are instants shown in the stop's zone;
    changing a stop's zone keeps wall-clock times; the DST rule equals `ZonedDateTime.of`.
12. **Days are derived and capped at 92**; day numbers count from the trip's first day.
13. **Plans move between stops as copy + delete** (`list_id` immutable).
14. **Re-flow:** later plans shift by the change only when they'd overlap; arrivals and reorders shift
    by the first overlap; nothing ever shifts earlier or across midnight; crossed-out plans don't count;
    a global "Shift Later Plans" setting (default on).
15. **Shrinking (or moving) a range sends removed days' plans to Ideas** with a 5 s undo.
16. **The Day screen's rail is a list** (rows with times), not a minute-scaled canvas, so Dynamic Type
    and font scale 2.0 work.
17. **The parser** is on-device only, with a fixed grammar; an unresolved place becomes a `📍` note.
18. **No "collected"/"shopping" alerts for trips**; given/noted work through the root.
19. **M7 coordination:** `20261107150000` lands before `20261107160000`, so M7 writes
    `clearlist_bill_list_role` as `SELECT public.clearlist_list_role(l.id, p_user) FROM public.grocery_lists l WHERE l.id = p_list AND l.deleted_at IS NULL AND p_user IS NOT NULL`
    instead of "replacing it later" (`docs/plans/designs/M7-bills.md:112-114`, `:270`). M9's votes use
    `clearlist_tree_role` on the plan's list; the web trip page reads a tree by `root_list_id` in a
    service function.

### 10.2 Risks

- **The archive filing is a convention.** An older iPhone's "Restore" puts a stop on that device's Home
  (new builds ignore it). Tested in `homeAndArchiveSkipStops`.
- **Older iPhones deleting a trip** leave its stops as orphans on the owner's devices until deleted from
  the Archive (the server deletes the stops for members).
- **Realtime `in` filters** must be supported by the hosted Realtime (smoke 1); rebinds churn when many
  stops change at once (rebind debounced 1 s).
- **RLS cost** is unchanged in kind (two index lookups per row); confirm with `EXPLAIN ANALYZE` (smoke 6).
- **Copy + delete moves** lose `added_by`/`created_at` and write "deleted"/"added" to the activity feed.
- **Gesture conflicts:** the paging `TabView` and `List.onMove`, and `.draggable` inside a `LazyVStack`
  with sticky headers, need checking on a device (smoke 7).
- **Device-zone fallback** for trips without places: two phones in different zones can read different
  days until a place is set.
- **Editors can't add stops** (product limit, easy to relax later: a second INSERT policy plus the
  guard's owner check on the parent).

### 10.3 Builders must smoke-test (record results in the final report)

1. Hosted Realtime accepts a join with `list_id=in.(…)` and `root_list_id=eq.…`, delivers a plan insert
   in a stop and a new stop row to a member, and stops delivering after the member is removed.
2. PostgREST answers a tree refusal with HTTP 400, `code` `23514`, the `clearlist_tree:` message and the
   hint, and both apps detect it; a `list_shares` insert on a stop gives 403 with "Share the whole trip
   instead.".
3. `cost_minor` (`bigint`) arrives as a JSON number on both platforms; `day_date` as `"yyyy-MM-dd"`.
4. With the current App Store build on a second iPhone (same iCloud): stops appear only in Archive with
   "In a trip"; deleting the trip there leaves orphans in the new build's Archive.
5. An older Android build as a member of a shared trip sees the trip and its own plans only.
6. `EXPLAIN ANALYZE` of a 500-plan stop pull as an editor: index lookups only.
7. On a device: drag from Ideas onto a sticky header and onto a chip; long-press chip opens the day;
   swiping days doesn't fight row reordering; VoiceOver actions move plans; font scale 2.0 / AX5 layouts.
8. A trip planned for another zone (device in London, trip in Tokyo): days, times, the countdown and the
   DST vectors read correctly.
9. CloudKit schema deployed with the 18 new keys before release (owner step).

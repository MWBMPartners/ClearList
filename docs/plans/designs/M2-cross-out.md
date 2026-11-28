# M2 design: Cross out (double tap, or the long-press menu)

Design for plan §6 M2 (`docs/plans/2026-11-holidays-itineraries-bills.md:262-291`). It assumes M1
(links) has landed first: M1 adds `ListItem.link`, `list_items.link`, the next Supabase migration and
Room version 2. Every `file:line` below is from `feature/holiday-planning` at `cba637b4`, before M1.
Rebase onto M1 and re-find each anchor by its symbol name; the line numbers will drift.

iOS paths are relative to `ios/Clearlist/` unless they start with `ClearlistTests/`. Android paths
are relative to `android/`, and `…/` stands for `src/main/kotlin/com/mwbm/clearlist/<module path>/`.

---

## 0. The model in one paragraph

An item is **crossed out** when `crossedOutAt != nil` **and** it isn't checked. A tick wins over a
cross-out: `isCrossedOut = crossedOutAt != nil && !isChecked`, on both platforms and everywhere. A
crossed-out item:

- stays where it was, in its aisle section, struck through at 45% opacity;
- is never in Collected;
- is left out of every "remaining", "total" and "done" count.

Crossing out an item that's crossed out restores it. You can only cross out an unchecked item, and
only on a list you can edit. Checking a crossed-out item (checkbox, swipe or shopping mode) clears
the cross-out and collects it. Widgets, the Watch and Siri never show a crossed-out item (D3), so
they can't tick one; a check-off they queued before it was crossed out still clears the cross-out
when it's applied. Unchecking also clears any leftover cross-out.
The fields are `crossedOutAt` and `crossedOutBy` (a display name, as `checkedBy` is). They travel as
one merge group, as the check group does, and as a **separate** group from it (except that a remote
tick that wins brings the remote pair with it, §2.4 rule 3).

---

## 1. Data model

### 1.1 iOS (SwiftData, CloudKit-mirrored)

`ModelsListItem.swift`, after `checkedAt` (`:22`):

```swift
/// When it was crossed out: still on the list, not collected (see `isCrossedOut`).
var crossedOutAt: Date? = nil
/// Who crossed it out (display name), on shared lists; nil on personal lists.
var crossedOutBy: String? = nil
```

- Both fields are optional and default to nil. No enum and no `init` parameter is added, so CloudKit
  gets a lightweight additive schema change.
- Older builds ignore the new CKRecord keys and show the item as an ordinary unchecked one. That is
  acceptable.
- **Owner step:** deploy the CloudKit schema to production before release (VERIFICATION.md:62).

Add these to the `extension ListItem` at `:90-105`:

```swift
var isCrossedOut: Bool { crossedOutAt != nil && !isChecked }
/// Still to get: neither collected nor crossed out. Every "remaining" count uses this.
var isOpen: Bool { !isChecked && crossedOutAt == nil }
/// A collected item can't be crossed out; restoring clears who and when.
func setCrossedOut(_ crossedOut: Bool, by userName: String?, at date: Date = Date()) {
    guard crossedOut else { clearCrossOut(); return }
    guard !isChecked else { return }
    crossedOutAt = date
    crossedOutBy = userName
}
/// Writes only what changes (CloudKit and the save observer see real edits only).
func clearCrossOut() {
    if crossedOutAt != nil { crossedOutAt = nil }
    if crossedOutBy != nil { crossedOutBy = nil }
}
/// The list screen's action: signed with `myName` on a shared list, unsigned on a personal one.
func toggleCrossedOut(in list: ClearList, myName: String) {
    setCrossedOut(!isCrossedOut, by: list.isSharedRemotely ? myName : nil)
}
```

`toggleChecked(by:)` (`:95-104`) calls `clearCrossOut()` first, in both directions.

`isOpen` deliberately reads the raw `crossedOutAt`. An item that is unchecked and has a leftover
`crossedOutAt` is crossed out, so it isn't open.

### 1.2 Android (Room)

- **Domain model.** In `core/model/…/ListItem.kt:11-38`, add `val crossedOutAt: Instant? = null` and
  `val crossedOutBy: String? = null`, after `checkedAt`. Then add:
  - `val isCrossedOut: Boolean get() = crossedOutAt != null && !isChecked`
  - `val isOpen: Boolean get() = !isChecked && crossedOutAt == null`
  - `fun withCrossedOut(crossedOut: Boolean, by: String?, at: Instant): ListItem`. It returns `this`
    when asked to cross out a checked item, and clears both fields on restore.
- **Ticks clear the cross-out.** `withChecked` (`:41-46`) sets `crossedOutAt = null` and
  `crossedOutBy = null` in both branches.
- **Entity.** In `core/database/…/entity/ListEntities.kt:105-132`, add `val crossedOutAt: Instant? = null`
  and `val crossedOutBy: String? = null`, and map them in `toDomain` and `toEntity` (`:239-289`).
  Instants are stored as text by `ColumnConverters.kt:34-37`.
- **Version.** In `ClearlistDatabase.kt:126`, `VERSION` becomes **3** (M1 takes 2; if M1 didn't bump
  Room, M2 uses 2). Export `schemas/com.mwbm.clearlist.core.database.ClearlistDatabase/3.json`.
- **Migration.** Add to `ClearlistMigrations.all` (`ClearlistMigrations.kt:12-14`), keeping it in
  version order:

  ```kotlin
  /** M2: crossed out (iOS ListItem.crossedOutAt/crossedOutBy, ModelsListItem.swift). */
  internal val MIGRATION_2_3 = object : Migration(2, 3) {
      override fun migrate(connection: SQLiteConnection) {
          connection.execSQL("ALTER TABLE list_items ADD COLUMN crossedOutAt TEXT")
          connection.execSQL("ALTER TABLE list_items ADD COLUMN crossedOutBy TEXT")
      }
  }
  ```

### 1.3 Shared lists (Supabase)

Add the migration `supabase/migrations/20261107130000_list_item_cross_out.sql`. It must sort after
M1's migration; if M1's timestamp is the same or later, use M1's timestamp + 1 h. The file is
step A (non-destructive).

```sql
-- Crossing out (owner request, plan M2, 7 November 2026): an item can be crossed
-- out. It stays on the list, struck through, isn't collected, and every member
-- reads who crossed it out ("Crossed out by Sam"), as checked_by names who
-- collected it (a display name, written by the app like checked_by).
--
-- Step A. Non-destructive: two nullable columns, two checks, one trigger, one
-- function body. Older apps never send the new columns and show a crossed-out
-- item as an ordinary one; a tick from them clears the cross-out (below).

ALTER TABLE public.list_items
  ADD COLUMN crossed_out_at timestamptz,
  ADD COLUMN crossed_out_by text
    CONSTRAINT list_items_crossed_out_by_length CHECK (char_length(crossed_out_by) <= 200),
  ADD CONSTRAINT list_items_crossed_out_by_needs_time
    CHECK (crossed_out_by IS NULL OR crossed_out_at IS NOT NULL);

-- A collected item is never also crossed out: a tick, from any app version,
-- clears the cross-out, and a cross-out sent for a ticked item is dropped rather
-- than refused, so a stale offline edit can't fail on every retry. A name
-- without a time is dropped the same way.
CREATE FUNCTION public.list_items_cross_out() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  IF NEW.is_checked THEN NEW.crossed_out_at := NULL; END IF;
  IF NEW.crossed_out_at IS NULL THEN NEW.crossed_out_by := NULL; END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.list_items_cross_out() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER list_items_cross_out
  BEFORE INSERT OR UPDATE OF is_checked, crossed_out_at, crossed_out_by ON public.list_items
  FOR EACH ROW EXECUTE FUNCTION public.list_items_cross_out();
```

Then `CREATE OR REPLACE FUNCTION public.clearlist_prepare_list_notification(...)`:

- Copy its body from the newest migration that defines it, today
  `20261106120000_indexed_push_audience_and_scan_window.sql:50-138`.
- Change only `all_done` (`:99-100`) to
  `NOT EXISTS (… AND li.deleted_at IS NULL AND NOT li.is_checked AND li.crossed_out_at IS NULL)`, so
  "Everything's done 🎉" ignores crossed-out items.
- Keep the REVOKE and GRANT lines as they are.

The rest of the backend needs no change:

- **Who and when.** `crossed_out_by` holds a **display name**, as `checked_by` does
  (`001_clearlist_schema.sql:195`; API_CONTRACT §2.2: "a display name, not a uuid"). It has no
  server stamping, to mirror `checked_by` exactly (decision D6).
- **RLS.** Nothing new. The existing `list_items` UPDATE policy (owner, or the `owner`/`editor`
  roles) covers the columns, so viewers can't cross out. The table-level grants
  (`public-schema.sql:2208-2210`) cover new columns.
- **Realtime.** Nothing new. `list_items` is in `supabase_realtime` as a whole table
  (`20260611111837_cooperative_lists_hardening.sql:439`), so the columns arrive in
  `postgres_changes` rows.
- **Account deletion.** The handover (`20260926182918:134-136`) sets only `user_id`, so the trigger
  doesn't fire and the checks hold.

---

## 2. Sync

### 2.1 How the check group flows today

**iOS**

- **Field group.** `SyncedItemFields` (`ServicesSharedListItemMerge.swift:98-135`) holds `isChecked`,
  `checkedBy` and `checkedAt`. `checkedAt` is in whole seconds (`ServerBounds.epochSeconds`,
  `:43-48`).
- **Merge.** `merging` (`:174-180`) keeps the three local fields together if any one of them
  differs from the base.
- **Writes.**
  - `changes(since:)` (`:226-232`) PATCHes all three, with `NSNull` for cleared values and a `Z`
    string for the time.
  - `fullBodyFields` (`:202-210`) always includes them.
  - `apply(to:)` (`:247-256`) replaces `checkedAt` only when the second differs.
  - Remote rows come in through `init(_ remote:)` (`:146-152`).
- **Engine.**
  - `itemToggled` (`ServicesSharedListSyncEngine.swift:632-639`) calls `pushItem` and logs
    "checked" or "unchecked".
  - `pushItem` (`:693-705`): `outgoingFields`, then the baseline, `noteAlerts` and the journal
    write, then the I/O.
  - `sendQueuedItem` (`:729-764`) builds the full body from `entry.fields.fullBodyFields`.
  - `send` (`:1646-1660`) sends the PATCH, or an upsert when there is no baseline or the PATCH
    matched nothing.
  - Pulls and realtime go through `applyRemoteItem` (`:948-1014`): a three-way merge against
    `serverFields` and the journal.
  - Echo detection uses `contentHash` (`:1667-1681`).
  - The offline journal (`ServicesOfflineItemJournal.swift`) stores `SyncedItemFields` as JSON.

**Android** mirrors this:

- `core/sync/…/SyncedItemFields.kt`: `merging` `:41-73`, `fullBodyFields` `:79-100`, `changes`
  `:103-129`, `applyTo` `:132-158`, `from(item)` `:162-179`, `from(remote, fallback)` `:186-206`.
- `RemoteListItem.kt:12-35`.
- `SharedListSyncEngine.kt`: `itemToggled` `:377-385`, `pushItem` `:438-450`, `noteAlerts`
  `:497-507`.
- `ListRepository.toggle` (`:373-386`) calls `withChecked`, then `engine.itemToggled` and
  `listEdited`.

### 2.2 The cross-out group

Add it to `SyncedItemFields` on both platforms, after `dueAt`. The Swift version:

```swift
/// Whole seconds, like `checkedAt`.
var crossedOutAt: Int?
var crossedOutBy: String?
```

Android adds the same fields as `val crossedOutAt: Long? = null` and `val crossedOutBy: String? = null`,
each with a default, so older journals still decode.

| Where | Rule |
|---|---|
| `init(item)` / `from(item)` | `crossedOutAt = item.crossedOutAt.flatMap(ServerBounds.epochSeconds)`, `crossedOutBy = item.crossedOutBy.map { ServerBounds.text($0, limit: ServerBounds.displayNameLength) }`. The **raw** values are carried even while the item is checked. |
| `init(remote)` / `from(remote)` | `crossedOutAt = SupabaseTimestamp.parse(remote.crossedOutAt).flatMap(ServerBounds.epochSeconds)` (clamped as for `checked_at`), and `crossedOutBy = remote.crossedOutBy` as it is. |
| `merging` | A new group after the check group: if `local.crossedOutAt != base.crossedOutAt` or `local.crossedOutBy != base.crossedOutBy`, take both from local. |
| `changes(since:)` | If either field differs, put `crossed_out_at` (a `Z` string, or `NSNull` / `JsonNull`) and `crossed_out_by` (the name, or null). |
| `fullBodyFields` | **Only once set:** if `crossedOutAt != nil` or `crossedOutBy != nil`, include both columns, with an explicit null for the missing one. A server without the columns still accepts every item that was never crossed out. |
| `apply(to:)` / `applyTo` | `crossedOutAt` is compared by whole seconds and keeps the local sub-second instant, as `checkedAt` does (iOS `:253-256`, Android `:146-155`). `crossedOutBy` is copied when it differs. |

These paths need no edit:

- **Codable.** Swift's synthesized `Decodable` uses `decodeIfPresent`, and the Kotlin defaults do the
  same job, so older journal JSON decodes with nil.
- **Insert and PATCH.** The pushes already copy `entry.fields.fullBodyFields` into the body
  (`ServicesSharedListSyncEngine.swift:749`), so they need nothing more. The same goes for Android.

Then, on each platform:

- **`RemoteListItem`**
  - iOS (`ServicesSupabaseManager.swift:310-354`): add `var crossedOutAt: String? = nil` and
    `var crossedOutBy: String? = nil`, with the CodingKeys `crossed_out_at` and `crossed_out_by`.
  - Android: add `@SerialName("crossed_out_at") val crossedOutAt: String? = null` and the
    `crossed_out_by` counterpart.
- **Bounds**
  - iOS `ListItem.fitServerBounds()` (`ServicesSharedListItemMerge.swift:72-84`) also cuts
    `crossedOutBy` to `displayNameLength`.
  - Android `ListItem.fitServerBounds()` (`core/sync/…/ServerBoundsFitting.kt:8-15`) does the same.
- **Echo hash.** iOS `contentHash` (`:1667-1681`) adds
  `hasher.combine(item.crossedOutAt.flatMap(ServerBounds.epochSeconds))` and
  `hasher.combine(item.crossedOutBy)`. Without them, the save observer would treat a local
  cross-out as a remote echo. Android has no save observer.
- **Bulk rows with mixed keys: already fixed by M1 (conductor's correction).** A PostgREST bulk
  insert needs every object to have the same keys. "Only once set" columns break that as soon as
  one row in a batch is crossed out.
  - M1 §0 already fixes this on both platforms. `columnGroups` splits the rows into groups with
    identical key sets and sends one POST per group.
  - Do **not** add `SupabaseRows.uniform`. Filling absent keys with `null` would make a
    merge-duplicates upsert erase values that other devices had set. It would also break the rule
    that optional columns stay out of full rows until they are set.
  - Nothing new is needed here beyond a test showing that crossed-out and plain rows land in
    separate groups.

### 2.3 Hot path, activity and alerts

- **Pushing a cross-out.**
  - iOS: the list screen calls `syncEngine.pushItem(item, listID: list.id)` when
    `list.isSharedRemotely`, as `addOrIncrement` does (`ViewsListDetailView.swift:1497`).
  - Android: `ListRepository.toggleCrossedOut` calls `engine.pushItem(item, written)` and then
    `engine.listEdited(written)`, modelled on `bump` (`ListRepository.kt:450-459`).
- **No feed entry and no push alert.** `list_activity_action_check` stays as it is (decision D8).
- **`noteAlerts` "list is done".**
  - iOS `:712`: `list.items.allSatisfy { $0.isChecked || $0.isCrossedOut }`.
  - Android `:502`: `.all { it.isChecked || it.isCrossedOut }`.
  - Add `ClearList.allCollected` (iOS) or `ListStats.allCollected` (Android) for this.
- **Wire rules.** The pair is sent together. Restoring sends explicit nulls. Times are whole-second
  UTC `Z`. The pair stays out of full rows until set. No server-owned column is ever sent.
- **Rollout.** A build that sends the columns needs the migration first. Until then a crossed-out
  item's PATCH fails with PGRST204 and stays in the journal, as a `due_at` edit would on such a
  server. ROLLOUT: deploy before the release.

### 2.4 Check × cross-out conflicts

These are the rules, and how the clients and the server reach them.

1. **Checking a crossed-out item** clears the cross-out locally (`toggleChecked` / `withChecked`).
   The PATCH then carries both groups: `is_checked`, `checked_by` and `checked_at`, plus
   `crossed_out_at: null` and `crossed_out_by: null`.
2. **Crossing out is refused for a checked item** (`setCrossedOut` / `withCrossedOut`).
3. **Offline race: A ticks while B crosses out.** Each device PATCHes only its own group.
   - If A lands first, the trigger drops B's cross-out, because `NEW.is_checked`.
   - If B lands first, A's tick fires the trigger, which clears the cross-out.
   - Either way the server holds *checked, not crossed out*.
   - If A's tick reaches B before B's cross-out has gone, B's merge takes the remote pair too
     (the remote tick wins, SYNC_SPEC §4.3), so B sends nothing. Sending it would change nothing,
     but the write would restamp `last_modified_by` with B, and B's next "collected" alert batch
     would then claim A's tick (M2 review item 4, `aRemoteTickTakesTheRemoteCrossOutSoNothingIsSent`).
   - If B's cross-out was already in flight, B's copy holds both until its next pull. It displays
     as checked, because a tick wins. B's next delta pull brings the normalised row (`updated_at`
     was bumped) and, with nothing unsent, takes it.
4. **Offline race: A restores while B renames** (or makes any other edit). The groups are
   independent and both survive.
5. **An older app ticks a crossed-out item.** The trigger clears the cross-out, so the item never
   "comes back crossed out" after a later untick.
6. **Personal lists (CloudKit, no server).** An old build may tick a crossed-out item and leave a
   stale `crossedOutAt`. Because a tick wins, it still shows as collected. If the old build then
   unticks it, it shows crossed out again on new builds. This is accepted: it's rare and harmless.

### 2.5 Existing iOS sync tests for the check group, and the M2 tests

The existing tests that cover the check group:

- `SyncMergeAndMoneyTests`: `checkedStateTravelsWithWhoAndWhen` (:38),
  `checkingSendsAllThreeCheckColumns` (:71), `subSecondTimestampDifferencesAreNotEdits` (:80),
  `applyWritesMergedValuesToTheItem` (:88).
- `Round2SyncTests`: `everySyncPathSurvivesAnAbsurdCheckedAt` (:34),
  `aRemoteCheckedAtOutsideTheRangeIsClamped` (:54).
- `Cycle2SyncTests.itemRowsHaveIdenticalKeysSoABulkUpsertKeepsEveryColumn` (:69).
- `Cycle1CompanionTests.companionCheckOffOnASharedListIsAttributedLikeAnInAppCheck` (:59).
- Patterns for optional pairs: `CollaborationExtrasTests.dueDatesSyncAsAWholeSecondAndOnlyOnceSet`
  (:31) and `ListAssignmentsTests.assigneeSyncsAsOneFieldAndOnlyWhenSet` (:203).
- Their Android ports are in `core/sync/src/test/…/SyncedItemFieldsTest.kt:43-187`.

The new tests are listed in §9.

---

## 3. Personal lists and older builds

- **Personal lists.** iOS personal lists sync through CloudKit as ordinary attributes. Android
  personal lists are Room only.
  - A cross-out on a personal list is never signed (`crossedOutBy = nil`), so no "Crossed out by"
    line appears. This mirrors `checked_by` (SYNC_SPEC §8.1: "Personal lists never record
    `checked_by`").
  - Personal backups send `crossed_out_at` with a null `crossed_out_by` once set; the checks allow
    that. Backup rows (and the first share's) send the pair as `null` when it isn't set, so a
    restore after a backup can't survive on the server and come back when the list is shared
    (M2 review item 2, API_CONTRACT §5.2).
- **Older app builds** show a crossed-out item as a normal unchecked item, counted in "remaining".
  This is acceptable: it's what they did before M2. A tick from them collects it (and, on a shared
  list, the server clears the cross-out). An old build never clears a cross-out it can't see, and
  its full-row upserts (merge-duplicates) and PATCHes leave the columns alone.

---

## 4. Setting: Settings ▸ Lists ▸ "Cross Out With"

Existing settings aren't synced across devices on either platform:

- iOS keeps them in `@AppStorage` / UserDefaults (`ViewsSettingsView.swift:20-34`), restored with
  the device.
- Android has `AppSetting`s in DataStore (`core/data/…/AppSettings.kt:68-258`). Those with
  `backedUp = true` move with Android backups.

"Stored and synced like the existing ones" therefore means exactly that: a local, backed-up
preference.

| | |
|---|---|
| Key | `clearlist.crossOutGesture` |
| Values | `"doubleTap"` (default), `"longPress"` |
| Unknown or empty value | reads as `doubleTap` |

**iOS**

- In the new file `UtilitiesCrossOut.swift`, which is app target only (the synchronized folder picks
  it up, so the owner's uncommitted `project.pbxproj` is never touched):

  ```swift
  enum CrossOutGesture: String, CaseIterable, Identifiable {
      case doubleTap, longPress
      var id: String { rawValue }
      var label: String { self == .doubleTap ? "Double Tap" : "Long-Press Menu" }
      static func from(_ raw: String) -> CrossOutGesture { CrossOutGesture(rawValue: raw) ?? .doubleTap }
  }
  ```

- Declare the literal key in both views, as `clearlist.smartSuggestions` is declared at
  `ViewsSettingsView.swift:31` and `ViewsListDetailView.swift:181`. `IosSettingsSourcesTest` parses
  the literals:

  ```swift
  @AppStorage("clearlist.crossOutGesture") private var crossOutGestureRaw = "doubleTap"
  ```

- `listsSection` (`ViewsSettingsView.swift:742-753`) becomes `Section { … } header: { Text("Lists") } footer: { … }`.
  After the Smart Quantity Suggestions toggle, add:

  ```swift
  Picker("Cross Out With", selection: $crossOutGestureRaw) {
      ForEach(CrossOutGesture.allCases) { Text($0.label).tag($0.rawValue) }
  }
  .accessibilityIdentifier("cross-out-gesture")
  ```

  The footer text is: `Crossing out keeps an item on the list, struck through, without collecting it. With Double Tap, opening an item waits a moment for a second tap.`

**Android**

- Add `enum class CrossOutGesture(val raw: String) { DOUBLE_TAP("doubleTap"), LONG_PRESS("longPress") }`
  with `fromRaw` in `core/model` (next to `AppStyle`).
- In `AppSettings.kt`, after `SMART_SUGGESTIONS` (`:141`) and in `ALL` after it (`:201`):

  ```kotlin
  /** Lists ▸ Cross Out With. Unknown → Double Tap (UtilitiesCrossOut.swift, ViewsSettingsView.swift). */
  public val CROSS_OUT_GESTURE: AppSetting<CrossOutGesture> =
      choice("clearlist.crossOutGesture", CrossOutGesture.DOUBLE_TAP, CrossOutGesture::fromRaw) { it.raw }
  ```

- `SettingsViewModel`:
  - `SettingsState.crossOutGesture`, read as `defaultListType` is at `:62` and `:294`;
  - `setCrossOutGesture`, as `:307` is;
  - add the setting to the observed list at `:208`.
- `SettingsSections.kt:454-465`: add `{ position -> CrossOutGesturePicker(position, state.crossOutGesture, actions.setCrossOutGesture) }`
  after the switch row, and `footer = stringResource(R.string.settings_lists_footer)`.
- `CrossOutGesturePicker`: in `Controls.kt`, copy `ListTypePicker` (`:193-290`) without the leading
  symbol, with `Modifier.testTag("cross-out-gesture")`.
- `ListDetailViewModel` (`:558-570`): add `settings.flow(AppSetting.CROSS_OUT_GESTURE)` to the
  combined flows, as `ListDetailState.crossOutGesture`.

---

## 5. Gestures

### 5.1 iOS row today

`itemRow` (`ViewsListDetailView.swift:834-909`) works like this:

- It is a plain `Button { detailItem = item }` around `ItemRow`, labelled `"\(item.name), details"`.
- Inside it are the checkbox `Button` (`item-toggle-<name>`, `ViewsComponentsItemRow.swift:38-39`)
  and the assign `Menu`.
- Swiping right gives Collect/Restore, swiping left gives Delete (`:866-884`), and a long press opens
  `.contextMenu` (`:885-908`).
- Reorder is `.onMove` in edit mode (`:799`).

**Decision D1.** In Double Tap mode, iOS keeps the row `Button` and *defers* its single tap,
instead of replacing it with `onTapGesture(count: 2)` / `onTapGesture`. The plan names those
modifiers, but replacing the Button changes several things between the two settings:

- the row's accessibility element (label, activation, the `app.buttons[...]` queries the UI tests
  use);
- the precedence of the nested checkbox and assign Menu inside a gesture-bearing List row.

The deferred tap keeps the row identical in both modes. It also uses exactly Android's 300 ms
double-tap window (`combinedClickable`).

`RowTapGate` lives in `UtilitiesCrossOut.swift`:

```swift
/// Double Tap mode: a row's first tap waits `window`; a second tap on the same row
/// inside it crosses out instead of opening. A tap on another row replaces the wait.
@MainActor final class RowTapGate {
    static let window: TimeInterval = 0.3
    private var pending: (id: UUID, at: Date, task: Task<Void, Never>)?
    static func isSecondTap(on id: UUID, after previous: (id: UUID, at: Date)?, at now: Date) -> Bool {
        guard let previous else { return false }
        return previous.id == id && now.timeIntervalSince(previous.at) < window
    }
    func tap(_ id: UUID, now: Date = Date(), single: @escaping @MainActor () -> Void, double: () -> Void) {
        if Self.isSecondTap(on: id, after: pending.map { ($0.id, $0.at) }, at: now) {
            cancel(); double(); return
        }
        cancel()
        let task = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(300))
            guard !Task.isCancelled else { return }
            self?.pending = nil
            single()
        }
        pending = (id, now, task)
    }
    func cancel() { pending?.task.cancel(); pending = nil }
}
```

In `ListDetailView`, add `@State private var tapGate = RowTapGate()` and `.onDisappear { tapGate.cancel() }`.
Then:

```swift
private var crossOutGesture: CrossOutGesture { .from(crossOutGestureRaw) }
private func canCrossOut(_ item: ListItem) -> Bool { !isReadOnlyShare && !item.isChecked }
private func usesDoubleTap(_ item: ListItem) -> Bool {
    crossOutGesture == .doubleTap && canCrossOut(item) && editMode != .active
}
```

- **The row's action.**

  ```swift
  if usesDoubleTap(item) {
      tapGate.tap(item.id, single: { if ListViewSafety.isAvailable(item, in: modelContext) { detailItem = item } },
                  double: { toggleCrossOut(item) })
  } else {
      detailItem = item
  }
  ```

  Collected rows, viewers and edit mode stay instant.
- **VoiceOver.** When `usesDoubleTap(item)`, add `.accessibilityAction(.default) { detailItem = item }`,
  so VoiceOver's activate opens the item without the wait.
- **Custom action, on every unchecked row in both modes.**

  ```swift
  .accessibilityActions {
      if canCrossOut(item) {
          Button(item.isCrossedOut ? "Restore" : "Cross Out") { toggleCrossOut(item) }
      }
  }
  ```

  Add `.accessibilityValue(item.isCrossedOut ? "Crossed out" : "")` to the row Button.
- **Context menu (both modes).** Inside `if !isReadOnlyShare`, right after Mark Collected/Uncollected
  (`:890-895`):

  ```swift
  if !item.isChecked {
      Button { toggleCrossOut(item) } label: {
          Label(item.isCrossedOut ? "Restore" : "Cross Out",
                systemImage: item.isCrossedOut ? "arrow.uturn.backward" : "strikethrough")
      }
  }
  ```

  Hide "Who's Getting It" (`:896-902`) for crossed-out items, and the row's assign control (`:845`):
  `!item.isChecked && !item.isCrossedOut`.
- **The action**, next to `toggleCheck` (`:1509`):

  ```swift
  /// Crosses an item out or restores it (Settings ▸ Lists ▸ Cross Out With).
  private func toggleCrossOut(_ item: ListItem) {
      guard canCrossOut(item), ListViewSafety.isAvailable(item, in: modelContext) else { return }
      #if canImport(UIKit)
      HapticFeedback.impact(.light)
      #endif
      withAnimation(.easeInOut(duration: 0.2)) {
          item.toggleCrossedOut(in: list, myName: syncEngine.myName)
          list.markAsUpdated()
      }
      if list.isSharedRemotely { syncEngine.pushItem(item, listID: list.id) }
      if list.reminderEnabled { NotificationService.shared.cancelReminderIfComplete(list) }
  }
  ```

  It signs with `myName`, which falls back to "Someone", exactly as `toggleCheck` signs
  `checked_by` (`:1516`).
- **What doesn't change:** swipe actions and the long-press menu; the checkbox, still instant (child
  Buttons own their taps); and reorder (edit mode bypasses the gate).
- **Latency.** In Double Tap mode, opening an unchecked item takes 300 ms longer. Long-Press Menu
  mode removes the wait. Both are in the footer text.

### 5.2 Android row

`ItemEntry` (`feature/listdetail/…/ListDetailItems.kt:298-406`) is a `SwipeActionsRow`:

- `onClick` opens the item, and the `longPressMenu` modifier opens the context menu (`Menus.kt:128-155`).
- `SwipeActionsRow` (`core/designsystem/…/component/SwipeRows.kt:94-230`) installs
  `combinedClickable` (`:196-206`) and the semantics `customActions` (`:191-193`, `:207-213`).

**`SwipeActionsRow` / `SwipeActionsRowLayout` gain three optional parameters:**

- `onDoubleClick: (() -> Unit)? = null`. Pass it to `combinedClickable`, and install
  `combinedClickable` when `onClick`, `onLongClick` or `onDoubleClick` is set. Compose then delays
  `onClick` by `doubleTapTimeoutMillis` (300 ms). TalkBack's activate calls `onClick` at once.
- `accessibilityActions: List<CustomAccessibilityAction> = emptyList()`, appended to the swipe
  actions.
- `stateDescription: String? = null`, set in the merged semantics.

**`ItemEntry`**

- `val canCrossOut = canEdit && !item.isChecked`, and
  `val crossOut = { haptics(ClearlistHaptic.LIGHT); actions.toggleCrossOut(item.id) }`.
- **Menu.** After the Mark Collected entry (`:362-368`), when `canCrossOut`:

  ```kotlin
  MenuEntry(stringResource(if (item.isCrossedOut) R.string.menu_restore_crossed_out else R.string.menu_cross_out),
            if (item.isCrossedOut) "arrow.uturn.backward" else "strikethrough", onClick = crossOut)
  ```

  Add "Who's Getting It" and `AssignButton` (`:369`, `:392`) only when `!item.isCrossedOut`.
- **`SwipeActionsRow` arguments:**
  - `onDoubleClick = crossOut.takeIf { canCrossOut && state.crossOutGesture == CrossOutGesture.DOUBLE_TAP && !state.isReordering }`;
  - `accessibilityActions = if (canCrossOut) listOf(CustomAccessibilityAction(label) { true.also { crossOut() } }) else emptyList()`,
    with the same label as the menu entry;
  - `stateDescription = stringResource(R.string.item_crossed_out).takeIf { item.isCrossedOut }`.
- **Actions.** `ListDetailActions.toggleCrossOut: (UUID) -> Unit` calls
  `ListDetailViewModel.toggleCrossOut`. That calls the repository, then the same list-reminder
  follow-up that `toggle` runs (`ListDetailViewModel.kt:657-662`), without recording a purchase.
- **Repository.** `ListRepository.toggleCrossedOut(list, itemId)`, beside `toggle` (`:373-386`):
  - `writeItem(list, itemId, touchesList = true) { current, item -> item.withCrossedOut(!item.isCrossedOut, if (current.isSharedRemotely) engine.myName else null, clock()) }`;
  - then `engine.pushItem(item, written)` and `engine.listEdited(written)`.
- **Symbol.** Add `"strikethrough"` (Material `format_strikethrough`) to `tools/generate_icons.py`
  `SYMBOLS`, then regenerate with the pinned 0.48.2 package. If the package can't be fetched, use
  `"xmark.circle"` on **both** platforms instead. Never hand-edit `SfSymbolDrawables.kt`.

---

## 6. Visuals

- **iOS `ItemRow`** (`ViewsComponentsItemRow.swift:16-201`):
  - Opacity: `let fade = item.isCrossedOut ? (reduceTransparency || contrast == .increased ? 0.7 : 0.45) : 1`,
    from `@Environment(\.accessibilityReduceTransparency)` and `@Environment(\.colorSchemeContrast)`.
  - Emoji: `.opacity(item.isChecked ? 0.45 : fade)`.
  - Name:
    `.strikethrough(item.isChecked || item.isCrossedOut, color: item.isCrossedOut ? theme.text : theme.textSecondary)`,
    keeping `theme.text` as the colour when crossed out, then `.opacity(fade)`.
  - The quantity chip, photo badge, Compact meta and second line each get `.opacity(fade)`.
  - The checkbox and assign control stay fully opaque: they're live controls.
  - `isMine` adds `&& !item.isCrossedOut`.
  - Add `.animation(.easeInOut(duration: 0.2), value: item.isCrossedOut)`.
- **Second line.** It is the first branch of `secondLine` (`:156-200`), before the assignee branch:

  ```swift
  if let text = ItemAttribution.crossedOutText(by: item.isCrossedOut ? item.crossedOutBy : nil) {
      Text(text).font(.app(size: 12)).foregroundStyle(theme.textTertiary).lineLimit(1)
  }
  ```

  `ItemAttribution.crossedOutText(by:)` (`ServicesSharedListItemMerge.swift:263-310`) returns
  `"Crossed out by \(name)"` for a trimmed, non-empty name, and nil otherwise. This mirrors
  "Collected by" (`:189-193`). Without a name, the row keeps its usual second line, dimmed.
- **Android `ItemRow`** (`core/designsystem/…/component/ItemRow.kt:74-160`):
  - New parameter `isCrossedOut: Boolean = false`.
  - `fade` = `CROSSED_OUT_ALPHA = 0.45f` through `animateFloatAsState`.
  - The name gets `TextDecoration.LineThrough` when `isChecked || isCrossedOut`, with the text colour.
  - `Modifier.alpha(fade)` on the emoji (unless checked), name, quantity, photo badge, second line
    and meta. `mine` excludes crossed-out rows.
  - Android has no public contrast or transparency setting, so it stays at 0.45 (decision D11).
- **Android second line.** `ItemSecondLine` (`ItemRowText.kt:13-73`) gains
  `data class CrossedOutBy(val name: String)`. `of(...)` gains
  `isCrossedOut: Boolean = false, crossedOutBy: String? = null`, and its first branch is
  `isCrossedOut && !crossedOutBy.isNullOrBlank() -> CrossedOutBy(crossedOutBy.trim())`.
  `ItemRowFor` (`ListDetailItems.kt:413-470`) passes both values.
- **Elsewhere.** Use the same strike plus 0.45 treatment in:
  - iOS `ShoppingModeRow` (`ViewsShoppingModeView.swift:880-930`) and `ArchivedItemRow`
    (`ViewsArchivedListDetailView.swift:125-165`);
  - Android `ShoppingModeScreen` rows (`:444-446`) and `ArchiveSheet` rows (`:453-484`).
- **Section count.** iOS `CategorySectionHeader(count:)` (`ViewsListDetailView.swift:794`) and
  Android `ListEntry.SectionTitle` (`ListDetailItems.kt:137`) count `!isCrossedOut` rows only.

---

## 7. Counts

Change these on both platforms.

- **iOS `ClearList`** (`ModelsList.swift:267-316`):
  - `uncheckedCount` counts `isOpen`.
  - New `var countedCount: Int` counts `!$0.isCrossedOut`.
  - `progress` is `checkedCount / countedCount`, or 0 when that is 0.
  - `estimatedTotal` (`:290-294`) skips crossed-out items.
  - New `var allCollected: Bool` is `items.allSatisfy { $0.isChecked || $0.isCrossedOut }`.
  - `totalCount` stays `items.count`, because template "N items" counts what gets copied.
- **Android `ListStats`** (`core/features-logic/…/ListDetail.kt:165-174`) gets the same
  `countedCount`, `uncheckedCount`, `progress`, `estimatedTotal` and `allCollected`.

The tables below list each site, where it lives on each platform, and the change.

**List screens and Home**

| Site | iOS | Android | Change |
|---|---|---|---|
| List cards | `ViewsComponentsListCard.swift:35` | `HomeRows.kt:67` | total → `countedCount` |
| Home "N to get" | `ViewsHomeView.swift:796` | `Home.kt:94` | sum of `uncheckedCount` |
| Completion nudge | `ViewsHomeView.swift:121`, `:556` | `HomeRows.kt:186-203`; `HomeScreen.kt:402` | `progress`; "All N items checked off" uses `checkedCount`; guard `countedCount > 0` |
| List header line | `ViewsListDetailView.swift:1942-1943` | `ListDetailHeader.kt:58-59` | total → `countedCount` |
| `completedAt` | `ContentView.swift:427` | `AppLaunch.kt:89-101` | via the new `progress` |
| Archive summaries | `ViewsArchivedListsView.swift:114`, `ViewsArchivedListDetailView.swift:105` | `Archive.kt:57-66` | `countedCount` |
| Templates | `ViewsHomeView.swift:1294`, `ViewsNewListSheet.swift:169`, `:311` | `HomeList.kt:496` | unchanged (`totalCount`) |
| People filter | `ViewsListDetailView.swift:2168` | `PeopleFilterChip.kt:47-56` | open = `isOpen` |
| Assignment progress | `ServicesListAssignments.swift:188`, `:198-213` | `ListAssignments.kt:176-223` | skip crossed-out items in done and total |
| Share Out | `ViewsShareOutSheet.swift:31` | `ShareOut.kt:93` | `isOpen` |
| Combine sheet | `ViewsCombineShoppingSheet.swift:46` | `CombinedShopping.kt:31-32` | `isOpen` / `uncheckedCount` |

**Shopping**

| Site | iOS | Android | Change |
|---|---|---|---|
| Shopping mode rows | `ViewsShoppingModeView.swift:54` | `Shopping.kt:182-185` | unchanged: crossed-out rows stay visible |
| Shopping focus | `ViewsShoppingModeView.swift:64` | none | `!isChecked && !isCrossedOut` |
| Shopping header "c of t" and summary | `ViewsShoppingModeView.swift:219`, `:259`, `:346`, `:349`, `:427` | `ShoppingMode.kt:93` (`totalCount = items.count { !it.isCrossedOut }`) | `countedCount` |
| Live Activity / ongoing notification | `ViewsShoppingModeView.swift:411` (`rows.filter { !$0.isCrossedOut }` before `currentSection`); `ShoppingLiveActivity.update` (`:471-505`) filters again; `ServicesShoppingActivityService.swift:35` uses `countedCount` | `ShoppingMode.kt:59-66` (both uses of `rows` filtered) | leave crossed-out items out |
| `ShoppingModeItem` / `ShoppingRow` | protocol at `:446-458` gains `isCrossedOut` | `ShoppingSession.kt:30-47` gains `val isCrossedOut: Boolean get() = false`; `SoloRow` overrides | `CombinedItem` returns false |
| Combined shopping | `ModelsCombinedSession.swift:64`, `:80`, `:117` skip crossed-out source items; fingerprint `:72` adds `isCrossedOut` | `ShoppingSession.kt:112-117`, `:134`, `:189-193` | merged sessions leave them out (D4) |

**Companions, reminders and exports**

| Site | iOS | Android | Change |
|---|---|---|---|
| Widgets, Watch / Wear, Siri / App Intents | snapshot builder `ContentView.swift:382`: `orderedItems.filter { !$0.isCrossedOut }`. Extract it as `@MainActor static func widgetSnapshots(of:accountScope:)` so it can be tested | `Widget.kt:154` (`WidgetSnapshots.of`), feeding `WatchCompanion.watchSnapshot` (`:222-237`) | leave crossed-out items out (D3) |
| Reminder count / cancel | `ServicesNotificationService.swift:77-78`, `:110` | `Schedules.kt:233-244` | `uncheckedCount`; `allCollected` |
| Due reminders | `ServicesNotificationService.swift:123` (`remindsHere`) | `Schedules.kt:254` | `&& !isCrossedOut` |
| Push "all done" | `ServicesSharedListSyncEngine.swift:712` | `SharedListSyncEngine.kt:502` | `allCollected`; server SQL as in §1.3 |
| AI export | `ServicesAIExportService.swift:111-121` | `Export.kt:368-379` | `totalItems = countedCount`; crossed-out items left out |
| Text export | `ViewsSettingsView.swift:920-925` | `Export.kt:202` | crossed-out rows read `"✗ <emoji> <name> (qty)"`, in place, instead of ☐. Extract iOS as `static func exportText(of:)` |

**Other paths**

- **Chips.** `addOrIncrement` (iOS `ViewsListDetailView.swift:1489-1498`) and `ListAdd.bumped`
  (Android `Personalisation.kt:165`) *restore* a crossed-out match without bumping its quantity
  (D5). Add `static func bumpOrRestore(_:)` on iOS.
- **Companion tick.** iOS `ExtensionItemMutation.apply` (`ServicesExtensionItemMutation.swift:26`)
  and Android `CompanionToggle.apply` (`ShoppingSession.kt:262-268`) call `clearCrossOut()` (or
  clear both fields).
- **Recurring reset.** `resetForNewCycle` (iOS `ModelsList.swift:253-262`, Android
  `Schedules.kt:148-165`) also restores items with `crossedOutAt < due`.
- **Copies.** `ListTemplates.copy` (`ModelsList.swift:545-568`) and `PermanentListCycle.copyOf`
  (`Shopping.kt:289-314`) already build items field by field, so copies never carry a cross-out.
  No change; the tests pin this.
- **Clear Collected and Finish.** These only touch checked items, so crossed-out items stay. No
  change.

---

## 8. Strings, identifiers and parity tests

All iOS strings are copied verbatim to Android.

**`ViewsListDetailView.swift`** (Android `feature/listdetail`)

| String | Android name | Where |
|---|---|---|
| `Cross Out` | `menu_cross_out` | context menu label and accessibility action |
| `Restore` | `menu_restore_crossed_out` | context menu label and accessibility action |
| `Crossed out` | `item_crossed_out` (in `core/designsystem`) | row accessibility value / `stateDescription` |

**`ServicesSharedListItemMerge.swift`** (Android `core/designsystem`)

| String | Android name | Note |
|---|---|---|
| `Crossed out by \(name)` | `item_crossed_out_by` = `Crossed out by %1$s` | `ItemAttribution.crossedOutText` |

**`ViewsSettingsView.swift`** and **`UtilitiesCrossOut.swift`** (Android `feature/settings`)

| String | Android name | iOS source |
|---|---|---|
| `Cross Out With` | `settings_cross_out_with` | `ViewsSettingsView.swift` (picker title) |
| `Double Tap` | `settings_cross_out_double_tap` | `UtilitiesCrossOut.swift` (`CrossOutGesture.label`) |
| `Long-Press Menu` | `settings_cross_out_long_press` | `UtilitiesCrossOut.swift` (`CrossOutGesture.label`) |
| the footer text in §4 | `settings_lists_footer` | `ViewsSettingsView.swift` |

**Exports** (iOS `ViewsSettingsView.swift`, Android `Export.kt`): the `✗ ` prefix is a symbol in
code, not a resource.

**Identifiers and tags**

- The settings picker is `cross-out-gesture` on both platforms (iOS accessibility identifier,
  Android testTag).
- Rows keep `item-toggle-<name>` and the `"<name>, details"` label.
- UI tests find menu entries and actions by the labels "Cross Out" and "Restore".

**Parity source tests** (as in `EventSourcesTest.kt`)

- `feature/listdetail/src/test/…/CrossOutSourcesTest.kt` pins `menu_cross_out`,
  `menu_restore_crossed_out` and the iOS `Label(item.isCrossedOut ? "Restore" : "Cross Out"` line.
- `core/designsystem` `ComponentSourcesTest` adds `item_crossed_out_by` and `item_crossed_out`.
- `feature/settings` (new `SettingsCrossOutSourcesTest.kt`, or the existing settings sources test)
  pins the four settings strings and the `"cross-out-gesture"` identifier.
- `core/data` `IosSettingsSourcesTest` must pass unchanged with `CROSS_OUT_GESTURE` added. It checks
  the key and the `"doubleTap"` default.

---

## 9. Tests

### 9.1 iOS: new file `ClearlistTests/CrossOutTests.swift`

**Suite `CrossOutSyncTests`.** These go into SYNC_SPEC §9.14, and Android ports them under the same
names.

| Test | Rule |
|---|---|
| `crossOutTravelsWithWhoAndWhen` | Local cross-out (who and when) is kept as a group while a remote notes edit merges in. |
| `crossingOutSendsBothColumnsAndRestoringSendsNulls` | The PATCH keys are exactly `crossed_out_at` (a whole-second `Z` string) and `crossed_out_by`. Restoring sends both as null. |
| `crossOutStaysOutOfFullRowsUntilSet` | Unset: neither key is present. Set: both are. On a personal list `crossed_out_by` is null. |
| `remoteRowsReadTheCrossOutAndOlderServersSendNone` | Decoding works with and without the columns. |
| `subSecondCrossOutDifferencesAreNotEdits` | A 0.4 s difference compares equal and gives an empty patch. |
| `checkingACrossedOutItemClearsItInTheSamePatch` | `toggleChecked(by: "Sam")`: the patch has the check group plus both cross-out nulls. |
| `aTickOnOneDeviceAndACrossOutOnAnotherShowAsCollected` | Base plain, local crossed out, remote checked: the merge keeps both groups, and the patch against the remote is the cross-out pair only. After `apply`, the item is in `collectedItems` and `!isCrossedOut`. |
| `offlineCrossOutSurvivesRestartAndMergesARemoteRename` | Through the `OfflineItemJournal` JSON round trip, then `merge` of a remote rename: the next patch is the cross-out pair only, and `acknowledge` empties the journal. |
| `legacyJournalEntriesWithoutCrossOutKeysStillDecode` | A `SyncedItemFields` JSON without the keys decodes with nil. |
| `everySyncPathSurvivesAnAbsurdCrossedOutAt` | `distantFuture` and a huge date: the full body, PATCH and row encode, and `apply` gives a finite date. |
| `crossedOutByIsBoundedToTheServerLimit` | A 300-scalar name becomes 200 in the fields and after `fitServerBounds`. |
| `bulkItemRowsWithCrossOutGoInTheirOwnColumnGroup` | M1's `columnGroups` over plain, crossed-out and due-dated rows gives one group per key set, keeps first-appearance order and the values, and adds no nulls. |

**Suite `CrossOutModelTests`**

| Test |
|---|
| `crossingOutKeepsTheItemInPlaceAndUnchecked` (in `ListDetailView.sections`, not in `collectedItems`) |
| `crossingOutAgainRestoresIt` |
| `aCollectedItemCantBeCrossedOut` |
| `sharedListsNameWhoCrossedItOutAndPersonalListsDont` (`toggleCrossedOut(in:myName:)`) |
| `theCrossedOutLineNamesWhoCrossedItOut` (`ItemAttribution.crossedOutText`) |
| `resetRestoresItemsCrossedOutBeforeTheReset` |
| `copiesNeverCarryACrossOut` |
| `companionCheckOffClearsACrossOut` (`ExtensionItemMutation.apply`) |
| `aChipForACrossedOutItemRestoresItInsteadOfBumping` |
| `crossOutGestureDefaultsToDoubleTap` (`""`, `"bogus"` → `.doubleTap`; `"longPress"` → `.longPress`) |
| `aSecondTapOnTheSameRowInsideTheWindowIsADoubleTap` (`RowTapGate.isSecondTap`: same row within 0.3 s → true; at 0.3 s, another row or no previous tap → false) |

**Suite `CrossOutCountsTests`**

| Test |
|---|
| `countsIgnoreCrossedOutItems` (`uncheckedCount`, `countedCount`, `progress`, `estimatedTotal`; `totalCount` unchanged) |
| `aListWhoseOnlyOpenItemsAreCrossedOutIsComplete` (`allCollected`, `progress == 1`) |
| `widgetSnapshotsLeaveCrossedOutItemsOut` |
| `shoppingCountsAndLiveActivitySkipCrossedOutItemsButTheListShowsThem` (`visibleItems` keeps them; `focus` and `completedAisles` skip them) |
| `combinedShoppingLeavesCrossedOutItemsOut` |
| `assignmentsAndShareOutIgnoreCrossedOutItems` |
| `dueRemindersSkipCrossedOutItems` |
| `exportMarksCrossedOutItems` |
| `aiExportLeavesCrossedOutItemsOut` |

**UI tests** (new file `ClearlistUITests/CrossOutUITests.swift`). Run them alone first, with Gradle
idle.

- `testDoubleTapCrossesOutAndRestoresAnItem`:
  - Launch with `-clearlist.crossOutGesture doubleTap`, then add Milk and Bread.
  - Double-tap `app.buttons["Milk, details"]`: its value is "Crossed out", and "Show collected
    items" doesn't exist.
  - Long-press it: "Restore" is in the menu. Tap Restore: the value is gone.
  - Tap Bread once: Item Details opens. Close it.
  - Tap Milk's checkbox: "Collected". The checkbox is unaffected by double-tap mode.
- `testLongPressMenuCrossesOutWithInstantTaps`:
  - Launch with `-clearlist.crossOutGesture longPress`.
  - Long-press Milk and tap "Cross Out": "Crossed out".
  - Double-tap Bread: Item Details opens, and Bread isn't crossed out.

### 9.2 Android

**Ports.** The same names, in backtick sentence form, each with a KDoc citing the iOS test.

- `core/sync/src/test/…/CrossOutSyncTest.kt`: every `CrossOutSyncTests` row. The
  column-group test goes against M1's `SupabaseRows.columnGroups`, and the journal tests against
  `OfflineItemJournal`.
- `core/model/src/test/…/CrossOutModelTest.kt`: in place and unchecked, restore, collected can't be
  crossed out, and `withChecked` clears it.
- `core/features-logic/src/test/…/CrossOutLogicTest.kt`:
  - `ListStats` counts and complete;
  - `WidgetSnapshots.of`;
  - shopping (`ShoppingModeContent.of`, `liveState`, `completedAisles`);
  - combined (`CombinedShoppingSession`);
  - assignments and Share Out;
  - `ListSchedule.resetForNewCycle`;
  - `PermanentListCycle.copyOf`;
  - `CompanionToggle.apply`;
  - `ListAdd` (chip);
  - `Export`;
  - `remindsHere`.
- `core/designsystem` `ItemRowTextTest`: `the crossed-out line names who crossed it out`.
- `core/data` `AppSettingsTest`: `cross out gesture defaults to double tap`.
- `ListRepositoryTest` (`core/database` tests): `shared lists name who crossed it out and personal
  lists don't`.

**Android-only extras**

- `SharedListSyncEngineOutboundTest`: `crossing out a shared item sends one PATCH with both columns
  and no feed entry`, and `restoring sends both as null`.
- `EngineOverRoomTest`: `a crossed-out item survives a restart in the journal and replays`.
- `ClearlistMigrationsTest`: `the app opens a version 2 database file and keeps its items, none
  crossed out` (`createDatabase(2)`, insert, open, read). The existing version 1 test still runs the
  whole chain.

**Compose (Robolectric)** in `feature/listdetail/src/test/…/CrossOutGestureTest.kt`:

- `a double tap crosses out and a single tap opens after the double tap window`
  (`performTouchInput { doubleClick() }`; `mainClock.advanceTimeBy(300)` for the single tap);
- `long press mode opens items at once and offers Cross Out in the menu`;
- `the row offers Cross Out and Restore as accessibility actions`
  (`SemanticsProperties.CustomActions`);
- `collected rows open at once in double tap mode`.

**Screenshots**

- New: `ComponentScreenshotTest` gets the item row crossed out, shared ("Crossed out by Sam") and
  personal, in all five styles.
- Deliberately re-recorded, with the reason in the commit: the Settings screenshots, because the
  Lists section gains a row and a footer.

### 9.3 Backend: `supabase/tests/cross-out.test.mjs` (using `sharedList()`)

1. `crossing out is a synced pair: editors write it, viewers can't, names are bounded`. Bob sets the
   pair; Carol's UPDATE returns `[]`; 201 characters are rejected with
   `list_items_crossed_out_by_length`; a name without a time stores both as null.
2. `a tick clears the cross-out, even from an app that never sends the columns`. Cross out, then
   `tick(alice, id)` with `is_checked` only, gives both null. A cross-out sent for a ticked item is
   dropped.
3. `an older app's edits leave a cross-out alone`: an UPDATE of `name` only keeps the pair.
4. `a list whose only open items are crossed out is all done`: tick three, cross out the fourth,
   then `prepare(alice, "collected")` gives `batches[0].all_done === true`.

The "rollout order" test (`full-schema.test.mjs:175-204`) passes once ROLLOUT lists the file.

---

## 10. Docs (in the same commits)

**`android/docs/API_CONTRACT.md`**

- §2.2 table (`:225-254`): add `crossed_out_at` (timestamptz, null, W/R, whole seconds) and
  `crossed_out_by` (text, CHECK ≤ 200, needs a time; a display name like `checked_by`).
- Triggers (`:256-267`): add `list_items_cross_out`.
- §0.3 (`:55`) and §2.10 (`:419`, `:422`): add the cross-out times and names to the bounds.
- §5.2 (`:794-811`): the full body has the pair "only when set".
- §5.3 (`:821-823`): the pair is always sent together.
- §5.6 (`:868`): `RemoteListItem` gains `crossed_out_at?` and `crossed_out_by?`.
- §5.8 (`:885-886`): the third merge unit.
- §3.12: `all_done` ignores crossed-out items.

**`android/docs/SYNC_SPEC.md`**

- §2.9: the `contentHash` list (`:312`).
- §4.1: table rows (cross-out group).
- §4.3: the merge pseudo-code, PATCH body and full body (`:561-598`).
- §8.1: `crossed_out_by` (signed with `myName` on shared lists only; restoring clears it; checking
  clears it).
- §8.2: no feed action.
- §8.3: `listIsDone`.
- New §9.14 `CrossOutTests.swift` (the `CrossOutSyncTests` table above).
- §10, items 3 and 4.
- Then run `python3 tools/test_port_map.py` from `android/` to regenerate `docs/TEST_PORT_MAP.md`.

**`supabase/ROLLOUT.md`**

- Add `#   20261107130000_list_item_cross_out` to the step A list (`:98-116`), after M1's file.
- Add a compatibility paragraph after `:161-165`: "adds `list_items.crossed_out_at` /
  `crossed_out_by` … older builds never send them; a tick from any build clears a cross-out;
  `all_done` now ignores crossed-out items. Deploy before releasing app builds that cross out; until
  then such a build's crossed-out items fail to sync (PGRST204) and retry."

**`supabase/BACKEND_REVIEW.md`**: a "7 November: cross out (local only, not deployed)" entry.

- The trigger is SECURITY INVOKER, with an empty `search_path` and no execute grant.
- The checks.
- `crossed_out_by` is client-supplied, like `checked_by`, so an editor could write any name. This
  is accepted for parity, with a follow-up note to stamp both from the profile.
- The `all_done` change.
- RLS is unchanged.

**`android/STATUS.md`**: a dated log line.

**`docs/IOS_RECOMMENDED_CHANGES.md`** (per the owner's memory note): none expected. Log anything
the port finds.

---

## 11. Decisions

- **D1. iOS defers the row Button's tap (`RowTapGate`, 300 ms) instead of using `onTapGesture`
  modifiers.**
  - It keeps one accessibility element and the nested controls the same in both modes.
  - The window equals Android's.
  - VoiceOver's activate skips the wait.
- **D2. Check and cross-out are separate merge groups, but they can't both stand.**
  - A tick clears the cross-out, and you can't cross out a collected item.
  - Display treats a tick as winning.
  - A server trigger enforces "never both" for every app version.
  - A single 5-field group was rejected: it would push the new columns on every tick, breaking
    servers before the migration and the "optional stays out" rule.
- **D3. Widgets, Watch, Wear and Siri never see crossed-out items.**
  - The snapshot builder leaves them out on both platforms.
  - So companion counts and rows ignore them with no change to the snapshot format or older Watch
    builds.
- **D4. Combined shopping leaves crossed-out source items out.**
  - A merged row can't show a partial cross-out.
  - Solo shopping mode shows them dimmed, as the owner asked, but doesn't count them, and they can
    still be swiped to collect (which clears the cross-out).
- **D5. A quick-add chip for a crossed-out item restores it without adding one more.**
- **D6. `crossed_out_by` is a display name, signed with `myName` ("Someone" fallback), mirroring
  `checked_by`.**
  - The server doesn't stamp it, for parity.
  - It is bounded to 200 characters.
  - The CHECK requires a time.
- **D7. `estimatedTotal` (budget bar, widget spend) leaves crossed-out items out.**
- **D8. No activity-feed entry and no push for crossing out.** Doing so would need a feed-action
  migration and new strings on both apps. The row's "Crossed out by" line is the record.
- **D9. A recurring reset restores items crossed out before the reset. Copies never carry a
  cross-out. Clear Collected and Finish leave crossed-out items alone.**
- **D10. Mixed-key bulk upserts reuse M1's `columnGroups`** (one POST per key set). The conductor
  replaced the earlier "uniform" plan, because filled-in nulls would erase other devices' values.
- **D11. Opacity is 0.45, or 0.7 on iOS under Increase Contrast or Reduce Transparency.**
  - The strike carries the meaning.
  - Android has no public equivalent setting and stays at 0.45.
- **D12. Crossed-out rows hide the assign control and "Who's Getting It".** Section counts and every
  "N to get" count use open items only. `totalCount` keeps meaning "every item", for templates.

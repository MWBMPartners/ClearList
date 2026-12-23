# Clearlist shared-list sync specification (iOS reference, for the Kotlin port)

> Target path in the Android repo: `docs/SYNC_SPEC.md`
> Reference implementation: the iOS app "Clearlist" at commit `dc33df7` ("prepare the shared backend for the Android app").
> This document describes how the iOS client actually behaves, not how its comments say it behaves. When the two differ, the code wins and the difference is called out.
> Requirement words: **MUST** means the rule is needed for the two clients to work together or converge. **SHOULD** means local behaviour that the iOS tests pin and that Android should match.

---

## 0. Source file key

All iOS paths are relative to `ios/Clearlist/` unless they start with `ClearlistTests/` (relative to `ios/`) or `supabase/` (repo root). Citations use `File.swift:line`.

| Short name | Full path |
|---|---|
| `ServicesSharedListSyncEngine.swift` | the engine: share, join, push, pull, realtime, queues, dedup, cursor |
| `ServicesOfflineItemJournal.swift` | item journal and the per-item serial push coordinator |
| `ServicesListMetadataJournal.swift` | `SyncedListMetadata` and `ListMetadataJournal` |
| `ServicesSharedListItemMerge.swift` | `ServerBounds`, `SyncedItemFields` (three-way merge), `ItemAttribution` |
| `ServicesRealtimeClient.swift` | Phoenix/Supabase Realtime v2 client |
| `ServicesSupabaseManager.swift` | REST calls, row shapes, timestamps, auth/session, errors |
| `ServicesAccountLifecycle.swift` | account leases, request gate, account-data migration, deletion |
| `ServicesListAlerts.swift` | push-alert batching and `list-notify` calls |
| `ServicesListAssignments.swift` | assignee identity |
| `UtilitiesListViewSafety.swift` | duplicate-row rendering, pending-delete commit, reorder |
| `ContentView.swift` | launch, foreground and background pipeline, join deep links |
| `ViewsHomeView.swift` (`ListDeletion`, line 1374) and `ViewsComponentsListDeletionUndo.swift` (`ListDeleter`) | list deletion flow |
| `ModelsList.swift`, `ModelsListItem.swift`, `ModelsEnums.swift` | local models and enum raw values |
| `ServicesSharedBills.swift` | shared-list bills (M7, §12): availability probe, pull and cache, outbox, realtime apply, `BillWire` rows |
| `ServicesBillStore.swift` | `BillStore` (the bill screens' API), `BillRules`, `LocalBillStore` (personal bills in SwiftData) |
| `ModelsBill.swift`, `UtilitiesBillMath.swift` | personal-bill models and their snapshots; `BillMath`, `BillSnapshot`, `BillDraft` |
| `ServicesBillScanService.swift` | parse-receipt bill mode, then on-device OCR |

---

## 1. Source of truth, identifiers, timestamps

### 1.1 Model

- **Supabase is the shared source of truth** for shared lists. Each device keeps a full local working copy: SwiftData on iOS, Room or similar on Android. The UI reads and writes only the local copy; sync runs in both directions in the background (`ServicesSharedListSyncEngine.swift:10-36`).
- A list is "shared" when the local flag `isSharedRemotely == true`. Lists that aren't shared are personal. When a user is signed in, iOS also backs up personal lists to the same `grocery_lists`/`list_items` tables (`SupabaseSyncService`). That path only writes lists where `isEligibleForBackup` is true, meaning not shared and owned by this account (`ModelsList.swift:83-85`). It is not part of this spec.
- **Conflict model (the code, not the header comment).** The header says "last-writer-wins per row (server updated_at order)" (`ServicesSharedListSyncEngine.swift:32-33`). The real behaviour is a **field-level three-way merge**:
  - A field the local user changed since the last known server value (the *baseline*) keeps the local value.
  - Every other field takes the server value.
  - Writes are field-level PATCHes, so two members editing different fields of the same item never overwrite each other.
  - When both edit the same field, the PATCH that reaches the server last wins.
  - The client never compares timestamps to decide a merge (§4).
- Server-side stamping (`supabase/migrations/20260926182918_account_deletion_lifecycle.sql:101-123`, `001_clearlist_schema.sql:41-47`):
  - `updated_at = now()` on every UPDATE (trigger `set_updated_at`).
  - `last_modified_by = auth.uid()` on INSERT and UPDATE (trigger `clearlist_stamp_modified`).
  - `user_id` is frozen on UPDATE.
  - `list_items.version` is incremented on UPDATE.
  - `list_items.last_modified_at = now()`.
  - `list_items.added_by` is frozen after insert. On insert, the server overwrites it with the inserter's profile display name and only falls back to the value the client sent if the profile has none (`20261014120000_list_item_attribution.sql:8-24`).
  - **Clients never send** `updated_at`, `last_modified_by`, `created_at`, `version` or `deleted_at` in item upsert bodies (`ServicesSupabaseManager.swift:411-423`; test `SupabaseRowsTests.itemRowsHaveIdenticalKeys…`).

- **Trips (M5, §11):** a list can be a trip (`layout == "itinerary"`) holding stops and sub-stops (`parentListID`, `rootListID`, `sortOrderInParent`), one owner per tree; a stop is stored filed under its trip. Sharing, members, the channel and lifecycle are the root's; a tree is pulled once, through its root.

### 1.2 Identifiers

- Lists and items are UUIDs that the client creates. The local id **is** the server primary key (`grocery_lists.id`, `list_items.id`).
- **Case:**
  - iOS sends `UUID.uuidString`, which is **UPPERCASE**, in JSON bodies and REST filters (`ServicesSupabaseManager.swift:393`, `:417-418`, `:1082`, `:1129`).
  - Postgres `uuid` accepts either case and always returns lowercase.
  - Realtime topics, realtime filters, `list-notify` bodies, the RSVP and mute RPCs, and the keyset paging cursor use **lowercase** (`ServicesSharedListSyncEngine.swift:309`, `ServicesSupabaseManager.swift:806-807`, `:1147`).
  - **Android MUST:**
    - Parse every id into `java.util.UUID` before comparing.
    - Send lowercase. Kotlin's `UUID.toString()` already produces lowercase, which is equivalent.
    - Lowercase every value before putting it in a realtime topic or filter, or in `list-notify` bodies.
- **User ids:**
  - The account scope is `session.userId.lowercased()` (`ServicesSupabaseManager.swift:1452`). Without a session it is `"guest"`.
  - Assignee ids are stored and sent **lowercased** (`ServicesSharedListItemMerge.swift:132`, `:153`; `ServicesListAssignments.swift:58`).
  - The echo check compares `last_modified_by == myUserId` as strings (`ServicesSharedListSyncEngine.swift:895`, `:907`). Both sides come from the server in lowercase. Android MUST lowercase both sides.
- **The same remote id can exist once per account scope.** A device can hold account A's copy and account B's copy of the same shared list (`ClearlistTests/AccountLifecycleTests.swift:73`). Android's local key SHOULD be `(accountScope, id)`, or Android must otherwise guarantee that per-account copies never collide.
- When the owner stops sharing, the detached personal copy and all of its items get **fresh UUIDs** (`ServicesSharedListSyncEngine.swift:546-547`).

### 1.3 Timestamps

| Use | Format and precision | Ref |
|---|---|---|
| Pull cursor (`lastSync`) | The server `updated_at` of the newest row applied by a *completed* pull, kept as an instant. Only server clock values are used. | `ServicesSharedListSyncEngine.swift:1187-1194` |
| `updated_at=gt.` filter | `SupabaseTimestamp.string(from:)`: ISO-8601 **UTC with `Z` and no fractional seconds**, for example `2026-06-11T10:36:00Z`. The fraction is dropped, which gives a ≤1 s overlap. It never contains `+`, so it is query-string safe. | `ServicesSupabaseManager.swift:455-458`, `:1131`; `TimestampParsingTests.swift:46` |
| Keyset page cursor | The server's raw `updated_at` string, with microseconds and offset kept. It is quoted and percent-encoded. | `ServicesSupabaseManager.swift:1141-1150` |
| `checked_at`, `due_at`, `event_at` | Whole seconds since epoch (`Int`), sent as a `Z` string. Clamped to `[0, 253402300799]`. A non-finite value becomes `nil`. | `ServicesSharedListItemMerge.swift:33-53`, `:110-117` |
| Full-pull window `fullPullUntil` | **Local** clock. The only local-clock value in sync. | `ServicesSharedListSyncEngine.swift:1074`, `:1888-1894` |

**Parsing must accept every form below and reject garbage** (`ServicesSupabaseManager.swift:447-453`; `TimestampParsingTests.swift`):

- `…T10:36:00.123456+00:00`
- `…T10:36:00+00:00`
- `…T10:36:00Z`
- `…T10:36:00.123Z`
- non-UTC offsets, compared as the same instant
- Sub-second ordering must survive parsing.

In Kotlin, `OffsetDateTime.parse(s, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant()` covers all of these.

---

## 2. Lifecycle

### 2.1 Engine state (per account scope)

| State | Persisted? | Purpose | Ref |
|---|---|---|---|
| `sharedListIDs` | derived | Lists being synced: shared, visible to this account, and `shareRole != "revoked"` | `ServicesSharedListSyncEngine.swift:182`, `:1520-1533` |
| `subscribedLists` and `ListSubscriberCounts` | no | Open realtime channels, ref-counted per presenting screen | `ServicesSharedListSyncEngine.swift:179-181`, `:1725-1747` |
| `serverFields[itemID]` | via `itemJournal.acknowledged` | Last item field values the server is known to hold (baseline) | `ServicesSharedListSyncEngine.swift:190` |
| `lastAppliedRemoteHash[itemID]` | no | Stops a remotely applied change being pushed back as an echo | `ServicesSharedListSyncEngine.swift:187`, `:1631-1648` |
| `remotelyDeletedIDs` | no | Item deletes the engine itself caused; the save observer must not tombstone them | `ServicesSharedListSyncEngine.swift:192` |
| `identifierIndex` | no | Local row handle → (itemID, listID), used to resolve deletes | `ServicesSharedListSyncEngine.swift:194` |
| `queuedDeletes` | yes, key `clearlist.coopQueue.<scope>.deletes` | Pending item tombstones `[{itemID, listID}]` | `ServicesSharedListSyncEngine.swift:202-215` |
| `queuedUpsertItemIDs` | yes, key `.upserts` (`[String]`) | Item ids with unsent edits, in order | `ServicesSharedListSyncEngine.swift:207`, `:216` |
| `itemJournal` (`OfflineItemJournal`) | yes, key `.itemJournal` | Pending edits with their baselines, acknowledged baselines, deletions | `ServicesOfflineItemJournal.swift:5-109` |
| `listMetadataJournal` | yes, key `.listMetadata` | Pending list metadata edits with baselines, acknowledged | `ServicesListMetadataJournal.swift:84-153` |
| Pull cursor | yes, keys `clearlist.sharedSync.<scope>.<LISTID>` and `….fullPullUntil` | Delta position and forced-full-pull window | `ServicesSharedListSyncEngine.swift:1875-1913` |
| `ListAlerts.Pending` | yes, key `clearlist.listAlerts.pending` | Push-alert batches | `ServicesListAlerts.swift:45-72`, `:99` |

Android may name these keys however it likes. They are local only. The **semantics** must match.

### 2.2 App launch (configure)

`ContentView.task` (`ContentView.swift:78-114`) runs, in order:

1. Account-data migration.
2. `SharedListSyncEngine.configure(context)` (`:91`).
3. Personal backup (`syncAll`), only when the scene is active.
4. Redeem any invite token captured before sign-in (`:109`).
5. `ListAlerts.enable(prompting:false)` (`:112`).
6. `ListAlerts.reportNow()` (`:113`).

`configure` (`ServicesSharedListSyncEngine.swift:231-265`) is idempotent: it returns at once if it has already run. (Android's suspends while Room loads the queues; a second call meanwhile waits for the first, so the caller that runs next finds it configured.) It does the following:

1. Configures realtime with the project URL, the anon key, and a token provider that returns the current access JWT.
2. Sets `realtime.onReconnected` to run `refreshIfNeeded → reconcileAllShared → flushQueues` (`:241-248`).
3. Observes session refreshes and, on each, calls `realtime.refreshAccessToken()` (`:249-253`).
4. `loadQueues()`, described in §3.4.
5. Registers the local-DB save observer (§2.9).
6. `rebuildSharedListCache()`, which also seeds missing baselines (§4.5).
7. If signed in, launches `loadMyDisplayName → reconcileAllShared → flushQueues`.

**Configure does not open realtime channels.** Channels open only when a screen presents a list (§2.6), or after share or join.

### 2.3 Foreground and background

**Becoming active** (`ContentView.swift:123-146`): the app calls `handleScenePhaseActive()` (`ServicesSharedListSyncEngine.swift:268-276`), which runs `refreshIfNeeded() → realtime.refreshAccessToken() → reconcileAllShared() → flushQueues()`. The same call runs when a pending account deletion clears (`ContentView.swift:119-122`).

**Leaving active** (`ContentView.swift:147-155`):

- `modelContext.save()` runs. This triggers the save observer, which schedules pushes with a 400 ms debounce.
- `ListAlerts.reportNow()` runs inside a background task.
- `ListDeleter.commit()` runs on `.background`, so any list waiting in its Undo window is deleted (`ViewsComponentsListDeletionUndo.swift:116-118`).
- iOS does not explicitly unsubscribe channels on background. The OS suspends the socket. On return, the failure is detected and the client reconnects (§2.7), and the foreground reconcile catches up anyway.

Android SHOULD do the same: on `ON_START` (process foreground), run refresh → reconcile all → flush. On `ON_STOP`, flush pending debounced pushes and report alerts. Use WorkManager for work that must finish.

### 2.4 Owner shares a list (bootstrap upload)

`shareList(list, inviteRole = "editor")` (`ServicesSharedListSyncEngine.swift:370-438`):

1. Requires sign-in. The list must belong to this account's backup scope or be unassigned (`:378-381`).
2. `loadMyDisplayName()`.
3. Bring the list and every item within `ServerBounds` (§7.2). Save locally.
4. **Upsert the list row:** `POST /rest/v1/grocery_lists` with `Prefer: resolution=merge-duplicates,return=minimal`. The body is `SupabaseRows.list(list, userID, soleWriter: true)` (`ServicesSupabaseManager.swift:407-441`; `ServicesSharedListSyncEngine.swift:389-394`): a **sole-writer row**, with every event column, `null` when unset (API_CONTRACT §5.1-5.2). Nobody has joined yet, and the row has the personal backup's id, so a value cleared since the last backup must be cleared here or the first pull brings it back.
5. Set the metadata baseline: `listMetadataJournal.receive(sent, local:)`, then persist (`:393-394`).
6. **Owner membership** via `bootstrapOwnerMembership` (`ServicesSupabaseManager.swift:910-932`):
   - Plain `POST /rest/v1/list_shares` with `{list_id, user_id, role:"owner", display_name?}`.
   - **HTTP 409 means the row already exists and is treated as success.** Do not use upsert or ignore-duplicates; RLS rejects those.
   - If a display name exists, `PATCH list_shares?list_id=eq.X&user_id=eq.ME` with `{display_name}`.
7. **Upsert all items in one request** (`POST /rest/v1/list_items` with merge-duplicates). Each row comes from `ItemAttribution.firstPushRow(…, soleWriter: true)` (`ServicesSharedListSyncEngine.swift:1645-1649`), which stamps `added_by` (§8.1) and sends every optional item column, `null` when unset (§4.3 "Full body"). Android: `SharedListSyncEngine.shareList` (`core/data/…/SharedListSyncEngine.kt:661-671`).
8. For each item: `serverFields[id] = fields` and `itemJournal.remember(fields)`. Persist.
9. Mark the local copy:
   - `isSharedRemotely = true`
   - `sharedAccountScope = scope`
   - `shareRole = "owner"`
   - `shareOwnerId = uid`
   - add to `sharedListIDs`
10. `openChannel`, which also runs a full pull (§2.6).
11. **Create the invite** (`ServicesSupabaseManager.swift:942-967`):
    - `POST /rest/v1/share_invites` with `Prefer: return=representation`.
    - Body: `{list_id, invited_by, role, token, expires_at: now+7d}`.
    - `token` is 32 lowercase hex characters (128-bit CSPRNG), generated by the client (`:937-939`).
    - The server stores only a hash. The raw token is kept in the device keychain under `inviteToken.<inviteId lowercased>`.
    - Link: `https://clearl1st.mwbm.io/join?token=<token>`.
12. **Failure after step 6:** if anything fails once the server row and owner membership exist, the local copy is still marked shared, saved, and its channel opened, so it is not left as a "personal" list that the backup would write twice. Then the error is rethrown (`:423-436`).

**Trips (M5):** `shareList` on a trip node shares the root's whole tree instead (`shareTree`, §11.7): every list's sole-writer row parents first (`listBatches`), the owner membership on the root only, stale rows under the root cleaned up, then every list's items.

### 2.5 Join with an invite

Deep links (`ShareAndCycleTests.swift:33`):

- `https://clearl1st.mwbm.io/join?token=…`
- `clearlist://joinList?token=…`

If the user isn't signed in, the token is stashed and redeemed after sign-in (`ContentView.swift:683-724`).

`joinList(token)` (`ServicesSharedListSyncEngine.swift:457-500`):

1. `loadMyDisplayName()`.
2. Call `POST /rest/v1/rpc/accept_invite` with `{p_token}`. The result is `{success, error, role, list_id, list_name, list_emoji, list_type, accent_color_hex, budget, owner_id}` (`ServicesSupabaseManager.swift:263-284`, `:991-998`).
3. `success != true`, or no `list_id`, means failure:
   - The error string `"Account unavailable"` is shown as the friendly account-deletion message.
   - Otherwise the server's error is shown, or "Couldn't join this list."
4. Find the local list by id for the current account. If none exists, create it:
   - `name = list_name ?? "Shared List"`
   - emoji from `list_emoji`, or the list type's default emoji when null
   - `listType = list_type ?? general`
   - `accentColorHex ?? "#007AFF"`
5. `activateSharedCopy(list, role ?? "editor", owner_id, metadata)`, where the metadata is the server's name, emoji, colour and budget (`:1129-1143`):
   - Set shared, scope, role, owner. `isArchived = false`, `archiveReason = nil`.
   - **Apply the server metadata over the local copy, then `listMetadataJournal.adopt(...)`.** The server copy becomes both the state and the baseline, and any unsent local metadata edit is discarded, so the autosave that follows has nothing to PATCH (tests in `StaleSharedMetadataTests`).
   - `seedMissingBaselines(list)`, `pullCursor.restart(list)` (forcing a full pull), persist.
6. `openChannel(list)`, which does the full pull. Return the list id for navigation.

The server's `accept_invite` writes the `"joined"` activity row (`supabase/migrations/20260927100300_accept_invite_requires_sharing_owner.sql:130`). The client does not.

### 2.6 Realtime subscribe and unsubscribe (ref-counted)

- `subscribe(list)` adds a reference count, then calls `openChannel` (`ServicesSharedListSyncEngine.swift:284-287`).
- `unsubscribe(listID)` closes the channel when `ListSubscriberCounts.remove` returns true (`:291-294`, `:1735-1742`).
- **Ref-counting rules** (`ListSubscriberCountsTests`):
  - Every subscribe must be balanced by exactly one unsubscribe.
  - The channel closes only when the last presenter leaves.
  - Removing an uncounted list returns `true`, so a channel opened by share or join with no presenter is closed by the next screen that leaves.
  - `forget(list)` drops only that list's counts.
- Presenters are: the list detail screen (`ViewsListDetailView.swift:492/499`), shopping mode (`ViewsShoppingModeView.swift:226/239`) and combined shopping mode (`ViewsCombinedShoppingModeView.swift:103/117`).

`openChannel(list)` (`:296-345`):

- **Guards:** signed in, no pending account deletion, `isSharedRemotely`, visible to this account, `shareRole != "revoked"`.
- If the list is newly added to `sharedListIDs`, seed missing baselines. Index its items.
- If the channel is already joined, just launch `reconcile(list)`.
- Otherwise join topic **`realtime:coop:<listid-lowercase>`** with these postgres bindings (schema `public`):

  | event | table | filter |
  |---|---|---|
  | `*` | `list_items` | `list_id=eq.<id>` |
  | `*` | `grocery_lists` | `id=eq.<id>` |
  | `INSERT` | `list_activity` | `list_id=eq.<id>` |
  | `*` | `list_shares` | `list_id=eq.<id>` |

- Presence: key = my user id. Payload `{name: myName, shopping: Bool, user_id}` (`:1232-1236`).
- Then launch `reconcile → refreshMembers → refreshActivity → flushQueues` (`:339-344`).

`closeChannel` sends `phx_leave` and clears presence and shoppers for the list (`:347-352`). When no channels remain, the socket disconnects (`ServicesRealtimeClient.swift:212-224`).

**Trips (M5):** a stop's screen holds its trip's channel (presenters counted by the root); a tree binds every live list with `in.(…)` filters and rebinds when the set changes (§11.5).

**Shopping presence:** `setShopping(Bool, listID)` re-tracks presence with `shopping` set (`ServicesSharedListSyncEngine.swift:1224-1230`). Other members see the names of every member whose payload has `shopping == true` and whose `user_id != me` (`:316-325`).

### 2.7 Realtime client protocol, reconnect and backoff

Protocol: `ServicesRealtimeClient.swift:16-24`.

- **Socket:** `wss://<project>/realtime/v1/websocket?apikey=<anon>&vsn=1.0.0`.
- **Frames:** JSON `{topic, event, payload, ref, join_ref?}`.
- **Join** (`:246-272`): `phx_join` with
  - `payload = {config:{broadcast:{self:false, ack:false}, postgres_changes:[bindings], presence:{key}}, access_token}`
  - `ref == join_ref ==` a fresh counter value.
- After the join is acknowledged (`phx_reply` with `status:"ok"` and `ref == joinRef`), send a presence `track` (`:274-286`, `:373-389`). A reply that isn't ok schedules a rejoin.
- **Heartbeat:** topic `phoenix`, event `heartbeat`, every **25 s**. If the previous heartbeat is still unanswered at the next tick, the socket is treated as dead and the failure path runs (`:311-333`).
- **Stale frames:** frames tagged with a superseded join are dropped by `belongsToCurrentJoin` (`:427-433`):
  - If `join_ref` is present, it must equal the current join ref.
  - If not, for `phx_close`/`phx_error` only, `ref` must equal the current join ref.
  - Every other frame is kept.
- **`phx_error` and `phx_close`:** mark the channel unjoined and schedule a rejoin with the channel's own backoff counter (`:415-417`, `:470-481`).
- **Socket failure** (receive error, send error on the current socket, or missed heartbeat): close, set `awaitingRejoin = true`, schedule a reconnect (`:448-467`).
- **Backoff** (`:484-486`): `min(30, 2^attempt)` seconds, which gives **1, 2, 4, 8, 16, 30, 30…**. The attempt counter is capped at 64. The socket counter and each channel's rejoin counter **reset only when a join is acknowledged** (`:383-384`).
- **`onReconnected`** fires on the first acknowledged join after a socket drop, or on any acknowledged join of a channel that had to rejoin (`:381-389`). The engine then runs `refreshIfNeeded → reconcileAllShared → flushQueues`. **This is what catches up on events missed while the stream was down.**
- **Token refresh** (`:228-242`): for joined channels, send `{event:"access_token", payload:{access_token}}`. Unjoined channels are rejoined. This runs after every session refresh and on foreground.
- **Manual `disconnect()`** suppresses reconnects (`:157-162`).
- **Events with invalid JSON values are dropped.** A frame that can't be serialised is never sent (`:288-293`).

### 2.8 Session and token

`ServicesSupabaseManager.swift`:

- Every REST call uses `validToken()`. If the access token expires within **60 s**, it refreshes first (`:1403-1413`).
- **Proactive refresh** runs 120 s before expiry. The delay is clamped to `[30 s, 86 400 s]`, and a non-finite delay becomes 30 s (`:1466-1477`).
- **Refresh is coalesced:** one in-flight refresh is shared by all callers, because Supabase rotates refresh tokens. It is retried **once immediately** on `URLError` other than cancelled. A second network failure keeps the session (`:604-650`; `RefreshRetryTests`).
- A refresh answered with **HTTP 400 or 401 signs the user out**, but only if the refresh token is still the current one (`:631-635`).
- Every request adds the headers `apikey: <anon>` and `Authorization: Bearer <jwt>`, plus `Content-Type: application/json` and an optional `Prefer` header.
- Any non-2xx response throws `httpError(status, message)`, where `message` is the body's `message ?? error ?? msg` or `"HTTP <code>"` (`:1289-1319`). Timeout is 30 s.

### 2.9 Outbound paths, debounce and write coalescing

There are two outbound paths (`ServicesSharedListSyncEngine.swift:16-23`).

**1. Hot paths (immediate push).** The UI calls these right after a mutation:

| Hook | Effect | Ref |
|---|---|---|
| `itemAdded` | `pushItem` + activity `"added"` | `:622-629` |
| `itemToggled` | `pushItem` + activity `"checked"` or `"unchecked"` | `:632-639` |
| `itemAssigned` | `pushItem` + activity `"claimed"`, `"assigned"` (with `target_name`) or `"unassigned"` | `:642-653` |
| `itemsAssigned` | one push each, no activity (Share Out and Take Turns) | `:657-660` |
| `itemWillBeDeleted` | must run **before** the local delete; see §6.1 | `:665-690` |

Each hook applies only if the list is shared and visible to the current account.

**2. Save observer (safety net).**

- Every local save of the engine's own context is observed. Saves from other contexts are ignored (`:1656-1706`; `SharedListSaveObserverTests`).
- `handleDidSave` (`:808-851`):
  - **Items:** index each. Skip if the list is a viewer copy, or if `lastAppliedRemoteHash[id] == contentHash(item)`, which means the change came from remote. Otherwise `schedulePush(id)`.
  - **Lists:** if the list is not a viewer copy, `listMetadataJournal.record(outgoingMetadata(list))`. If that leaves a pending entry, schedule a list push.
  - **Deleted rows:** see §6.1.
- `schedulePush` writes the journal entry right away. It records the current fields with baseline `sentFields ?? serverFields` and enqueues the upsert (`:853-862`).
- `scheduleFlush` runs a single shared task that sleeps **400 ms**, then `flushPendingPushes` calls `pushItem` or `pushListMetadata` for every pending id (`:864-887`). The debounce does not restart: the first scheduled call fixes the flush time and later calls join it.

**Android has no save observer.** `ListRepository` (`:core:data`) makes every screen's local write and then calls the hook iOS would reach: the hot paths above where iOS calls them (`itemAdded`, `itemToggled`, `pushItem` for a chip's quantity bump, `itemWillBeDeleted` before the local delete), `itemEdited` where iOS relies on the observer (any other item edit, each item a reorder moves, a link's items: `ContentView.handleAddItemsLink` only inserts them), and `listEdited` after every list write (the observer records every saved list; an unchanged one sends nothing). A shared list's deletion goes through `deleteList` (§6.4), never item tombstones (STATUS M7a). An item's photo (Item Details, STATUS M7f) is written by `ListRepository.setPhoto` with no hook at all: `photoData` is neither in `contentHash` (`:1631-1648`) nor among the outgoing fields, so iOS's observer has nothing to send for it and photos stay on the device. Shopping mode (STATUS M10a) uses the same hooks: a swipe is `setChecked` (`itemToggled`, and only when the item isn't already in that state, as iOS's `checkItem`/`uncheckItem` guard), and Finish on a permanent list is `archiveTripAndClear` (`itemWillBeDeleted` for each collected item before it's cleared, as `PermanentListCycle.archiveTripAndClear` passes `beforeDelete`; the dated archive is a new personal list, so nothing about it is sent).

**`pushItem(item, listID)`** (`:693-705`):

1. `fields = outgoingFields(item)`, which first fits the item within server bounds.
2. `baseline = coordinator.sentFields[id] ?? serverFields[id]`.
3. `noteAlerts(...)` (§8.3).
4. `itemJournal.record(...)`, `enqueueUpsert`, `persistQueues()`. **The write must reach disk before any I/O.**
5. Launch `sendQueuedItem(id)`.

**`contentHash` covers** (`:1668-1690`): name, emoji, quantity, unit, category, isChecked, checkedBy, notes, estimatedPrice, sortOrder, recipeSource, assignedTo, assignedToUserID, dueDate in whole seconds, link, and the cross-out pair: crossedOutAt in whole seconds and crossedOutBy (`:1685-1687`). Without the pair, the save observer would treat a local cross-out as a remote echo and never push it. (`checkedAt` is not in the hash. Android may include it; this is local only.)

**Crossing out** (holiday plan M2) is a hot path with no feed entry: the list screen calls `pushItem(item, listID)` when `list.isSharedRemotely`, as a chip's quantity bump does. Android: `ListRepository.toggleCrossedOut` calls `engine.pushItem` and then `engine.listEdited` (`core/data/…/ListRepository.kt:449-472`).

**Journal write coalescing** (`CoalescedWrite`, `:1918-1941`):

- `request()` coalesces any number of requests into one write on the next main-loop turn.
- `now()` writes at once and absorbs a pending request.
- `persistQueues()` (synchronous) is used **right before network I/O or a reset**. `schedulePersist()` (coalesced) is used for bookkeeping such as pull results and acknowledgements (`:1405-1414`).
- A superseded account operation writes nothing (`:1406`, `:1419`).
- In Kotlin: post to the main `Handler` (or a single-thread dispatcher). For the "now" path, use `SharedPreferences.commit()` or a synchronous DataStore write.
- **Android does the "now" path this way:** `DataStorePreferenceStore` applies every write in memory at once and saves it in the background, and the engine awaits `PreferenceStore.flush()` before each item, delete and metadata request. So the journal entry is on disk before its request leaves, without blocking the main thread on disk I/O; if it can't be saved, nothing is sent (`EngineOverRoomTest`).

### 2.10 Reconcile (pull)

**`reconcileAllShared()`** (`:1045-1059`) runs inside a `CoalescingRunner` (`:1752-1782`):

- Only one pass runs at a time.
- Callers that arrive mid-pass wait for it, and **exactly one** trailing pass follows.
- `cancel()` detaches the in-flight pass without blocking the next one (`CoalescingRunnerTests`).

Each pass:

1. **`importRemoteSharedLists()`** (`:1082-1120`). `GET list_shares?user_id=eq.ME&select=*`. For each membership:
   - If a local non-revoked list with that id exists and is shared, `setShareRole(share.role)` and continue.
   - Otherwise `GET grocery_lists?id=eq.X`. Skip the row if it is missing or `deleted_at != null`.
   - A local **revoked** copy is re-activated with `activateSharedCopy`.
   - Otherwise create a local list: id, name, emoji, list_type, accent, `budget = ServerBounds.amount(budget)`. Then `activateSharedCopy`.
2. `removeCloudKitDuplicates()`, described in §7.1.
3. `rebuildSharedListCache()`.
4. `reconcile(listID)` for each list in `sharedListIDs`, **one after another**.

**`reconcile(listID)`** (`:1156-1215`):

1. Guards: signed in, the list exists, is shared and is visible. Then `lastSync = cursor.lastSync`, `since = cursor.pullStart(now)`.
2. Fetch the list: `GET /rest/v1/grocery_lists?id=eq.<id>&select=*`. Tombstoned rows are returned too.
   - Row present: `applyRemoteList`, described in §5.3.
   - **Row absent (RLS hides it) and role is not owner:** `handleRevocation` and stop.
3. If the role is now `"revoked"` or the list is no longer in `sharedListIDs`, stop.
4. Fetch items: `fetchRemoteListItems(list, since)`, which **includes tombstones** and collects **all pages before returning**. Each page is:

   ```
   GET /rest/v1/list_items?list_id=eq.<id>&select=*&order=updated_at.asc,id.asc&limit=500
        [&updated_at=gt.<since as whole-second Z>]
        [&or=<percent-encoded keyset filter>]
   ```

   - Keyset filter: `(updated_at.gt."<rawStamp>",and(updated_at.eq."<rawStamp>",id.gt.<lowercase id>))`. Strip `"` and `\` from the stamp. Keep only hex and `-` in the id. Percent-encode everything outside the RFC 3986 unreserved set (`ServicesSupabaseManager.swift:1141-1150`, `:879-885`).
   - **Page size 500**, below PostgREST's default `max_rows` of 1000. **A page shorter than 500 is the last one.** An exact multiple ends with one empty page (`:1102`, `:1113-1126`).
   - If the next cursor equals the previous one (the server ignored the cursor), fail with an error. The cap is 2000 pages. **Nothing is applied from a partial pull.**
5. Re-check that the list is still live. Then apply each row with `applyRemoteItem(remote, pulse:false)` (§4.4) and track the newest parsed `updated_at`.
   - **A late pull never undoes what came after it began.** Each pull (list row, tree, items) remembers when it began, and each list and item its last acknowledged write (edit, insert, delete, rules, review, restore) or applied realtime row. A pulled row, tombstones included, whose list or item has such an event after the pull began is passed over (`isOutdated`), and the pull is made once more at once, for another member's change the row may hold. The order of the requests decides, not `updated_at`: replies to writes don't carry it, and `now()` is the start of a transaction, not the order of commits.
6. **Cursor rule:** advance only to a server timestamp this pull actually received (`if newest != lastSync`), and never to or past a row it passed over: that row comes with the next pull (if the cursor was already past it, in a forced full pull, the cursor restarts). An empty first pull leaves `lastSync == nil`, so the next pull is also full (`:1184-1194`). **Realtime events never advance the cursor** (`:896-897`).
7. **First pull** (`lastSync == nil`, not merely `since == nil`), and the user is not a viewer: every local item whose id is not among the remote rows, and which hasn't reached the server since the pull began, is pushed with `pushItem`. If no request for it is in flight, drop its seeded baseline first (`serverFields` and `itemJournal.forgetBaseline`), so the push is a **full insert** (`:1196-1209`).
8. Any error is swallowed. Realtime, reconnect or foreground will retry (`:1210-1212`).

**Cursor windows (`SharedPullCursor`, `:1875-1913`; `SharedPullCursorTests`):**

- `pullStart(now)` returns nil (full pull) while `fullPullUntil > now`. Once the window has passed it is **deleted**, and the result is `lastSync`.
- `restart` deletes `lastSync` only. `forget` deletes both `lastSync` and the window.
- The window does not destroy `lastSync`.

**Overlap windows in practice:**

- The `gt.` filter truncates to whole seconds, so rows in the cursor's own second are fetched again. This is harmless because applying the current row state is idempotent.
- After any dedup that touched a list, a 3600 s forced-full-pull window applies (`:1074`).
- Android MAY use a wider overlap safely. It MUST NOT use a narrower one, for example by sending microseconds with `gt`, without proving that no row is skipped.

**Full pull is triggered** when there is no cursor: a new share or join, `activateSharedCopy`, `resetSyncState`, a viewer's attempted delete, seeding baselines, or `forgetList`.

**Trips (M5):** the pass reconciles units, not lists: a trip through `reconcileTree` (its root's row, `fetchTree`, the `TreePlan`, then each live list's items), anything else as above (§11.3-11.4).

### 2.11 Members, roles and activity

**`refreshMembers(list)`** (`:1242-1265`) calls `GET list_shares?list_id=eq.X&order=joined_at.asc&select=*`:

- If my own row exists and its role differs and is one of owner, editor or viewer, call `setShareRole`.
- **If my row is missing and I am not the owner, call `handleRevocation`.**
- Triggers: `openChannel`, every `list_shares` realtime event, `resolveUnappliedDelete`, and after `removeMember` or `updateRole`.
- `list_shares` DELETE events under RLS carry only the primary key and reach every list's channel. React only if `old_record.id` (lowercased) is a member row already known for this list (`:918-926`). The server sets `REPLICA IDENTITY FULL` on `list_shares` (`20260611111837_cooperative_lists_hardening.sql:432-436`).

**`setShareRole(role)`** (`:1148-1153`):

- **Downgrade** (could edit before, now a viewer): `resetSyncState`. Drop unsent edits, queued deletes, baselines and the cursor, so a full pull overwrites the local copy.
- **Promotion** (couldn't edit, now can, and the list is synced): `seedMissingBaselines`.

**Activity feed:**

- `GET list_activity?list_id=eq.X&order=created_at.desc&limit=50&select=*`.
- Realtime INSERTs are prepended and the feed is capped at 50 (`:911-916`, `:1267-1276`).
- Recognised actions: `added`, `checked`, `unchecked`, `deleted`, `claimed`, `assigned` (uses `target_name`, default "someone"), `unassigned`, `joined`, `left`. Unknown actions are ignored (`:1278-1299`).

### 2.12 Account lifecycle (leases)

`ServicesAccountLifecycle.swift:4-51`; `ServicesSharedListSyncEngine.swift:88-175`.

- Each sign-in creates an `AccountLease{scope, generation}`. Signing out and back into the same account creates a **new generation**.
- Every async operation captures the lease. It must re-validate after each `await` and before touching models. A response from an old lease is discarded, and an old operation can never send a request with a new account's token (`AccountLifecycleTests`).
- **A user call holds its lease** (`leased`, `validatedLease`, `ServicesSharedListSyncEngine.swift:220-232`): the enclosing operation's lease, else the account's at the call, never the configured one in its place. **Validated** (`validatedLease`: under a lease the account has moved past they throw `CancellationError` before their first request): share, invite, join, leave, Stop Sharing, remove a member, change a role, revoke an invite, move a stop out. **Leased** (`leased`): read invites (which then validates as it reads the list, so it throws too), `refreshMembers` and `refreshActivity` (they return). `deleteList` isn't leased: it validates first (`requireAvailableList`) and leaves the lease to the calls it makes. The event replies (`fetchRSVPs`, `setRSVP`) and the mute (`setAlertsMuted`) rely on the request gate alone. **Android** (`SharedListSyncEngine`): `leased` for `refreshMembers` and `refreshActivity`; `withLease` (leased, then validated) for every other user entry point above, plus `fetchRsvps`, `setRsvp` and `setAlertsMuted`; `deleteList` and `deleteStop` (the trip screen's) check first and aren't leased; `joinList` checks again after its profile read (`SharedItemDeletePortTest`). A screen's call was already held to its generation before PAR2 (the old `withLease` bound the configured lease, and `AccountRequestGate` checks the operation's lease on every request); what changed is that an enclosing lease that has ended is kept rather than replaced, as on iOS.
- **On account transition** (`resetForAccountTransition`, `:117-142`):
  - The queues are persisted first, under the **old** scope.
  - Then every in-memory structure, channel, observer and task is dropped.
  - Unsent work survives on disk and resumes the next time that same account signs in.
- **Only once the change is complete** (the lease moved, the session set) is the engine configured for the new account. iOS does it from the screens rebuilt for the new `accountGeneration` (`ClearlistApp.swift:200`, `ContentView.swift:91`). Android does it from `AccountTransitions.completed()`, which `AuthClient` calls after publishing `account`. A configure started from the reset itself would, on `Dispatchers.Main.immediate`, run before the lease moves and configure the old account.
- **Pending account deletion** (`hasPendingAccountDeletion`): `suspendNetworking()` (`:102-111`), and every launched operation becomes a no-op (`:171`).
- **When deletion completes,** `removeDeletedAccountData(scope)` (`:144-163`):
  - Deletes every local shared list of that scope.
  - Clears the queues.
  - Removes every preference key with the prefixes `clearlist.coopQueue.<scope>.`, `clearlist.sharedSync.<scope>.` and `clearlist.backup.<scope>.`.
- **Lookups are scoped** (`fetchList` `:1498-1506`, `fetchItem` `:1508-1516`):
  - A list resolves to the shared copy in the current scope first, then to a personal copy in the current backup scope.
  - An item resolves only inside a shared list of the current scope.
  - `isVisible(in scope) = !isSharedRemotely || (scope != "guest" && sharedAccountScope == scope)` (`ModelsList.swift:79-81`).

---

## 3. Offline journal (items)

### 3.1 Contents

`ServicesOfflineItemJournal.swift:5-30`. The journal is JSON-encoded. It has three maps, each keyed by the item id string:

| Map | Value | Meaning |
|---|---|---|
| `entries[itemId]` | `{listID, fields: SyncedItemFields, baseline: SyncedItemFields?, revision: UUID}` | An unsent local edit, the last server-known state (nil means the server has never seen the item, so it is an insert), and a revision id |
| `acknowledged[itemId]` | `{listID, fields}` | The last state known to be on the server. This is the durable form of `serverFields`. |
| `deletions[itemId]` | `listID` | A durable tombstone waiting to be sent |

Decoding is tolerant: missing keys decode as empty (`legacyJournalWithoutAcknowledgedKeyStillDecodes`).

### 3.2 Operations and invariants

| Operation | Rule | Ref |
|---|---|---|
| `record(item, list, fields, baseline)` | No-op if a deletion is recorded. Otherwise set the entry with `baseline ?? acknowledged.fields` and a **new revision** (always replaced, no dedup). | `:33-40` |
| `merge(remote, item)` | Only if an entry exists. `merged = entry.baseline != nil ? remote.merging(localEdits: entry.fields, since: entry.baseline) : entry.fields` (**a pending insert keeps its local fields**). Then `entry.fields = merged`, `entry.baseline = remote`, new revision. | `:42-51` |
| `remember(fields)` | Sets `acknowledged`, unless a deletion is recorded. | `:53-56` |
| `seedMissingBaseline(local, hasLegacyPendingEdit)` | Only when there is no acknowledged state, no entry, no deletion and no legacy pending edit. Sets `acknowledged = local` and returns true. | `:62-69` |
| `forgetBaseline` | Removes `acknowledged`, so the next push is a full insert. | `:73-75` |
| `acknowledge(item, sent)` | No-op if no entry exists (for example after a deletion). Set `acknowledged = sent.fields`. If the entry's revision equals `sent.revision`, remove the entry. **Otherwise rebase: `entry.baseline = sent.fields`.** The next PATCH is relative to the request that actually completed, which is how a reversal (A→B→A) is still sent. | `:77-88` |
| `remove(item)` | Drops the entry and acknowledged state. | `:90-93` |
| `recordDeletion(item, list)` | `remove` + `deletions[item] = list`. | `:95-98` |
| `acknowledgeDeletion` | Removes the deletion. | `:100-102` |
| `remove(listID)` | Drops everything for that list. | `:104-108` |

### 3.3 Send path, serialisation and idempotency

**`SerialItemPushCoordinator`** (`ServicesOfflineItemJournal.swift:114-141`):

- At most **one request in flight per item**. A second `flush` for the same item returns at once, and its durable entry is picked up by the active loop.
- The loop: `while let entry = next() { sentFields[id] = entry.fields; try await send(entry); acknowledge(entry) }`. It returns on the first error, and the entry stays durable.
- When the loop finishes, it clears `sentFields[id]` and resumes everything waiting in `waitUntilIdle(id)`.
- **A delete for an item waits until any in-flight insert or patch has finished** (`ServicesSharedListSyncEngine.swift:1326-1328`). Otherwise a zero-row PATCH could be acknowledged before a late insert recreates the item.

**`sendQueuedItem(id)`** (`ServicesSharedListSyncEngine.swift:729-764`), for each entry:

1. `isInsert = entry.baseline == nil`. For an insert with no display name loaded yet, load it first.
2. The item must exist and belong to `entry.listID`. The list must be shared, visible and not a viewer copy. **Otherwise throw:** the entry stays, and `flushQueues` later drops or resets it.
3. Build the body:
   - Insert: `ItemAttribution.firstPushRow`.
   - Update: `SupabaseRows.item`.
   - Then **overwrite every synced column with `entry.fields.fullBodyFields`**, so the full body describes the captured revision even if the live model has changed since.
4. **`send(out, baseline)`** (`:1610-1628`):
   - No baseline: `POST /rest/v1/list_items` with `Prefer: resolution=merge-duplicates,return=minimal` and the full body (upsert). Then `serverFields = fields`.
   - Baseline present: `patch = fields.changes(since: baseline)`. **If the patch is empty, send nothing** (the entry is still acknowledged).
   - Otherwise `PATCH /rest/v1/list_items?id=eq.<id>&deleted_at=is.null&select=id` with `Prefer: return=representation`. Matched means the response array is not empty.
   - **If zero rows matched, fall back to the full-body upsert.** This covers an item that was never inserted, or one tombstoned by someone else. The upsert body has no `deleted_at`, so it **cannot revive** a tombstoned row (§6.4).
   - Then `serverFields = fields`.
5. **On acknowledge:** `itemJournal.acknowledge`. If the entry is gone, remove the id from `queuedUpsertItemIDs`. If the live item still equals the sent fields, set `lastAppliedRemoteHash` so the save observer doesn't push it again. `schedulePersist`.

**Idempotency:**

- Upserts use merge-duplicates.
- PATCHes set absolute values.
- A repeated tombstone PATCH re-stamps `deleted_at`, which is harmless.
- Activity rows are **not** idempotent and are **not** retried (best effort).

### 3.4 Durability and replay

**`loadQueues()` at configure** (`ServicesSharedListSyncEngine.swift:1436-1481`):

1. **Metadata journal:** decode it. For each pending entry whose list is shared and visible, **apply `entry.fields` to the local list**. The journal wins over the local DB at startup.
2. Decode the deletes and upserts.
3. **Item journal:**
   - Every `deletions[id]` is re-enqueued as a queued delete, and the id is removed from upserts.
   - Every `acknowledged[id]` becomes `serverFields[id]`.
   - Every entry whose id is not being deleted and whose list is shared and visible: if the local item exists and belongs to the same list, apply `entry.fields` to it. **If the item doesn't exist locally, recreate it** with `id = itemId`, `name = fields.name`, apply the fields and attach it to the list. Then `serverFields[id] = entry.baseline` and enqueue the upsert.

**`flushQueues()` replay order** (`:1362-1400`) runs on configure, on foreground, on reconnect, and after `openChannel`:

1. **List metadata:** `sendListMetadata` for every pending list.
2. **Queued deletes,** in insertion order.
3. **Queued upserts,** in insertion order:
   - If the item is missing, or its list is no longer shared or visible, drop the id and its journal entry.
   - If the list is a viewer copy, `resetSyncState(list)`.
   - If there is no journal entry (legacy id-only queue), record one from the live item with baseline `serverFields`, then persist.
   - Then `sendQueuedItem`.

**Retry policy:** there is no timer-based retry for REST writes. A failed write stays durable and is retried on the next trigger: configure, foreground, realtime reconnect, `openChannel`, or the next edit of that item or list. Android SHOULD use the same triggers. It MAY add WorkManager with network constraints, provided the per-item serialisation (§3.3) is kept.

### 3.5 Conflict handling during replay

- A replayed entry carries its **own baseline**, so only fields the user actually changed offline are PATCHed.
- If a remote change arrives before replay, `itemJournal.merge` rebases the entry onto the remote state and the next PATCH contains only the local edits (§4.4).
- Fields edited on both sides: **local wins** on this device's next PATCH, and the server then holds whichever PATCH arrived last.
- If the item was tombstoned remotely while the edit was pending, the tombstone wins: the entry is dropped and the local item deleted (§4.4).

---

## 4. Item three-way merge

### 4.1 Replicated fields (`SyncedItemFields`)

`ServicesSharedListItemMerge.swift:98-135`.

| Field | Column | Local source | Normalisation (local → fields) | Merge group |
|---|---|---|---|---|
| name | `name` | `name` | as-is (fitted to 1000 before push) | own |
| emoji | `emoji` | `emoji` | as-is | own |
| quantity | `quantity` (double) | `quantity` | `ServerBounds.quantity`: non-finite → 1, clamp to [0, 100000] | own |
| unit | `unit` | `unit` | as-is | own |
| category | `category` | `category.rawValue` | — | own |
| isChecked | `is_checked` | | | **check group** |
| checkedBy | `checked_by` | display name, or `nil` | | **check group** |
| checkedAt | `checked_at` | Date | whole epoch seconds, clamped | **check group** |
| sortOrder | `sort_order` (int) | | | own |
| notes | `notes` | | fitted to 10 000 | own |
| price | `price` | `estimatedPrice` | `ServerBounds.amount`: non-finite → nil, clamp to [0, 99 999 999.99] | own |
| recipeSource | `recipe_source` | | | own |
| assigneeID | `assignee_id` | `assignedToUserID` | **lowercased** | **assignee group** |
| assigneeName | `assignee_name` | `assignedTo` | fitted to 200 | **assignee group** |
| dueAt | `due_at` | `dueDate` | whole epoch seconds, clamped | own |
| crossedOutAt | `crossed_out_at` | `crossedOutAt` | whole epoch seconds, clamped (`ServicesSharedListItemMerge.swift:168`) | **cross-out group** |
| crossedOutBy | `crossed_out_by` | `crossedOutBy`: display name, or `nil` | fitted to 200 (`:169`) | **cross-out group** |
| linkPriceMinor | `link_price_minor` | `ListItem.linkPrice` (iOS `linkPriceMinor`, `ServicesSharedListItemMerge.swift:466`) | a JSON integer; 1…9 999 999 999 or nil (`ServerBounds.linkPrice`) | **link price group** |
| linkPriceCurrency | `link_price_currency` | the baseline's code | three ASCII capitals, else nil | **link price group** |
| linkPriceAt | `link_price_at` | the baseline's `at` | whole epoch seconds; nil outside 1970…9999 (`ServicesSharedListItemMerge.swift:501`, `:831-833`) | **link price group** |
| linkPriceKey | `link_price_key` | the baseline's `key` | exactly 16 lowercase hex digits, else nil (`ServicesSharedListItemMerge.swift:41-56`) | **link price group** |

The cross-out pair carries the **raw** values even while the item is checked. A tick wins on display: `isCrossedOut = crossedOutAt != nil && !isChecked`, and `isOpen = !isChecked && crossedOutAt == nil` (`ModelsListItem.swift:108`, `:112`; Android `ListItem.isCrossedOut`/`isOpen`, `core/model/…/ListItem.kt:56`, `:62`). Journals written before cross-outs decode both fields as nil (`legacyJournalEntriesWithoutCrossOutKeysStillDecode`; Android's fields default to null, `core/sync/…/SyncedItemFields.kt:49-51`).

`AisleCategory` raw values (`ModelsEnums.swift:46-59`): `produce`, `meatSeafood`, `dairy`, `bakery`, `cannedPantry`, `frozen`, `beverages`, `snacks`, `spicesCondiments`, `household`, `cleaning`, `healthPharmacy`, `other`.

`ListType` raw values (`ModelsEnums.swift:14-19`): `grocery`, `todo`, `packing`, `gift`, `general`.

**Not replicated:**

- `addedBy`: insert only (§8.1).
- `createdAt`: taken from the server on a remote insert (§8.1).
- `photoData`, `isRecurring`, `recurringInterval`, extension toggle state.
- The `source` column is always `"manual"`.

**Plan fields (M5, §11.2):** `startAt`, `endAt` (whole seconds), `durationMinutes`, `dayDate` (the **times** group), `place` (the **place** group), `costMinor` + `currency` (the **cost** group), `bookingRef`, `travelModeToNext`: each group merged and sent whole, only once set, through `ServerBounds` on both sides (`ServicesSharedListItemMerge.swift:381-395`, `:423-439`). Journals written before M5 decode them as nil (`journalEntriesWithoutPlanFieldsStillDecode`).

**Link price (M9e, design §3.1-§3.2):** `linkPriceMinor`, `linkPriceCurrency`, `linkPriceAt` and `linkPriceKey` are one **link price group**, merged whole: a local change to any of the four keeps all four local (`ServicesSharedListItemMerge.swift:619-622`, `hasLinkPriceEdit` `:633-635`; Android `SyncedItemFields.merging`, `core/sync/…/SyncedItemFields.kt:149-152`, `:168`), so a price is never one member's amount with another's currency or key. The group is flat fields, not a nested value (decision P7), so journals written before M9e decode all four as nil. The group is bounded on both sides through `ServerBounds.linkPrice` (all four or none). A baseline whose key doesn't match the item's link is stale and never applies, but it still syncs; iOS's sync engine hashes the baseline in its echo check too, so a baseline saved on a pulled item is pushed (`ServicesSharedListSyncEngine.swift:2603`); Android's engine diffs the fields and needs no such hash.

### 4.2 Remote → fields

`init(_ remote:, fallback:)`, `ServicesSharedListItemMerge.swift:140-156`:

- `emoji`: a remote null or empty value **keeps the local emoji**.
- `category`: a remote raw value unknown to this app version **keeps the local category**.
- `quantity`, `price`: clamped as above, since other clients and the web can store values outside the app's range (`ServerBoundsClampTests`).
- `checked_at`, `due_at`, `crossed_out_at`: parsed, then whole seconds, then clamped. `1900-01-01` becomes 0 (`:192`).
- `assignee_id`: lowercased.
- `name`, `unit`, `notes`, `recipe_source`, `checked_by`, `assignee_name`, `crossed_out_by`: as-is.
- A server before `20261107130000` sends no cross-out keys: both are nil.

### 4.3 Merge rule

`merging(localEdits:since:)`, `ServicesSharedListItemMerge.swift:160-187`:

```
result = remote
if base == nil: return remote            // no ancestor: remote wins outright
for f in [name, emoji, quantity, unit, category, sortOrder, notes, price, recipeSource, dueAt]:
    if local.f != base.f: result.f = local.f
localCheckEdit = local.isChecked != base.isChecked || local.checkedBy != base.checkedBy || local.checkedAt != base.checkedAt
if localCheckEdit:
    result.(isChecked, checkedBy, checkedAt) = local.(isChecked, checkedBy, checkedAt)   // travel together
if local.assigneeID != base.assigneeID || local.assigneeName != base.assigneeName:
    result.(assigneeID, assigneeName) = local.(assigneeID, assigneeName)                // one choice
remoteTickWins = !localCheckEdit && result.isChecked && !base.isChecked
if !remoteTickWins && (local.crossedOutAt != base.crossedOutAt || local.crossedOutBy != base.crossedOutBy):
    result.(crossedOutAt, crossedOutBy) = local.(crossedOutAt, crossedOutBy)            // independent of the check group
```

- **Check × cross-out** (`ServicesSharedListItemMerge.swift:332-344`). The two groups merge independently, except **when the remote tick wins**: the check group comes from the remote, which ticked an item that was open at the base. Then the remote pair is taken too. When device A ticks while device B crosses out offline, B's merge takes A's tick and the pair as the server holds it (cleared by its `list_items_cross_out` trigger), B's copy shows the item as collected, and B sends nothing (`aRemoteTickTakesTheRemoteCrossOutSoNothingIsSent`). Sending B's pair would change nothing (the trigger drops a cross-out on a checked row), but the write would restamp `last_modified_by` with B, and `clearlist_prepare_list_notification`'s `ticked` CTE (`last_modified_by = p_actor`) would then put A's tick in B's next "collected" batch (M2 review item 4). A local tick still sends its cross-out nulls with it (design §2.4 rule 1). If B's cross-out PATCH was already in flight when the tick landed, the trigger drops it and bumps `updated_at`; until B's next pull brings the normalised row, B's copy holds both and shows the item as collected, because a tick wins (`aTickOnOneDeviceAndACrossOutOnAnotherShowAsCollected`). Locally the same rule holds: `toggleChecked` clears the cross-out in both directions, `setCrossedOut` refuses a checked item, a companion tick clears it (`ModelsListItem.swift:115-139`; `ServicesExtensionItemMutation.swift:27`). Android: `SyncedItemFields.merging` (`core/sync/…/SyncedItemFields.kt:79-96`); `ListItem.withChecked`, `withCrossedOut` (`core/model/…/ListItem.kt:69-96`); `CompanionToggle.apply` (`core/features-logic/…/ShoppingSession.kt:272-280`).

- **Tie-break:** for a field changed on both sides, the **local** value is kept locally and PATCHed. The server's final value is whichever write it applied last.
- **Equality:** compare normalised values. Timestamps are whole seconds, so sub-second differences are not edits (`subSecondTimestampDifferencesAreNotEdits`). NaN can't appear, because quantity and price are sanitised before comparison (`JournalNumberSanitisingTests`).

**PATCH body** (`changes(since:)`, `ServicesSharedListItemMerge.swift:212-239`):

- Include only the columns that differ. A cleared optional is sent as **JSON `null`**.
- Check group: if any of the three differ, send `is_checked`, `checked_by` (or null) and `checked_at` (a `Z` string or null).
- Assignee group: if either differs, send both `assignee_id` and `assignee_name` (or null).
- `due_at`: a `Z` string or null.
- Cross-out group: if either differs, send both `crossed_out_at` (a whole-second `Z` string or null) and `crossed_out_by` (or null). Restoring sends both as null (`:297-300`; Android `core/sync/…/SyncedItemFields.kt:154-158`).
- Link price group (M9e): if any of the four differs, send all four, with explicit nulls to clear (`ServicesSharedListItemMerge.swift:782`; Android `SyncedItemFields.kt:292`).

**Full body** (`fullBodyFields`, `:362-383`), for a shared list's full rows (an insert, or the fallback when a PATCH matched no live row):

- Always: `name, emoji, quantity, unit, category, is_checked, sort_order, notes|null, price|null, recipe_source|null, checked_by|null, checked_at|null`.
- **`assignee_id` and `assignee_name` only if either is set.**
- **`due_at` only if set**, because older servers lack these columns. Likewise `link`.
- **The link price group only once set** (M9e), all four together, so a shared list's full row can't erase a price another member wrote (`ServicesSharedListItemMerge.swift:712-713`; Android `SyncedItemFields.kt:244-245`).
- **`crossed_out_at` and `crossed_out_by` only if either is set**, both of them, with an explicit null for a missing half (Android `core/sync/…/SyncedItemFields.kt:108-134`).
- "Only once set" also protects other members: such a row can land on a row they write, and a merge-duplicates upsert with `null` would erase what they set.

**Sole-writer body** (`soleWriterBodyFields`, `:385-392`; Android `soleWriterBodyFields()`, `core/sync/…/SyncedItemFields.kt:141-144`): the full body plus every one of `optionalColumns` (`assignee_id`, `assignee_name`, `due_at`, `link`, `crossed_out_at`, `crossed_out_by`; Android `OPTIONAL_COLUMNS`) it left out, as `null`. Only the rows their owner alone writes use it: the first share (§2.4) and the personal backup (API_CONTRACT §8), through `SupabaseRows.item(…, soleWriter: true)`. They share ids, so without the nulls a value cleared after a backup survives on the server, and the sharer's first pull, whose baseline is the local copy it sent, brings it back to every member (`SoleWriterRowsTests`, §9.15). A personal list's backup sends `crossed_out_by: null`. A column joins `optionalColumns` only once its migration is live or ROLLOUT requires it before the apps ship: a server without it answers `PGRST204` to the whole body (API_CONTRACT §5.2 has the decision and the alternative rejected).

`SupabaseRows.item` (`ServicesSupabaseManager.swift:443-457`) adds `id`, `list_id`, `source:"manual"`, `added_by|null` and `user_id` when known. **Every item row in a bulk upsert must have the same set of keys** (`itemRowsHaveIdenticalKeysSoABulkUpsertKeepsEveryColumn`), because PostgREST bulk inserts take the union of keys. A shared list's rows whose optional columns differ go in one POST per key set (`SupabaseManager.columnGroups`, M1), and are never filled in with null (`bulkItemRowsWithCrossOutGoInTheirOwnColumnGroup`); sole-writer rows all have every key, so they are one group.

**apply(to:)** (`:241-260`):

- Write only the fields that differ.
- Category is applied only if it is a known raw value.
- `checkedAt` is replaced when the seconds differ, or when the local date isn't representable. `crossedOutAt` follows the same rule, keeping the local sub-second instant; `crossedOutBy` is copied when it differs (`:324-329`; Android `applyTo`, `core/sync/…/SyncedItemFields.kt:190-197`, where an `Instant` is always representable).

### 4.4 Applying a remote item row

`applyRemoteItem`, `ServicesSharedListSyncEngine.swift:947-1014`, in this order:

1. **A local delete waiting to be sent wins.** If `queuedDeletes` contains the id, ignore the remote row.
2. **Tombstone** (`deleted_at != null`): drop `serverFields`, the journal entry and the queued upsert. If the item exists locally, mark it in `remotelyDeletedIDs`, unindex it, remove it from the list and delete it. **The tombstone beats any unsent local edit.**
3. Find the existing item. If none, create `ListItem(id, name)` attached to this list.
4. `ItemAttribution.receive(remote, isNew)` (§8.1).
5. `incoming = SyncedItemFields(remote, fallback: item)`. `hasUnsentEdits = isQueued || (serverFields != nil && live != serverFields)`.
6. Compute `merged`:
   - **A journal entry exists:** `pending = itemJournal.merge(incoming)`. Then `merged = pending.merging(localEdits: live, since: serverFields[id])`, which also folds in edits made after the last outbound snapshot. Then `itemJournal.record(merged, baseline: incoming)`.
   - **Else if queued and `serverFields == nil`** (legacy queue with no ancestor): `merged = live`. A queued edit is never thrown away.
   - **Else:** a new item gets `incoming`. An existing one gets `incoming.merging(localEdits: live, since: serverFields[id])`. With no baseline, the remote value wins.
7. `merged.apply(item)`. `serverFields[id] = incoming`. `itemJournal.remember(incoming)`. `schedulePersist`.
8. **Only if there were no unsent edits:** `lastAppliedRemoteHash[id] = hash(item)`, so the save observer doesn't echo it. If there were unsent edits, the item stays dirty and the next save pushes the merged local fields against the new baseline.
9. Realtime-applied rows (`pulse:true`) highlight for 3 s. This is UI only.

### 4.5 Baseline storage and seeding

Baselines live in `serverFields` in memory and are persisted as `itemJournal.acknowledged`. Each journal entry also carries its own `baseline`.

**`seedMissingBaselines(list)`** (`ServicesSharedListSyncEngine.swift:1541-1558`):

- Runs for lists newly tracked in `rebuildSharedListCache`, on `openChannel` (first insert), on `activateSharedCopy`, and on promotion.
- Skipped for revoked lists.
- Metadata: `seedMissingBaseline(local)`.
- For each item with no acknowledged state, no entry, no deletion and no legacy pending id: `acknowledged = serverFields = current local`. If any item was seeded, **restart the cursor to force a full pull**.
- **Why:**
  - Without a baseline, the next edit would send every field and revert collaborators' changes.
  - With a seeded baseline, only later edits are sent, and the full pull then takes the server's value for every field not edited since.
  - If the full pull doesn't return the item, its seeded baseline is dropped and it is pushed as an insert (§2.10 step 7).

### 4.6 Tombstones and resurrection

- Item deletes are **soft deletes**: `PATCH list_items?id=eq.X&select=id` with `{deleted_at: now}` (§6.1).
- **Resurrection is impossible by design:**
  - Full upsert bodies never include `deleted_at` (`ServicesSupabaseManager.swift:411-414`).
  - PATCHes are filtered by `deleted_at=is.null`.
  - The client never writes `deleted_at = null`.
  - **Android MUST NOT** send `deleted_at` in any item upsert or PATCH except the tombstone itself, and MUST NOT clear it.
- After a tombstone, the id is dead. Re-adding "the same" item creates a new UUID.
- Undo of an item delete never needs to resurrect anything:
  - The tombstone is only sent when the undo window ends. `PendingItemDelete` survives a crash (`ContentView.swift:261-267`).
  - `ListViewSafety.commitPendingDelete` calls the hook only while the list still exists (`UtilitiesListViewSafety.swift:35-40`).

---

## 5. List metadata journal

### 5.1 Fields (`SyncedListMetadata`)

`ServicesListMetadataJournal.swift:3-64`.

| Field | Column | Normalisation |
|---|---|---|
| name | `name` | fitted to 1000 before push |
| emoji | `emoji` | as-is |
| accentColorHex | `accent_color_hex` | as-is |
| budget | `budget` | `ServerBounds.amount` (non-finite → nil; clamp to [0, 99 999 999.99]) |
| eventAt | `event_at` | whole epoch seconds; `"infinity"`/`"-infinity"` read as nil (`SupabaseTimestamp.parse`) |
| eventPlace | `event_place` | fitted to 200 locally. **Remote values are not re-bounded on receive.** |
| eventEndAt | `event_end_at` (20261107140000) | whole epoch seconds, through `ServerBounds.eventEndSeconds` on both sides: nil without a start, before it, or more than 366 days (31 622 400 s) after it. Infinite values read as nil. |
| place | `place_name`, `place_address`, `place_lat`, `place_lng`, `place_maps_id`, `place_tz` | `ServerBounds.place` locally **and on receive** (rounding is idempotent, so another writer's 7-decimal value isn't a local edit). A remote place needs `place_name`, `place_lat` and `place_lng` (`Place(remote)`, `ModelsPlace.swift:43-47`). |

Journals written before M4 decode `eventEndAt` and `place` as nil (synthesized `decodeIfPresent`; `journalEntriesWithoutPlacesStillDecode`).

**Android** (`core/sync/…/SyncedListMetadata.kt`): `eventEndAt: Long?` and `place: SyncedPlace?` (`:31-35`), both `= null`, so a journal `SyncJson` wrote before M4 decodes with neither (`ListMetadataJournalTest`). `SyncedPlace` (`SyncedPlace.kt`) is the `@Serializable` mirror of `core/model`'s `Place`, with `columns()` (the six `place_*`, explicit nulls for its missing optionals, `:28-36`) and `from(remote)` (null unless `place_name`, `place_lat` and `place_lng` are all present, `:46-52`). `RemoteList` (`RemoteList.kt:20-29`) has the seven columns, each `= null`. `from(list)` and `from(remote)` (`:133-165`) apply `ServerBounds.eventEndSeconds` and `ServerBounds.place`, the remote place included; `SupabaseTimestamp.parse` reads `infinity` as absent (`core/common/…/SupabaseTimestamp.kt:20-23`).

A **place counts only while `event_place` equals its name**, Unicode scalar by scalar (`ClearList.effectivePlace`, `ModelsPlace.swift:86-100`; the server's `grocery_lists_event_consistency` drops a place whose name `event_place` no longer gives). The journal carries the raw (bounded) place; readers use `effectivePlace`. An end counts only through `ServerBounds.eventEnd` (`effectiveEventEnd`). Android: `EventPlace.effective` and `EventRange.effectiveEnd` (`core/features-logic/…/EventDetails.kt:88`, `:119`); Kotlin's `==` on strings compares UTF-16 units, which is the same scalar-by-scalar test as iOS's `sameText`, so no helper is needed.

**Structure group (M5, §11.2):** `layout`, `parentListID`, `rootListID`, `sortOrderInParent` (`ServicesListMetadataJournal.swift:16-26`): owner-only, merged and PATCHed whole (`changes(since:includeStructure:)`), taken from the server on every other copy; sole-writer rows send all four. Journals written before M5 decode them as nil (`listJournalEntriesWithoutStructureStillDecode`); `ListMetadataJournal.hasServerBaseline` tells a server-seen baseline from a seeded one.

**Not synced as shared metadata:**

- `list_type`: set at creation only.
- `is_pinned`, `is_archived`: personal. They appear in `SupabaseRows.list` only when `shareRole == nil` or `"owner"`, are never PATCHed, and are never applied from remote (`ServicesSupabaseManager.swift:401-404`; `ServicesSharedListSyncEngine.swift:1028`).
- `is_permanent`, recurrence, reminder, completion dates.

Two **merge groups** (M4 design §1.6); every other field merges on its own:
- **Dates:** `eventAt` and `eventEndAt`.
- **Place:** `eventPlace` and `place`.

A group with any local change since the baseline keeps all of its local fields, and is PATCHed whole, so a text edit and a place pick (or a new start and a new end) made on two devices can't mix into a mismatched pair.

### 5.2 Rules

- **`merging(local, baseline)`** (`:72-91`): **no baseline means the server copy wins outright.** Without a baseline, nothing proves a local value is an edit rather than a stale copy, such as a list rejoined after revocation or one that arrived through iCloud. Otherwise, take the server value for each field and keep the local value where `local != baseline`, by group for the dates and the place.
- **`changes(since:)`** (`:93-119`):
  - `name`, `emoji`, `accent_color_hex`: sent if they differ, or always when there is no baseline.
  - `budget`: always sent when there is no baseline, otherwise if it differs. A nil budget is sent as **JSON `null`** (`clearingBudgetWritesExplicitNull`).
  - **Dates group**, when `eventAt` or `eventEndAt` differs: `event_at` if a baseline exists or it's non-nil; `event_end_at` (a whole-second UTC `Z` string, or `null`) if the baseline's or the current end is non-nil.
  - **Place group**, when `eventPlace` or `place` differs: `event_place` if a baseline exists or it's non-nil; all six `place_*` (values, with `null` for a missing address, Maps ID or zone; all `null` when cleared) if the baseline's or the current place is non-nil.
  - So an unset event is never in a first push, clearing sends `null`, and a list that never had an end or a place never sends those columns (servers before 20261107140000 lack them).
- **`eventFields`** (`:53-60`, full rows through `SupabaseRows.list`): `event_at`, `event_end_at` and `event_place` each only when set, and the six `place_*` only when there's a place (explicit nulls for its missing optionals).
- **`soleWriterEventFields`** (`:62-73`, `SupabaseRows.list(…, soleWriter: true)`: the first share and the personal backup): `eventFields` plus every event column it left out, as `null`, so an event, end or place removed after a backup is removed on the server before anyone joins (`anEventClearedBeforeSharingIsClearedOnTheServer`). Android: `SyncedListMetadata.soleWriterEventFields()` sends `event_at` and `event_place`; its M4 port adds `event_end_at` and the six `place_*` there.
- **`apply(to:)`** (`:121-133`): the end by whole seconds, like the start; the text by scalars and the place from the same merged group, so they never disagree.
- **Android** ports each line: `eventFields` (`core/sync/…/SyncedListMetadata.kt:42-48`), `merging` by group (`:57-77`), `changes` (`:85-101`), `applyTo` (`:108-129`).
- **`ListMetadataJournal`** (`:84-153`):
  - `record(fields)`:
    - No-op if `fields == acknowledged` and nothing is pending. This means an unchanged pull creates no outbound echo.
    - No-op if the pending entry already has these exact fields.
    - Otherwise `pending = {fields, baseline: acknowledged, revision: new}`. **A reversal is kept** while an older version may be in flight; its acknowledgment rebases it.
  - `receive(remote, local)`:
    - `merged = pending ? remote.merging(local, pending.baseline) : acknowledged ? remote.merging(local, acknowledged) : remote`.
    - Then `acknowledged = remote`, drop pending, `record(merged)`.
    - Note that `local` is the **live** list state.
  - `adopt(remote)`: `acknowledged = remote`, drop pending. Used on join and rejoin.
  - `seedMissingBaseline(local)`: only when there is neither acknowledged state nor a pending entry.
  - `acknowledge(entry)`: `acknowledged = entry.fields`. Same revision → remove the entry. Otherwise rebase `pending.baseline = entry.fields`.
  - `remove(list)`.

### 5.3 Send and apply

**`pushListMetadata`** (`ServicesSharedListSyncEngine.swift:766-772`): skipped for viewer copies. Otherwise record, persist, launch `sendListMetadata`.

**`sendListMetadata`** (`:774-797`):

- One flight per list.
- Loop while a pending entry exists. The list must be shared and visible. **A viewer copy resets its sync state and stops**, so it never retries forever.
- `patch = fields.changes(since: baseline)`. If the patch is not empty:
  - `PATCH /rest/v1/grocery_lists?id=eq.X&deleted_at=is.null&select=id` with `Prefer: return=representation`.
  - **Zero rows is treated as HTTP 403 "This shared list is no longer editable."** (`ServicesSupabaseManager.swift:1190-1198`).
- Acknowledge, then `schedulePersist`.
- On error, return and keep the entry for foreground or reconnect.

**`applyRemoteList`** (`ServicesSharedListSyncEngine.swift:1016-1029`):

- `deleted_at != null` and the role is not owner: `handleRevocation`. The owner ignores it.
- Otherwise `merged = listMetadataJournal.receive(SyncedListMetadata(remote), local: SyncedListMetadata(list))`, apply it, and `schedulePersist`.
- **Echo:** a realtime `grocery_lists` event with `last_modified_by == me` is ignored **unconditionally** (`:903-907`). An older approach that keyed on in-flight flags was racy.

---

## 6. Deletion and access-loss semantics

### 6.1 Item delete

**`itemWillBeDeleted(item, from:)`** must be called **before** the local delete (`ServicesSharedListSyncEngine.swift:665-690`):

- **Viewer copy:** no tombstone and no feed entry. Unindex the item, add it to `remotelyDeletedIDs`, and `pullCursor.restart(list)`, so the next full pull restores the item to the read-only copy.
- **Otherwise:**
  1. Unindex, mark in `remotelyDeletedIDs`, `itemJournal.remove`, drop the queued upsert.
  2. `enqueueDelete`: journal deletion + `queuedDeletes` append (no duplicates), drop the pending push, drop `serverFields` (`:1303-1311`).
  3. `persistQueues()`.
  4. Launch: `logActivity("deleted", name, emoji)`, then `sendQueuedDelete`.

**Save-observer delete pass** (`:827-850`). For each deleted local row in `identifierIndex`:

- Skip if the delete was caused remotely (`remotelyDeletedIDs`).
- Skip if the list is not in `sharedListIDs`.
- Skip if the list can no longer be fetched (the whole list was deleted).
- **Deleting a whole list never tombstones its items.**
- A viewer copy restarts its cursor and is skipped.
- Otherwise enqueue a delete. Persist **once** for the whole save, then send the deletes.

**`sendQueuedDelete`** (`:1319-1339`):

1. One flight per item id. Wait until the item's push coordinator is idle.
2. If the delete is still queued: `PATCH /rest/v1/list_items?id=eq.X&select=id` with `{deleted_at: now Z}` and `Prefer: return=representation` (`ServicesSupabaseManager.swift:1156-1165`).
3. Rows returned: acknowledge (remove from queue and from journal deletions).
4. **No rows** (`resolveUnappliedDelete`, `:1346-1354`):
   - `GET list_items?id=eq.X&select=deleted_at`.
   - No row is readable (never uploaded, or access lost), or it is already deleted: acknowledge.
   - **A live row exists that we couldn't change:** keep the tombstone and `refreshMembers`. A demotion then resets the state, and the full pull restores the item.
5. Network error: keep the delete for retry.

### 6.2 Member leaves

`leaveList` (`:504-518`; `ServicesSupabaseManager.swift:1036-1043`):

1. `logActivity("left")` **first**. Once the membership row is gone, RLS refuses the insert.
2. `DELETE /rest/v1/list_shares?list_id=eq.X&user_id=eq.ME`.
3. `forgetList(list)`: close the channel whatever the ref count, drop members, activity and every sync state, and forget the cursor (`:1570-1592`).
4. **Delete the local copy.** Because the list was dropped from `sharedListIDs` first, no item tombstones are sent.

### 6.3 Owner stops sharing

`stopSharing` (`:522-550`; `ServicesSupabaseManager.swift:1049-1052`):

1. `DELETE /rest/v1/share_invites?list_id=eq.X`, **then** `DELETE /rest/v1/list_shares?list_id=eq.X`. If the invite delete fails, nothing else happens, so an unused link can't outlive Stop Sharing.
2. Any failure other than cancellation throws `stopSharingFailed`, and nothing changes locally. The user can retry.
3. On success:
   - `forgetList`.
   - `isSharedRemotely = false`, `sharedAccountScope = nil`, `shareRole = nil`, `shareOwnerId = nil`.
   - **Give the list and every item new UUIDs.** It is now a personal list and the personal backup may upload it under its new id.
   - iOS changes the ids on the same model, so a screen showing the list stays on it. Android re-keys the Room row (`SharedListStore.rekeyList`) and records old → new (`SharedListSyncEngine.rekeyedId`) before it does; the list screen and the share sheet follow the new id (`observeListFollowingRekeys`) instead of reading the old one going as the list deleted.
4. The server row and its items stay in place under the old id until a delete removes them.

**What members see:**

- Their membership disappears: a `list_shares` DELETE event leads to `refreshMembers`, which finds their row missing.
- `reconcile` also stops seeing the list row.
- Both paths call `handleRevocation`, described in §6.5.

**Trips (M5):** Stop Sharing is the root's and detaches the whole tree with new ids, parents and roots rewritten (§11.7).

### 6.4 Owner deletes the list

`deleteList` (`:556-574`), called through `ListDeletion.delete` (`ViewsHomeView.swift:1374-1399`) after the 6 s Undo window of `ListDeleter` (`ViewsComponentsListDeletionUndo.swift:16-88`):

- **Personal list:** deleted locally at once.
- **Shared list, role `"revoked"`:** `forgetList` and delete locally. **No request is made.**
- **Role `"owner"`:**
  1. Remember the old id. `stopSharing(list)`, which re-ids the local copy.
  2. Best effort: `softDeleteList(oldID)`. `PATCH grocery_lists?id=eq.OLD` with `{deleted_at: now}`, then `PATCH list_items?list_id=eq.OLD&deleted_at=is.null` with the same body, both with `Prefer: return=minimal` (`ServicesSupabaseManager.swift:714-720`). Errors are ignored.
  3. Delete the local copy.
- **Editor or viewer:** `leaveList`.
- **On failure** (for example offline), the list stays and reappears with the message "“Name” is still on this device. …". Undo messages: "Deleted “X”", "Deleted “X” and stopped sharing", "Left “X”", and "Deleted “X”" for a revoked copy (`ListDeleter.message`, `ViewsComponentsListDeletionUndo.swift:83-87`).
- **Permanent lists can't be deleted.** Only one Undo is pending at a time; a new delete commits the previous one. Going to the background commits.

**Trips (M5):** deleting a trip deletes the tree after the root's soft delete (the server deletes the stops and their plans); deleting one stop queues one stop tombstone (§11.6, API_CONTRACT §5.18).

### 6.5 Revoked access and handleRevocation

Triggers:

- The list row is invisible during reconcile and we are not the owner.
- `grocery_lists.deleted_at` is set and we are not the owner.
- Our own membership row is missing in `refreshMembers`.

`handleRevocation` (`ServicesSharedListSyncEngine.swift:1033-1039`):

- `forgetList`, then `shareRole = "revoked"`, `isArchived = true`.
- **Items are kept** as an archived, read-only copy under the original account scope.
- `isSharedViewer` returns true for both `viewer` and `revoked` (`ModelsList.swift:318-320`), so nothing is ever pushed from this copy.
- Revoked lists are excluded from `sharedListIDs` and never open a channel.

**Rejoin:** if `fetchMyShares` later returns this list again, or the user accepts a new invite, `activateSharedCopy` un-archives the copy, adopts the server metadata, and forces a full pull.

**Trips (M5):** revocation and role changes reach every list of the tree; the root is archived and stops stay filed (§11.7).

### 6.6 Role demotion

Covered in §2.11: a downgrade to viewer drops every unsent edit and queued delete for that list and re-pulls everything.

---

## 7. Dedup, server bounds and errors

### 7.1 SharedCopyDeduplicator (CloudKit duplicates)

`ServicesSharedListSyncEngine.swift:1789-1869`.

On iOS, CloudKit mirrors every row while each of the user's devices also inserts shared rows under the same Supabase id, so a list or item can exist twice locally. **Android has no CloudKit.** If the Android local DB enforces a unique `(scope, id)` key, it doesn't need this pass. Port it only if Android ever adds a second replication layer, such as a backup restore that merges.

For reference, the rules (`SharedCopyDeduplicatorTests`, `AttributionDedupTests`):

- **Scope:** only shared lists of the current account scope. Personal lists and other accounts' copies are left alone.
- **Survivor choice** must be identical on every device. Earliest wins by:
  - Lists: `(createdAt ms floor, updatedAt ms floor, name)`.
  - Items: `(createdAt ms floor, name, sortOrder)`.
  - Milliseconds are floored because CloudKit keeps millisecond precision. NaN dates sort first.
- The survivor takes the state the engine was maintaining: metadata, role, owner and archive flags for lists; synced fields for items.
- Duplicate lists hand their items and recipes to the survivor. `isPinned` is ORed.
- Duplicate items with the same id inside a list are deleted.
- Deleted duplicates are unindexed, so **no server tombstone** is ever queued for them.
- Every list touched gets a 1 h forced-full-pull window, which re-inserts anything lost when two devices each deleted the other's copy.
- Separately, the UI renders each id only once (`ListViewSafety.uniqueByID`, `UtilitiesListViewSafety.swift:27-30`).

### 7.2 ServerBounds (exact numbers)

Source: `ServicesSharedListItemMerge.swift:16-184`; Android `core/common/…/ServerBounds.kt` (the M4 rows at `:83-176`, checked by code point with no regex, pinned on ART by `ServerBoundsTest`). Server CHECKs: `supabase/migrations/20260927100200_bound_shared_text_and_activity_names.sql`.

| Bound | Value | Applied to |
|---|---|---|
| `nameLength` | **1000** Unicode scalars | `list_items.name`, `grocery_lists.name`, `list_activity.item_name` |
| `notesLength` | **10 000** | `list_items.notes` |
| `displayNameLength` | **200** | `assignee_name`, `event_place`, `added_by`, `list_activity.user_name` and `target_name`, `list_shares.display_name`, profile `display_name` |
| `maxAmount` | **99 999 999.99** (numeric(10,2)) | `price`, `budget`. Clamp to `[0, max]`; non-finite → null |
| quantity | `[0, 100 000]`, non-finite → **1** | `quantity` |
| `latestEpochSecond` | **253 402 300 799** (9999-12-31T23:59:59Z) | `checked_at`, `due_at`, `event_at`, `event_end_at`. Range `[0, latest]`; non-finite → nil |
| `addressLength` / `mapsIDLength` / `timeZoneIDLength` | **500** / **200** / **64** | `place_address`, `place_maps_id`, `place_tz` (`:86-96`) |
| `maxEventSpanSeconds` | **366 × 86 400** | `event_end_at` (`eventEnd`/`eventEndSeconds`, `:161-174`): nil without a start, before it, or later than this after it; compared in whole seconds |
| `coordinate` | 6 decimals: `sign × floor(abs(v) × 1e6 + 0.5) / 1e6`, −0 → 0 (`:98-104`) | `place_lat`, `place_lng`. `51.50735095` → `51.507351`; `-0.0000004` → `0`; `89.99999995` → `90` |
| `place` | field by field (`:106-123`) | name: trimmed, cut to 200, **trimmed again** (idempotent), empty → no place; address: lines split at `\n`/`\r`, trimmed, empty dropped, joined with `", "`, cut to 500, trimmed, empty → nil; lat/lng finite and in range (checked before rounding: `90.0000001` → no place), then `coordinate`; Maps ID 1–200 scalars U+0021…U+007E, zone by the `place_tz` pattern checked by character: otherwise **dropped**, never cut |
| `bookingRefLength` / `bookingRef` (M5) | **200** (`ServicesSharedListItemMerge.swift:179-211`) | `booking_ref`: every run of Unicode White_Space (line breaks included) → one U+0020; other C0 (U+0000-U+001F) and C1 (U+007F-U+009F) controls removed, without breaking a run; leading/trailing spaces trimmed; cut to 200 at a grapheme, then a trailing space trimmed; empty → nil. Idempotent. `"  AB C\n123\u{7}  "` → `"AB C 123"` |
| `maxMinor` / `cost` (M5) | **0…1 000 000 000** + 3 ASCII letters (`:213-224`) | `cost_minor` + `currency`: nil unless both set and in range; the code uppercased (ASCII only); never cut. `cost(1250,"gbp")` → `(1250,"GBP")`; `"GB"`, −1, a missing half → nil |
| `maxDurationMinutes` / `duration` (M5) | **1…10 080** (`:226-230`) | `duration_minutes`, else nil |
| `dayDate` (M5) | `yyyy-MM-dd`, ASCII digits, a real Gregorian date, 1970…9999 (`:232-251`) | `day_date`, else nil (Ideas). `2026-02-29` → nil, `2028-02-29` kept, Arabic-Indic digits → nil |
| `maxPlanSpanSeconds` / `planTimes` (M5) | **604 800** (`:253-259`) | `start_at`, `end_at`, `duration_minutes` in whole seconds: end nil unless start set and `start ≤ end ≤ start + 604800`; duration through `duration`, then nil when the end is kept. `(100,50,30)` → `(100,nil,30)`; `(100,200,30)` → `(100,200,nil)`; `(nil,200,30)` → `(nil,nil,30)` |
| `layout` / `travelMode` (M5) | 1-32 / 1-16 ASCII lowercase letters (`:261-276`) | `grocery_lists.layout`, `list_items.travel_mode_to_next`, else nil |
| `sortOrderInParent` (M5) | clamped to ±1 000 000 | `sort_order_in_parent` |
| set_display_name | **1–60** scalars after trimming | `rpc/set_display_name`. The error text is "Your name must be 1 to 60 characters long." (`ServicesSupabaseManager.swift:1228-1254`) |

**Text cutting** (`ServerBounds.text`):

- Count **Unicode scalars**, which is what Postgres `char_length` counts.
- Cut at a **grapheme-cluster boundary**, so an emoji is never split. `"a"×998 + 👨‍👩‍👧` cut at 1000 gives `"a"×998`.
- In Kotlin: iterate with `BreakIterator.getCharacterInstance()` and sum `codePointCount` per cluster.

**`fitServerBounds`:**

- Items: name, notes, quantity, price, assignee name, link, and `crossedOutBy` cut to 200 (`:188-203`; Android `core/sync/…/ServerBoundsFitting.kt:8-19`).
- Items (M5) also: the place (`ServerBounds.place`), `bookingRef`, the cost pair, the times triple (`planTimes`; a start that isn't a real instant is cleared), `dayDate`, `travelModeToNext`, each written only when it changes (`ServicesSharedListItemMerge.swift:290-324`). Lists (M5) also `layout` and `sortOrderInParent` (`:328-344`).
- Lists: name, budget, event place, the place and the end (`:207-223`; Android `core/sync/…/ServerBoundsFitting.kt:27-41`). The place and the text naming it are fitted as a pair: when `eventPlace` named the raw place, it becomes the bounded place's name, so fitting never makes a place stale. A place that can't be bounded is cleared (all six fields); an end that doesn't count is cleared. On Android the fitting runs where the row is written, as for the other fields (`ServerBoundsOverRoomTest` › a place outside the server's checks is dropped where the row is written).
- It runs on the local model **before** every journal snapshot (`outgoingFields`, `outgoingMetadata`, `ServicesSharedListSyncEngine.swift:1486-1494`), before sharing (`:385-386`), on joining (`activateSharedCopy`, `:1137`) and in the personal backup's snapshot (`SupabaseSyncService.Snapshot`, `ServicesSupabaseService.swift:30-32`). Local and server values therefore match, and a push can never be rejected and retried forever. A personal list keeps its full text until a backup takes it; a view-only copy, which sends nothing, is never cut.
- **Android** (STATUS M8i): `ListRepository` cuts a shared copy's list and items (not view-only) inside the write's transaction, so the row is stored as the engine sends it; `PersonalBackup.syncAll` cuts each backed-up list and its items where they're stored before snapshotting; `shareList` and the engine's sends of stored rows (the 400 ms flush, the first full pull's upload, a queued item without a journal entry) cut a row still out of bounds through `SharedListStore.updateList`/`updateItem`, which read and write in one transaction, so an edit written meanwhile is cut rather than lost.

**JSON:** a body containing NaN or ±∞ fails as an ordinary encoding error rather than crashing (`ServicesSupabaseManager.swift:1280-1286`; `RequestBodyEncodingTests`). kotlinx.serialization rejects these by default; keep `allowSpecialFloatingPointValues = false`.

### 7.3 Error handling

| Case | Behaviour | Ref |
|---|---|---|
| Item push or PATCH fails | Loop stops; entry stays durable; retried on the next trigger | `ServicesOfflineItemJournal.swift:133-139` |
| Item PATCH matches 0 rows | Fall back to the full upsert | `ServicesSharedListSyncEngine.swift:1621-1624` |
| Metadata PATCH matches 0 rows | Thrown as 403 "no longer editable"; entry kept; a demotion via `refreshMembers` or a reset clears it | `ServicesSupabaseManager.swift:1195-1197` |
| Delete matches 0 rows | Resolved through `fetchRemoteItemIsLive` (§6.1) | |
| 409 on owner membership insert | Success (already exists) | `ServicesSupabaseManager.swift:921-923` |
| 400 or 401 on token refresh | Sign out | `ServicesSupabaseManager.swift:631-635` |
| 401 or 403 on REST | Thrown; no automatic retry; the next trigger retries after `validToken` refresh | |
| 403 `"Account unavailable"` | Message "Account deletion is in progress, so this account can't do that. Your personal data remains available." Other errors read `"Supabase error <code>: <message>"` | `ServicesSupabaseManager.swift:477-493`; `Cycle3CollabTests` |
| Join RPC `error: "Account unavailable"` | Same friendly message | `ServicesSharedListSyncEngine.swift:469-472` |
| Pull error (network or paging) | Swallowed; nothing applied; the cursor doesn't move | `ServicesSharedListSyncEngine.swift:1210-1212` |
| Stop sharing fails | `stopSharingFailed`; local state unchanged | `ServicesSharedListSyncEngine.swift:529-537` |
| Pending account deletion | All sync networking suspended | `ServicesSharedListSyncEngine.swift:102-111`, `:171` |
| Model deleted or re-ided while a request is suspended | Check after each await with `SharedListModelLifetime.require(list, id)`; on mismatch the operation is cancelled | `ServicesSharedListSyncEngine.swift:357-362`, `:1717-1722` |
| Tree refusal (HTTP 400, `code` 23514, message `clearlist_tree: …`) | A structure PATCH: the shape is dropped (snaps back), the rest re-sent, a tree pull scheduled. A stop upload: the stop is detached, never retried (§11.6) | `ServicesSupabaseManager.swift:600-617`; `ServicesSharedListSyncEngine.swift:1072-1082`, `:897-906` |

---

## 8. Attribution, activity and push alerts

### 8.1 Attribution

**`last_modified_by`** is stamped only by the server, from the JWT. Clients use it **only** for echo suppression on realtime `list_items` and `grocery_lists` events (`ServicesSharedListSyncEngine.swift:895`, `:907`). `list-notify` also uses it to decide which items "the actor" changed (`20261027120000_android_push_devices.sql:99`, `:122`). **So a client's pushes must have landed before it calls `list-notify`** (§8.3).

> **Interop note for Android.** Realtime echo suppression is by *user*, not by device. An edit the same account makes on the iPhone reaches that account's Android device only through a delta pull: on subscribe, foreground or reconnect. iOS has the same gap between its own devices and fills it with CloudKit. Android MAY schedule a debounced `reconcile(list)` when it receives an own-user event whose fields differ from the local copy. This is safe, because pulls are idempotent.

**`checked_by`** is set when an item is checked:

- In-app: to `myName`, which is the cached display name or **`"Someone"`** if none has loaded (`ViewsListDetailView.swift:1394`, `ViewsShoppingModeView.swift:332`).
- From widgets and companions: to `myDisplayNameIfLoaded`, which may be nil (`ClearlistTests/Cycle1CompanionTests.swift:59`).
- Unchecking clears `checked_by` and `checked_at` (`ModelsListItem.swift:138-148`).
- Personal lists never record `checked_by`.

**`crossed_out_by`** is set when an item is crossed out (`toggleCrossedOut(in:myName:)`, `ModelsListItem.swift:131-133`; Android `ListItem.toggledCrossedOut`, `core/model/…/ListItem.kt:103-112`, signed with `engine.myName` by `ListRepository.toggleCrossedOut`):

- On a shared list: to `myName` (the cached display name, or **`"Someone"`**), exactly as an in-app tick signs `checked_by`. The server doesn't stamp it.
- Personal lists never record it; their backups send `crossed_out_at` with a null `crossed_out_by`.
- Restoring clears both. Checking (or unchecking) clears both, on every path: in-app, shopping mode, companions and the recurring reset.
- The row's second line reads "Crossed out by <name>" for a trimmed, non-empty name, else the usual line (`ItemAttribution.crossedOutText`, `ServicesSharedListItemMerge.swift:371-374`; Android `core/sync/…/ItemAttribution.kt:54-59`).

**`added_by`** (`ItemAttribution`, `ServicesSharedListItemMerge.swift:266-310`):

- **First push only:** if the local `addedBy` is nil and a real display name is loaded (trimmed, non-empty, cut to 200), set it and send it.
- Never send the "Someone" placeholder. Never re-attribute an existing value.
- Personal backups never stamp `added_by`.
- The server overwrites it on insert with the profile name and freezes it.

**Receiving a remote row:**

- A remote `added_by` fills only a **missing** local value.
- For a **newly inserted local copy**, `createdAt = server created_at floored to the second + this device's own sub-second fraction`. Every member then reads the same "Added …" time, and a user's devices still order their copies differently, so dedup never ties.
- Updates never move `createdAt`.
- An unparsable `created_at` keeps the local time.

**Row subtitle:** "Added <relative> by <name>" only on shared lists with a non-blank name. Otherwise "Added <relative>".

### 8.2 Activity log writes

`POST /rest/v1/list_activity` with `Prefer: return=minimal` (`ServicesSupabaseManager.swift:1055-1068`):

- Body: `{list_id, user_id, user_name: bound200(displayName ?? "Someone"), action, item_name?: bound1000, item_emoji?, target_name?: bound200}`.
- Best effort: errors are ignored and the write is never retried.

| Action | When | Ref |
|---|---|---|
| `added` | `itemAdded` | `ServicesSharedListSyncEngine.swift:628` |
| `checked` / `unchecked` | `itemToggled` | `:635-638` |
| `claimed` | `itemAssigned` and the assignee is me (user id, case-insensitive) | `:645-651` |
| `assigned` (+ `target_name`) | `itemAssigned` to someone else | |
| `unassigned` | `itemAssigned` with no assignee | |
| `deleted` | `itemWillBeDeleted` (editors only), before the tombstone is sent | `:687` |
| `left` | `leaveSharedList`, before the membership DELETE | `ServicesSupabaseManager.swift:1038` |
| `joined` | written by the server's `accept_invite` | migration |

Bulk assignment (`itemsAssigned`) writes no feed entries. Crossing out and restoring write none either (decision D8): the row's "Crossed out by" line is the record.

### 8.3 Push-notification batching (`list-notify`)

**Device registration** (`ServicesSupabaseManager.swift:761-769`):

- `rpc/clearlist_register_push_device` with `{p_token, p_environment: "production"|"sandbox"}`.
- **Android adds `p_platform: "fcm"`.** FCM tokens are kept exactly as given and must match `[A-Za-z0-9_:-]{32,1024}`. APNs tokens are lowercase hex (`20261027120000_android_push_devices.sql:20-48`).
- Sign-out: `rpc/clearlist_unregister_push_device {p_token}`. Before it, report everything still waiting, with a 5 s cap (`ServicesListAlerts.swift:160-173`).
- Preferences: `rpc/clearlist_notification_prefs` and `rpc/clearlist_set_notification_prefs {p_items_given, p_items_collected}`, shape `{itemsGiven, itemsCollected}`.
- Mute: `rpc/clearlist_set_list_muted {p_list (lowercase), p_muted}`.

**What triggers a batch** (`noteAlerts`, `ServicesSharedListSyncEngine.swift:709-722`). It is evaluated in every `pushItem`, against `baseline = sentFields ?? serverFields`, and skipped on viewer copies:

- **collected:** `baseline != nil && fields.isChecked && !baseline.isChecked`. `listIsDone = list.allCollected`: every item is checked or crossed out (`ServicesSharedListSyncEngine.swift:713`; `ModelsList.swift:303-305`; Android `SharedListSyncEngine.noteAlerts`, `core/data/…/SharedListSyncEngine.kt:508-509`, and `ListStats.allCollected`, `core/features-logic/…/ListDetail.kt:192`), as the server's `all_done`. A cross-out never starts a batch.
- **given:** `fields.assigneeID != nil && fields.assigneeID != baseline?.assigneeID && fields.assigneeID != me`. This fires on an insert too.
- **noted:** `baseline != nil && fields.notes != baseline.notes && fields.assigneeID != nil && fields.assigneeID != me` and the notes aren't blank once trimmed of Swift's `.whitespacesAndNewlines` (Android `SwiftText.trimmed`: NEL is blank, the separators U+001C–U+001F aren't, unlike Kotlin's `isBlank`). Only an account's id counts: an item given to someone without the app (a household name) tells nobody.

**Batching** (`ServicesListAlerts.swift:33-41`, `:178-199`, `:245-284`):

- Timers are per `(kind, list)` and **restart** on every new event (debounce).
- `collected`: **90 s**, or **5 s** when the list is complete.
- `given` and `noted`: **20 s**, with the item ids accumulated per list.
- Pending batches are persisted per account scope. A different signed-in scope discards them. A signed-out user collects nothing.

**Report** (`:255-284`):

1. If `hasUnsentItems(list)` is true, meaning any queued upsert for that list exists (`ServicesSharedListSyncEngine.swift:725-727`), reschedule in **10 s**. The server counts items by `last_modified_by`, so edits must have landed first.
2. Then `POST <supabase>/functions/v1/list-notify` with `Bearer` auth, a 20 s timeout, and body `{"listId": "<lowercase>", "kind": "collected"|"given"|"noted"|"shopping", "itemIds"?: ["<lowercase>", …]}`. `itemIds` is omitted when empty, which is always the case for collected and shopping (`ServicesSupabaseManager.swift:805-809`).

**Outcome** (`ServicesListAlerts.swift:86-96`):

| Reply | Outcome | Action |
|---|---|---|
| 2xx | `done` | Remove the sent items or the collected flag |
| 429 | `retry(after: clamp(retryAfter ?? 60, 1…600) + 1)` | Reschedule |
| 400, 401, 403, 404, 503 | `drop` | Remove |
| other statuses, network error | `keep` | Retry on the next launch or background |

Cancellation leaves the batch untouched.

**Self-cancelling timer (iOS, suspected bug).** `report` starts with `timers[key]?.cancel()` (`ServicesListAlerts.swift:256`). When a timer fires, that handle is the task running the report, so the report cancels itself before it calls `notifyList`. `URLSession` then most likely fails with `URLError.cancelled`. That is not a `CancellationError`, so the outcome is `keep`, and the batch goes out only at the next `reportNow` (leaving the foreground or relaunching). Android removes the fired timer from the map before reporting, so the debounce times above hold. This has not been confirmed on a device. If it is confirmed, the iOS fix is the same one-line change.

**`reportNow`** runs on launch and on leaving the foreground, and reports everything that is waiting.

**`shopping`:** sent at once when the user taps "Tell everyone you're shopping". `done` or `retry` counts as told (`ServicesListAlerts.swift:202-210`; `ViewsShoppingModeView.swift:130-146`). It is not batched.

The server answers 403 when the caller isn't a member who can edit, 429 with `{retryAfter}`, 503 when push isn't configured, and `{sent:0}` when there is nothing to send (`supabase/functions/list-notify/handler.ts:159-173`).

---

## 9. Test invariants to port 1:1

Each row gives the test name (`ClearlistTests/<file>:<line>`) and the rule it pins. Where a test drives a UI or iOS-only component, port the **rule** to the equivalent Android unit.

### 9.1 OfflineItemJournalTests.swift

| Test | Rule |
|---|---|
| `queuedEditSurvivesRestartAndMergesUnrelatedRemoteChange` (:7) | The journal round-trips through JSON. After a remote rename merges into a pending quantity edit, the result has both, `baseline == remote`, the next PATCH holds only `quantity`, and acknowledging the same revision empties the entries. |
| `olderRequestCannotAcknowledgeANewerEdit` (:28) | Acknowledging an older revision keeps the newer entry's fields. |
| `pendingInsertWithoutBaselineKeepsItsLocalFields` (:40) | `merge` on an entry with no baseline returns the local fields (local quantity 3 beats remote 1). |
| `acknowledgedBaselineSurvivesRestartBeforeANewOfflineEdit` (:51) | After an ack and a restart, a new `record(baseline: nil)` uses the acknowledged state as its baseline, so the merge keeps the remote rename plus the local quantity, and the PATCH holds only `quantity`. |
| `legacyJournalWithoutAcknowledgedKeyStillDecodes` (:73) | `{"entries":{}}` decodes with empty `acknowledged`. |
| `upgradeSeedsOnlyRowsWithoutPendingEditsBeforeOfflineChanges` (:79) | `seedMissingBaseline` returns false and seeds nothing when a legacy pending edit exists. Otherwise it seeds, and later edits merge against the seed. |
| `deletingAPendingEditPersistsATombstoneInsteadOfRestoringTheItem` (:99) | After `recordDeletion`, a late `acknowledge` of the old insert neither restores the entry nor sets `acknowledged`. The tombstone persists through JSON until `acknowledgeDeletion`. |
| `serialSenderSendsAReversalAfterTheSuspendedRequestCompletes` (:117) | One request per item. An edit queued while a request is suspended (baseline = `sentFields`) doesn't start a second request. When the first finishes, the reversal is sent (requests `[2, 1]`), the server ends at 1, and the journal is empty with `acknowledged.quantity == 1`. |
| `deletionWaitsForAnInFlightInsertBeforeRemovingItsTombstone` (:156) | `waitUntilIdle` blocks the delete until the insert completes. The operation order is `["insert", "delete"]` and the server finally has no item. |

### 9.2 ListMetadataJournalTests.swift

| Test | Rule |
|---|---|
| `offlineRenameSurvivesRestartWithoutOverwritingRemoteBudget` (:7) | An offline rename survives restart. A remote budget change merges in. The pending PATCH holds only `name`. Acknowledging clears it. |
| `clearingBudgetWritesExplicitNull` (:27) | Clearing the budget gives the patch `{budget: null}` and nothing else. |
| `acknowledgementOfOlderRequestRetainsAReversal` (:37) | rename → revert while the rename is in flight → acknowledging the rename leaves a pending entry whose patch is `name = original`. Acknowledging that clears it. |
| `unchangedRemotePullDoesNotCreateAnOutboundEcho` (:53) | `record(fields)` equal to acknowledged with nothing pending leaves nothing pending. |

**PlaceTests.swift** (holiday plan M4, list fields). Android ports these under the same names (`core/common` `ServerBoundsTest`, `core/sync` `PlaceSyncTest`/`ListMetadataJournalTest`, `core/features-logic` `EventDetailsTest`; `TEST_PORT_MAP.md`):

| Test | Rule |
|---|---|
| `placeBoundsKeepValidPlacesAndDropOthers` | The coordinate vectors; out-of-range or non-finite coordinates and an empty name give no place; the name trimmed, cut at 200 and trimmed again; the address on one line; an invalid Maps ID or zone dropped, the place kept; `place(place(p)) == place(p)`. |
| `aStructuredPlaceCountsOnlyWhileTheTextNamesIt` | `effectivePlace` needs `eventPlace` equal to the name scalar by scalar (a canonically equal NFD text doesn't count); an unbounded raw place never counts; `fitServerBounds` keeps the pair a pair, clears a place it can't bound, and clearing a place nils all six fields. |
| `eventEndDropsWithoutAStartOrBeforeIt` | `eventEnd` nil without either date or before the start (whole seconds); `effectiveEventEnd`; fitting drops an end the start moved past. |
| `endsMoreThan366DaysAfterTheStartAreDropped` | Exactly 366 days is kept, one second more is dropped, locally, in the fields, in full rows and from a remote row. |
| `infiniteTimestampsReadAsAbsent` | `"infinity"`, `"-infinity"` (any case, optional sign) parse as nil; a remote row with them has no start or end, and applying it clears them. |
| `placeAndDatesSyncAsGroupsOnlyOnceSet` | Never set: no `event_end_at` or `place_*` in full rows or first pushes; a start move or text edit alone sends that column alone; an end sends `event_at` + `event_end_at`; a place sends `event_place` + all six (nulls for missing optionals); clearing sends nulls; a rename touches neither group. |
| `placeGroupMergesAsAWhole` | A local text edit beats a remote place pick as a group (the place goes); a local end keeps the local start against a remote start move; untouched groups take the server's; the journal's pending patch sends the whole group. |
| `remoteListsCarryPlacesAndOlderServersSendNone` | All seven columns decode and apply (`effectivePlace` with its zone, `effectiveEventEnd`); missing keys, explicit nulls, a half place, an end before or without a start give none. |
| `remotePlacesAreBoundedSoTheyDontEcho` | An 8-decimal place and a bad Maps ID from another writer are bounded on receive; applying them and fitting leaves nothing pending. |
| `journalEntriesWithoutPlacesStillDecode` | A pre-M4 journal decodes with nil end and place and sends only its own columns; the new fields round-trip. |

### 9.3 Cycle1SyncEngineTests.swift

| Suite / Test | Rule |
|---|---|
| ServerBoundsClamp `nonFiniteOrOutOfRangeQuantitiesAreClampedBeforeReachingTheItem` (:30) | Remote quantity: NaN or ±∞ → 1; −3 → 0; 250 000 → 100 000; 2.5 and 0 unchanged. Applied to the item. |
| `pricesMustBeFiniteAndNonNegative` (:42) | Remote price: NaN or ∞ → nil; −4 → 0; 3.49 unchanged; nil → nil. |
| `decodedRowsOutsideTheAppsRangeAreClamped` (:52) | A decoded row with quantity 999999.99 gives 100 000. Price −2.5 gives 0. Null emoji is accepted. |
| `remoteBudgetIsClampedWhenMergedIntoTheList` (:64) | Budget: ∞ or NaN → nil, −20 → 0. `receive` with no baseline applies nil and leaves nothing pending. |
| RequestBodyEncoding `nonFiniteNumbersFailAsAnEncodingErrorInsteadOfRaising` (:83) | NaN or ±∞ anywhere in a body throws an encoding error. |
| `validBodiesRoundTrip` (:89) | Doubles, JSON null and booleans survive encoding. |
| ListSubscriberCounts `channelClosesOnlyWhenTheLastPresenterLeaves` (:100) | add, add, remove → false; remove → true; add, remove → true. |
| `releasingAChannelNoPresenterCountedClosesIt` (:113) | Removing an uncounted list returns true. |
| `forgettingAListDropsOnlyThatListsPresenters` (:121) | `forget(A)`: remove A → true; remove B → false, then true. |
| CoalescingRunner `overlappingTriggersShareOnePassPlusOneTrailingPass` (:147) | Three overlapping runs give exactly 2 passes. A later run gives a 3rd. |
| `cancelDetachesTheInFlightPassWithoutBlockingTheNextOne` (:171) | After `cancel()`, a new run executes immediately. The stale pass's waiters don't trigger extra passes. |
| SharedListDeletePass `deletingTheWholeListDeliversItsItemsWithTheListAlreadyGone` (:223) | When a whole list is deleted, the save notification lists every item as deleted and the parent list can't be fetched. The engine relies on this to skip tombstones. |
| `deletingOneItemLeavesItsListFetchableSoTheTombstoneIsSent` (:242) | A single item delete leaves the list fetchable, so a tombstone is sent. |
| SharedCopyDeduplicator `duplicateListsMergeIntoTheEarliestWithItemsReparentedAndDeduped` (:302) | The earliest list survives whatever the insertion order. Items are reparented and deduplicated (the earliest item survives). Pinned is ORed. `touchedListIDs` is set. |
| `removedDuplicatesAreNeverTombstoneCandidates` (:326) | The deleted rows equal those reported; none remain in the delete index; there is no cascade. |
| `survivorTakesTheStateTheEngineWasMaintaining` (:353) | The survivor takes the maintained copy's metadata, role, archive flag and item fields. |
| `personalListsAndOtherAccountsCopiesAreLeftAlone` (:382) | Only shared copies in the current scope are deduplicated. |
| `survivorOrderIgnoresSubMillisecondDifferencesAndBreaksTiesByContent` (:400) | Within the same millisecond the name decides. An earlier second wins. |
| SharedPullCursor `aForcedListPullsInFullUntilTheWindowEndsWithoutLosingItsCursor` (:414) | Key `clearlist.sharedSync.<scope>.<LISTID>`. Inside the window `pullStart == nil`; other lists are unaffected; `lastSync` is kept. After the window, `pullStart == lastSync` and the window is cleared. `forget` clears both. |
| JournalNumberSanitising `nonFiniteLocalValuesCannotStopTheJournalPersisting` (:447) | A local NaN quantity becomes 1 and ∞ price becomes nil. Fields equal themselves. Journals encode. A −∞ budget becomes nil. |

### 9.4 Round2SyncTests.swift

| Test | Rule |
|---|---|
| `nonFiniteAndHugeDatesConvertWithoutTrapping` (:19) | `epochSeconds`: NaN or ±∞ → nil; 1e300 → 253402300799; −1e300 or distantPast → 0; floors fractions. `date(epochSeconds:)` clamps both ends. |
| `everySyncPathSurvivesAnAbsurdCheckedAt` (:34) | For an absurd `checkedAt`, the full body, PATCH and row encode; applying gives a finite date; the round trip is stable. |
| `aRemoteCheckedAtOutsideTheRangeIsClamped` (:54) | Remote `1900-01-01` gives `checkedAt == 0`. |
| StaleSharedMetadata `aStaleCopyRecordedWithoutBaselineLosesToTheServer` (:75) | Record with no baseline, then `receive(server)` gives the server copy with nothing pending. `merging(baseline: nil)` returns the server copy. |
| `adoptingTheServersCopyLeavesTheActivationSaveNothingToSend` (:87) | After `adopt`, the activation autosave records nothing. A later rename's PATCH is `["name"]` only. |
| `adoptionDiscardsAStaleUnsentEdit` (:101) | `adopt` drops a pending edit. A later identical `receive` leaves nothing pending. |
| `aSeededBaselineSendsOnlyRealEditsAndTakesTheServerForTheRest` (:113) | A seed doesn't replace an existing baseline. Edit emoji → PATCH `["emoji"]`. `receive(server)` takes the server's name, colour and budget and keeps the local emoji pending. |
| `aSeedNeverOverridesAPendingEdit` (:134) | A pending entry blocks seeding. |
| PagedPull `everyRowArrivesOnceAcrossPagesEvenWhenTimestampsTie` (:175) | 1203 rows with hundreds of tied µs timestamps and a server cap of 1000: every row arrives exactly once, in order, in 3 requests; page size < 1000. |
| `anExactMultipleEndsWithOneEmptyPage` (:196) | 1000 rows at page size 500 take 3 requests. |
| `aServerIgnoringTheCursorFailsInsteadOfLoopingOrApplyingAPartialPull` (:204) | A repeated page throws after 2 calls. |
| `theKeysetFilterKeepsMicrosecondsAndIsQuerySafe` (:216) | The exact filter string (see §2.10), with the id lowercased and no raw `+ " & ,`. `queryValue("ab+c&limit=1") == "ab%2Bc%26limit%3D1"`. |
| RefreshRetry `aLostResponseIsRetriedOnceImmediately` (:232) | A network loss gives 1 retry. |
| `refusalsAndCancellationAreNotRetried` (:243) | An HTTP 400 or a cancellation is not retried. |
| `aSecondNetworkFailureKeepsTheSessionForLater` (:256) | Two attempts, then the error is thrown and the session is kept. |
| DisplayNameValidation `namesOutsideTheServersLimitGetAPlainExplanation` (:272) | Trimmed 1–60 scalars. A 13-emoji family string fails. The exact error text is pinned. |
| CollaborationListIdentity `aCreatedInviteAlreadyFetchedIsNotListedTwice` (:297) | The invite list is deduplicated by id (share sheet). |

### 9.5 Cycle2SyncTests.swift

| Test | Rule |
|---|---|
| ServerBounds `textIsCutByServerCharactersWithoutSplittingAnEmoji` (:16) | Counts scalars and cuts at a grapheme boundary (examples in §7.2). |
| `modelsAreBroughtWithinTheServersColumns` (:27) | Item name → 1000, notes → 10 000, price 1e12 → max, NaN quantity → 1. List name → 1000, budget −5 → 0. Values already in range are unchanged. |
| SupabaseRows `listRowCoversBothFormerShapesAndKeepsPinAndArchivePersonal` (:51) | Personal row keys exactly `id, name, emoji, list_type, accent_color_hex, is_permanent, budget, is_pinned, is_archived, user_id`. Budget nil is sent as null. No `updated_at`. A member's (editor's) row has no pin, archive or `user_id`. |
| `itemRowsHaveIdenticalKeysSoABulkUpsertKeepsEveryColumn` (:69) | Bare and full item rows have the same keys. The required key set is pinned. No `updated_at` or `deleted_at`. Nulls are explicit. |
| PersonalBackup ×4 (:123, :138, :153, :169) | Personal-backup request economy: fingerprints, one bulk request per table, offline stops after 1 request, per-list fallback on a rejected batch. Port only if Android implements the personal backup. |
| CoalescedWrite `aPullsWorthOfRequestsIsOneWrite` (:192) | 200 `request()` calls give 0 writes until the next loop turn, then 1. |
| `anImmediateWriteAbsorbsThePendingRequest` (:201) | `request` + `now` gives 1 write with no extra write later. |

### 9.6 SyncMergeAndMoneyTests.swift

| Test | Rule |
|---|---|
| `withoutABaseTheRemoteVersionWins` (:22) | `merging(since: nil)` returns the remote copy. |
| `localEditsSurviveAnUnrelatedRemoteChange` (:28) | Remote rename + local quantity → both kept. |
| `checkedStateTravelsWithWhoAndWhen` (:38) | Local check, who and when are kept as a group; the remote notes are kept. |
| `patchContainsOnlyChangedColumns` (:55) | Only `quantity` and `price`. |
| `clearingAFieldSendsNull` (:65) | Clearing notes sends `null`. |
| `checkingSendsAllThreeCheckColumns` (:71) | `is_checked`, `checked_by`, `checked_at` (a string). |
| `subSecondTimestampDifferencesAreNotEdits` (:80) | A 0.4 s difference compares equal and gives an empty patch. |
| `applyWritesMergedValuesToTheItem` (:88) | `apply` makes `SyncedItemFields(item) == target`. |
| PendingItemDelete `recordAndClear` (:117) | The crash-safe pending item-delete marker. |
| SaveObserver `mixedEntityInsertsAndUpdatesRouteItemsAndListsWithoutForcedCasts` (:137) | Items and lists are routed separately; other entities are ignored. |
| `anotherContextsSaveCannotScheduleTheConfiguredContextsModels` (:172) | Only saves from the engine's own context are observed, including forged notifications. |
| `stoppingOrReleasingObserverEndsActualSaveDelivery` (:203) | `stop` is idempotent; releasing the observer unsubscribes it. |
| `deletedIdentifiersRemainAvailableWithoutResolvingDeletedModels` (:243) | Deleted ids are reported without being resolved; an id that is both updated and deleted counts as deleted only. |
| ModelLifetime `requestResumptionRejectsADeletedRetainedList` (:289) | After an await, a deleted list fails with cancellation. |
| `requestResumptionRejectsARepurposedPersonalCopyButAllowsLiveEdits` (:310) | A rename is fine; a re-id (after unsharing) cancels. |

### 9.7 FeatureAttributionTests.swift

| Test | Rule |
|---|---|
| `anInsertIsAttributedToTheAdderOnce` (:36) | `added_by` is the trimmed name. A retry under another name doesn't change it. |
| `anExistingAttributionIsNeverReplaced` (:47) | An existing `addedBy` is kept. |
| `withoutARealNameNothingIsStoredNotEvenThePlaceholder` (:55) | nil, empty or whitespace → `added_by: null`. Never "Someone". |
| `longNamesAreBoundedToTheServerLimit` (:71) | Cut to 200. |
| `personalBackupsNeverStampAndRowsKeepOneShape` (:77) | Backup rows don't stamp `added_by` and all have the same keys. |
| `rowsDecodeWithAndWithoutTheAttributionColumns` (:100) | `added_by` and `created_at` are optional. |
| `aRemoteInsertTakesTheNameAndTheServersCreationTime` (:114) | `createdAt` = server second + local fraction. |
| `anUnparsableOrMissingCreationTimeKeepsTheLocalOne` (:126) | Missing or invalid `created_at` keeps the local value. |
| `updatesOnlyFillAMissingNameAndNeverMoveTheCreationTime` (:136) | A blank name is ignored. The first real name is kept. `createdAt` is unchanged on updates. |
| `theServersExactTimeAloneWouldTieTwoDevicesCopies` (:163) | Identical timestamps tie, which is why the local fraction is added. |
| `everyDeviceKeepsTheSameCopyOfARemoteInsert` (:171) | Every device keeps the same survivor (the earliest fraction). |
| `theAddersOwnCopyStillWinsOverARemoteCopy` (:199) | A local creation before the server stamp wins. |
| `sharedListsNameWhoAddedTheItem` / `sharedItemsWithoutANameShowOnlyTheTime` / `personalListsNeverShowAName` (:213, :217, :222) | Subtitle wording. |
| `onlyASignedInUserWithoutANameIsAskedAndOnlyOnce` (:231) | Display-name prompt gate. |

### 9.8 CollaborationExtrasTests.swift and ListAssignmentsTests.swift

| Test | Rule |
|---|---|
| `dueDatesSyncAsAWholeSecondAndOnlyOnceSet` (CollaborationExtrasTests:31) | `due_at` is absent from the full body when unset; whole seconds; patch `null` on clear; a remote rename keeps the local due date. |
| `eventDetailsSyncWithTheListAndStayOutOfFirstPushesUntilSet` (:51) | `event_at` and `event_place` are absent from a first push when unset; included when set; `null` on clear. |
| `remoteRowsCarryDueDatesEventsAndMutes` (:68) | Decodes `due_at`, `event_at`, `event_place`, `alerts_muted`; older servers send nil. |
| `noteBatchesRemoveOnlyWhatWasSent` (:184) | `Pending.remove` subtracts only the items that were sent. |
| `assigningWritesNameAndAccountAndIdentityIgnoresCase` (ListAssignmentsTests:96) | The name is trimmed; the user id is lowercased; the key is `u:<id>` or else `n:<lowercased name>`. |
| `assigneeSyncsAsOneFieldAndOnlyWhenSet` (:203) | Assignee columns are absent when unset; both are patched together; both are null on clear; a remote rename and a local assign both survive. |
| `remoteRowsReadTheAssigneeAndOlderServersSendNone` (:232) | `assignee_id` is lowercased on read; it is optional. |

### 9.9 ListAlertsTests.swift

| Test | Rule |
|---|---|
| `repliesDecideWhetherABatchIsDoneRetriedDroppedOrKept` (:22) | The outcome table in §8.3, with exact retry values 43, 61, 2 and 601. |
| `deviceTokensAreLowercaseHex` (:36) | APNs hex (Android: FCM tokens kept verbatim). |
| `waitingBatchesSurviveARelaunch` (:41) | Pending batches persist; corrupt or missing data means nothing is waiting. |
| `signedOutDevicesCollectNothing` (:59) | No batching without a session. |
| `prefsDecodeTheServersShape` (:66) | `{itemsGiven, itemsCollected}`; default both true. |

### 9.10 TimestampParsingTests.swift

| Test | Rule |
|---|---|
| `parsesPostgresMicrosecondOffsetForm` (:17) | `.123456+00:00` |
| `parsesSecondsOnlyOffsetForm` (:23) | `+00:00` |
| `parsesZuluForms` (:27) | `Z` and `.123Z` |
| `parsesNonUTCOffset` (:32) | `11:00+01:00` equals `10:00+00:00`. |
| `rejectsGarbageAndNil` (:39) | nil, empty, `"not a date"` and `2026-13-45T99:99:99Z` all give nil. |
| `emittedStringsAreQuerySafeAndRoundTrip` (:46) | Emitted strings have no `+`, end with `Z`, and round-trip whole seconds. |
| `microsecondOrderingIsPreservedAcrossParses` (:59) | `.1` < `.9` |

### 9.11 Cycle1RealtimeTests.swift (RealtimeJoinRefTests)

| Test | Rule |
|---|---|
| `framesTaggedWithASupersededJoinAreStale` (:7) | A non-matching `join_ref` is dropped. |
| `v1LifecycleEventsWithoutJoinRefAreMatchedByRef` (:13) | Without `join_ref`, `phx_close`/`phx_error` must match `ref`; a nil `ref` is kept. |
| `v1DataFramesAndOtherRepliesAreKept` (:20) | Data frames and other replies without `join_ref` are kept. |
| `backoffDoublesThenCapsAtThirtySeconds` (:26) | `[1, 2, 4, 8, 16, 30, 30]`; attempt 5000 gives 30. |

### 9.12 AccountLifecycleTests.swift

| Test | Rule |
|---|---|
| `suspendedAccountAResponseCannotReconcileIntoAccountB` (:22) | A response arriving after an account switch is discarded with cancellation. |
| `staleBatchCannotSendItsNextRequestWithANewAccountsCredentials` (:40) | An operation under an old lease can't send requests. |
| `signingOutAndBackIntoSameAccountRejectsOldRefresh` (:58) | A new generation for the same scope invalidates old requests. |
| `sameRemoteIDsRemainSeparateAcrossSavedAccountCopies` (:73) | Per-scope copies of the same id coexist; visibility and backup-eligibility rules. |
| `deletionRetryRestoresExactProofAndBearerWithoutCurrentSession` (:101), `inboxReceiptSharesTransactionAndSurvivesReload` (:116), `deletionCleanupFailureRetainsDurableProofAndSession` (:129), `deletionSecureStorageFailureCanRetryWithoutLosingProof` (:147), `concurrentDeletionCannotReplaceProofDuringTokenRefresh` (:169) | Account-deletion durability. Port if Android implements deletion. |

### 9.13 Deletion, safety and errors

| Test | Rule |
|---|---|
| `deletingHidesTheListUntilUndoOrTheWindowEnds` (Cycle1HomeTests:122) | A list is hidden during the Undo window; Undo restores it; one Undo at a time (a second delete commits the first); `commit` deletes. |
| `permanentListsAreNeverDeleted` (:154) | Permanent lists are never deleted. |
| `undoMessageSaysWhatHappensToASharedList` (:167) | Exact messages for personal, owner, editor and revoked lists. |
| `retainedEditorRejectsDeletedModelsBeforeAndAfterSave` (ListViewSafetyTests:14) | Deleted models are unavailable before and after the save. |
| `undoOrphanRemainsUsableUntilActuallyDeleted` (:35) | An item removed from its list is still usable until it is actually deleted. |
| `reorderUsesRenderedIDsAfterRemoteRemovalAndCheckoff` (:52) | Reorder moves the ids the user saw, then reconciles with current membership; `sortOrder` becomes 0..n per category. |
| `invalidDragOffsetsAndViewerMovesDoNotChangeOrder` (:80) | Invalid offsets don't reorder; **viewers can't reorder**. |
| `accountUnavailableReadsAsPlainLanguage` (Cycle3CollabTests:10), `otherFailuresKeepTheirStatusAndServerMessage` (:16), `lifecycleRefusalsShowTheirGuidanceButServerConflictsKeepContext` (:24) | Error message mapping (§7.3). |
| `listInviteUsesTheClearlistSite` (ShareAndCycleTests:15), `joinTokenAcceptsTheSiteAndTheCustomScheme` (:33), `anOutgoingShareDoesNotComeBackAsAJoin` (:24) | Invite link formats; an outgoing share doesn't come back as a join. |
| `companionCheckOffOnASharedListIsAttributedLikeAnInAppCheck` (Cycle1CompanionTests:59) | Widget or companion check sets `checked_by` to the loaded name; uncheck clears it; personal lists never set it. |

### 9.14 CrossOutTests.swift (CrossOutSyncTests)

Holiday plan M2 (`docs/plans/designs/M2-cross-out.md` §2, §9.1). Android ports these under the same names in `core/sync/src/test/…/CrossOutSyncTest.kt` (all 13; the personal backup's part of `bulkItemRowsWithCrossOutGoInTheirOwnColumnGroup` is `PersonalBackupTest › a personal backup's rows send every optional column in one column group`).

| Test | Rule |
|---|---|
| `crossOutTravelsWithWhoAndWhen` (:56) | A local cross-out (who and when, whole seconds) is kept as one group while a remote notes edit merges in. A remote cross-out wins when the pair is untouched locally; a local restore survives a remote rename. |
| `crossingOutSendsBothColumnsAndRestoringSendsNulls` (:78) | The PATCH keys are exactly `crossed_out_at` (a whole-second UTC `Z` string, `2026-11-07T09:00:00Z` from `09:00:00.7`) and `crossed_out_by`; a re-signing sends both. Restoring sends both as `null`; an unsigned cross-out sends `crossed_out_by: null`. No server-owned column. |
| `crossOutStaysOutOfFullRowsUntilSet` (:104) | A shared list's full rows: unset, neither key in the full body or `SupabaseRows.item`. Set: both. On a personal list `crossed_out_by` is null. Restored: neither key again (the sole-writer rows of §9.15 send the nulls). |
| `remoteRowsReadTheCrossOutAndOlderServersSendNone` (:132) | `crossed_out_at` (microseconds, `+00:00`) decodes to whole seconds and applies; explicit nulls clear; a row without the keys gives nil; `1900-01-01` clamps to 0. |
| `subSecondCrossOutDifferencesAreNotEdits` (:157) | A 0.4 s difference compares equal and gives an empty patch; applying the whole second keeps the local sub-second instant. |
| `checkingACrossedOutItemClearsItInTheSamePatch` (:169) | `toggleChecked(by: "Sam")` on a crossed-out item: the patch is the check group plus `crossed_out_at: null`, `crossed_out_by: null`. |
| `aTickOnOneDeviceAndACrossOutOnAnotherShowAsCollected` (:184) | Base plain, local crossed out, remote checked: the remote tick wins, so the merge takes the remote pair too and the patch against the remote is empty. After `apply` the item is in `collectedItems`, `!isCrossedOut`, `uncheckedCount == 0`, `progress == 1`. A copy holding both (a cross-out already in flight) shows the same, and the normalised row from the next pull is taken whole. |
| `aRemoteTickTakesTheRemoteCrossOutSoNothingIsSent` (:229) | M2 review item 4. A remote tick over a local cross-out merges to exactly the remote fields, directly and through `OfflineItemJournal.merge` (the entry has nothing to send); a local rename beside the cross-out survives and is the only patch key. Without a remote tick (a remote note) the local cross-out is kept; an item already checked at the base keeps a local clear. A local tick of a crossed-out item still patches the check group and both cross-out nulls when a remote rename arrives. |
| `offlineCrossOutSurvivesRestartAndMergesARemoteRename` (:280) | Through the `OfflineItemJournal` JSON round trip, then `merge` of a remote rename: the merged fields have both, the next patch is the cross-out pair only, and `acknowledge` empties the journal. |
| `legacyJournalEntriesWithoutCrossOutKeysStillDecode` (:311) | `SyncedItemFields` and journal JSON without the keys decode with nil; such an entry sends nothing for the pair. |
| `everySyncPathSurvivesAnAbsurdCrossedOutAt` (:335) | `distantFuture`, `1e300`, NaN, infinity and `distantPast`: the full body, PATCH and row encode; seconds stay within `[0, 253402300799]`; `apply` gives a finite date and the fields round-trip. |
| `crossedOutByIsBoundedToTheServerLimit` (:353) | A 300-scalar name becomes 200 in the fields, the full body and after `fitServerBounds`; an emoji at the limit is dropped whole. |
| `bulkItemRowsWithCrossOutGoInTheirOwnColumnGroup` (:370) | M1's `columnGroups` over a shared list's plain, crossed-out and due-dated rows gives one group per key set, in first-appearance order, keeping the values and adding no nulls. The personal backup's snapshot of the same list is one group of five: sole-writer rows carry every key, two with a cross-out time and three with nulls. |

### 9.15 SoleWriterRowsTests.swift

M2 review item 2 (API_CONTRACT §5.2, §8). Android ports these under the same names in `core/data/src/test/…/SoleWriterRowsTest.kt`; its list rows carry `event_at` and `event_place` only until Android's M4 port adds the end and the place. A fake server applies each upsert as PostgREST's merge-duplicates does (a column the body leaves out keeps its value), group by group.

| Test | Rule |
|---|---|
| `soleWriterRowsSendEveryOptionalColumnAndSharedRowsOnlyWhatIsSet` (:76) | `optionalColumns` is exactly `assignee_id, assignee_name, due_at, link, crossed_out_at, crossed_out_by`. A sole-writer item row has each as `null` when unset and otherwise the shared row's keys and values, never a server-owned column; a set value is sent as in the shared row. A sole-writer list row has every event column as `null` (iOS: `event_at`, `event_end_at`, `event_place` and the six `place_*`), the shared row none, and both rows keep one key set. |
| `aCrossOutRestoredBeforeSharingIsNotCrossedOutOnTheServer` (:119) | Crossed out on a personal list, backed up, restored, then shared before the next backup: the server row's `crossed_out_at`/`crossed_out_by` are `null`, and the sharer's next pull (baseline = what it sent) leaves the item open. A backup after a restore clears it too. |
| `aLinkDueDateOrAssigneeClearedBeforeSharingIsClearedOnTheServer` (:158) | The same for a link, a due date and an assignee: all four columns `null` on the server after the share, and the next pull merges to the sent fields. |
| `anEventClearedBeforeSharingIsClearedOnTheServer` (:189) | A list with a date, an end and a place (iOS), backed up, then cleared and shared: every event column `null` on the server, and the pulled metadata equals what was sent. |


### 9.16 TripSyncTests.swift, PlanBoundsTests.swift, TripTreeTests.swift (holiday plan M5, §11)

Android ports these under the same names: `core/sync` `TripTreeSyncTest`, `SyncedItemFieldsPlanTest`, `ListMetadataStructureTest`, `SupabaseRowsTest`, `OfflineItemJournalTest`, `ListMetadataJournalTest`; `core/data` `SharedListSyncEngineTreeTest`, `PersonalBackupTest`, `TripRepositoryTest`; `core/common` `ServerBoundsTest`; `core/features-logic` `TripTreeTest`. The engine's decisions are pure (`TripTreeSync`, the journals, the row builders), so those iOS tests need no server or configured engine; the engine's glue that applies them is pinned end to end by `TripTreeEngineTests.swift` (a real engine over a scripted PostgREST), ported as `core/data` `TripTreeEngineTest` (`FakeBackend` and the fake socket's `receive`). Android's `SharedListSyncEngineTreeTest` also drives the engine through `FakeBackend`.

**TripSyncTests.swift** (M5 design §4.11):

| Test | Rule |
|---|---|
| `planFieldsSyncAsGroupsOnlyOnceSet` | A full row has no plan key while none is set; any times field set → all four (`start_at`, `end_at`, `duration_minutes`, `day_date`) with nulls; a place → the six `place_*`; a cost → the pair; `booking_ref` and `travel_mode_to_next` alone. A sole-writer row names all fourteen, null when unset. |
| `planGroupsMergeAsWholes` | A local day move against a remote time edit keeps all four local times fields; a remote place pick applies beside a local booking edit; the cost pair merges whole. |
| `clearingAPlanGroupSendsExplicitNulls` | Clearing the cost sends exactly `{cost_minor: null, currency: null}`; Ideas (no day) sends the times group with nulls; clearing a place sends six nulls. |
| `remotePlanRowsAreBoundedSoTheyDontEcho` | Another writer's 10-decimal coordinates, a bad Maps ID, a 250-scalar booking ref, `"eur"`, `"Walk"` and an end before the start come back bounded; applied and fitted, the copy equals the incoming fields and nothing is pending. |
| `journalEntriesWithoutPlanFieldsStillDecode` | An M4-era `OfflineItemJournal` decodes with nil plan fields and sends none of their keys; fields with them round-trip. |
| `olderServersSendNoPlanOrTreeFields` | `RemoteListItem`/`RemoteList` without the keys decode with nil; a plain list's row names no tree column. |
| `unknownLayoutsReadAsPlainLists` | `layout: "board"` is kept (the CHECK takes it) but isn't a trip; `"Board!"` reads nil; a child with an unknown layout is still a stop; an unknown `list_type` is `.general`. |
| `structureIsOwnerOnlyAndMembersTakeTheServers` | `changes(includeStructure: false)` never has structure keys; with `true` all four once the group differs (a first push only when set); the owner's reshape survives a pull of another field; a member's merge (local shape replaced by the server's first) takes the server's; an editor's row carries no structure, the owner's does. |
| `listJournalEntriesWithoutStructureStillDecode` | An M4 `ListMetadataJournal` decodes with no structure and counts as a server baseline; a seeded baseline doesn't, round-trips, and becomes one after `receive`. |
| `listRowsGoParentsFirstThenByColumns` | The §11.2 `listBatches` vector `[C(B,+event_at), A, B(A), D(A,+event_at)]` → `[[A],[B],[D],[C]]`; a parent outside the batch is layer 0; plain rows group as `columnGroups` does. |
| `aTreePullCreatesUpdatesRemovesAndUploads` | Every row of the §11.4 table, for a member and the owner, children before parents in `remove`, parents first in `create`; a member removes anything absent, baseline or not; the owner's sub-stop whose parent is nowhere is neither removed, uploaded nor detached; a single realtime row touches only itself; a matching pull is empty. |
| `aStopThatArrivedThroughICloudIsAdoptedNotUploaded` | A seeded (iCloud) stop live on the server is an update where the server wins; absent and never seen there, the owner uploads it, never removes it. |
| `membersNeverUploadStops` | A member's stops absent remotely are removed, deepest first, with or without baselines, and never uploaded. |
| `newStopsAreFiledAndInheritTheTripsSharing` | `addStop`: named after the place when the name is blank, filed, itinerary layout, parent/root, order = max + 1, the root's sharing and backup scope, first/last day at local noon in the place's zone (sub-stops inherit it); refused for a 4th level, a member's copy and a 51st list. |
| `deletingAStopRemovesItsSubtreeAndQueuesOneTombstone` | `TripTreeSync.stopDelete` over the engine's unit: the subtree to forget, deepest first; one `QueuedListDelete` (whole-second `Z`) for the top, always (a row the server never had answers 204); one per stop in the queue. |
| `listDeletesPersistAndOlderQueuesDecode` | The queue round-trips; `{}` decodes empty; 2xx done, 401/408/409/429/5xx/offline keep, any other 4xx drop. |
| `stopSharingReidentifiesTheWholeTreeAndKeepsItsShape` | `TripTreeSync.unit` (the engine's `unitLists`) is root then stops by depth; every list and item gets a new id; parent/root rewritten; the same shape under the map. |
| `revocationOfTheRootRevokesEveryStop` | Every list of the unit (no other tree) becomes revoked; the root is archived, stops stay filed. |
| `roleChangesOnTheRootReachEveryStop` | `roleTargets` over the unit: the root and every stop but revoked ones, whatever role a stop held; `setRole` gives each the root's role and its own change; `roleChange` demotes editor→viewer/revoked, promotes viewer/nil→editor, nothing else. |
| `treeChannelsBindEveryLiveList` | The exact five bindings for a 3-list tree (lowercase, sorted `in.(…)`); a root alone gets today's four, byte for byte. |
| `treeChannelEventsRouteToTheirList` | `route`: a stop's item → that stop; another tree's → drop; a keyless DELETE → drop; the root's row → root; a row with `root_list_id` = root → the tree plan, whose single row creates (then, tombstoned, removes) the stop. |
| `aRefusedStructureEditSnapsBackAndSendsTheRest` | `dropStructure` resets only the shape (the name is still sent; a shape-only entry leaves nothing pending); a corrected root returned by the PATCH becomes the baseline and a newer entry carrying the sent shape takes it. |
| `aRefusedStopUploadDetachesItInsteadOfRetrying` | `treeRefusalHint` reads `23514` + `clearlist_tree:` + hint only; a plain CHECK and a 403 aren't refusals; `TripTreeSync.detach`: top level, unfiled, personal, new ids for the list and its items. |
| `backupSendsStopsOfEligibleTripsParentsFirst` | `backedUp`: eligible roots and their eligible stops (filed or restored), never an ineligible trip's, an archived list or an orphan; backup rows name the four tree columns only once set (a plain list none), the first share's all four; `listBatches` sends the root, then stops, then sub-stops. |
| `orphanedStopsShowInTheArchive` | `TripTree.orphans`; `archiveShown` lists top-level archived lists and orphans, never a filed stop. |
| `activatedStopsStayFiled` | `showActivatedCopy` un-archives a root, files a stop. |
| `collectedAlertsSkipTrips` | `alerts(in:)`: a tick on a plain list → collected; on a trip or a stop → none; a plan given to someone → given. |

**TripTreeSyncScenarioTests.swift** (the engine's tree glue, one scenario per M5 sync-review finding; each failed on the f54b12b6 behaviour):

| Test | Rule |
|---|---|
| `aSubStopWaitsForAParentICloudHasntDelivered` | Owner: a sub-stop with a seeded baseline whose parent is neither here nor on the server: no remove, upload or detach. With the parent here, both upload, parents first. The parent's tombstone removes it. A member's copy goes. |
| `aTruncatedPullDecidesNothingByAbsence` | `treePath(rootID:knownIDs:)` exactly (live rows, plus tombstones of known ids, lowercase, sorted, without the root; no known ids → `deleted_at=is.null`); `isCompletePull` is false at 100 rows; a full page removes, detaches and uploads nothing, for owner and member. |
| `sharingATripKeepsListsThatLiveOnThisDevice` | `shareCleanup`: a personal list here → `reshape`; a shared copy here in another trip → `upload(id, root:)`; a row no list here has → `tombstone`; tombstones and the tree's own rows → nothing. |
| `aStopICloudBringsAfterTheShareIsAdoptedWithNewIDs` | `readoptCandidates` (personal lists of the scope under the root, not other lists); `readopt`: tombstoned ones take `readoptedID` (lists and items; children follow), the rest keep theirs, all take the root's sharing and stay filed; the next plan uploads them parents first; `readoptedID(a0000000-0000-0000-0000-000000000000) == 1313c844-ff44-577d-939b-cb24c2ee96ac`. |
| `uploadsNeverLandOnATombstone` | `uploadCheck`: no row → upload; tombstoned under this root → remove (intended or not); elsewhere → reidentify if intended, else wait; an upsert's tombstoned reply → remove. |
| `aPullOlderThanAnUploadDoesntDetachIt` | `plan(changedDuringPull:)`: an owner's list confirmed after the fetch began isn't detached, a member's adopted during it isn't removed, a list removed during it isn't re-created, a fresher copy isn't updated; a tombstone still removes. |
| `newStopsReachMembersWithTheirPlans` | A trip root alone gets the five tree bindings with `in.(<root>)`; a plain list keeps four; a realtime row's created stop is in `itemPulls` (a complete pull's are not); `TreeCatchUps`: after `rebound`, `joined` is true once, only for that root. (When a channel rejoins is the engine's: `aTripsChannelRejoinsAndCatchesUpOnlyWhenItsBindingsChange`.) |
| `membersDropStopsTheServerNoLongerHas` | A member's stops without baselines, absent from a complete pull, are removed deepest first; a single row removes nothing. |
| `anUploadNeverPullsAMovedOutStopBackIn` | `uploadCheck` for live rows: elsewhere (top level, another trip) → wait unless intended (upload); under this root → adopt unless intended (upload). `uploadChecks` keeps the batch's order and makes a child wait with its parent. |
| `adoptedStopsTakeTheServersCopyAndTheTripsSharing` | `adoptRemote`: a new copy with the server's metadata and shape, filed, the root's sharing; a revoked copy is reused and takes the server's; `updateAction` merges tracked copies with the root's role, adopts the rest. |
| `aRefusedBulkUploadIsRetriedRowByRow` | `uploadRows`: the bulk, then each row in order after a tree refusal; refused rows reported, a tombstoned reply not accepted; a non-refusal error stops the run. |
| `membersDecideAbsenceOnlyForListsTheFetchAskedAbout` | Review 2, S2: `plan(asked:)` for a member removes an absent list only if the fetch asked about it (an unasked sub-stop whose parent isn't here waits too); asked about, all go; a tombstone removes regardless; the owner's upload doesn't depend on it. |
| `aBackupClearsAShapeOnlyItLastSent` | Review 2, S3: a stop's backup sends its shape and the ledger's fingerprint is marked (`tree:`), a plain list's isn't and sends none; moved out and turned back into a list, the next backup sends the four as `null` and records an unmarked fingerprint; then nothing is uploaded, and a later edit sends no structure keys; a list whose last fingerprint is unmarked or absent never sends nulls. |

**TripTreeEngineTests.swift** (review 2, S1-S4: the engine's glue, end to end; each failed with its engine line deleted, SYNC_SPEC §11.10):

| Test | Rule |
|---|---|
| `aPullOlderThanAnUploadKeepsTheStopItConfirmed` | Owner: a tree fetch held after reading its rows; the stop's upload lands meanwhile (`treeListAdded`, reply confirms it); the older reply lacks it, and it stays in the trip, same id (`applyTreePlan(…, since: started)`). |
| `aTripsChannelRejoinsAndCatchesUpOnlyWhenItsBindingsChange` | Member: the first join's acknowledgement owes nothing; a live stop row rebinds (`in.(<root>,<stop>)`) without a pull; the next acknowledgement pulls the tree once (a plan added meanwhile arrives); a second owes nothing; a rename keeps the bindings, so no rejoin and no pull (`onJoined`, `needsRebind`). |
| `aStopCreatedLiveArrivesWithItsPlans` | Member: a live stop row is adopted (the root's role, filed) and its plans pulled at once, with no tree pull (`itemPulls`). |
| `aStopAnotherDeviceUploadedFirstIsAdoptedNotSent` | Owner: a seeded stop absent from a held reply whose row lands meanwhile under the trip is adopted (the server's name, a server baseline), nothing sent (`uploadChecks` → adopt). |
| `aStopTombstonedUnderItsTripIsRemovedNotUploaded` | Owner: a stop added here whose row is a tombstone under the trip is deleted here, nothing sent, no intent left (→ remove). |
| `aListMovedInOverATombstoneElsewhereGoesUpUnderNewIDs` | Owner: a list moved in offline (intended) whose id is a tombstone in another trip goes up as `readoptedID`, its sub-stop following (parent rewritten here and on the server); the tombstone stays; its plan goes up and stays here with the adder's name, the item pulls failing (S5) (→ reidentify, `intended`, `reidentifyForUpload`, `uploadItems`). |
| `aRefusedStopUploadIsDetachedNotRetried` | Owner: a tree refusal of a stop detaches it: new id, top level, personal, not filed, no intent (`detachRefusedStop`). |
| `aStopICloudBroughtAfterTheShareIsReadoptedAndUploaded` | Owner: a personal stop under the shared root whose row is tombstoned is re-adopted as `readoptedID`, shared, filed, uploaded live under the root, with a server baseline (`readopt` in `reconcileTree`). |
| `sharingATripCleansUpRowsItsTreeNoLongerHas` | Sharing a personal trip whose backed-up rows include a list moved out (personal, an over-long name), a list moved into another shared trip of the owner, and a row no list has: the first is re-upserted with null structure, cut to the bounds where it's kept (S5); the second goes up under the other trip; the third is tombstoned; the tree's own list isn't touched (`shareCleanup` actions). |
| `aMemberKeepsAStopICloudBroughtDuringAPull` | Member: during a held reply a stop arrives (iCloud from the member's other iPhone; Android: put in the store) whose row is newer than the reply: kept; a stop the fetch asked about and the reply lacks is removed (S2). |
| `anOwnAccountStopRowPullsTheTree` | Owner: a stop row with this account's `last_modified_by` (made on another of its devices) on the trip's channel pulls the tree, adopting it; three such rows at once pull at most twice (S4). |

**PlanBoundsTests.swift** (design §1.6 vectors): `bookingRefsAreOneTrimmedLine`, `costsNeedBothPartsWithinRange`, `dayDatesMustBeRealDates`, `planTimesDropAnEndWithoutAStart`, `layoutsAndTravelModesAreLowercaseWords`, `fitServerBoundsCoversPlanFields` (§7.2).

**TripTreeTests.swift** (design §9.1): `makingATripStoresItsDatesAtNoon`, `zonesReadTheStoredPlaceAndInheritFromParents`, `everydayListsSkipStops`, `childrenSortByOrderThenDateThenID`, `depthAndTreeAreDerivedFromIDs`, `onlyTheOwnerShapesATree`, `turningBackIntoAListNeedsNoStops`, `movingInNeedsAPersonalChildlessListOfTheSameOwner`, `movingOutUnfilesTheList`, `reidentifyRewritesParentsAndRoots`, `movingAPlanCopiesEveryFieldAndDeletesTheOriginal` (10:30 in Rome on 2 June → 10:30 in Tokyo on 5 June, the end with it; to Ideas keeps the times), `orphansAreStopsWhoseTripIsMissing`, `copiesKeepPlanFields`, `placeAccessorOnItemsWritesOnlyWhatChanges`. (`homeAndArchiveSkipStops` belongs to the trip screens' build.)

`SoleWriterRowsTests.soleWriterRowsSendEveryOptionalColumnAndSharedRowsOnlyWhatIsSet` now pins `optionalColumns` with the fourteen plan columns after the M2 six.

---

### 9.17 SharedBillsTests.swift, BillModelTests.swift, BillScanTests.swift (holiday plan M7, §12)

Android ports these under the same names (design §8.3): `core/data` `SharedBillsTest` (a fake `HttpTransport` under a real `AuthClient`, `SupabaseRest` and `SupabaseRpc`; a silent realtime socket; a test clock and sleep; temporary files) and `BillScannerTest`; `core/database` `RoomBillStoreTest` for the model tests (Room needs the platform's SQLite, so it lives beside `BillDaoTest`). `SharedBillsTest`'s `BillServer` ports iOS's, request for request. iOS's harness is `BillServer` (a scripted PostgREST with the five tables and the server's stamps, the guards as `20261107160000_bills.sql` has them — a line's capacity and a removed line for claims; a closed bill changes only in a write that reopens it, and a delete of one changes nothing else; a closed or deleted bill's rows match no update; a quantity below its claims; one place per member; a payer on the bill; a returning place's claims trimmed to what's left — `return=representation`, scripted list-notify replies, and an `intercept` that answers a request first: a refusal, a lost reply after the write landed, an account switch mid-request, a slow reply), `BillClock` (a sleep that records its seconds, moves the clock and answers whether to go on) and `BillDevice` (a signed-in `SupabaseManager(transport:session:)` and a `SharedBills` on temporary files; `restart()` is a new store on the same files).

**SharedBillsTests.swift**:

| Test | Rule |
|---|---|
| `insertsSendOnlySetColumnsAndNeverServerOwnedOnes` | A new bill sends `POST bills` with exactly the 14 required keys (no merchant, date or printed total until set; never the payer), participants and lines one POST per column group (members `{id,bill_id,user_id,position}`, guests `{id,bill_id,name,position}`, lines with `unit_price_minor` only when set), all `ignore-duplicates,return=representation`, then `PATCH bills?id=eq.<B>` `{payer_participant_id}` alone, then list-notify. No body has a server-owned key; children never send `list_id`; every UUID is lowercase. Set optional columns are sent. |
| `editsPatchChangedFieldsAndClearWithNull` | An edit PATCHes only what changed (an extra with its split), `return=representation`; a cleared merchant or unit price is an explicit `null`; a removed line is `{"deleted_at":"<whole-second Z>"}`; close is `{"status":"closed"}`; the PATCH's returned row is what's shown. |
| `claimsUpsertOnLineAndParticipant` | `POST bill_claims?on_conflict=line_id,participant_id`, `merge-duplicates,return=representation`, body exactly `{line_id, participant_id, parts}`; the server holds one row per pair (absolute); an unclaim is `parts: 0` and the claim disappears; a non-manager editor claims only for themselves and can't close; a claim shows before its upload. |
| `outboxCoalescesAndKeepsOrder` | Offline: three taps on one pair are one claim op in the first tap's place; a new line's edit merges into its unsent insert; two bill edits merge into one PATCH; order `insert, insertMany, insertMany, patch(payer), claim, claim, insertMany, patch`; online they're sent in that order (participants and lines split by column group), the first offline attempt backed off 1 s. |
| `offlineClaimsSurviveARestartAndReplayInOrder` | Offline claims are in the outbox file; a new store on the same files (a relaunch, still offline) shows them over the cached bill; online they're sent in order and the outbox empties. |
| `refreshReappliesPendingOps` | A pull replaces the list's rows with the server's (another member's claim and rename arrive) and the waiting claim stays on top. |
| `aStaleCopyReconcilesWithTheServer` | A pull after missed changes (a line removed, a bill deleted, a member left) leaves exactly the server's bills, lines and people. |
| `aClosedBillRefusesEdits` | A closed bill refuses claims, lines, people and edits (`BillStoreError.closed`) and queues nothing; reopened, a claim goes up after the reopen PATCH. |
| `aRefusedClaimIsDroppedRefreshedAndExplained` | A stale claim meeting `23514` is dropped (not retried), the list pulled, and `lastError` reads "Someone already claimed the rest of Dal."; a claim on a bill another manager closed (403 `42501`) reads "This bill is closed." |
| `aDuplicateMemberIsRemapped` | A member added from two devices: the insert's `409 23505` refetches the participants, the claim goes to the server's place, nothing is shown as an error, and the bill shows Sam once. |
| `realtimeRowsApplyPerTableByTheServersStamp` | Each table's INSERT/UPDATE applies by key (a claim by line and participant) by the server's stamp; a claim of 0 and a tombstone hide it, and the tombstone's stamp keeps a late, older edit from bringing the line back; a settlement shows; an older row never overwrites, whoever wrote it, and a newer one this account wrote shows at once; my own write's echo (the same stamp and values) changes nothing and pulls nothing; a key-only DELETE removes; an undecodable row is skipped. |
| `rowsTheStampCantOrderArePulled` | A row without a stamp, or with the held row's stamp and other values, is applied as it came and the list pulled once (three such rows, one pull), which settles it. |
| `stampsReadToTheMicrosecond` | `stamp` is microseconds since 1970 exactly, reads a space for the T, 1–6 digits, `Z`, ±HH, ±HHMM and ±HH:MM, and nothing else (nor a number); `order` gives newer, older, same (the same instant written another way), tied and unordered. |
| `bindingsWaitForAvailability` | The probe's answers (200 → true; 404 `PGRST205`, 400 `42P01` → false; others → unknown); a trip's bindings are one `list_id=in.(…)` per table; a real engine joins no bill binding until the probe says yes, then joins the five `eq` bindings, pulls, and routes a channel row to the bills; a server without bills offers none (`canCreate` false, `create` → `.unavailable`). |
| `notifyRunsAfterTheInsertsAndRetriesOnce` | `needsAnnouncement` (creator, open, unannounced, a line, another member; never guests); the notify goes after the inserts with `{listId, kind:"bill", billId}` in 20 s; a 429 waits `retryAfter` capped at 120 s once, a second 429 drops it, a 503 drops it silently; a guest-only bill never asks; adding a member later announces it. |
| `signOutClearsCacheAndOutbox` | Another account's deletion leaves them; sign-out deletes the cache and the outbox and forgets the bills and availability; an outbox written for another account is never loaded. |
| `offlineCacheRoundTrips` | The cache file is `{"v":1,"scope","fetchedAt","rows":{the five tables}}` of raw rows; relaunched offline, a bill screen opens it from the cache. |
| `settlementsAreStoredWithoutUI` | A settlement is one insert with exactly its set columns and a `settled_at` PATCH; parties read back as members. |
| `theServerStubRefusesAsTheBillsGuardDoes` | On a closed bill the stub refuses an edit, a close with an edit, and a delete with an edit ("Reopen the bill to change it"), passes an unchanged value, a reopen with an edit, a close, and a delete alone, and then matches no update (RLS), as `bills_guard` does on PGlite. |
| `anOfflineReopenEditAndCloseKeepsTheEdit` | Launched offline over a closed bill, Reopen → Edit → Close queue as three ops (the barrier rule) and go as three PATCHes the guard accepts; the edit lands and the bill ends closed, with no refusal. |
| `anOfflineReopenEditCloseAndDeleteDeletesTheBill` | …and a delete after them goes alone too: the bill is deleted on the server with the edit, and a pull doesn't bring it back. |
| `aReturningPlacesTrimmedClaimShowsWithoutAnotherPull` | A re-join remaps to my removed place and restores it; the server trims my claim (its row says I wrote it); the pull after the accepted restore shows the trimmed claim, the line isn't over-claimed, and the trim's realtime row changes nothing. |
| `aLateOlderWriteDoesntHideMyNewerClaim` | A manager's older claim event, then my own echo, arriving after my accepted write leave my newer claim shown. |
| `aWriteAcceptedDuringAPullStaysShown` | A claim accepted while a pull that read before it is under way is replayed over the pull and stays shown. |
| `anInsertsIgnoredRowsStayShown` | An insert retried after a lost reply: the group that landed is ignored and not returned, yet its rows stay shown beside the returned ones. |
| `aClaimOnARemovedLineSaysTheLineWasRemoved` | A claim on a line a manager removed reads "Dal was removed from the bill.", from the guard's message, or from the pull when the refusal has none. |
| `aQuantityCutBelowTheClaimsSaysUnclaimFirst` | A quantity cut the server refuses ("More of this line is claimed than its quantity") reads "Unclaim some of Peroni first." and is pulled back. |
| `aRefusalAfterAnAccountSwitchIsNotShown` | A refusal whose pull runs across an account switch is dropped and explains nothing. |
| `aReplyAfterAnAccountSwitchIsDropped` | A send's reply under a lease that's gone is neither applied nor retried, and there's no backoff. |
| `aRefusedBillInsertDropsItsOps` | A refused bill insert takes its people, lines, payer and announcement with it ("You can't change this bill."). |
| `aClaimMovesPastAChangeToItsLine` | A claim after a change to its line goes after that change, not in the earlier claim's place. |
| `aSentOpIsNeverMergedInto` | An edit of a line whose insert was sent (its reply lost) goes after it as a PATCH, not into it. |
| `aMemberPayerManagesTheBill` | The member who paid manages the bill in any role, a viewer included, while on the list; off it, nothing. |
| `aRemovedPlaceIsRestored` | Joining a bill my removed place is on brings that place back (`deleted_at: null`), and a claim follows it. |
| `anotherAccountsCacheIsNeverRead` | A cache file in another account's scope isn't shown; the same file in this account's opens. |
| `aServerWithoutBillsRefusesChanges` | Once the probe says the server has no bills, a cached bill takes no claim, edit, close or delete. |
| `signOutForgetsTheBillToOpen` | An account transition forgets `clearlist.openListID` and `clearlist.openBillID`. |
| `aListImRemovedFromDropsItsBills` | The engine's revocation of a list drops its bills, cache file and outbox ops; another list's stay. |
| `aListForgottenMidRequestStaysForgotten` | A list forgotten while its claim was refused, or while its pull ran, explains nothing, isn't pulled, and isn't put back. |
| `openingASharedListPullsItsBillsOnce` | The engine's channel catch-up and the screen's `open` pull the list's bills once, whichever goes first; a bill screen opened later pulls again. |

**BillModelTests.swift**: `personalBillsRoundTripThroughSnapshots` (bounded text, You first, claims and the split survive, writing a snapshot back changes nothing), `unknownStoredValuesDecodeSafely` (defaults everywhere, `status: "settled"` reads closed and read-only and is never overwritten, unknown mode/split/source read safely, a claim without its links is ignored), `duplicateClaimsKeepTheNewest` (two CloudKit records for one pair: the latest counts, the next write keeps one), `orphanedClaimsAreIgnored` (a claim whose line went is ignored, then pruned), `deletingAListKeepsItsBills` (decision D14), `personalBillsApplyTheSharedRules` (capacity, quantity below claims, You and the payer stay, bounds, closed bills, hard delete with children), `personalSettlementsAreRecordedWithoutUI`.

**BillScanTests.swift**: `billRepliesDecodeToDrafts` (the design's sample reply; the device re-bounds names, quantities, amounts, lines, dates and currencies, and skips an undecodable line), `scanLimitAndRateLimitMapAsForReceipts` (402 `scan_limit`, 429, 422 map as `receiptResponse` does; a refused AI scan falls back to OCR with its message), `anOldServerReplyFallsBackToOCR` (a `receipt` without `bill` → "Bill reading isn't available yet." and OCR; signed out the AI isn't asked), `ocrLinesBecomeDraftLinesInMinorUnits` (half up at the ISO exponent, a negative item is discount, "Unknown Store" isn't a merchant, JPY and KWD), `requestsCarryTheModeAndCurrencyHint` (`{mode, imageBase64, currencyHint}`, 90 s, the hint only when it's 3 letters A-Z; list-notify's `{listId, kind, billId}` lowercase, 20 s).

### 9.18 M8 tests: balances, settlements, expenses, recurring bills, fx and payment links (holiday plan M8, design §11.2)

Android ports these under the same names, as sentences (design §11.3): `core/features-logic` `BalanceMathTest`, `FxTest`, `PaymentLinkTest`, `RecurrenceTest`, `QuickExpenseTest` and `BalanceScreensTest`; `core/data` `SharedBillsBalancesTest` (the added `SharedBillsBalancesTests` names), `RecurringBillsTest`, `FxRatesTest` and `PaymentLinksRepositoryTest`; `core/database` `BillDaoTest` (the model's round trip); `feature/bills` `BalancesViewModelTest`. A name whose sentence differs is a port under another name, listed as such in `TEST_PORT_MAP.md`.

| Test | Rule |
|---|---|
| `settlementStatusDecodesMissingAsConfirmedAndUnknownAsPending`, `aPaymentToAMemberIsRecordedPendingAndAnnounced`, `settlementsSendGroupFieldsTogether`, `aGroupGoesInOnePostWithUniformKeys`, `aSecondPendingRecordIsExplained`, `aDuplicateSettlementIsDroppedPulledAndExplained` | Recording: a missing `status` reads confirmed and an unknown one pending; a payment to a member is sent pending and announced once; a group goes in one POST with all four party columns (null where unset) and its paid fields together; a second live pending record, and a duplicate refused with `23505`, are explained and pulled, not retried. |
| `confirmAndDeclineAnswerTheWholeGroupAndAnnounceIt`, `confirmAndDeclineAnswerTheWholeGroupWithOneCall`, `onlyTheOneWhoConfirmsItCanAnswer`, `answerRepliesAreExplained`, `waitingForYouToConfirmOpensThePromptForTheHintedRow` | Answers: confirm and decline are one `answer` op for the whole payment; the payer is told only of a confirmed or declined one; only the person who confirms it can answer; `gone`, `already`, `forbidden` and `PGRST202` are explained; the `23505` hint opens that row's prompt. |
| `cancelAndUndoPatchAGroupByItsGroupID`, `undoTombstonesEveryRowOfAGroupAndRestoreBringsThemBack`, `aCancelAndItsUndoAreSentAloneInOrder`, `aPendingPaymentIsCancelledOnlyByItsRecorder`, `aConfirmedPaymentIsUndoneByItsRecipientConfirmerOrOwner`, `theOwnerRemovesSomeoneElsesPaymentWithoutAnUndo`, `aDeclinedPaymentCantBeRestored` | Take back: a group's cancel and undo are one PATCH by `group_id`, and cancel asks first; a single row's cancel and its undo go alone, in order; a pending payment is cancelled only by its recorder; a confirmed one is undone by its recipient, whoever confirmed it, or the owner; the owner's removal of someone else's payment offers no Undo (D34); a declined one can't be restored. |
| `declinedPaymentsArePulledForThirtyDaysAndDismissedLocally`, `declinedPaymentsShowToTheirPayerWithDismiss`, `aDeclinedPaymentIsToldToItsRecorderToo`, `aWaitingPaymentIsNotInTheHistoryOrTheBalances`, `aConfirmedPaymentIsNeverUnderWaitingToBeConfirmed`, `waitingRowsAreOrderedMineToAnswerThenMineWaitingThenDeclinedThenOthers`, `anotherPersonsWaitingPaymentHasNoActions`, `aPaymentToldToMeAsksMeToConfirmIt`, `aPaymentSomeoneElseRecordedForMeNamesBoth`, `aPaymentIRecordedWaitsAndCanOnlyBeCancelled` | Waiting and declined rows: declined rows are pulled for 30 days, dismissed on the phone, shown to the payer (and the recorder) with Dismiss; a waiting payment is in neither history nor balances and a confirmed one never shows as waiting; rows order as the sentence says; each person has only the actions the rule gives them; a payment someone else recorded names both people. |
| `aConvertedSettleUpAsksTheOtherPersonToConfirmTheTotal`, `aGroupIsOneRowWithItsChunksAddedUp`, `aSettleUpRowKeepsWhatsLeftWhileAPaymentWaits` | Settle Up: a converted settle-up asks the other person to confirm the total; a group is one row with its chunks added up; what's left on a row is the debt less the waiting payments, never below 0. |
| `theAlertRouteFindsTheRowOrItsGroup`, `theAlertRouteWaitsForThePaymentThenFocusesItsGroup`, `theSettlementAlertOpensTheBalancesPrompt`, `thePromptOpensTheRequestThenTheAlertsPaymentThenTheFirstUnasked`, `thePromptAsksOncePerPaymentPerSession` | The alert route: a tapped payment is found by its row id or its group, waited for (40 looks, half a second apart), then focused; the stored key opens Balances with its prompt; the prompt opens the request, then the alert's payment, then the first unasked one; each payment is asked once per session, keyed by its group. |
| `recurrenceBindingsWaitForTheBalancesProbe`, `recurrenceRowsApplyByTheEchoRule`, `aTemplateChangeOnTheListsChannelReachesTheRecurringBills`, `settlementRowsApplyByTheEchoRule`, `aServerWithoutM8KeepsBalancesButHidesItsFeatures`, `paymentRefusalsAreExplained`, `signOutForgetsBalancesState` | Probe and rows: template bindings join only after the probe says the server has M8; template and settlement rows apply by the echo rule and arrive on the list's channel; a server without M8 keeps balances and hides their features; refusals are explained; sign-out forgets the prompt memory, payment links and the balances state (the public fx rates stay). |
| `occurrencesClampToMonthEnds`, `dueWhenTheLocalDateArrives`, `todayIsGregorianWhateverTheDevicesCalendar`, `partsFromWeightsAddUpToOneUnit` | Dates and shares: monthly dates clamp to the month's end from the anchor; a template is due when the device's Gregorian date reaches its date; weights become parts that add to one unit. |
| `materializeAsksOnlyForDueTemplatesAsOwnersOrEditors`, `materializeStopsAtTwelvePerPull`, `existsAndStaleRepliesPull`, `aTemplateStillBeingSentIsntAskedFor`, `aServerWithoutTheRecurringRPCStopsForTheSession`, `recurrenceRefusalsAreExplained` | Materialise: only owners and editors ask, only for due templates, at most 12 a pull; `exists` and `stale` pull the list; a template still being sent isn't asked for; a server without the RPC stops asking for the session; refusals are explained. |
| `templatesSendOnlySetColumns`, `aScheduleChangeReplacesTheTemplate`, `anOldTemplateIsEditedInPlaceAndOnlyANewScheduleNeedsARecentDate` | Templates send only the columns they set; a schedule change replaces the template; an old template edited without a schedule change is saved in place, and only a new schedule is checked against the first-date window (§9.7 of the design). |
| `theTaxiSplitsAsTheVectorSays`, `sharesBecomeParts`, `sharesBecomeWeightsAndTheirAmounts`, `theTaxiFormSavesAnExpenseSplitThreeWays`, `aFormSavesOnlyWithANameAnAmountAndSomeoneInTheSplit`, `aGuestAddedTwiceIsOneGuest`, `anEditedExpenseKeepsItsShares`, `aPersonalExpenseIsSavedClosed`, `aSharedExpenseQueuesOneLineThenClosesTheBill`, `aSharedExpenseEditReopensChangesAndCloses`, `aPayerOutsideTheSplitOwesNothing`, `aPayerOutsideTheSplitIsStillTheExpensesPayer`, `expensesAndRecurringBillsNeverAskToPick`, `thePreviewsPenniesAreTheOnesStored` | Quick expenses: the vector split; shares become parts and back; a form saves only with a name, an amount and someone in the split; a guest added twice is one guest; an edit keeps its shares; a personal expense is saved closed; a shared one queues one line then closes, and an edit reopens, changes and closes; expenses never ask to pick; a payer outside the split is still the payer and owes nothing; the preview's pennies are the ones stored. |
| `sharedVectorsConvertExactly`, `ratesParseToMicros`, `halfwayRoundsAwayFromZero`, `missingRatesLeaveAmountsUnconverted`, `convertedFiguresAddUpToTheTotalShown`, `fxRepliesDecode`, `ratesCacheRoundTripsAndExpires`, `refreshWaitsOutRetryAfter` | Rates: conversion in micros, half away from zero, on the shared vectors; a missing rate leaves an amount unconverted; the converted figures add up to the total shown; fx replies decode; the cache round-trips and expires; a refresh waits out `retryAfter`. |
| `handlesNormaliseAndValidatePerProvider`, `urlsCarryTheAmountWhereSupported`, `onlyAllowedHostsAreEverBuilt`, `monzoOnlyForPounds`, `amountTextIgnoresTheLocale`, `coMembersLinksAreCachedPerListAndForgottenOnSignOut`, `ownLinksPatchOnlyTheSignedInRow` | Payment links: handles normalise and validate per provider; a link carries the amount where the provider takes one, and only the allowed hosts are built; Monzo is offered for pounds only; the amount text ignores the locale; co-members' links are cached per list and forgotten on sign-out; a person's own links patch only their row. |
| `sharedVectorsBalanceExactly`, `guestKeysMatchSHA256OfTheNormalisedName`, `payAtTableBillsOweNothing`, `unclaimedAndPayerlessBillsAreReportedNotCounted`, `settlementsNetAgainstDebts`, `formerMembersStayOutOfTheTransfers`, `creditsMakeThePayerOwe`, `simplifyVectorsMatch`, `simplifyIsMinimalOnSmallSets`, `simplifyPreservesEveryNet`, `nobodyBothPaysAndReceives`, `atMostOneFewerTransferThanParties`, `aboveFifteenPartiesTheGreedyMatchRuns`, `inputOrderNeverChangesTransfers`, `ledgersSumToZeroPerCurrency`, `largePaymentsChunkIntoRows`, `convertedPlansSettleEveryCurrency`, `rowsOrderMeFirstThenByCurrencyAndAmount`, `pendingPaymentsLeaveTheDebtAndAreReported`, `confirmedPaymentsSettleTheDebt`, `declinedPendingPaymentsDisappear`, `paymentsWaitForAMemberRecipientToConfirm`, `billsPastTheGrossCapAreTooLarge`, `expenseAndRecurringBillSourcesReadBack`, `balanceSentencesNameEveryone` | Balances: the shared vectors balance exactly; a guest's key is the SHA-256 of its normalised name; pay-at-table, unclaimed and payerless bills count nothing; settlements net against debts, and former members stay out of the transfers; simplification is minimal on small sets, keeps every net and, above 15 parties, runs the greedy match; input order never changes the transfers; ledgers sum to zero per currency; large payments chunk into rows; converted plans settle every currency; rows order me first; a waiting payment leaves the debt and is reported, a confirmed one settles it, a declined one disappears; a bill past the gross cap is too large; the sources read back; the sentences name everyone. |
Three iOS names are ported under another sentence and are kept out of the table above, because `tools/test_port_map.py` takes its other-name ports from a code map that this change doesn't edit (to confirm: whether to add them there): `cancelTakesBackEveryRowOfAGroupAndUndoBringsThemBack` (`BalancesViewModelTest`, "cancel asks first then takes every row back and undo brings them again"), `aNewExpensesPlacesAreDerivedAsOnAndroid` (`QuickExpenseTest`, "a new expense's places are derived as on iOS") and `settlementGroupFieldsRoundTripThroughSwiftData` (`BillDaoTest`, "settlement group fields round trip").

### 9.19 PlanVotesTests.swift, SharedVotesTests.swift (holiday plan M9c, §13)

Android ports these under the same names (design §A4 and §A6): `core/features-logic` `PlanVotesTest` (the pure order, tallies and words) and `core/data` `SharedVotesTest` (the store against a fake server: the probe, the pulls, the vote RPC and realtime rows; a silent socket; a test clock; temporary files). The stop screen's rules (`StopAgendaVotesTests.swift`) are not in this table: Android tests them as `feature/trip`'s `TripStateVotesTest`, `TripViewModelRoomTest` and `TripVotesScreenTest`, and as the iOS UI test `TripVotesUITests` (see §13.9).

**PlanVotesTests.swift**:

| Test | Rule |
|---|---|
| `ideasSortByVotesThenSortOrderThenID` | The Ideas order is most votes first, then sort order, then the id; crossed-out ideas weigh 0 (`IdeaOrderVectors.json`, the same on both platforms). |
| `idsOrderBytewiseInLowercase` | Ids compare as their lowercase UTF-8 bytes. |
| `personalTripsKeepTheirIdeasOrder` | With no tallies (a personal trip, or votes not shown) the board keeps its sort order. |
| `tallyCountsServerRowsAndMyPendingVote` | A tally counts each member once, from voted rows only; my pending vote replaces my row; every plan seen has an entry. |
| `voteTextReadsCountAndMine` | `VoteText`: "No votes", "Your vote" (one vote, mine), "1 vote", "N votes", "N votes, including yours". |

**SharedVotesTests.swift**:

| Test | Rule |
|---|---|
| `votesSendTheRPCWithAbsoluteValues` | A vote is `POST /rpc/clearlist_set_plan_vote` with exactly `{p_list, p_item, p_voted}`, lowercase, no Prefer header; the reply's row is applied by the echo rule. |
| `aTapAndUndoOfflineSendNothing` | A vote and its undo, made offline, leave nothing to send when the value is the one the server holds. |
| `aChangeWhileInFlightIsSentNext` | A tap during a send waits behind the op in flight and is sent next; the op in flight is never changed. |
| `aDoubleTapSendsTheValueOnce` | A waiting vote equal to the one in flight is dropped, so a double tap sends one RPC (M9c review F2). |
| `opsWaitForTheirPlanToReachTheServer` | A vote on a plan not yet on the server waits and goes once the plan is uploaded. |
| `repliesAndRealtimeRowsFollowTheEchoRule` | Replies and realtime rows follow §13.7. |
| `deletesRemoveTheHeldRowByID` | A DELETE removes the held row with that `id` in any list; an unknown `id` does nothing. |
| `pullsPageByIDOverATripsLists` | A trip's pull pages by `id` over the trip's lists (`in.(…)`), 500 a page, then `id=gt.<last>`. |
| `pullsReplaceAndReplayWhatArrivedMeanwhile` | A pull replaces each list's held rows, then replays what arrived while it ran, by the echo rule. |
| `pullsHoldUnvotedRowsSoALateOlderVoteIsIgnored` | A pull holds `voted = false` rows, so a late, older vote doesn't bring back a taken-back one. |
| `refusalsAreDroppedSilentlyAndPulled` | A refused write (API_CONTRACT §3.21) drops its op and pulls its list; nothing is shown. |
| `networkErrorsBackOffAndRetry` | Network errors, 408, 425, 429 and 5xx back off 1, 2, 4, 8, 16, then 30 s, and retry. |
| `aReplyAfterAnAccountSwitchIsNeitherAppliedNorRetried` | A reply that arrives after the account changed is neither applied nor retried. |
| `bindingsWaitForAvailabilityAndAreForTripsOnly` | The vote binding joins only a trip's channel, and only once the probe says available (§4.2). |
| `openingAStopPullsOnce` | Opening a stop pulls its votes once: a pull started since the channel's join isn't repeated (the pull mark, §13.4). |
| `forgettingAListDropsItsVotesCacheAndOps` | Forgetting a list drops its held rows, tallies, cache file and waiting ops. |
| `leavingRemovalAndAStopRemovedForgetTheirVotes` | Leaving a trip, being removed from it, or a stop leaving the tree forgets their votes. |
| `signOutClearsVotesCacheAndOutbox` | Sign-out clears the votes cache and the outbox. |
| `outboxRoundTripsAndForeignScopesAreDiscarded` | The outbox round-trips through its file; another account's scope, or a version other than 1, is discarded. |
| `offlineVotesReplayInOrderAfterARestart` | Votes made offline survive a restart and are sent in order. |
| `offlineCacheShowsVotesBeforeTheProbe` | The cached votes show before the probe has answered. |
| `talliesFeedTheIdeasOrder` | The tallies, including my unsent vote, feed the Ideas order. |
| `aUITestSeedShowsVotesWithoutTheServer` | The debug UI-test seed shows its rows with no probe, pull, send or cache write (§13.9). |

### 9.20 Grocery splits and "I didn't have any" (holiday plan M9d, design §5.2)

Android ports these under the same names (listed in the tables below) in `core/data` (`GrocerySplitTest`, `GrocerySplitFlowTest`, `SharedBillsExtrasTest`), `core/features-logic` (`BillMathTest`, `BillPresentationTest`), `core/database` (`ClearlistMigrationsTest`, `RoomBillStoreTest`) and `feature/bills` (`GrocerySplitViewModelTest`, `BillEditorFormTest`). Four iOS tests have Kotlin ports under other names, so they are not in the tables (the port map counts only exact names): `hadNoneShowsOnTheRowAndInVoiceOver` (`had none shows on the row and in TalkBack`, `BillPresentationTest` and `BillSentencesTest`), `pickBannerHidesOnceYouSayYouHadNone` (`the pick banner hides once you say you had none`, `BillPresentationTest`), `splitRestMessageSaysWhoIsLeftOutAndWhatStays` (`the split the rest message says who is left out and what stays`, `BillPresentationTest` and `BillSentencesTest`). The iOS UI test `testHadNoneLeavesYouOutOfSplitTheRest` has no Android twin: Android's screens are tested with Compose (`BillScreenSemanticsTest`, `WhoHadWhatScreenTest`).

**GrocerySplitTests.swift** (holiday M9.9):

| Test | Rule |
|---|---|
| `receiptLinesBecomeBillLinesInMinorUnits` | A receipt's lines become bill lines in minor units (R1, R4, R6). |
| `negativeLinesBecomeTheDiscountAndZeroLinesGo` | Negative lines are the bill's discount, pro rata; zero lines are dropped (G4). |
| `taxIsAddedOnTopOnlyWhenTheTotalSaysSo` | Tax is added on top only when the receipt's total says so, within ±1 minor unit (R2, R3, G5). |
| `onlySavingsIsNothingToSplit` | A receipt with only savings has nothing to split (R5). |
| `assigneesWinThenAddersThenNobody` | An item goes to its assignee, then to whoever added it, then to nobody. |
| `nameOnlyAssigneesBecomeGuestsUnlessTheyNameOneMember` | A name-only assignee is a guest, unless exactly one member has that name. |
| `severalPeopleOnOneLineShareIt` | Several people on one line share it evenly; guests are deduplicated by name, case-insensitively. |
| `oldTicksDontMatchButLastNightsDo` | Matching takes unticked items and items ticked since 00:00 the day before the receipt (G6). |
| `offlineAddersFallBackToNames` | Offline, the adder is the exact unique name in `addedBy` (G2). |
| `itemsNotYetUploadedAreMine` | An item with no server row yet is the device user's. |
| `prefilledClaimsSplitExactly` | Pre-filled claims split to the exact minor unit. |
| `theOfferNeedsASharedListYouCanBillAndTheExtras` | The offer needs a shared list the person may bill on, and the extras probe answering available. |
| `aSplitReceiptOpensItsBillInsteadOfASecond` | A receipt already split on the list opens its bill; no second split is started. |

**BillEditorFormTests.swift** (holiday M9.9):

| Test | Rule |
|---|---|
| `groceryAssignmentsFollowWhoIsThere` | Removing someone from the bill empties their lines' assignments. |
| `assignmentLabelsReadOneTwoOrShared` | A line's assignment reads one name, two names, or "Shared by n". |
| `editingAQuantityKeepsTheAssignment` | Editing a quantity keeps the line's assignment. |

**BillMathTests.swift** (holiday M9.10):

| Test | Rule |
|---|---|
| `splitTheRestSkipsPeopleWhoHadNone` | Split the Rest Evenly skips counted marks (V16, V19). |
| `splitTheRestLeavesLinesNobodyHad` | A line everyone marked stays unclaimed; running it twice changes nothing (V17). |
| `aClaimVoidsAStaleHadNoneMark` | A claim voids a stale mark for the counted maths (V18). |
| `sharedVectorsSplitTheRest` | The `splitRest` set in `BillVectors.json` gives the same results on both platforms. |

**BillPresentationTests.swift** (holiday M9.10):

| Test | Rule |
|---|---|
| `nobodyHadThisWhenEveryoneSaysSo` | "Nobody had this" shows when every participant has a counted mark and units remain. |
| `theNoneControlShowsOnlyForPlacesYouMayMark` | The None control shows only where the person may mark, the bill is open, and it changes something. |
| `splitTheRestHidesWhenItWouldChangeNothing` | Split the Rest is offered to managers on open bills only when it would change something. |

**BillModelTests.swift** (holiday M9.10):

| Test | Rule |
|---|---|
| `personalBillsKeepHadNoneMarks` | A personal bill keeps its marks across a save. |
| `theNewestRecordWinsBetweenAMarkAndAClaim` | Between a mark and a claim for one pair, the newer record wins; at the same instant a claim wins. |

**SharedBillsTests.swift** (holiday M9.9 and M9.10):

| Test | Rule |
|---|---|
| `prefilledClaimsGoAfterTheLinesAndBeforeTheAlert` | The op order is insert, people, lines, payer, one claim per pre-filled claim, then the announcement. |
| `receiptIDGoesOutOnlyWhenSet` | `receipt_id` is sent on a grocery split's insert and nowhere else. |
| `aSecondSplitIsRefusedAsAlreadySplitAndDropsItsOps` | A `23505` on a bill insert with `receipt_id` is `alreadySplit`; the bill's other ops are dropped. |
| `hadNoneGoesOutAsAClaimWithTheMark` | A mark is sent as a claim op with `{parts: 0, had_none}`. |
| `aPlainUnclaimStillSendsOnlyParts` | A plain claim or unclaim sends `{line_id, participant_id, parts}` and never `had_none`. |
| `pullsKeepMarksAndSnapshotsReadThem` | The claims pull has no `parts` filter; snapshots read marks. |
| `aClaimOverAMarkShowsTheClaim` | A claim over a mark shows as the claim, and the mark is gone. |
| `managersCantMarkMembers` | Managers mark guests and former members only; nobody marks another member; unmarking needs the right to claim. |
| `extrasWaitForTheProbe` | The extras probe gates the grocery split and the marks; an extras-only answer rebinds nothing and pulls nothing (§12.3). |
| `signOutForgetsTheExtrasProbe` | Sign-out forgets the extras answer. |
| `aSplitTheServerRefusedGivesWayToTheOneThere` (`GrocerySplitFlowTests.swift`) | After a save, a split the server refused gives way to the split it kept, with Open Split (§12.10). |

## 10. Interop checklist (summary of the MUSTs)

1. **Echo suppression:**
   - Ignore realtime `list_items` and `grocery_lists` events with `last_modified_by == me` (lowercased).
   - Never push state that came from a remote apply (content-hash or equivalent).
2. **Item writes:**
   - Full upsert (`POST`, `resolution=merge-duplicates`) only when there is no baseline.
   - Otherwise a field PATCH with `deleted_at=is.null&select=id`, `return=representation`, and a fallback to the full upsert when 0 rows match.
   - Never send `deleted_at` (except the tombstone), `updated_at`, `created_at` or `last_modified_by`.
3. **Merge groups:** `(is_checked, checked_by, checked_at)`, `(assignee_id, assignee_name)` and `(crossed_out_at, crossed_out_by)` are always sent together. The cross-out group is independent of the check group, except that when the remote tick wins the remote pair is taken too, so nothing is sent (§4.3); a tick clears the cross-out locally (and the server's trigger clears it for every app version), so a checked item is never shown crossed out. Every other column is sent independently.
4. **Optional columns** `assignee_*`, `due_at`, `link`, `crossed_out_*`, `event_*`, `place_*` are left out of a shared list's full rows and first pushes until set. Clearing sends JSON `null`. The first share and the personal backup send sole-writer rows instead: every optional column, `null` when unset (§4.3, API_CONTRACT §5.2).
5. **Time values** are whole-second UTC `Z` strings. The delta filter is `updated_at=gt.<floor-second Z>`. Paging uses keyset `(updated_at, id)` with the raw server stamp, page size 500, and all pages are collected before applying.
6. **Cursor:** advance only to the max server `updated_at` of a completed pull. Never advance from realtime. An empty first pull stays full.
7. **No baseline means the server wins** for both item and list metadata. Seed baselines from the local copy for shared rows that have none, then force a full pull.
8. **Tombstones** beat unsent edits. Pending local deletes beat remote edits. There is no resurrection.
9. **Viewer and revoked copies** never write. A demotion drops unsent work and re-pulls.
10. **Deleting or leaving a whole list never tombstones its items.** An owner deleting a list first stops sharing, then soft-deletes the old id.
11. **Bounds:** 1000 / 10 000 / 200 scalars (grapheme-safe), amounts in `[0, 99 999 999.99]`, quantity `[0, 100 000]` (non-finite → 1), dates in `[0, 253 402 300 799]`. Fit locally before snapshotting. Reject NaN when encoding JSON.
12. **Attribution:** `added_by` only on insert, only a real name. `list-notify` only after that list's queued item writes have landed. Lowercase ids in `list-notify`. Android registers its device with `p_platform: "fcm"`.
13. **Trips (§11):** structure (`layout`, `parent_list_id`, `root_list_id`, `sort_order_in_parent`) is the owner's, one group; members always take the server's. List rows go parents first across POSTs. A stop is stored filed (`is_archived`, "In a trip") and its archive flags are never read; everyday surfaces use `isEverydayList`. Memberships, invites, members, presence and the feed are the root's. A plan's `list_id` never changes. A tree pull fetches live rows plus tombstones of known lists, and decides by absence only when complete and only for lists unchanged since its fetch began. On the owner's devices a stop gone from the tree is detached, never deleted, and a sub-stop whose parent hasn't arrived waits; only a tombstone deletes. Members keep only what the server has, judging absence only for lists the fetch asked about. Uploads read the row first and never revive a tombstone nor pull back a stop that lives elsewhere. A realtime row below a root with this account's `last_modified_by` starts a tree pull instead of being dropped. A backup sends the four structure nulls only for a list whose last backup from this device sent a shape.

---

## 11. Trips: trees of lists (holiday plan M5)

Design: `docs/plans/designs/M5-trips.md` §1, §3, §4; server: `supabase/migrations/20261107150000_trips.sql` (API_CONTRACT §2.1-§2.2). iOS: `ModelsTrip.swift` (`TripLayout`, `TripTree`, `TripTreeEdits`), `ServicesTripTreeSync.swift` (`TreePlan`, `TripTreeSync`, `ListDeleteQueue`), and the tree layer of `ServicesSharedListSyncEngine.swift`. Android ports them as `core/model` `TripLayout.kt` (and `ClearList.isItinerary`/`isTripNode`/`isStop`/`treeRootId`/`canShapeTree`/`isEverydayList`), `core/features-logic` `TripTree.kt` (`TripTree`, and `TripTreeEdits` as pure functions over immutable lists), `core/data` `TripTreeSync.kt`, `TripRepository.kt` and `SharedListSyncEngine.kt` (§11.9).

### 11.1 Model

- A **trip** is a list with `layout == "itinerary"`; **stops** have `parentListID` = the trip, **sub-stops** a stop (`ModelsList.swift`, the four optional fields after `reminderDate`). Every list below the top carries `rootListID` and `sortOrderInParent` (nil reads 0). At most 3 levels and 50 lists; one owner, who alone shapes the tree (`ClearList.canShapeTree`: personal, or `shareRole == "owner"`).
- Every stop is stored **filed**: `isArchived = true`, `archiveReason = "In a trip"` (`fileUnderTrip`, `ModelsTrip.swift`), so every surface that doesn't know trips skips it, in new and older builds. New code never reads a stop's archive flags. Orphans (`TripTree.orphans`: root or parent not on the device) show in the Archive (`TripTree.archiveShown`). Everyday surfaces check `ClearList.isEverydayList` (`!isArchived && parentListID == nil`; in a SwiftData predicate both terms), so a stop an older iPhone restored from its Archive stays out of them: `ContentView.activeLists` (widgets, Watch, Siri, AI export, Live Activity countdowns), reminders and recurring resets (`ServicesNotificationService.swift`), combine shopping, the receipt pickers. Android filters the same way.
- Items in trips are **plans** with the fourteen plan fields (`ModelsListItem.swift`, after `link`): `startAt`, `endAt`, `durationMinutes`, `dayDate` (`"yyyy-MM-dd"`, nil = Ideas), the six place fields (`ListItem.place`), `bookingRef`, `costMinor` + `currency` (integer minor units, ISO 4217), `travelModeToNext` (M6, no UI). All optional, nil defaults, never in `init` (CloudKit additive).
- Days are derived, never stored: `TripTree.zone(of:in:)` (the node's own zone, `TripTree.ownZone`: its **stored** place's zone, else its parent's, else the device's), `TripTree.days(of:in:)` and `tripDays(rootID:in:)` over `TripTime` (`UtilitiesTripDays.swift`). A stop's range is stored at local noon (`TripTime.noon`); `makeTrip` stores an existing list's event dates again at noon of the days they read as. The zone reads the stored place, not `effectivePlace`, so an older build's edit of the place text doesn't shift a node's days and times; on a shared trip the server clears the place fields at that edit (`20261107140000`) and the node then inherits its parent's zone (a known limit). `TripTreeEdits.movePlan` takes the trip's `lists` (no default), so an inherited zone never reads as the device's.

### 11.2 Wire groups and rows

- **Item groups** (`SyncedItemFields`, `ServicesSharedListItemMerge.swift:381-395`): times (`start_at`, `end_at`, `duration_minutes`, `day_date`), place (six `place_*`), cost (`cost_minor`, `currency`), `booking_ref`, `travel_mode_to_next`. Each through its `ServerBounds` rule on both sides (`setPlan`, `:423-439`; remote values re-bounded, so another writer's value never looks like a local edit). Merge (`:471-531`): each group as a whole. Full rows (`planBodyFields`, `:534-544`): a group only once any of it is set (the times group with explicit nulls). PATCH (`changes(since:)`, `:621-661`): a group whole when it differs; clearing sends nulls. `apply(to:)` (`:663-700`) compares instants in whole seconds. The echo hash combines every plan field (`ServicesSharedListSyncEngine.swift:2194-2228`).
- **Sole-writer rows** (the first share, the personal backup, and a tree's uploads) name all fourteen plan columns (`optionalColumns`, `:564-570`), null when unset. The first share's and the uploads' also name all four structure columns (`soleWriterStructureFields`, `ServicesListMetadataJournal.swift:117`), null when unset; the **backup's name them only once set** (`SupabaseRows.list(backup: true)`, `structureFields`): a device that hasn't yet received a move of a list into a shared trip would otherwise move it back out (the guard allows the owner). The exception (review 2, S3) is a list whose **last backup from this device** sent a shape: with none now, its row sends all four as `null` (`structureBackedUp: true`; §11.8). A list moved out of a personal trip keeps its `layout`, so its row carries all four (`parent_list_id`/`root_list_id` null) anyway; one also turned back into a plain list (no shape left) would otherwise keep its row live under the old root, counting toward that trip's `too_many` and refusing its new stops' backups.
- **Structure group** (`SyncedListMetadata`, `ServicesListMetadataJournal.swift:16-26`, `:76-128`): `layout` (`ServerBounds.layout`), `parentListID`, `rootListID` (lowercased), `sortOrderInParent` (clamped to ±1 000 000). Merged as a whole (`:165-189`); `changes(since:includeStructure:)` (`:192-198`) sends all four only when `includeStructure` (the owner) and the group differs, or on a first push once one is set. `SupabaseRows.list` adds the group only in the owner/personal branch (`ServicesSupabaseManager.swift:493-499`). `apply(to:)` applies it (`applyStructure`, `:245-253`).
- **`listBatches`** (`ServicesSupabaseManager.swift:1416-1452`), used by `upsertListRows` (`:1390`): rows in layers by their parent within the batch (a parent outside the batch counts as written: layer 0), each layer split by key set; a cycle (impossible) goes last. Item rows keep `columnGroups`.
- **Journal** (`ListMetadataJournal`, `ServicesListMetadataJournal.swift:258-389`): seeded baselines are marked (`seededKeys`, optional, so older journals decode), and `hasServerBaseline` (`:270`) is true only for a state the server was seen to hold (`receive`, `adopt`, `acknowledge`). `acknowledge(_:listID:storedShape:)` (`:345`) and `dropStructure` (`:364`) are the snap-backs of §11.6.

### 11.3 Units: which lists are trees

`rebuildSharedListCache` (`ServicesSharedListSyncEngine.swift:2075`) maps every synced shared list to its unit (`treeOf`): a stop whose root is a synced copy here belongs to the root's; anything else (a plain list, a trip, an orphaned stop) is its own. `sharedRootIDs` (the units) is what `reconcileAllShared` (`:1371`) pulls, through `reconcileUnit` (`:1389`): a top-level trip, or a top-level list with synced children (`isTreeRoot`, `:1636`), pulls as a tree; anything else as before. A fresh join learns the layout from its first pull and then pulls the tree.

### 11.4 Tree pull and `TreePlan`

`reconcileTree`: the root's row (revocation, metadata), then `fetchTree(rootID:knownIDs:)` (`TripTreeSync.treePath`: `GET grocery_lists?root_list_id=eq.<root>&or=(deleted_at.is.null,id.in.(<known>))&select=*&order=id.asc&limit=100`, where `<known>` is the unit's lists and the re-adoption candidates, lowercase, sorted, without the root; with none, `deleted_at=is.null`). Deleted stops pile up without bound (the server's `too_many` counts only live rows), so tombstones are fetched only for lists this device has. A full page (100 rows) is **incomplete** (`isCompletePull`): absence then decides nothing. The fetch's start is a generation (`beginTreePull`); lists with an event after it (confirmed by an upload's reply, adopted, added, removed, detached: `noteTreeEvent`) are `changedDuringPull`. On the owner's devices, the **re-adoption** pass runs next (§11.7), then `TripTreeSync.plan` (`ServicesTripTreeSync.swift`), applied by `applyTreePlan`, uploads awaited, then each live list's items, root first (`pullItems`).

| Local | Remote | Outcome |
|---|---|---|
| — | live | `create` (parents first): `adoptRemote` (`:1603`) — the server's metadata and shape, filed, the root's sharing, `adopt` as baseline, item baselines seeded, a full first pull; an existing copy (revoked, or iCloud's) is reused |
| live | live | `update`: `applyRemoteList` (`:1330`), where a non-owner's local shape is replaced by the server's before the merge; a copy whose role differs from the root's (a rejoin) is adopted anew |
| live | tombstoned | `remove`: deleted locally, no server writes, no item tombstones; its unsent edits and queued item edits go too |
| live, server baseline | absent | member: `remove`. **Owner: `detach`** — a personal top-level list with new ids (`TripTreeSync.detach`). On the owner's devices a local delete is mirrored by iCloud to the others, including the one whose moved-out copy it is, so only a tombstone deletes (deviation from design §4.4) |
| live, no server baseline (seeded counts as none) | absent | owner: `upload` (`uploadTreeLists`, checked first, below); **member: `remove`** (iCloud mirrors a member's copies to their other iPhone, and a demotion wipes baselines: a member keeps only what the server has) |
| changed during the pull | live or absent | nothing: the snapshot is older (a tombstone still removes) |
| — | tombstoned | nothing |
| live, its parent tombstoned in the pull | — | `remove` (and everything below a removed list) |
| live, its parent neither here nor in the pull | — | member: `remove`; **owner: nothing** — iCloud hasn't delivered the parent yet; a delete would be mirrored to the device that made it, an upload refused (`parent_missing`) |
| member: not asked about (not in the fetch's known ids) | absent, or its parent neither here nor in the pull | nothing (review 2, S2) |

**Members decide absence only for lists the fetch asked about** (`plan(asked:)`, the known ids of `treePath`; review 2, S2). A member's other iPhone adopts a new stop from a pull or realtime and iCloud mirrors it here; if that happens after this device's fetch began, the reply predates the stop's row, and removing it would be mirrored back to the other iPhone. The fix chosen of the two the review offered ("skip lists created after the fetch began" / "require absence in two pulls") is the first, read as *not asked about*: it needs no state across pulls, can't be fooled by two overlapping pulls (which would both count as "two pulls"), and doesn't delay removing a stop the server dropped. It is exact because a member's copies only ever come from the server: one the device had when the fetch began was on the server then, so its absence means the server dropped it; the owner's rules are unchanged (an upload reads the row first).

A realtime row runs the same plan with `complete: false`, which acts only on the row it names; its new stops' items are pulled at once (`TripTreeSync.itemPulls`). An update is merged (`applyRemoteList`) for a tracked copy with the root's role, else adopted anew (`TripTreeSync.updateAction`, `adoptRemote`).

**Uploads** (`uploadTreeLists`): first `fetchListRows(ids)` (`GET grocery_lists?id=in.(<ids>)&select=*`), then `TripTreeSync.uploadChecks` with each list's row and whether this device put it in the tree (**intended**: `pendingTreeUploads`, persisted at `clearlist.coopQueue.<scope>.treeUploads` as lowercase ids, an absent key decoding as none; set by `treeListAdded` and the re-adoption, cleared when the upload lands, the list is adopted, removed or forgotten):

| Row | Intended here | Otherwise |
|---|---|---|
| none | upload | upload |
| tombstoned under this root | remove locally (deletion wins) | remove locally |
| tombstoned elsewhere | new ids (`readoptedID`; children follow), then upload | wait |
| live under this root | upload | adopt the server's row (another device uploaded it after this pull's snapshot) |
| live elsewhere (another trip, top level) | upload (it moves) | wait (iCloud's copy of a stop another device moved out online, or of a move another device hasn't sent; iCloud or that device settles it) |

A list whose parent in the batch waits, waits; one whose parent is removed goes with it. The rows go as sole-writer rows through `upsertTreeListRows` (`POST grocery_lists?select=*`, `Prefer: resolution=merge-duplicates,return=representation`, batched parents first): a reply with `deleted_at` met a tombstone (merge-duplicates keeps it) and is removed locally, not accepted (`TripTreeSync.uploadRows`). A tree refusal of the bulk is retried row by row; refused rows are detached. Accepted lists' items go as sole-writer first-push rows (`ItemAttribution.firstPushRow`, which attributes an item without an adder to this device's display name and keeps it on the item: iOS writes the model, Android `setAddedBy`, review 2, S5).

### 11.5 Realtime

One channel per unit (`subscribe(to:)`, `:303`: presenters counted by the root; `channelRoot(of:)`, `:320`, is what a stop's screen reads members, presence and the feed from). Bindings `TripTreeSync.bindings(rootID:listIDs:isTree:)`: a plain list keeps the four single-list bindings byte for byte; a tree (`isTreeRoot`: a trip, **even without stops**, so its first stop's row arrives live; or a list with stops) binds `list_items` and `list_activity` with `list_id=in.(<live ids, lowercase, sorted>)`, `grocery_lists` `id=eq.<root>` and `root_list_id=eq.<root>`, and `list_shares` `list_id=eq.<root>`. `rebindTreeChannelIfNeeded` joins again when the bindings change (`needsRebind`: a stop added or removed, a list turned into a trip or back; a repeated join supersedes the old one; deviation: no `leave` first, so the socket stays up), and the channel then **owes a tree pull once the new join is acknowledged** (`TreeCatchUps`; `RealtimeChannel.onJoined`): a re-join isn't a reconnect, so `RealtimeClient` reports nothing missed, but events on any list during the switch, and a new stop's plans until it, are only in a pull. Rebinds run after `reconcileUnit`, `reconcileTree`, a stop add, delete or upload, a `layout` PATCH and a realtime row of the root or a stop. `handleRemoteChange` (`:1194`) routes by row (`TripTreeSync.route`): items to their list when it's in this unit, the root's row as before, a row below the root through the plan, activity into the root's feed. **A row below the root with this account's `last_modified_by`** isn't dropped as an echo (review 2, S4): it is this device's echo or another of this account's devices' write, and iCloud doesn't carry the latter when that device is an Android phone (an owner with an iPhone and an Android phone would miss their own stop changes live). It starts the unit's tree pull (`requestTreePull`: one at a time per tree; rows arriving during it owe exactly one more) instead of being applied. Of the review's two options ("apply own-account tree rows" / "start a tree pull") the pull is the safer: a lone row applied to a copy this device hasn't tracked yet (its own upload, whose reply the echo can beat) is adopted wholesale, overwriting edits made since the upload was sent, while the pull reads it against `changedDuringPull` (the upload's events are newer than its fetch) and merges tracked copies. Its cost is a pull per burst of own stop writes. Item rows and the root's own row keep echo suppression. The feed is fetched for every live list (`fetchActivity(listIDs:)`, `ServicesSupabaseManager.swift:1241`).

### 11.6 Outbound and refusals

- **Structure** goes only from the owner (`sendListMetadata`, `:1044-1086`). A PATCH with structure columns asks for `select=id,layout,parent_list_id,root_list_id,sort_order_in_parent` and returns it (`patchListMetadataRow`, `ServicesSupabaseManager.swift:1365`): a stored shape that differs from the sent one (a corrected root, a kept layout) is applied locally and becomes the baseline (`snapBackStructure`, `:1089`). A **refusal** (HTTP 400 whose body has `code` 23514 and a message starting `clearlist_tree:`, `SupabaseError.isTreeRefusal`/`treeRefusalHint`, `:600-617`) drops only the shape (`dropStructure`), re-sends the rest, and schedules the unit's pull. Any other error keeps today's behaviour.
- **New stops** (`treeListAdded`): intended (`pendingTreeUploads`) and noted (a pull under way ignores its absence), then uploaded at once on a shared trip through the checks of §11.4 (sole-writer rows, parents first), then their items as sole-writer first-push rows (failed, the first full pull pushes them); a refused upload detaches the stop (`detachRefusedStop`), never retried.
- **Deleting a stop** (`treeListsWillBeDeleted`, before the local subtree delete; `TripTreeSync.stopDelete`): one `QueuedListDelete` for the top, **always** (a device's journal says nothing about another owner device's upload; a row the server never had answers 204), persisted at `clearlist.coopQueue.<scope>.listDeletes`; sent as `PATCH grocery_lists?id=eq.<stop>` `{"deleted_at": <queued instant>}` (`softDeleteListOnly`). 2xx done, 401/408/409/429/5xx/offline kept, other 4xx dropped (`sendQueuedListDelete`). `flushQueues` order: metadata, list deletes, item deletes, upserts.
- **Plans** use the item paths; moving one between stops is a copy plus a delete (`TripTreeEdits.movePlan`), keeping the local time of day (`TripTime.moveTime`).
- **Alerts:** no "collected" alert for a trip node's plans (`SharedListSyncEngine.alerts(in:)`, `:810`).
- **Moving a stop out of a shared trip** (`moveStopOutOfSharedTrip`, `:865`): online only; the PATCH, then the local detach.

### 11.7 Lifecycle (tree-wide)

`shareList` on a trip node shares the root's tree (`shareTree`): sole-writer rows parents first, the root's owner membership, then a clean-up of live rows under the root the local tree doesn't have (`fetchTree(root, knownIDs: [])`, `TripTreeSync.shareCleanup`; deviation, the backup never deletes): a personal list of this account on the device (moved out since its backup) → its sole-writer row with its own shape, cut to the server bounds where it's kept first (`fitServerBounds` on the model; Android `fitListToServerBounds`, review 2, S5), so the row is what the device holds (a tree refusal leaves it); a shared copy on the device in another of the owner's trips (moved there, upload pending) → its upload there now, intended; a row no list on the device has (deleted while the trip was personal) → tombstoned. A list on the device is never tombstoned. Then every list's items, every list marked shared (stops stay filed), the root's channel.

**Re-adoption** (owner, each tree pull; `readoptCandidates`, `readopt`): a personal list of this account (or unassigned) under the shared root is a stop another owner device made while the trip was personal there, brought by iCloud after the share; never uploaded or pulled, it would be invisible to members and an orphan after Stop Sharing. It takes the root's sharing, stays filed, and becomes intended; one whose row the pull shows tombstoned (the clean-up tombstoned what the sharing device didn't have) takes new ids first, for it and its items, children following: `TripTreeSync.readoptedID`, a name-based UUID (version 5 layout: SHA-256 of `"clearlist.readopt." + <lowercase id>`, first 16 bytes, version nibble 5, RFC 4122 variant), so every device (Android too) derives the same and two devices never make two stops. Only candidates the pull's fetch asked about are re-adopted. Known limit: a stop deleted on one owner device while another still holds it as personal (iCloud lag) can come back this way. `stopSharing` (`:584`) unshares the root and re-ids the whole tree (`TripTreeEdits.reidentify`, parent/root rewritten). `deleteList` on a root deletes the tree after Stop Sharing and the root's soft delete (the server deletes the stops and their plans); on a stop of a shared trip it deletes that stop (owner) as above. `leaveList` leaves the root and deletes the tree. `handleRevocation` (`:1360`) revokes every list of the unit (`TripTreeSync.revoke`: root archived, stops filed). Role changes reach every list (`setTreeShareRole`, `:1503`). `activateSharedCopy` keeps stops filed (`showActivatedCopy`, `:1486`).

### 11.8 Personal backup

`SupabaseSyncService.backedUp` (`ServicesSupabaseService.swift:83`): eligible top-level roots (not archived, not templates), each followed by its eligible live stops by depth whatever their archive flag; never an ineligible trip's stops or an orphan. Rows are sole-writer rows, but the structure columns go only once set (§11.2), or as four `null`s when this device's last backup of the list sent a shape (review 2, S3). The ledger (`clearlist.backup.<scope>.fingerprints`) records that: a fingerprint of a row with a shape is prefixed `tree:` (`Snapshot.structureMark`; base64 has no `:`, and fingerprints from before read as shapeless, so they never cause nulls), and `backupSnapshots` builds each snapshot against its list's last fingerprint (`Snapshot(_:userID:previous:)`). The hash is of the row without the nulls, so once they've landed the next backup's row (without them) is unchanged and isn't sent again. Only this device's own last backup counts: a device that never backed the list up with a shape, or hasn't received the shape yet, still never sends nulls (finding 8). `upsertListRows` sends rows parents first. Known limit: a device whose copy of a stop is still under a personal trip (it hasn't yet received the stop's move into a shared trip) backs that stale shape up and moves the row back; only a server-side rule could tell a backup's upsert from a deliberate move.

### 11.9 Android

Ported line for line, with the iOS file:line in each comment; the pure decisions are the same functions under the same names, and the tests are the iOS suites under the same names (`core/data` `TripSyncTest` 27, `TripTreeSyncScenarioTest` 13, `TripTreeEngineTest` 11, `SharedListSyncEngineTreeTest`; `core/features-logic` `TripTreeTest`; `core/data` `TripRepositoryTest`; `core/sync` `PlanBoundsTest` 6; `core/network` `SupabaseRestTreeTest`; `core/database` `ClearlistMigrationsTest`, `RoomSharedListStoreTest`).

- **Model and storage.** `ClearList.layout`/`parentListId`/`rootListId`/`sortOrderInParent` and the fourteen `ListItem` plan fields (`dayDate` kept as the wire string, `costMinor: Long`); Room version 5 (`ClearlistMigrations.MIGRATION_4_5`: four `lists` columns with indices `(accountScope, rootListId)` and `(accountScope, parentListId)`, fourteen `list_items` columns, all null for existing rows). `SharedListStore.listsInTree`, `saveLists`, `deleteSubtree` and `rekeyTree` are each one transaction (`RoomSharedListStore`).
- **Wire.** `SyncedItemFields` plan groups, `SyncedListMetadata` structure group, `ListMetadataJournal.acknowledge(entry, listId, storedShape)`/`dropStructure`, `RemoteListShape`, `SupabaseRows.list(backup = true)`/`listBatches`, `ServerBounds` plan rules (code-point scans; Unicode White_Space spelled out, as `Character.isWhitespace` differs), `fitServerBounds` for plans and the list's layout and order.
- **Engine.** `SharedListSyncEngine`: `treeOf`/`sharedRootIds`, `reconcileUnit`/`reconcileTree`/`applyTreePlan`/`pullItems`, `readopt`, `uploadTreeLists`, `treeListAdded`, `treeListsWillBeDeleted`/`deleteStop`, `moveStopOutOfSharedTrip`, `shareTree`, tree-wide `leaveList`/`stopSharing`/`deleteList`/`handleRevocation`/role changes, `snapBackStructure`, the tree channel with `RealtimeChannel.onJoined` and `TreeCatchUps`, and `alerts`/`showActivatedCopy`. Queues persist at `clearlist.coopQueue.<scope>.listDeletes` and `.treeUploads`.
- **Deviations.** `TripTreeSync` lives in `core/data`, not `core/sync`: it reads `TripTree` (`core/features-logic`), `SupabaseError` and `RealtimePostgresBinding` (`core/network`), which `core/sync` can't depend on; `treePath`/`isCompletePull` are `SupabaseRest`'s, which builds the request, and `TripTreeSync` forwards them. A channel's bindings read the live lists from `treeOf` (which every adopt, upload, remove and detach keeps) instead of the store, so a join is built without a database read; iOS reads the same lists from SwiftData. Stop Sharing, a detach and a re-adoption re-key rows in one `rekeyTree` transaction where iOS re-ids models in place; screens follow the new id through `SharedListSyncEngine.rekeyedId`. Android has no iCloud, so its stops arrive only through a tree pull (members) or are made here (the owner); the iCloud rows of §11.4 still answer as on iOS for the same inputs.
- **Everyday lists.** `isEverydayList` filters Home and its templates and archive count (`HomeContent`), the Room queries behind Home, the widgets, the watch, App Actions, the AI export and share imports (`ClearListDao.observeHomeLists`/`observeTemplates`/`observeScheduledLists`, `ListItemDao.observeOpenDueItems`), reminders, resets and due reminders (`ListSchedule.dueReset`, `ListNotifications.reset`/`reminder`/`remindsHere`), countdown notices (`EventCountdownNotices`), combine shopping (`CombinedShopping.combinable`), Buy Again (`BuyAgainSheet`) and the receipt target (`ReceiptMatching`); the Archive lists roots and, given every list, orphans (`ArchiveContent.of(allLists:)`, `TripTree.archiveShown`).

### 11.10 The engine harness (review 2, S1)

The tree layer's decisions are pure, but the glue that applies them had no test: deleting it left both suites green. Each line below now has a test, on both platforms under the same name (§9.16 `TripTreeEngineTests.swift`), that fails when it is deleted.

- **iOS:** `SharedListSyncEngine(supabase:realtime:connectsRealtime:)` builds an engine over `SupabaseManager(transport:session:)`, whose transport is `TreeServer` (`ClearlistTests/TripTreeEngineTests.swift`: PostgREST's answers for the tree layer's requests, in memory; a tree fetch that can be held after reading its rows; tree refusals by id), and a `RealtimeClient` that is never configured, so channels register and join without a socket and the test delivers their events itself (`RealtimeChannel.onPostgresChange`, `onJoined`). Every list each test makes belongs to a fresh account scope, whose UserDefaults keys the suite removes. The engine checks visibility against its own manager (`isVisible(in: supabase.accountScope)`, not `isVisibleToCurrentAccount`, which reads `SupabaseManager.shared`); `settle()` awaits every launched operation and the debounced push; `boundBindings(_:)`, `treeUploadIntents` and `hasServerBaseline(_:)` read state; `reconcileUnit(_:)` is internal.
- **Android:** `TripTreeEngineTest` drives `SharedListSyncEngine` through `FakeBackend` (whose `treeGate` holds a tree fetch after it has read its rows, and `listRowsLand` stores `upsertListRows`' rows as PostgREST would) and a fake socket whose `receive` delivers frames (`phx_reply` acknowledgements and `postgres_changes`) through the real `RealtimeClient`.

Mutations (each line deleted or made inert alone; the tests that then failed):

| # | Line (both platforms unless marked) | Mutation | iOS: failing tests | Android: failing tests |
|---|---|---|---|---|
| M1 | `applyTreePlan(…, since: started)` in `reconcileTree` | `started` dropped | `aPullOlderThanAnUploadKeepsTheStopItConfirmed` | a pull older than an upload keeps the stop it confirmed |
| M2 | `onJoined` catch-up pull (`openChannel`) | closure deleted | `aTripsChannelRejoinsAndCatchesUpOnlyWhenItsBindingsChange` | a trip's channel rejoins and catches up only when its bindings change |
| M3 | item pulls after a realtime create (`.treeList`) | loop deleted | `aStopCreatedLiveArrivesWithItsPlans` | a stop created live arrives with its plans |
| M4a | `uploadChecks` dispatch: `.upload` | nothing sent | `aListMovedInOverATombstoneElsewhereGoesUpUnderNewIDs`, `aPullOlderThanAnUploadKeepsTheStopItConfirmed`, `aRefusedStopUploadIsDetachedNotRetried`, `aStopICloudBroughtAfterTheShareIsReadoptedAndUploaded`, `sharingATripCleansUpRowsItsTreeNoLongerHas` | a list moved in over a tombstone elsewhere goes up under new IDs, a pull older than an upload keeps the stop it confirmed, a refused stop upload is detached not retried, a stop added to a shared trip is uploaded with its items, a stop iCloud brought after the share is readopted and uploaded, sharing a trip cleans up rows its tree no longer has |
| M4b | `uploadChecks` dispatch: `.reidentify` → `reidentifyForUpload` | nothing sent | `aListMovedInOverATombstoneElsewhereGoesUpUnderNewIDs` | a list moved in over a tombstone elsewhere goes up under new IDs |
| M4c | `uploadChecks` dispatch: `.adopt` | not adopted | `aStopAnotherDeviceUploadedFirstIsAdoptedNotSent` | a stop another device uploaded first is adopted not sent |
| M4d | `uploadChecks` dispatch: `.remove` | not removed | `aStopTombstonedUnderItsTripIsRemovedNotUploaded` | a stop tombstoned under its trip is removed not uploaded |
| M4e | `uploadChecks`' `intended` (`pendingTreeUploads`) | always false | `aListMovedInOverATombstoneElsewhereGoesUpUnderNewIDs`, `sharingATripCleansUpRowsItsTreeNoLongerHas` | a list moved in over a tombstone elsewhere goes up under new IDs, sharing a trip cleans up rows its tree no longer has |
| M4f | `reidentifyForUpload`: children follow the new id | deleted | `aListMovedInOverATombstoneElsewhereGoesUpUnderNewIDs` | a list moved in over a tombstone elsewhere goes up under new IDs |
| M4g | upload reads the rows first (`fetchListRows`) | no rows | `aListMovedInOverATombstoneElsewhereGoesUpUnderNewIDs`, `aStopAnotherDeviceUploadedFirstIsAdoptedNotSent`, `aStopTombstonedUnderItsTripIsRemovedNotUploaded` | a list moved in over a tombstone elsewhere goes up under new IDs, a stop another device uploaded first is adopted not sent, a stop tombstoned under its trip is removed not uploaded |
| M5a | `readopt` in `reconcileTree` | deleted | `aStopICloudBroughtAfterTheShareIsReadoptedAndUploaded` | a stop iCloud brought after the share is readopted and uploaded |
| M5b | re-adoption candidates fetched with the tree | none | `aStopICloudBroughtAfterTheShareIsReadoptedAndUploaded` | a stop iCloud brought after the share is readopted and uploaded |
| M6a | share clean-up: `.reshape` upsert | deleted | `sharingATripCleansUpRowsItsTreeNoLongerHas` | sharing a trip cleans up rows its tree no longer has |
| M6b | share clean-up: `.upload` under the other trip | deleted | `sharingATripCleansUpRowsItsTreeNoLongerHas` | sharing a trip cleans up rows its tree no longer has |
| M6c | share clean-up: `.tombstone` | deleted | `sharingATripCleansUpRowsItsTreeNoLongerHas` | sharing a trip cleans up rows its tree no longer has |
| M7a | `detachRefusedStop` for refused rows | not called | `aRefusedStopUploadIsDetachedNotRetried` | a refused stop upload is detached not retried |
| M7b | `detachRefusedStop` detaches | detach deleted | `aRefusedStopUploadIsDetachedNotRetried` | a refused stop upload is detached not retried |
| M8 | `needsRebind` guard in `rebindTreeChannelIfNeeded` | deleted | `aTripsChannelRejoinsAndCatchesUpOnlyWhenItsBindingsChange` | a trip's channel rejoins and catches up only when its bindings change |
| M9 | S2: `asked:` passed to the plan | nil | `aMemberKeepsAStopICloudBroughtDuringAPull` | a member keeps a stop iCloud brought during a pull |
| M10 | S4: own-account tree row → `requestTreePull` | not called | `anOwnAccountStopRowPullsTheTree` | an own account stop row pulls the tree |
| M11 | S3: nulls when the last backup sent a shape | never | `aBackupClearsAShapeOnlyItLastSent` | a backup clears a shape only it last sent |
| M12 | S5: reshape cut where it's kept (`fitServerBounds` / `fitListToServerBounds`) | uncut | `sharingATripCleansUpRowsItsTreeNoLongerHas` | sharing a trip cleans up rows its tree no longer has |
| M13 | S5: `uploadItems` keeps the adder (`setAddedBy`) | deleted | — (none: iOS's `firstPushRow` writes the model) | a list moved in over a tombstone elsewhere goes up under new IDs |

No mutation left both suites green. `needsRebind` itself stays `bound != wanted`; its test is now the engine's (M8), not a restatement of `!=`.

## 12. Shared bills (holiday plan M7)

Design: `docs/plans/designs/M7-bills.md` §7. iOS: `SharedBills` (`ServicesSharedBills.swift`), the engine's glue in `ServicesSharedListSyncEngine.swift` (`treeBindings`, `refreshBills`, `catchUpBills`, `billsBecameAvailable`, `handleRemoteChange`). Wire patterns: API_CONTRACT §4.2 (bindings), §5.20 (REST and the iOS client), §3.10 and §3.12 (scan and announcement).

### 12.1 Model

- **Shared-list bills are server rows, not SwiftData** (design D6): the device keeps a read cache and an outbox. Other people's financial details never reach the user's iCloud, and there's no three-way merge: a claim is an absolute value per (`line_id`, `participant_id`) row, and edits are field-level PATCHes (per-field last writer wins, like list metadata, §5).
- **Personal bills** (a personal list's, or Receipts ▸ Split a Bill) are SwiftData models (`ModelsBill.swift`) in the user's CloudKit store, written at once by `LocalBillStore`; they never use the outbox, never reach our server and aren't in the personal backup (§8 of API_CONTRACT). A personal list shared later keeps its bills personal; stopping sharing hides the list's server bills (design §1.2).
- Both stores implement `BillStore` (`ServicesBillStore.swift`) and apply `BillRules` before a change, so a screen behaves the same on either.
- **What's shown** = the server's rows per list (pull, realtime, accepted writes) ⊕ the unsent ops, recomputed after every change (`rebuild`): at once for this device's changes and a pull's, and for realtime rows once their burst has passed (`rebuildAfterBurst`: 50 ms after the burst's first row, so a bill made on another phone, about 70 rows, rebuilds its list and tells its screens once, and a longer burst at most every 50 ms). Every read rebuilds the lists realtime rows changed first (`catchUp`), so nothing reads them stale; only telling the screens waits. A list forgotten, or an account changed, mid-burst waits for nothing. Rows are keyed by their own `list_id`: a trip's stop has its own bills, which ride on the trip's channel.
- **Marks in snapshots** (holiday M9.10, §12.10): a `bill_claims` row with `parts > 0` is a claim; one with `parts == 0 && had_none == true` is a mark ("I didn't have any"); an absent `had_none` reads as false. A claim clears a mark (a claim wins, §12.5). Shared bills keep marks in the same rows and cache. Personal bills keep them in Room's `bill_claims.hadNone` (Room v8, `MIGRATION_7_8`) and, on iOS, in `BillClaim.hadNone` (CloudKit field `CD_hadNone`, an owner step).

### 12.2 Lifecycle

| Event | What happens |
|---|---|
| Engine `configure` (signed in) | after the first reconcile, `probeIfNeeded` (`GET bills?select=id&id=eq.00000000-0000-0000-0000-000000000000`, a primary-key lookup that matches nothing, once per session; unknown answers are asked again) |
| Probe says available | `onAvailable` → every open channel joins again with the five bill bindings, its bills are pulled; the outbox flushes |
| A list's channel opens | after `reconcileUnit`, its unit's bills are pulled (`refreshBills(of:unlessPulledAfter:)`: the root and its live stops in one pull), unless a pull of them started since the channel's join (the **pull mark**, below) |
| A rebind's join is acknowledged (`onJoined` catch-up) | the unit's bills are pulled with its tree |
| Realtime reconnect | `catchUpBills`: probe if unknown, pull every open channel's bills, flush |
| Foreground | the outbox flushes |
| A bill screen, or a shared list's screen, opens | `open(listID:)`: the cache shows at once if nothing's in memory; probe, pull unless one started since the call (the pull mark), flush |
| An op is refused | dropped, the list pulled, `lastError` set unless the account changed meanwhile |
| A restore (`PATCH bill_participants {deleted_at: null}`) is accepted | the list is pulled: the server trimmed the returning place's claims in that statement, and their rows weren't returned (§12.5) |
| Removed from a list (revocation), or leaving it | `forget(listIDs:)` for the unit's lists: their bills go from memory, the cache file and the outbox; a pull or send under way for them brings nothing back (M7 review N8; `ServicesSharedListSyncEngine.swift:706-707`, `:1570-1580`; `ServicesSharedBills.swift:1575-1591`) |
| Sign-out, account switch | `resetForAccountTransition`: cache directory and outbox file deleted, memory cleared, availability forgotten; `forgetOpenRequests` forgets `clearlist.openListID` **and** `clearlist.openBillID` (M7 review N8; `ServicesSupabaseManager.swift:744`, `:750-755`) |
| Account deletion | `removeDeletedAccountData(scope:)`: the same for that account; personal bills stay (design §1.8) |

### 12.3 Availability

`BillWire.availability(status:data:)`: 2xx → available; 404 `PGRST205` or 400 `42P01` → unavailable for the session (no bindings, `canCreate` false, changes refused with `.unavailable`); anything else → unknown (nil), asked again on reconnect or a bill screen. Bindings are added by `treeBindings` only while available, so a new build on a server without the migration never asks Realtime for a table it doesn't publish. While unknown (a launch offline), bills already in memory or the cache can still change; their ops wait for the probe.

**The extras probe** (holiday M9.9 and M9.10, §12.10): `GET /rest/v1/bills?select=receipt_id&id=eq.00000000-0000-0000-0000-000000000000`, once a session after the bills probe answers available. 2xx → extras available; `400` with code `42703` (the server lacks `20261107200000`) → unavailable for the session; anything else → unknown, asked again at the next reconnect or bill screen. Grocery splits and the marking UI show only while extras are available; cached marks still show as captions. The probe runs in one job, bills, then balances, then extras. An answer that only brings the extras (bills and balances already known) **rebinds nothing and pulls nothing**: `onAvailable` stays quiet (iOS's `probeIfNeeded` guard; Android's `extras wait for the probe`). `resetForAccountTransition` forgets it with the bills probe.

### 12.4 Pull

Five parallel paged GETs over the unit's lists (`eq.` for one, `in.(…)` for several), 500 rows a page (`SupabaseManager.itemPageSize`), ids ascending, claims by (`line_id`, `participant_id`) with an `or=` keyset. Each list's rows are replaced (a pull is what heals anything else), then everything that reached the device while it ran is **replayed over it by the echo rule** (§12.6): realtime changes, key-only DELETEs, and the rows of writes accepted during the pull (`accept` appends them to the pull's buffer), so a write accepted mid-pull isn't lost to the older read; a row the stamp can't order is applied as it came, with no further pull. Then the cache is written (`refresh(listIDs:unlessPulledAfter:)`, `ServicesSharedBills.swift:1368-1430`). A list being pulled is pulled once more after, not concurrently. Each pull holds a token per list (`pullsRunning`): a list forgotten while its pull ran (§12.2) isn't put back.

**The pull mark** (M7 review N9; `:1355-1356`): `pullCount` counts pulls as they start and `pullStarts` keeps each list's latest. `pullMark()` reads the count; `refresh(…, unlessPulledAfter: mark)` skips a list whose pull started after the mark. The engine takes a mark before it joins a list's channel and passes it to the channel's catch-up (`ServicesSharedListSyncEngine.swift:423-434`); `open(listID:)` takes one when it's called. Whichever starts second skips, so opening a shared list (whose screen calls `open`) pulls its bills once.

**The claims pull has no `parts` filter** (holiday M9.10, §12.10): `bill_claims?list_id=…` pages every row, marks included, keyset by (`line_id`, `participant_id`). A pull replaces the held rows, so a `parts=gt.0` filter would drop every mark. A row with `parts > 0` is a claim; `parts == 0 && had_none == true` a mark; anything else nothing. The unfiltered pull works against servers with and without `20261107200000` (rows without the column read as false) and needs no probe; it adds only the `parts = 0` rows that unclaims leave.

### 12.5 Outbox

`Application Support/bill-outbox.json` (`{"v":1,"scope","ops":[…]}`; API_CONTRACT §5.20). Kinds: `insert` (bill, settlement), `insertMany` (participants, lines), `patch`, `claim`, `notify`. Optimistic: each change is applied in memory and queued.

- **Coalescing:** a patch merges into the bill's last waiting op when it writes the same row, was never sent and isn't in flight (the payer never merges into an insert); a claim replaces the waiting claim of its pair in place unless an op on that line came after it (then it moves to the end). **The barrier rule** (M7 iOS client review S1; `isBarrier`, `ServicesSharedBills.swift:897-905`; `enqueue`, `:907-960`): a patch whose body has a `status` or `deleted_at` key (close, reopen, a tombstone, a restore's `null`) merges into nothing and nothing merges into it, because `bills_guard` judges a write by them: a closed bill changes only in a write that reopens it, and the write that deletes a closed bill may change nothing else (`20261107160000_bills.sql:283-295`). So an offline Reopen → Edit → Close goes as three PATCHes, each one the guard accepts.
- **Sending:** FIFO, one at a time. **Every write asks for its stored row back** (`return=representation`; the Prefer headers are API_CONTRACT §5.20), so the device holds the server's stamp of what it wrote. 2xx → the server's state: the returned rows by the echo rule (§12.6), and the op itself for what the reply didn't carry (an insert's rows ignored as duplicates: already there; nothing held is overwritten; `accept`, `:1194-1217`); a PATCH that returns no row was refused by RLS. 401 → refresh once; network, 408, 425, 429, 5xx → stop and back off 1, 2, 4, 8, 16, 30 s, then 30 s. Other statuses → drop, pull, and explain, unless the account changed meanwhile (the lease is checked after the pull, and the flush stops: M7 review N5; `refuse`, `:1224-1267`). The explanation reads the line's name as the user last saw it, before the pull:
  - a claim's `23514` whose message starts "The line was removed", or whose line the pulled bill no longer has → "<line> was removed from the bill." ("This line" when it can't be named; M7 review N1);
  - a claim's `23514` "Someone already claimed the rest of this line", or one without a message → "Someone already claimed the rest of <line>.";
  - a line edit's `23514` "More of this line is claimed than its quantity" → "Unclaim some of <line> first." (M7 review N2);
  - otherwise "This bill is closed." when the pulled bill is closed, else "You can't change this bill.".

  The guard messages are `20261107160000_bills.sql:536`, `:542`, `:370`. A refused bill insert drops the bill's other ops. A reply under a lease that's gone is neither applied nor retried.
- **Mark op** (holiday M9.10): a `claim` op on the pair whose body is `{line_id, participant_id, parts: 0, had_none: <bool>}`, sent as `POST bill_claims?on_conflict=line_id,participant_id` with `Prefer: resolution=merge-duplicates,return=representation`. Plain claims and unclaims keep M7's body `{line_id, participant_id, parts}` and never carry `had_none`: the server clears a mark itself when parts > 0, and an unclaim must not touch a mark. Coalescing is as above: the pair's last op replaces the waiting one in place, so a mark after a claim is one op. Taking a mark back is `had_none: false`, which needs only the right to claim for that place.
- **Grocery split refusals** (holiday M9.9). A `bills` insert refused with `23505` whose body carries `receipt_id` is `alreadySplit`: "This receipt is already split." The bill's other ops are dropped with it and the list is pulled, so the split the server kept appears. Key on the code and the body, never on `details`. Any other `23505` keeps its M7 meaning (on a participants insert, a duplicate member) or reads "You can't change this bill.". A mark refused with `42501` reads "You can't change this bill." (the UI never offers the forbidden case). **After a save**, an `alreadySplit` refusal does not leave the split sheet on a claim screen for a bill that is gone: the sheet says "This receipt is already split." and offers Open Split for the kept split, then OK (§12.10).
- **Duplicate member** (`23505` on a participants insert): refetch the bill's participants, remap the local id to the server's in every later op, restore a removed server place with `deleted_at: null` (a barrier), send the rest. **The pull comes after a re-join**: when the remap queued a restore, the list is pulled once the restore is accepted (`accept`), since `bill_participants_guard` trims the returning place's claims to what's left in that statement and those rows aren't returned; a pull sent alongside the restore would read them untrimmed. A remap that queued no restore pulls at once (`remapDuplicateMembers`, `:1122-1163`).
- **Announcement** (`notify`): queued after the inserts when `needsAnnouncement` (§3.12 of API_CONTRACT); a 429 defers it (`notBefore`) once, other ops continue; any other answer removes it silently.

### 12.6 Realtime

`SharedBills.apply(change)` (`ServicesSharedBills.swift:1489-1516`): into the row's list (only lists already pulled; rows during a pull are also buffered for replay) by **the echo rule**; a DELETE's key removes the row wherever it's held. Undecodable rows are skipped (DEBUG logs the table only).

**The echo rule** (M7 iOS client review S2; `BillWire.order`, `:219-253`; `applyServerRow`, `:1518-1529`) applies to every row from the server: a realtime change, a row replayed after a pull, a write's returned row. Its stamp is `updated_at`, which every bill table's guard sets with `clock_timestamp()` under the row lock, so one row's stamps follow commit order (`20261107160000_bills.sql:243-248`), and which clients never send. The incoming row against the row held from the server for the same key:

| Stamps | Order | What happens |
|---|---|---|
| nothing held, or the incoming stamp is later | `newer` | applied |
| the incoming stamp is earlier | `older` | ignored (a late row the held one supersedes) |
| the same stamp, the same values on every column both carry | `same` | nothing (a write's own echo) |
| the same stamp, other values | `tied` | applied, then the list is pulled |
| a stamp missing on either side | `unordered` | applied, then the list is pulled |

Stamps are compared as integer microseconds since 1970 (`BillWire.stamp`, `:159-217`; `SupabaseTimestamp` keeps only milliseconds): `T` or a space before the time, 1–6 fractional digits, `Z` or an offset of ±HH, ±HHMM or ±HH:MM; anything else reads as missing. Values are the same when numbers match by value, timestamps by instant, ids in any case, and null only null (`sameValues`, `:255-271`). A pull the rule asks for is launched once per list however many rows ask (`requestPull`, `:1358-1366`), and none is asked for during a pull's replay. Who wrote the row no longer matters (`last_modified_by` isn't read): the old rule, "ignore a row this account last modified that's already held", hid the server's own corrections (a returning place's claims, trimmed in its user's statement) and let a late, older event overwrite a newer write. Tombstones and claims of 0 are held like any row (the snapshots skip them), so their stamp keeps ordering later rows: a late, older edit can't bring a removed line back.

Marks (holiday M9.10) add nothing to this rule: a `bill_claims` row with `parts = 0` is held like any row, so a mark that arrives in realtime is ordered by its stamp like a claim, and §12.1 decides what each held row shows.

### 12.7 Conflicts

Design §7.5: different claim rows never conflict; the last unit taken twice is queued by the server's line lock and the second gets `23514` (dropped, explained, pulled); a manager and the claimer on one row: last writer wins; two managers: per-field last writer wins; an edit after close is refused and dropped ("This bill is closed."); a quantity cut below its claims is refused locally first (`unclaimFirst`); a removed participant's claims count as unclaimed and later ops for them are refused and dropped.

### 12.8 Android

`core/data` `SharedBills.kt` ports `SharedBills`, `BillOp`, `BillTables` and `BillWire` (with `BillWire.stamp`, `Order`, `order` and `sameValues`) under the same names, with `BillOutbox` (`filesDir/bill-outbox.json`) and `BillCache` (`cacheDir/bills/<list>.json`) for the two files, byte for byte iOS's shapes. State is `StateFlow`s (`isAvailable`, `lastError`, …); a list's bills, settlements, templates and declined payments are read now through `billsNow`, `billNow`, `settlements`, `recurrences` and `declined` (each catching up first), and `billsByList`, `settlementsByList`, `recurrencesByList` and `declinedByList` are the `Flow`s that tell the screens (iOS keeps the dictionaries private for the same reason); the store calls (`BillStore`, `BillStore.kt`) are `suspend`, because a list's role is read from Room (`SharedBills.listRole`, set by the engine) and personal bills are Room's (`core/database` `RoomBillStore`, the port of `LocalBillStore`). The REST calls are `SupabaseRest.billRequest` (status and body whatever the status; a 401 refreshes the session once), `insertBillRow(s)` (one POST per column group), `patchBillRow`, `upsertBillClaim`, `probeBills`, `fetchBillParticipants` and `fetchBillRows` (the paged pull); the bindings are `CoopChannel.billBindings`; the engine's glue (`treeBindings`, `refreshBills`, `catchUpBills`, `billsBecameAvailable`, `handleRemoteChange`, and the account lifecycle's `suspend`/`resetForAccountTransition`/`removeDeletedAccountData`) is in `SharedListSyncEngine.kt` as on iOS. A bill alert's tap opens `clearlist://list?id=<LIST>&bill=<bill>` (`SharedListPush.link`), which stores `AppSetting.OPEN_BILL_ID` before `OPEN_LIST_ID`, as iOS stores `clearlist.openBillID`.

The M7 sync fix (iOS 97e26e6e) on Android: the echo rule is `BillWire.order` and `SharedBills.applyServerRow`; `SupabaseRest.insertBillRows` returns every column group's reply so `SharedBills.sendGroups` can collect their rows; the refusal texts are `BillStoreError.LineRemoved`/`Claimed`/`UnclaimFirst` told apart by `SharedBills.LINE_REMOVED_REFUSAL`, `CLAIMED_REFUSAL` and `QUANTITY_BELOW_CLAIMS_REFUSAL` (pinned to iOS by `IosBillSourcesTest`); the pull mark is `SharedBills.pullMark()` with `refresh(listIds, unlessPulledAfter)`, taken by `SharedListSyncEngine.openChannel` before `realtime.join`; `forget(listIds)` is called by `leaveList` and `handleRevocation`; the account transition's `SharedListAccountTransitions.forgetOpenRequests` clears `OPEN_LIST_ID` and `OPEN_BILL_ID`; `AuthClient.startNewAccountGenerationForTesting` is the tests' account switch. A shared list's screen calls `SharedBills.open(listId)` as iOS's does (`ViewsListDetailView.swift:333`); the engine's catch-up and the screen's open share one pull. `SharedBillsTest` ports the 40 iOS tests under their names, over a stub that refuses as the bills guards do.

### 12.9 Balances, settlements and recurring bills (holiday plan M8, design §8)

The M8 server is `20261107170000_balances.sql`, the `fx` function and list-notify's `settlement` kind (API_CONTRACT §1.8, §2.11, §2.12, §3.17–3.19, §5.21). iOS's port is `ServicesSharedBills.swift`, `ServicesFxRates.swift`, `ServicesPaymentLinks.swift` and the engine's bindings; Android's is `SharedBills`, `FxRates`, `PaymentLinks`, `BalanceActions` and `BillDao` (Room v7, `bill_settlements` gains `groupId`, `paidAmountMinor`, `paidCurrency`, `fxDate`). The rules, with their tests under §9.18:

- **Availability.** After the bills probe (§12.4), `GET bill_recurrences?select=id&id=eq.<all-zero UUID>`: 200 turns balances on; 404 `PGRST205` or 400 `42P01` turns them off (a server without M8); anything else leaves them unknown, to be asked again on reconnect or open. Bills off means balances off. Turning balances on binds the template table (`list_id=eq.<L>`, or `in.(…)` for a trip) and pulls. With balances off, shared Mark as Paid, Settle Up, Add Expense and recurring bills are hidden; personal lists are unchanged.
- **Pull (balances on).** Settlements with `or=(deleted_at.is.null,declined_at.gte.<now − 30 days>)`, and the templates with `list_id=eq.<L>&deleted_at=is.null` (a sixth GET per list).
- **Status.** The server-owned columns (`status`, `confirmed_at`, `confirmed_by`, `declined_at`, `notified_at`, `answer_notified_at`) are never sent. A missing `status` (an M7 row) reads confirmed; an unknown one reads pending. The optimistic status: the confirmer is `to_user_id`, or, for a converted payment (`paid_minor` set, `from` not the recorder), `from_user_id`; pending when that confirmer is an account other than mine. The stored row replaces the guess.
- **Record.** One payment is one row: `id`, `list_id`, `amount_minor`, `currency`, the `from_*` or `to_*` party set, `settled_at`. A group (a chunk past 10⁹, or a converted settle-up) is one POST with all four party columns (null where unset), one `group_id`, and the paid fields together. Inserts ask `return=representation` and `resolution=ignore-duplicates`. Groups need balances on. A personal payment is one Room row, always confirmed.
- **Notify.** `{listId, kind: "settlement", settlementId}` after a pending record (the one announcement, to the person who confirms it) and after a confirmed or declined answer (to the payer, or to the recorder of a converted payment). The reply handling is the same as kind `bill`'s.
- **Answers.** Confirm and decline are outbox ops `answer` → `rpc/clearlist_confirm_settlement` or `rpc/clearlist_decline_settlement` with `{"p_settlement": <id>}` and no `Prefer`. The optimistic change covers every live pending row of the group. Replies: `confirmed` or `declined` apply the rows and notify; `already` applies (a decline's `confirmed` says "This payment was already confirmed." and doesn't pull); `gone` applies, pulls and says "This payment was cancelled."; `forbidden`, `PGRST202` and other 4xx drop the op, pull and say "You can't change this payment."; network errors and 5xx retry.
- **Take back.** Cancel and undo are `PATCH deleted_at` (now, or null) by id, or by `?group_id=eq.<G>` for a group (the op's `byGroup` flag, kept on disk). A taken-back row stays held as a tombstone, so an offline Undo shows at once. Cancel and undo of a pending payment: its recorder. Of a confirmed one: its recipient, whoever confirmed it, or the list's owner. A declined one: nobody. Restore: the same people, but not the owner (D34).
- **Refusals.** An insert's `23505` "…waiting for you to confirm it" with an id hint is no error: the confirm prompt opens for that row after a pull. `23505` "This payment is waiting…" reads "This payment is already waiting to be confirmed."; `23505` "This payment was already recorded" reads as before; `23514` is a refused payment; anything else is forbidden. The strings are iOS's (§9.6).
- **Recurring bills.** A template's insert sends the set columns and one payer column; an edit sends the changed columns only. A change of `repeats` or of the anchor date replaces the template (the old one is tombstoned, a new id is inserted), and only that schedule change is checked against the first-date window (`RecurrenceDraft.validate(today, editing:)`; iOS `keepsSchedule(of:)`, T8 finding 1). A list over 20 templates reads "A list can have at most 20 recurring bills".
- **Materialise.** After each pull (balances on) and on foreground for open channels, owners and editors only: each live, unpaused template whose `next_due` is on or before the device's Gregorian date is asked with `rpc/clearlist_add_recurring_bill` for `next_index`, in order. At most 12 bills a pull and 24 asks a template a session (asks, not bills). `created` goes on; `exists` and `stale` pull the list; `not_due`, `paused`, `gone` and `forbidden` move to the next template; `PGRST202` stops asking for the session; any other failure stops the pass.
- **Quick expense.** Shared (balances on): one bill insert (`source` expense, status open, merchant and date when given), the people, one line, one claim per person with parts above 0, the payer, then `status: closed`; no notify. An edit reopens a closed bill, changes the header, lines, people, claims (decreases first) and payer, tombstones the places it drops, then closes. Personal: one Room write, closed, with You always on it.
- **Fx.** `POST /functions/v1/fx` with the session's bearer token and body `{}`. Rates are cached on disk until `expiresIn`; a `503` waits `retryAfter` (60 s to 6 h), a `429` waits `retryAfter` (60 s to 1 day), any other failure waits 5 minutes; a `stale: true` reply is shown with "Rates from the European Central Bank, <date>".
- **Payment links.** Own handles: `PATCH clearlist_profiles?id=eq.<me>` with `pay_monzo`, `pay_paypal` or `pay_revolut`. They are never cached on disk. Co-members' links come from `rpc/clearlist_payment_links`, cached in memory per list and forgotten at sign-out and when the person leaves (the iOS memory cache is 10 minutes; Android's lifetime to confirm).
- **Alerts.** `clearlist://list?id=<LIST>&settlement=<id, lowercase>` stores `AppSetting.OPEN_SETTLEMENT_ID` before `OPEN_LIST_ID`. The list screen opens Balances, focuses the payment's group, opens the prompt when the viewer can answer, and clears the key. A push's `data.settlementID` becomes `SharedListPush.settlementId`.
- **Sign-out.** Forgets the templates, declined rows, the dismissed-rows file, the prompt memory, the pull marks, the asks and the payment-link cache. The public fx rates stay.

Android-only M8 tests (added by the 14 November milestone review; not iOS names, so not in §9): `BalanceEntriesTest` (the alert route's gate: waits, then focuses the group; forgotten after 20 s; a screen that goes keeps the key), `BalanceEntriesSourcesTest` (the trip screen's M8 slots are passed), `a payment recorded on another screen moves a personal scope's balances` (`BalancesViewModelTest`), `testADoubleTapRecordsOnePayment` (`BalancesUITest`), `the preview's pennies are the ones stored on a shared list` (`SharedBillsBalancesTest`), `personal payments are observed as they change, and a payment is deleted whole` (`RoomBillStoreTest`) and `the convert switch's spoken value keeps its state` (`BalanceSourcesTest`).

### 12.10 Grocery splits and "I didn't have any" (holiday plan M9d: M9.9 and M9.10)

Design: `docs/plans/designs/M9d-grocery-splits-optout-price.md` §1 (grocery splits), §2 ("I didn't have any"). The server is `20261107200000_bill_extras.sql` (API_CONTRACT §2.11, §5.20; ROLLOUT step A). M9.11 (price check on links) and M9.7 (the read-only trip page) were dropped by the owner on 13 November and have no rules here. iOS: `UtilitiesGrocerySplit.swift`, `ViewsGrocerySplitSheet.swift`, `ServicesSharedBills.swift`, `ServicesBillStore.swift`. Android: `core/data` `GrocerySplit.kt`, `GrocerySplitFlow.kt`, `SharedBills.kt`; `core/features-logic` `BillMath.kt`, `BillPresentation.kt`; `feature/receipts`, `feature/analytics`, `feature/bills`.

- **A split is an ordinary bill.** It is built from the saved receipt: `one_paid`, `source` `scan`, the scanner pays. Its insert carries `receipt_id`; no other bill sends one (§12.5 for the refusals, API_CONTRACT §2.11 for the rules).
- **Matching.** An item goes to its assignee (an account; else a name, which is a member only when exactly one member has it, else a guest), then to whoever added it (the `list_items.user_id` the adders' request returns: 50 ids a request, sequential, 10 s each), then to nobody. Several people on one line share it evenly. The items are the unticked ones and those ticked since 00:00 the day before the receipt. Any failure of the adders' request means no adders: the offline name fallback applies to the whole split.
- **Dates and money.** The bill's date is the receipt's day in the device's zone (iOS `GrocerySplit.draft(…, calendar:)`; Android reads `DeviceZone`), and the cutoff is the start of the day before it in that zone. A negative line is the bill's discount, pro rata; tax counts as added on top only when the receipt's total says so (±1 minor unit).
- **Offer and routes.** The offer comes after check-off, or from Receipt details' "Split This Receipt". It needs a shared list the person may bill on, the extras probe answering available (§12.3), and a line of the receipt to owe. Several eligible lists ask "Split With". A receipt already split on the list opens that bill, with "This receipt is already split." and Open Split.
- **Eligible lists are re-read.** Receipt details re-reads which lists can take the split when the extras answer or the account's lists change (Android; iOS re-reads on every body).
- **A refused save.** If the server refuses the split after Save (another phone split the receipt first), the split sheet gives way to the split the server kept: "This receipt is already split." with Open Split and OK, not a claim screen for a bill that is gone. iOS: `GrocerySplitFlow.replacement(of:receiptID:in:bills:)`. Android: `GrocerySplitFlow.replacement`, which the sheet's view model watches after the save and after Open Split.
- **One split per receipt per list**, enforced by the server (`bills_one_per_receipt`). A closed split still counts; a deleted one frees the receipt; another list may split the same receipt.
- **Who Had What.** One row per named line, with a menu of Unclaimed, each included person and Everyone. A row is one element with the role of a button (iOS: `accessibilityElement` removed so VoiceOver reads a control; Android: `Role.Button`), its label the line's name, its value who had it, its hint "Double-tap to choose who had it." (Android "choose who had it"). The matched count and, when the adders are unknown, the offline line are footers.
- **Android only.** The split sheet's state is held by `GrocerySplitShowing` (per account generation), so a rotation, a fold or a text-size change keeps the sheet open with its choices; process death still closes it (the receipt is saved; Split This Receipt again). The review reaches the split sheet through the composition local `LocalGrocerySplitHost`, which the shell sets once. There is no 450 ms wait between the check-off alert and the offer, because the dialogs are state-driven. iOS waits 450 ms between them (a timing heuristic, accepted in its review); since that review its Cancel is enabled once the receipt is saved, so a dropped offer can't trap the user.
- **The probe gates the UI.** Grocery splits and the marking UI show only while extras are available (§12.3). Old servers degrade quietly.
- **"I didn't have any" (M9.10): who may mark.** A person marks their own place. A bill's managers mark guests' and former members' places, and never another member's. Unmarking is whoever may claim for the place. Closed bills take no marks or unmarks.
- **A claim wins.** Any `parts > 0` clears the mark: on the server (§12.5), in snapshots, and in the optimistic apply (a claim replaces a held row; a plain unclaim keeps a held mark). Marks have no money effect: Split the Rest Evenly skips a line's counted marks, a line everyone marked stays unclaimed, and the banner's "pick" counts a mark on my place as having looked (`billToPick`).
- **Counted marks.** A mark counts only for a known line and participant, and not on a place that has a counted claim (`BillMath.countedHadNone`). Captions, the banner, Share Among and Split the Rest's message read the counted marks.
- **Personal bills.** Marks are kept in Room (`bill_claims.hadNone`, v8, `MIGRATION_7_8`: `ALTER TABLE bill_claims ADD COLUMN hadNone INTEGER NOT NULL DEFAULT 0`) and in iOS's `BillClaim.hadNone`. Where two records of one pair exist, the newer wins and a claim beats a mark at the same instant.
- **Line control.** iOS's None capsule (`bill-had-none-<line name>`) is its own VoiceOver element with the selected trait and input labels "None" and its spoken label. Android's is its own TalkBack node (at least 48 dp, `selected`, `Role.Button`), reached in TalkBack through the row's custom action with the same words; Voice Access answers to the spoken label, "I Didn't Have Any", not the visible "None" (Compose has no input-label API; accepted, STATUS).
- **Owner step.** The iOS CloudKit schema needs `CD_hadNone` on `CD_BillClaim` before an iOS build of this release ships (design §7). Nothing else is owed by the owner for this design.

## 13. Plan votes (holiday plan M9c)

Design: `docs/plans/designs/M9c-votes-web-trip.md` §A4 (the ideas board's votes, part A). Part B, the read-only trip pages, was dropped by the owner on 13 November and has no rules here. iOS: `SharedVotes` (`ServicesSharedVotes.swift`) and the engine's glue in `ServicesSharedListSyncEngine.swift` (`treeBindings`, `refreshVotes`, `catchUpVotes`, `votesBecameAvailable`, `handleRemoteChange`, `forget`, the account lifecycle). Wire: API_CONTRACT §2.13, §3.21, §4.2, §5.22.

### 13.1 Model

- **Votes are server rows, held as a read cache.** One row per (plan, member), absolute: `voted` true or false, keyed `<item_id>|<user_id>` in lowercase. The device keeps its held rows per list and an outbox of unsent votes, one op per plan. What's shown = the held rows ⊕ the unsent ops, recomputed after every change. Tallies count each member once, from voted rows only; my unsent vote replaces my row.
- **Who votes and sees votes:** the members of a shared trip, viewers included (the role is a member's role; no role, and a revoked role, show nothing). A personal trip has no votes and asks the server for none.
- **A stop's votes open only on a shared trip.** Both apps open a stop's votes only when the trip is shared (iOS `StopAgendaVotes.opens`, Android `votesShown`), so a personal stop makes no probe and no pull. On a read-only (archived) screen, or for an archived trip, the stop shows no vote buttons and sorts by sort order.
- **What gets a button:** Idea cards that aren't crossed out, on a stop of a shared trip. Scheduled plans and tombstones show none.

### 13.2 Lifecycle

| Event | What happens |
|---|---|
| Engine `configure` (signed in) | after the first reconcile and the bills probe, `probeIfNeeded` (`GET plan_votes?select=id&id=eq.00000000-…`, API_CONTRACT §5.22), once a session; an unknown answer is asked again |
| Probe says available | `votesBecameAvailable`: each open trip channel joins again with the vote binding, the trip's votes are pulled, and the outbox flushes |
| A trip's channel opens | after `reconcileUnit`, `refreshVotes` for the tree's roots, unless a pull started since the channel's join (the pull mark, §13.4) |
| A rebind's join is acknowledged | the tree's votes are pulled with its tree (`onJoined`) |
| Realtime reconnect | `catchUpVotes`: probe if unknown, pull every open trip's votes, flush |
| Foreground | the outbox flushes |
| A shared trip's stop screen opens (not read-only) | `open(listIDs:)`: the cache shows at once; probe; one pull unless one started since the call; flush |
| A plan reaches the server (its upload) | `plansReachedServer`: a vote waiting for it is sent |
| A list is forgotten (removed, left, a stop removed or moved out, Stop Sharing, deleted) | `forget(listIDs:)`: its held rows, tallies, cache file, waiting ops and pull state go |
| Sign-out, account switch | `resetForAccountTransition`: the votes cache and the outbox are deleted, memory cleared |
| Account deletion | `removeDeletedAccountData(scope:)`: the same for that account |

### 13.3 Availability

`VoteWire.availability` answers as the bills' probe does (§12.3): 2xx available; 404 `PGRST205` or 400 `42P01` unavailable for the session (no vote binding; a vote is refused in memory); anything else unknown, asked again on reconnect or when a stop opens. While unknown, the cached votes show and a vote is queued; it waits for the probe to say available before it's sent.

### 13.4 Pull

For a trip: the held rows of each of its lists are pulled as pages of 500 by `id` (`list_id=in.(…)`, or `eq.` for one list), `&id=gt.<last>` until a short page. A page that brings no new id ends the pull. Rows with `voted = false` are held, so a late, older vote can't come back. When the pull ends, each list's held rows are replaced by the pulled ones, then whatever arrived during the pull (realtime rows and DELETEs, buffered) is replayed over them by the echo rule (§13.7), and the cache is written. **The pull mark:** the count of pulls as they start, so a list whose pull started after a caller's mark is skipped; the channel takes its mark before the join and `open` takes one when called, so opening a stop pulls once. A list that's busy is pulled once more afterwards. A list forgotten while its pull ran isn't put back.

### 13.5 Outbox

The outbox is a file `{"v":1,"scope":"<account>","ops":[{"id","listID","itemID","voted"}]}`: another scope, or a version other than 1, is discarded; an op without a list or plan id is skipped; a missing `voted` is false; a missing `id` is a new op.

**Voting (`setVote(voted, itemID, listID)`).** Shown at once, then queued:

- A waiting op for the plan takes the new value in place; otherwise one is appended. **The op in flight is never changed**; a tap meanwhile waits behind it and is sent next.
- **A waiting vote equal to the one in flight is dropped** (the op in flight carries that value, and stays queued if its send fails). A double tap faster than a redraw therefore sends one RPC (M9c review F2).
- When nothing is in flight for the plan and the value equals what the server holds for me (false when nothing is held), the plan's op is removed: a tap and its undo send nothing.
- A no-op when the caller isn't a member of the list, is signed out, or the server is known to lack votes.

**Sending (`flush`).** FIFO, one op at a time, while signed in, available and not pending deletion. The flush picks the first op whose plan is on the server (`isItemOnServer`); the session's lease is checked after each send.

- 2xx: the op is removed if the value sent is still its value; the reply's row is applied by the echo rule (and appended to a running pull's buffer). A reply that can't be read, isn't for the op's list and plan, or is `tied` or `unordered` (§13.7) pulls the list.
- Network error, 401 (after one refresh), 408, 425, 429 or 5xx: back off 1, 2, 4, 8, 16, then 30 s, and retry. The reply under a lease that has gone is neither applied nor retried.
- Any other answer: the op is dropped silently and its list is pulled (unless it was forgotten meanwhile). A refusal's reasons are API_CONTRACT §3.21; no message is shown.

### 13.6 Realtime

The vote binding is API_CONTRACT §4.2. The engine hands each `plan_votes` change to `SharedVotes.apply` before any tree routing. An INSERT or UPDATE is applied to its own list by the echo rule; a row of a list not pulled yet is left for that list's pull (it's buffered if a pull is running). A DELETE carries only `id`: the held row with that `id` is removed from whichever list holds it; an unknown `id` changes nothing and asks for no pull; a running pull's buffer gets it too.

### 13.7 The echo rule

The same rule as the bills (§12.6), `BillWire.order`, on the server's `updated_at` (set by `clock_timestamp()` under the row lock, API_CONTRACT §2.13). Who wrote a row isn't read. The incoming row against the held row for the same (plan, member):

| Stamps | Order | What happens |
|---|---|---|
| nothing held, or the incoming stamp is later | `newer` | applied |
| the incoming stamp is earlier | `older` | ignored |
| the same stamp | `same` | nothing (a write's own echo; the held row isn't overwritten) |
| the same stamp, other values | `tied` | applied, then the list is pulled |
| a stamp missing on either side | `unordered` | applied, then the list is pulled |

A pull the rule asks for is requested once per list, and none is requested during a pull's replay.

### 13.8 Clean-ups and limits

- **Clients never delete a vote.** Taking one back is `voted = false`. The server removes votes when a member leaves or is removed, on Stop Sharing, when a list leaves its trip, when a plan or list is deleted for good, and when an account is deleted (API_CONTRACT §2.13). A DELETE for an id the device doesn't hold is ignored.
- A vote on a plan that never reaches the server (added offline, then deleted before its upload) waits in the outbox until its list is forgotten or the account changes. The plan is gone, so nothing shows it.

### 13.9 Android, and the UI

- `core/data` `SharedVotes.kt` ports `SharedVotes`, `VoteOp`, `VoteWire` and the outbox and cache under the same names; the wire is `core/network` `VoteRows.kt` (the paths, the list filter, the RPC body) and `SupabaseRest` (`probeVotes`, `setPlanVote`, `fetchVoteRows`); the binding is `CoopChannel.voteBindings`. `SharedVotes` is a Hilt singleton on the main dispatcher. `setVote` and `showsVotes` are `suspend`, because a list's role is read from Room. `runFlush` clears the in-flight id in a `finally`, so a cancelled send doesn't leave the op marked in flight.
- The UI reads it through `TripVotesSource` (`feature/trip` `TripVotes.kt`). The stop screen's Idea cards carry a thumbs-up button (`plan-vote-<uuid>`; the count beside it once anyone has voted), and the card's menu has Vote or Remove Vote. The Ideas header reads "Ideas, N, most votes first" when votes order the board.
- The iOS UI test seed (`-clearlist.uiTestSeedVotes`, DEBUG only) has no Android launch twin. Android's screens are tested with Compose over a fake `TripVotesSource`; `SharedVotes.seedForUiTests` is for instrumented tests.
- The §9.19 tests pair with their Kotlin ports in `docs/TEST_PORT_MAP.md`. The map now covers every `ios/ClearlistTests` case; `StopAgendaVotesTests` pairs there with Android's `TripVotesScreenTest` and `TripStateVotesTest`.

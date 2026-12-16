# M9a design: Now and next, Day map, Optimise my day

Design for plan §6 M9 items 1, 2 and 5 (`docs/plans/2026-11-holidays-itineraries-bills.md:585-611`), with §4 (models,
`:141-166`), §8 (checks, `:657-679`), §9 (compliance, `:681-708`) and §10 (owner steps, `:710-721`). It builds on M5
(`docs/plans/designs/M5-trips.md`), M4 (`docs/plans/designs/M4-places-weather.md`), M6 (no design doc; the code is the
spec) and M3 (the flip clock, its Live Activity and Android's final-hour notification). Builders implement this without
more design decisions.

Citations are `file:line` at `0a161acf`. HEAD `cffa0b39` changed only docs since then. iOS paths are relative to
`ios/` and Android paths to `android/` unless they say otherwise; `…/` is
`src/main/kotlin/com/mwbm/clearlist/<module path>/`.

**Work in flight when this was written.** These files had another task's uncommitted edits (bills on trips):
- iOS: `ViewsTripRootView.swift` (+183 lines), `ServicesSupabaseManager.swift`, `ViewsHomeView.swift`,
  `ModelsTrip.swift`;
- Android: `feature/trip/…/TripViewModel.kt` (+196), `TripScreen.kt`, `TripState.kt`, `feature/trip/build.gradle.kts`,
  `feature/trip/src/main/res/values/strings.xml`.

Their line numbers will move. Find each anchor again by the symbol named beside it, and start any M9a task that edits
these files (§11) only after that work is committed.

**Numbering.** No migration, no Room version, no CloudKit field, no new secret. Three new shared vector files:
`ios/ClearlistTests/NowNextVectors.json`, `DayMapVectors.json`, `OptimiseVectors.json`.

**In scope:** the "Now and next" Live Activity (iOS), ongoing notification (Android) and widget (both); the local
"Leave in 10 min for …" reminder; the day map with the route in plan order and "open the next stop in Maps"; Optimise
my day (brute force ≤ 8, nearest neighbour + 2-opt above, an ETA matrix in batches of 10, time saved, undo).

**Not in scope:** push-updated Live Activities (no ActivityKit push), road-following route lines, offline map
downloads, opening-hours data, anything on the Watch, Siri or the web.

---

## 0. The three features in one paragraph each

**Now and next.** During a trip the phone always knows the next plan: the soonest timed plan on a trip day that isn't
done or crossed out. With the M6 travel time into it, it also knows when to leave (`start − travel`). iOS shows this
in a Live Activity, Android in an ongoing notification, and both in a home-screen widget, counting down to "leave by",
or to the start when no travel time is known. Ten minutes before leave-by a local notification says
"Leave in 10 min for Tower of London". Nothing new syncs, and no ETA is fetched in the background.

**Day map.** A Map button on the Day screen opens a sheet with the day's places as numbered pins, joined by a dashed
line in plan order. Below the map is a list of the same stops, and a card for the selected stop with "Open in Maps".
The selection starts on the next stop. iOS uses MapKit. Android uses MapLibre with OpenFreeMap's keyless vector tiles
(§3.1 says why), and falls back to a drawn schematic when the map can't load.

**Optimise my day.** "Optimise Day" reorders a day's untimed plans that have places, within the positions they
already hold, to minimise travel. Fixed plans stay put: timed, done or placeless ones. Up to 8 plans it tries every
order; above 8 it runs repeated nearest-neighbour, then 2-opt. Travel times come from the M6 caches, then the `places`
function's `eta` op (up to 10 destinations per call, at most 12 calls), and straight-line estimates fill anything
missing. The sheet shows the time saved; "Use This Order" writes only `sortOrder`, with a 5-second Undo.

---

## 1. Foundations: what exists, and the few shared additions

### 1.1 Existing pieces this builds on

| Piece | iOS | Android |
|---|---|---|
| Timed plan, Now/Next lines ("Next · Dinner · 19:00") | `TimedPlan`, `TripNowNext` `Clearlist/UtilitiesTripText.swift:207-250` | `TripNowNext` `core/features-logic/…/TripText.kt:296-335` |
| Day screen, toolbar, pages, Now-and-next banner | `Clearlist/ViewsTripDayView.swift:32-118` (toolbar `:89-112`, `day-map` behind `TripFeatures.dayMap` `:100-103`), `DayPage` `:122-212`, `NowNextBanner` `:297-319` | `TripDayScreen` `feature/trip/…/TripScreen.kt:461-497`; `DayPage`, `NowNextBanner` `feature/trip/…/TripDayScreen.kt:92-189`, `:284-314` |
| Feature flag | `TripFeatures.dayMap = false` `UtilitiesTripText.swift:344-348` | `TripFeatures.DAY_MAP = false` `TripText.kt:445-447` |
| Plans of a day in `DayOrder`, value snapshots | `TripPlanEdits.plans(of:on:)`, `travelPlan`, `timedPlan`, `write` `Clearlist/ServicesTripPlanEdits.swift:28-88` | `TripPlanEdits` `core/features-logic/…/TripPlanEdits.kt` (`reorder` `:143-154`); VM `write` `feature/trip/…/TripViewModel.kt:173-183` (copies `sortOrder` via `withPlanFieldsOf` `:578-585`) |
| Trip tree, zone, days | `TripTree.root/zone/days/tripDays` `Clearlist/ModelsTrip.swift:143-198`; `TripTime.localDate/epoch/parseDay` `UtilitiesTripDays.swift:26-125` | `TripTree` `core/features-logic/…/TripTree.kt:73-150`; `TripState.zone/days/tripDays` `feature/trip/…/TripState.kt:119-127` |
| Gaps, minutes, verdict, keys, batches, budget, back-off, directions, words | `Clearlist/UtilitiesTravel.swift:56-336` (`TravelMath.minutes` `:73`, `verdict` `:88-98`, `TravelKey.key` `:143-146`, `departure` `:140`, `TravelBatcher` `:161-183`, `TravelBudget` 20/min `:233-254`, `TravelDirections` `:275-292`, `TravelText` `:296-336`) | `core/features-logic/…/TravelLogic.kt` (`TravelRequests.of` `:187-199`, `TravelBatcher` `:201-227`, `TravelBudget` 15/min `:288-313`, `TravelDirections` `:323-356`, `TravelText` `:358-`) |
| Gap row (request building, mode default) | `TravelGapSlot.request` `Clearlist/ViewsTravelGap.swift:51-56`; `TravelDefaults` `:22-25`; `ListItem.travelPoint` `:27-30` | `TravelGap.kt:107` (`TravelRequests.of(a, b, mode, from.planEnd?.epochSecond, zone)`), `DirectionsOpener` `:52-59` |
| ETA store and cache | `TravelETAStore` `Clearlist/ServicesTravelETA.swift:151-304` (`value(for:)` `:221-232`, `want` `:236-241`), `TravelCache` `:85-139` (`v1|mode|lat4,lng4|lat4,lng4|h<hourOfWeek>`; 24 h fresh, 7 days kept, 500 entries) | `TravelEtaStore` `core/data/…/TravelEtaStore.kt:51-257` (`value` `:88-96`, `want` `:102-112`, `process` `:158-188`, `send` `:190-231`), `TravelCache` `TravelCache.kt:19-125`, `TravelQuota` 100/h, 500/day `:131-193` |
| `places` `eta` op | n/a today (`ServicesSupabaseManager.swift:1117` "There's no iOS `places` call") | `PlacesReply.etaBody` / `etas` / `EtaOutcome` `core/network/…/PlacesReply.kt:59-177` |
| Server `eta` | `supabase/functions/places/handler.ts:122-147`: 1…10 destinations, `departAt` within −1…+366 days, per-account eta limits 20/min, 120/h, 600/day (`index.ts:5-8`), eta answers kept in isolate memory only | |
| M3 Live Activity | `EventCountdownActivityService` `Clearlist/ServicesEventCountdownActivity.swift:17-66`; `EventCountdownPlanner` `UtilitiesFlipClock.swift:155-194`; `EventCountdownWindow` 8 h `:135-147`; `EventCountdownAttributes` `ModelsShoppingActivity.swift:136-146`; widget `ClearlistWidget/EventCountdownActivityWidget.swift:16-106`; called from `ContentView.refreshCompanionData` `Clearlist/ContentView.swift:317-344` (`:324-329`) | `EventCountdownNotices` `core/data/…/EventCountdownNotices.kt:52-139` (final hour: `EventCountdownWindow.length = 3600 s` `core/features-logic/…/FlipClock.kt:125-139`); `AndroidEventCountdown` `core/platform/…/AndroidEventCountdown.kt:24-106`; receiver `app/…/startup/EventCountdownReceiver.kt:19-33`; DI `app/…/di/RemindersModule.kt:86-102` |
| Notifications | `NotificationService.requestAuthorizationIfNeeded` `Clearlist/ServicesNotificationService.swift:35-45`; due reminders' 64-request room `:133-140`; taps write `clearlist.openListID` `Clearlist/ClearlistApp.swift:44-52` | channels `core/platform/…/ClearlistNotifications.kt:29-97`; `canPost` `:143-148`; `access` `:105-117`; exact-alarm policy `AlarmManagerDueReminderAlarms.kt:20-50` (`WINDOW` 10 min); `ArmedReminders` ledger `core/data/…/DueReminders.kt:103-`; `NotificationPrompt` `:172-193` |
| Widgets | `ClearlistWidgetBundle.swift:9-18`; timeline pattern `ClearlistWidget.swift:17-56`; App Group snapshots `Clearlist/UtilitiesAppGroup.swift:594-853` (`writeSnapshot` `:825-835`, `EventPhase` `:119-129`); written in `ContentView.syncListsToAppGroup` `:403-422` | Glance widget `widget/…/ClearlistWidget.kt:39-135`; redraw scheduling `WidgetUpdates.kt:41-147`; RemoteViews Chronometer countdown `WidgetViews.kt:436-485` + `res/layout/widget_countdown_timer.xml`; `WidgetEntryPoint.kt` |
| Deep links | `handleDeepLink` / `handleOpenListLink` `ContentView.swift:678-695`, `:778-783`; `openBillID` precedent `ClearlistApp.swift:47-49`, `ViewsListDetailView.swift:175`, `:335` | `DeepLink.OpenList` `core/network/…/DeepLink.kt:19-27`, `:78`; `AppLinkRouter.open` `core/data/…/AppLinks.kt:146-163`; `AppSetting.OPEN_BILL_ID` `AppSettings.kt:179` |
| Undo toast | `TripUndoToast` `Clearlist/ViewsTripRootView.swift:428-452` (ids `trip-undo-message`, `trip-undo`) | `TripUndoToast` `feature/trip/…/TripScreen.kt:418` |
| Settings ▸ Lists | `ViewsSettingsView.swift:769-779` (`settings-shift-later`, `settings-travel-mode`), footer `:780-782` | `AppSettings.SHIFT_LATER_PLANS` / `DEFAULT_TRAVEL_MODE` `core/data/…/AppSettings.kt:216-226` |
| UI-test seeds | `UITestTripSeed` `Clearlist/ServicesTripSeed.swift:15-110` (trip 3 days ahead; `-clearlist.uiTestSeedTravel stub` gives more plans places); `UITestTravelSeed` `UtilitiesUITestSeeds.swift:52-88` | `feature/trip/…/TripSeed.kt` |
| Shared vectors pattern | `ClearlistTests/TravelVectors.json`, loaded in `ClearlistTests/TravelTests.swift:14-28` | copy `core/features-logic/src/test/…/TravelVectors.kt` (8-space indent), checked by `app/src/test/…/TravelVectorsSourcesTest.kt`, inputs in `app/build.gradle.kts:188-195` |
| Place model | `Place` `Clearlist/ModelsPlace.swift:17-23`: name, address, lat, lng, appleMapsID, timeZoneID; **no opening hours** | the same six fields (M4 §1.3) |
| Foreground state | `scenePhase` in `ContentView` `:17`, `:126-159` | `@ProcessLifecycle Lifecycle` `app/…/di/StartupModule.kt:102-104` |

The widget extension compiles only these app files (`ios/Clearlist.xcodeproj/project.pbxproj:157-167`):
`AppIntentsToggleItemIntent.swift`, `ModelsShoppingActivity.swift`, `UtilitiesAppGroup.swift`, `UtilitiesCurrency.swift`
and `UtilitiesExtensions.swift`. **`project.pbxproj` holds the owner's uncommitted changes and must not be touched.**
So every type the widget extension reads goes into `ModelsShoppingActivity.swift` (ActivityKit attributes) or
`UtilitiesAppGroup.swift` (snapshot and phase), and the app hands it pre-formatted strings. New files under
`ios/Clearlist/`, `ios/ClearlistWidget/`, `ios/ClearlistTests/` and `ios/ClearlistUITests/` join their targets on
their own (folder-synced).

### 1.2 Shared additions (made by the first task that needs them, §11)

1. **iOS `TravelRequests`** (`UtilitiesTravel.swift`, after `TravelRequest` `:152-159`), the port of Android's
   `TravelRequests.of` (`TravelLogic.kt:187-199`):
   ```swift
   nonisolated enum TravelRequests {
       /// A walk has no departure (one key all week); drive and transit keep it.
       static func of(from: TravelPoint, to: TravelPoint, mode: TravelMode, departure: Int?, zone: TimeZone) -> TravelRequest
   }
   ```
   It is used in `ViewsTravelGap.swift`, next to `TravelDefaults`. It is an `@MainActor` helper for a gap between two
   items, and `TravelGapSlot.request` (`:51-56`) is rewritten to call it, with no change in behaviour:
   ```swift
   extension TravelRequests {
       /// The gap from `from` to `to` exactly as the gap row asks for it: the earlier plan's mode (else the
       /// device default), departure = its planEnd, keyed in `zone`. Nil unless both have places.
       @MainActor static func gap(from: ListItem, to: ListItem, zone: TimeZone) -> TravelRequest?
   }
   ```
   Android already has `TravelRequests.of`. It gains a matching `gap(from: ListItem, to: ListItem, default: TravelMode,
   zone: ZoneId): TravelRequest?` in `TravelLogic.kt`, and `TravelGap.kt:107` calls it.
2. **`TravelText.journey(minutes:mode:)`** gives "14 min walking", "9 min driving" and "22 min by public transport":
   `"\(TripText.duration(minutes: m)) \(spokenMode(mode))"`. It is added on both platforms, next to `spoken`.
3. **Deep link to a day.** The link is `clearlist://list?id=<root>&stop=<stop>&day=<yyyy-MM-dd>`, with lowercase
   UUIDs. A tap stores `clearlist.openTripDay = "<stop>|<day>"` and then opens the list, which is the `openBillID`
   pattern. The trip's screen pushes that Day screen once and clears the key (§2.8).
4. **Seeds (debug only).**
   - `-clearlist.uiTestSeedTripToday YES` makes `UITestTripSeed.firstDayOffset` 0, so the trip is in progress.
   - With `-clearlist.uiTestSeedTravel stub`, the seed adds an **optimise day** on London's third day, `dayAt(2)`:
     - a timed anchor, "Hotel breakfast" at 08:00 (place: Covent Garden hotel, 51.5117, −0.1240, Europe/London);
     - then three untimed plans with places, in a deliberately bad order:
       - "Tate Modern" (51.5076, −0.0994);
       - "Natural History Museum" (51.4967, −0.1764);
       - "St Paul's Cathedral" (51.5138, −0.0984).

     Android's `TripSeed.kt` gains the same flag and plans.
5. **Vectors.** There are three new JSON files beside `TravelVectors.json`, 1-space indented. Each has a Kotlin copy in
   `core/features-logic/src/test/kotlin/com/mwbm/clearlist/core/featureslogic/` (`NowNextVectors.kt`,
   `DayMapVectors.kt`, `OptimiseVectors.kt`, with the `TravelVectors.kt` header and indent rules).
   - One new `:app` test, `M9VectorsSourcesTest`, holds a list of the names. Its JUnit test is `` `the <Name>Vectors
     copy is the iOS json, line for line` ``, one test per name, run in a loop. It uses the
     `TravelVectorsSourcesTest` code.
   - One `inputs` block in `app/build.gradle.kts` covers all three iOS files and all three Kotlin copies.
   - Each later task adds its name to the list.

### 1.3 Backend: no change

The `eta` op already takes 1…10 destinations (`handler.ts:124`) and charges one Apple call per request
(`reserveCall(…, 1, …)` `:194`). An optimise run makes at most 12 calls (§4.4), which fits the per-account limits of
20 a minute, 120 an hour and 600 a day (`index.ts:5-8`) and each client's own 15/100/500.
- A server-side "matrix" op would only fan out to the same Apple calls behind one HTTP request. It would add code and
  a new cost rule, and save nothing on Apple's quota. Rejected.
- `android/docs/API_CONTRACT.md` §3.15 gains a note that iOS now calls `eta` too, for Optimise only, and gets the
  batching rules (§7). The wire is unchanged.

---

## 2. Now and next

### 2.1 The rules (pure; iOS `Clearlist/UtilitiesNowNext.swift`, Android `core/features-logic/…/NowNext.kt`)

```swift
/// One timed plan on a trip, reduced to what Now and next reads. Times are whole seconds since 1970.
nonisolated struct NowNextPlan: Equatable, Sendable {
    var id: String            // the plan's id, lowercase
    var tripID: String        // the root's id, lowercase
    var stopID: String        // the plan's list, lowercase
    var day: String           // its dayDate, yyyy-MM-dd
    var name: String
    var placeName: String?
    var start: Int
    var zoneID: String        // TripTree.zone(of: stop).identifier: times display in it
    var checked = false
    var crossedOut = false
    /// dayDate is one of the stop's days (TripTree.days). An Idea keeps a remembered startAt (M5 §6.6): never "next".
    var onDay = true
    /// The reminder rule for shared trips (§2.6); display ignores it.
    var remindsHere = true
    /// The M6 leg into this plan, from the cache (fresh or stale); nil when there's no leg or no value.
    var travelSeconds: Int?
    var travelMode: TravelMode?
}

nonisolated enum NowNext {
    static let activityWindow = 8 * 3_600     // iOS: EventCountdownWindow.length (UtilitiesFlipClock.swift:136)
    static let postWindow = 3_600             // Android: the ongoing notification's final hour
    static let legsToAsk = 3                  // §2.2
    static let legHorizon = 12 * 3_600
    static let snapshotCount = 8, snapshotHorizon = 36 * 3_600

    static func eligible(_ p: NowNextPlan) -> Bool { !p.checked && !p.crossedOut && p.onDay }
    /// Eligible plans with start > now, by (start, id), at most `limit`.
    static func upcoming(_ plans: [NowNextPlan], now: Int, limit: Int = .max) -> [NowNextPlan]
    /// start − TravelMath.minutes(seconds: travel) × 60; nil without travel. Same rounding as the gap row's "Leave by".
    static func leaveBy(_ p: NowNextPlan) -> Int?

    enum Phase: Equatable { case leaveIn(until: Int), timeToLeave(until: Int), startsIn(until: Int), startingNow }
    /// With travel: now < leaveBy → leaveIn(leaveBy); now < start → timeToLeave(start); else startingNow.
    /// Without:     now < start → startsIn(start); else startingNow.
    static func phase(_ p: NowNextPlan, now: Int) -> Phase

    /// iOS: the first upcoming plan, if it starts within activityWindow (≤, inclusive).
    static func activityTarget(_ plans: [NowNextPlan], now: Int) -> NowNextPlan?

    /// Who sees a reminder for a plan: everyone on a personal trip; on a shared trip (the root's isSharedRemotely),
    /// the plan's assignee or, unassigned, everyone. The assignee id compares case-insensitively.
    static func remindsHere(tripIsShared: Bool, assigneeKey: String?, assigneeUserID: String?, me: String?) -> Bool
}
```

Android adds the ongoing notification's own rule. It is pure and lives in `NowNext.kt`, and only Android calls it:
```kotlin
public data class Ongoing(val show: NowNextPlan?, val phase: NowNext.Phase?, val alarms: Map<String, Long>)
/**
 * The first upcoming plan only.
 * - It shows from open = (leaveBy ?: start) − postWindow until start.
 * - Alarms: "open" (when it isn't open yet); "leave" (while shown with leaveBy > now); "start" (while shown).
 */
public fun ongoing(plans: List<NowNextPlan>, now: Long): Ongoing
```

**Decisions behind the rules:**
- "Next" means `start > now`. A plan that has started is "now", not "next", so the surfaces move on to the following
  plan and its leave-by.
- Assignees don't change what is shown: the surfaces are the trip's agenda. They do change who is reminded (§2.6).
- Plans of every live trip of the account count, so two trips at once (rare) are merged by start.

### 2.2 Collecting the plans and their legs

**iOS** (`Clearlist/ServicesNowNext.swift`, new, `@MainActor`). `NowNextCollector.collect(in context:, accountScope:,
store: TravelETAStore) -> NowNextCollection`.
- **Roots:** lists with `layout == "itinerary"` and `parentListID == nil`, not archived, not templates,
  `isVisible(in: accountScope)` (`ModelsList.swift:89`).
- **Trees:** `rootListID == root.id`, plus the root. Each node is read with `TripTree.days(of:in:)` and
  `TripTree.zone(of:in:)`.
- **Plans:** for each node and each of its days, `TripPlanEdits.plans(of: node, on: day)` in `DayOrder`. Each plan with
  a `startAt` becomes a `NowNextPlan`, with `onDay` = the day is one of the node's days. An Idea is never read,
  because only day sections are walked.
- **Leg:** `TravelGaps.pairs(day.map(TripPlanEdits.travelPlan))` (`UtilitiesTravel.swift:59-66`) gives the leg whose
  `to` is the plan. The request is `TravelRequests.gap(from:to:zone:)`, and the value is `store.value(for:)`. A stale
  value is used; none means `travelSeconds = nil`.
- The collection also returns:
  - `trips[tripID] = (name, emoji, accentColorHex)`;
  - `legs[planID] = TravelRequest`;
  - `zones[stopID] = TimeZone`.

**Android.** `core/data/…/NowNextFeed.kt`, new: `data: Flow<NowNextData>`, combined from:
- `ListStore.tripTrees(scope)`;
- `accountScope`;
- `TravelEtaStore.revision`;
- `AppSettings.DEFAULT_TRAVEL_MODE`;
- `myUserId`.

It uses the same steps through `TripTree`, `TripPlanEdits.plans(items, day)` (`TripPlanEdits.kt:25`, the day in
`DayOrder`), `TravelGaps.pairs`, `TravelRequests.gap` and `travel.value`.
- `ListStore` gains a default method, so the test fakes compile unchanged:
  `public fun tripTrees(scope: String): Flow<List<TripTreeRows>> = flowOf(emptyList())`, with
  `public data class TripTreeRows(val lists: List<ClearList>, val items: Map<UUID, List<ListItem>>)`.
- `RoomListStore` overrides it (`core/database/…/RoomListStore.kt`, beside `observeTree` `:59-68`). It uses one new
  DAO query for the scope's live, non-template roots with `layout = 'itinerary'` and `parentListId IS NULL` and
  `isArchived = 0`, plus every list whose `rootListId` is one of them. It is combined with
  `itemDao.observeVisibleItems(scope)`, filtered to those lists.

**Asking for legs (the one fetch).**
- When the app refreshes in the foreground, the legs of the first `legsToAsk` upcoming plans are asked for, if:
  - they start within `legHorizon`;
  - the leg exists;
  - its value is nil.
- They go through the M6 store with the slot `now-next|<from>|<to>` (iOS `store.want(slot:_:)`, Android
  `travel.want(slot, request)`), under the M6 budgets, back-off and gate. Those already dedupe and debounce for 1 s.
- On iOS the foreground test is `scenePhase == .active`. On Android it is
  `processLifecycle.currentState.isAtLeast(STARTED)`.
- Rationale (§9 "don't pre-fetch"): these legs are shown at once on the lock screen and in the widget, and are needed
  for the reminder. It costs at most 3 cached calls per day of plans, and nothing in the background.

### 2.3 iOS: the Live Activity

**Attributes** (`ModelsShoppingActivity.swift`, inside its `#if canImport(ActivityKit) && os(iOS)`, after
`EventCountdownAttributes` `:136-146`):
```swift
/// "Now and next" during a trip: the next plan, its travel and when to leave. Fixed per trip; the plan changes in
/// the content state. Shared with the widget extension, which draws it.
nonisolated struct TripNowNextAttributes: ActivityAttributes {
    let tripID: String          // root id, lowercase
    let tripName: String
    let tripEmoji: String
    let accentColorHex: String

    struct ContentState: Codable, Hashable {
        var planID: String
        var stopID: String
        var day: String
        var planName: String
        var caption: String      // "Next · Tower of London · 11:00" (NowNextText.caption)
        var start: Date
        var startText: String    // "11:00" in the stop's zone
        var leaveBy: Date?
        var journey: String?     // "14 min walking" (TravelText.journey)
        var modeSymbol: String?  // TravelText.symbol(mode): figure.walk / car.fill / tram.fill
    }
}
```

**Planner** (pure, `UtilitiesNowNext.swift`), modelled on `EventCountdownPlanner` (`UtilitiesFlipClock.swift:155-194`):
```swift
nonisolated enum NowNextActivityPlanner {
    typealias State = TripNowNextAttributes.ContentState
    /// What an activity shows: its fixed attributes as plain values (ActivityAttributes isn't Equatable) and its state.
    struct Target: Equatable { var tripID, tripName, tripEmoji, accentColorHex: String; var state: State }
    struct Running: Equatable { var activityID: String; var target: Target }
    struct Plan: Equatable {
        var end: [String] = []                     // activity ids to end (dismissal .immediate)
        var update: Running? = nil                 // the activity to update, with its new state in target.state
        var start: Target? = nil
    }
    /// - No target: end everything.
    /// - End activities of other trips.
    /// - Same tripID and same name/emoji/colour: update when the state differs, else nothing.
    /// - Otherwise end it and start again.
    /// - Duplicates of the kept activity are ended.
    static func plan(target: Target?, running: [Running]) -> Plan
}
```
The target is `NowNext.activityTarget(plans, now)` turned into attributes and state by `NowNextText`.

**Service** (`ServicesNowNext.swift`): `TripNowNextActivityService.shared.sync(target:now:)`, mirroring
`EventCountdownActivityService.sync` (`ServicesEventCountdownActivity.swift:25-49`).
- It requires `ActivityAuthorizationInfo().areActivitiesEnabled` to start.
- A failed `Activity.request` (the app is in the background) is ignored.
- Content: `ActivityContent(state:, staleDate: leaveBy > now ? leaveBy : start, relevanceScore: (leaveBy ?? start) −
  now ≤ 3600 ? 100 : 60)`.

**When it starts, moves and ends.** It runs on every `NowNextService.refresh` (§2.7), so at:
- launch;
- activation;
- leaving the app;
- debounced saves;
- iCloud imports;
- ETA arrivals.

It starts when the next plan is within 8 h (ActivityKit's limit, the M3 rule). It moves to the following plan, or
ends, at the next app run after a plan starts. The trip being over means there is no upcoming plan, so it ends.

**Presentation** (`ClearlistWidget/TripNowNextLiveActivity.swift`, new; registered in `ClearlistWidgetBundle.swift`
after `EventCountdownLiveActivity()`). The phase is computed at render from `Date.now` with
`NowNextPhase(state:now:)` (§2.5). It re-renders at each update and when it goes stale.

| Phase | Big line (30 pt bold rounded, accent) | Caption (12 pt medium secondary) | Detail (13 pt secondary) |
|---|---|---|---|
| leaveIn | `Text("Leave in ") + Text(timerInterval: Date.now...leaveBy, countsDown: true)` | `state.caption` | `Image(systemName: modeSymbol)` + `journey` |
| timeToLeave (stale at leaveBy) | `Text("Time to leave")` | `state.caption` | as above |
| startsIn | `Text("Starts in ") + Text(timerInterval: Date.now...start, countsDown: true)` | `state.caption` | none |
| startingNow (stale at start, no travel) | `Text("Starting now")` | `state.caption` | none |

- **Lock screen:** a 54 pt circle with the trip emoji at 18% accent (`AccentContrast.readable`, as
  `EventCountdownActivityWidget.swift:52-82`), then the three lines; `.accessibilityElement(children: .combine)`.
- **Dynamic Island:**
  - expanded: leading emoji; centre `planName` (16 bold, 1 line); trailing the big line at 20 pt; bottom
    `startText` + " · " + `journey`.
  - compact: leading the mode symbol, or the emoji without travel; trailing the timer (to leaveBy, else start) at
    13 pt, max width 52, or `startText` when stale.
  - minimal: the emoji, `.accessibilityLabel("Next plan: \(planName)")`.
- **Tap:** `widgetURL` is the day link (§1.2 item 3).

### 2.4 Android: the ongoing notification (the M3 deviation, kept)

On iOS a Live Activity can only start while the app runs, so it starts as early as ActivityKit allows (8 h). Android
can post from the background at the right moment, so, as M3 decided (`FlipClock.kt:125-128`), it shows **only the
final hour before you must leave**: from `(leaveBy ?: start) − 60 min` until the plan's start.
- It re-posts itself at leave-by, when the phase changes.
- It hands over at the start to the next plan, whose own hour may already be open.
- Unlike iOS, it changes phase without the app running. That is better behaviour; it's logged for
  `docs/IOS_RECOMMENDED_CHANGES.md`, though iOS can't follow without ActivityKit push.

**`core/data/…/NowNextNotices.kt`** (new) is shaped like `EventCountdownNotices` (`EventCountdownNotices.kt:52-139`):
```kotlin
public interface NowNextSurface {
    public fun post(post: NowNextPost)          // ongoing, silent, updates in place (tag "now-next", id 6)
    public fun cancel()
    public fun arm(name: String, at: Instant)   // names "open", "leave", "start"; re-arming replaces
    public fun disarm(name: String)
}
public data class NowNextPost(
    val planId: String, val rootId: String, val stopId: String, val day: String,
    val title: String,        // NowNextText.caption: "Next · Tower of London · 11:00"
    val text: String,         // §2.9 ongoing text
    val countdownTo: Instant, // leaveBy in leaveIn, else start
    val accentColorHex: String,
)
public class NowNextNotices(
    private val feed: Flow<NowNextData>,
    private val surface: NowNextSurface,
    private val leaveAlarms: LeaveAlarms,                // §2.6
    private val prefs: PreferenceStore,
    private val leaveReminders: Flow<Boolean>,           // AppSettings.LEAVE_REMINDERS
    private val canNotify: () -> Boolean,                // ClearlistNotifications.canPost && channel TRIP_LEAVE on
    private val isForeground: () -> Boolean,
    private val travel: TravelEtaStore,
    private val clock: () -> Instant,
) {
    public suspend fun refresh()
    public fun follow(scope: CoroutineScope): Job       // feed + setting, debounce DueReminders.SETTLE, distinctUntilChanged
}
```
- `apply` holds a `Mutex`. It computes `NowNext.ongoing`, posts or cancels, and arms or disarms the three names. It
  records the posted plan id under `clearlist.nowNext.posted` and the armed names under `clearlist.nowNext.armed`, as
  M3 does (`EventCountdownNotices.kt:106-137`). It also runs the leave reminders (§2.6) and the leg asks (§2.2).
- Wiring:
  - `NowNextModule.kt` (new, `app/…/di/`);
  - `ClearlistApp.kt:56-62` (`nowNext.follow(scope)`);
  - `AppStartupSteps.kt:65-67` and `RearmRemindersReceiver.kt:38-40` (`nowNext.refresh()`);
  - a new `app/…/startup/NowNextReceiver.kt` (actions below), declared next to `EventCountdownReceiver` in
    `app/src/main/AndroidManifest.xml:174-177` with `exported="false"`.

**`core/platform/…/AndroidNowNext.kt`** (new) implements `NowNextSurface` and `LeaveAlarms`.
- The ongoing notification is built like `AndroidEventCountdown.post` (`:36-65`):
  - on channel `ClearlistNotifications.TRIP_NOW_NEXT`;
  - `setUsesChronometer(true).setChronometerCountDown(true).setWhen(countdownTo)`;
  - `setOngoing`, `setOnlyAlertOnce`, `setSilent`, `CATEGORY_EVENT`;
  - `setTimeoutAfter(start − now)`;
  - colour `accentArgb`;
  - promoted like the shopping Live Update (`AndroidShoppingNotices.kt:91-92`):
    `setRequestPromotedOngoing(true)` and `setShortCriticalText(<the countdown as "12 min">)`;
  - tap: `ClearlistNotifications.openListIntent`, extended with the day link (§2.8).
- Alarms: `PendingIntent.getBroadcast` to `NowNextReceiver`, action `com.mwbm.clearlist.NOW_NEXT`, data
  `clearlist-now-next:<name>`. They use the due-reminder policy: exact when `canBeExact`, else
  `setWindow(at, WINDOW)`.
- `NowNextReceiver`:
  - `NOW_NEXT` → `finishAsync(scope) { notices.refresh() }`;
  - `LEAVE` → §2.6.

**Channels.** `ClearlistNotifications.createChannels` (`:71-97`) gains:
- `TRIP_NOW_NEXT = "trip_now_next"`, IMPORTANCE_DEFAULT, no sound, vibration or badge, as `EVENT_COUNTDOWN`;
- `TRIP_LEAVE = "trip_leave"`, IMPORTANCE_HIGH, like `DUE_ITEMS`.

Each has a name and description (§2.9). A new notification id is `TRIP_LEAVE_NOTIFICATION = 7`. The ongoing one uses
id 6, distinct from M3's 5.

### 2.5 Widgets

**iOS snapshot** (`UtilitiesAppGroup.swift`; Foundation only, plain `struct`/`enum` as `WidgetListSnapshot` and
`EventPhase` are, because the Watch and Share targets compile this file too):
```swift
/// One upcoming plan for the Now and Next widget, pre-formatted by the app (the extension has no trip code).
struct NowNextEntry: Codable, Equatable {
    let tripID: String, tripName: String, tripEmoji: String, accentColorHex: String
    let stopID: String, day: String, planID: String, planName: String
    let start: Date
    let leaveBy: Date?
    let caption: String        // "Next · Tower of London · 11:00"
    let startText: String      // "11:00"
    let journey: String?       // "14 min walking"
    let modeSymbol: String?
    /// clearlist://list?id=<tripID>&stop=<stopID>&day=<day>
    var link: URL? { … }
}

enum NowNextPhase: Equatable {
    case leaveIn(Date), timeToLeave(Date), startsIn(Date), startingNow
    init(start: Date, leaveBy: Date?, now: Date)                  // the §2.1 rule on Dates
    /// The entry to show at `date`: the first whose start is after it.
    static func current(_ entries: [NowNextEntry], at date: Date) -> NowNextEntry?
    /// The one after `current` (the medium widget's "Then" line).
    static func following(_ entries: [NowNextEntry], at date: Date) -> NowNextEntry?
    /// Every leaveBy and start after `now`, sorted, without repeats, at most 16.
    static func boundaries(_ entries: [NowNextEntry], after now: Date) -> [Date]
}
```
- `AppGroupService` gets `writeNowNext(_ entries: [NowNextEntry], accountScope:) -> Bool` and
  `readNowNext() -> [NowNextEntry]`, under the key `clearlist.tripNowNext`, through `writeSnapshot` / `readSnapshot`
  (`:825-850`).
- The app writes `NowNext.upcoming(plans, now, limit: 8)` with `start ≤ now + 36 h`, mapped by `NowNextText`. When the
  write changed something it calls `WidgetCenter.shared.reloadTimelines(ofKind: "TripNowNextWidget")`.

**iOS widget** (`ClearlistWidget/TripNowNextWidget.swift`, new; registered in the bundle):
- **Configuration:** `StaticConfiguration(kind: "TripNowNextWidget")`, `.configurationDisplayName("Now and Next")`,
  `.description("Your trip's next plan and when to leave.")`, families `.systemSmall`, `.systemMedium` and
  `.accessoryRectangular`.
- **Timeline:** entries at `now` plus `NowNextPhase.boundaries(entries, after: now)`, policy
  `.after(boundaries.last ?? now + 3600)`. With no entries there is one entry and the policy is `.after(now + 6 h)`.
- **Layout:** every family shows the current entry's phase. Lines (`Text(timerInterval:)` from `entry.date`):
  - **small:** emoji + caption (2 lines, 12 pt); the big line (22 pt bold rounded, accent); the journey (12 pt).
  - **medium:** small's lines, plus "Then · \(planName) · \(startText)" for `following` (13 pt secondary).
  - **accessoryRectangular:** `planName` (headline); the big line (body, monospaced digits); the journey (caption).
- **Empty:** "No plans coming up" (headline) and "During a trip, your next plan shows here." (caption, secondary;
  small and medium only).
- **Tap:** `widgetURL(entry.link)`; empty → `clearlist://`.
- **Background:** `.containerBackground(.fill.tertiary, for: .widget)`, as `ClearlistWidget.swift:68-70`.

**Android widget** (`widget/…/TripNowNextWidget.kt`, new Glance widget):
- **Receiver:** `TripNowNextWidgetReceiver` in `widget/src/main/AndroidManifest.xml`, with
  `res/xml/trip_now_next_widget_info.xml`:
  - `minWidth="110dp" minHeight="40dp" targetCellWidth="2" targetCellHeight="1"`;
  - `resizeMode="horizontal|vertical"`, `updatePeriodMillis="0"`, `widgetCategory="home_screen"`;
  - label `@string/now_next_widget_name`, description `@string/now_next_widget_description`.
- **Data and families:**
  - It reads `NowNextFeed.data` through `WidgetEntryPoint` (`fun nowNextFeed(): NowNextFeed`).
  - It picks the family by width, with the same 250 dp break as `ClearlistWidget.family` (`ClearlistWidget.kt:91-97`):
    small below, medium at or above.
- **Content:** a pure `NowNextWidgetContent.of(plans, trips, now, locale)` in `NowNext.kt` gives:
  - `caption`;
  - `phase`;
  - `countdownTo: Instant?`;
  - `headline` ("Time to leave", "Starting now", or null while a countdown runs);
  - `journey`, `then` and `link`.
- **Countdown:** the RemoteViews Chronometer of `WidgetViews.kt:473-485`, made `internal` and reusable, with
  `widget_countdown_timer.xml`. The caption "Leave in" or "Starts in" sits before it.
- **Redraw:** `NowNextWidgetUpdates` (new, modelled on `WidgetUpdates`):
  - It follows the feed (debounce 500 ms) and runs `updateAll`.
  - A one-off WorkManager job, unique work `clearlist.nownext.redraw` with REPLACE, runs at the next
    `NowNext.boundaries`.
  - Periodic work `clearlist.nownext.refresh` runs every 15 min while one is placed; `onEnabled` and `onDisabled`
    start and stop it.
- **Tap:** `actionStartActivity` with the day link intent.

### 2.6 "Leave in 10 min for Tower of London"

**Rule** (pure, both platforms):
```swift
nonisolated enum LeaveNotices {
    static let prefix = "clearlist.leave."         // + plan id lowercase: the request / alarm id
    static let lead = 600                          // fires 10 min before leave-by
    static let minAhead = 5                        // never scheduled less than 5 s ahead (never late)
    static let horizon = 86_400                    // at most a day ahead
    static let maxPending = 6
    struct Notice: Equatable { var id: String; var plan: NowNextPlan; var fireAt: Int; var leaveBy: Int }
    /// - Upcoming, remindsHere, with leaveBy.
    /// - fireAt = leaveBy − lead; now + minAhead ≤ fireAt ≤ now + horizon.
    /// - Not already fired for this start (fired[plan.id] == plan.start).
    /// - By (fireAt, plan id); the first maxPending.
    static func plan(_ plans: [NowNextPlan], now: Int, fired: [String: Int]) -> [Notice]
    /// The fired ledger after a refresh:
    /// - a previously scheduled notice whose fireAt ≤ now has fired, so record plan id → start;
    /// - drop records whose start < now − 86 400.
    static func fired(_ previous: [String: Int], scheduled: [Notice], now: Int) -> [String: Int]
    /// Android, at delivery: ceil((leaveBy − now) / 60), 0 when ≤ 0.
    static func minutesLeft(leaveBy: Int, now: Int) -> Int
}
```

**Content:**
- **Title:** `NowNextText.leaveTitle(minutes: 10, name:)` = "Leave in 10 min for Tower of London". Android, at
  delivery, uses `minutesLeft`: ≥ 1 gives "Leave in \(n) min for …", 0 gives "Time to leave for …". After start the
  notice is dropped.
- **Body:** `NowNextText.leaveBody(plan)` = "14 min walking · starts 11:00".
- **Sound:** default.
- **Tap:** the day link (§2.8).
- **iOS:**
  - `threadIdentifier = "clearlist.leave.<tripID>"` (grouped per trip);
  - `userInfo = ["listID": <root uuidString>, "tripStopID": <stop lowercase>, "tripDay": <day>]`;
  - interruption level `.active` (Time Sensitive needs an entitlement: an owner option, §8).

**Scheduling, rescheduling and dedupe.**
- **iOS** (`LeaveReminderScheduler`, in `ServicesNowNext.swift`). It works through a
  `LeaveNotificationCenter` protocol: `status`, `pendingIDs`, `add` and `remove`, with a `UNUserNotificationCenter`
  adapter and a fake for tests. Each refresh:
  1. Reads the ledger `clearlist.trip.leaveScheduled` (JSON `[id: {plan, fireAt, start}]`) and
     `clearlist.trip.leaveFired` (`[planID: start]`). It runs `LeaveNotices.fired`.
  2. If the setting is off, or the status isn't `.authorized`, `.provisional` or `.ephemeral`, it removes every
     pending id with the prefix, clears the scheduled ledger and stops. The fired ledger is kept.
  3. It computes `plan`, removes pending prefixed ids that are not wanted, and adds every wanted notice. Re-adding an
     id replaces it, so a changed plan or ETA moves it.
     - The trigger is `UNTimeIntervalNotificationTrigger(timeInterval: max(1, fireAt − now), repeats: false)`, an
       absolute interval, so a time-zone change on arrival can't move it.
  4. It saves the scheduled ledger.
- **iOS's 64-request cap.** `refreshDueReminders` (`ServicesNotificationService.swift:136-140`) changes its room to
  `max(0, 60 − (reservedByLists − pendingLeave) − LeaveNotices.maxPending)`. Six slots are always left for leave
  reminders, whatever order the two refreshes run in.
- **Android** (`NowNextNotices`). The same ledgers live in prefs, with the same keys. `LeaveAlarms`:
  ```kotlin
  public interface LeaveAlarms {
      public fun arm(alarm: LeaveAlarm)   // id = LeaveNotices.prefix + planId
      public fun cancel(id: String)
  }
  public data class LeaveAlarm(
      val id: String, val fireAt: Instant, val leaveBy: Instant, val start: Instant,
      val name: String, val body: String, val rootId: String, val stopId: String, val day: String,
  )
  ```
  - `AndroidNowNext.arm` with an exact alarm uses `setExactAndAllowWhileIdle(fireAt)`. With an inexact one it uses
    `setWindow(fireAt − WINDOW/2, WINDOW)`: a 10-minute window centred on the mark, which is why the minutes are
    worked out at delivery.
  - The intent goes to `NowNextReceiver` with action `com.mwbm.clearlist.LEAVE` and the fields as extras.
  - The receiver:
    1. posts on `TRIP_LEAVE` (tag = id, id 7, `CATEGORY_REMINDER`, `PRIORITY_HIGH`, `DEFAULT_ALL`, autoCancel), unless
       `now ≥ start` or the app may not post;
    2. records `fired[planId] = start`;
    3. calls `refresh()`.
  - Android has no 64 cap, but keeps `maxPending = 6` for parity.
- **Triggers:**
  - **iOS:** every `NowNextService.refresh` (§2.7).
  - **Android:** `follow`, covering plan writes, ETA revisions and the setting, plus
    `refresh` at launch, after a reboot, a time or zone change, an update, and on every alarm.
- **Quiet when the trip is over:** no upcoming plans means no notices. Done, crossed out, deleted or moved-to-Ideas
  plans drop out at the next refresh, as do archived trips, another account (the scope changes the feed), a revoked
  share (the rows go) and the setting turned off.

**Setting and permission.**
- **Settings ▸ Lists ▸ "Leave Reminders"**: a `Toggle`, id `settings-leave-reminders`, key
  `clearlist.trip.leaveReminders`, default `true`, stored like every setting (per device, backed up).
  - It sits after "Default Travel Mode" (`ViewsSettingsView.swift:772-775`).
  - The section footer gains a paragraph: "During a trip, Leave Reminders tell you 10 minutes before you need to set
    off for your next plan."
  - When notifications are refused, a footnote shows under the toggle: "Turn on notifications for Clearlist in
    Settings to get them." (id `settings-leave-reminders-off`).
  - Android: `AppSettings.LEAVE_REMINDERS = bool("clearlist.trip.leaveReminders", true)` in the settings list
    (`AppSettings.kt:249-254`). `IosSettingsSourcesTest`'s `@AppStorage` count goes up by 1.
- **Asking.** Never unprompted. A card on today's Day page asks (`LeavePromptCard`): iOS
  `Clearlist/ViewsLeavePromptCard.swift`, Android `feature/trip/…/LeavePromptCard.kt`.
  - **Placement:** first row of `DayPage`, above `NowNextBanner`, on the current page only.
  - **Rule (pure):**
    ```swift
    LeavePrompt.shows(enabled:, notAskedYet:, dismissed:, isToday:, hasUpcomingTimedPlan:) -> Bool
    ```
    It is `enabled && notAskedYet && !dismissed && isToday && hasUpcomingTimedPlan`.
    - iOS `notAskedYet` = status `.notDetermined`.
    - Android = `ClearlistNotifications.access(context, NotificationPrompt.hasAsked) == NOT_ASKED`, so never before
      Android 13.
  - **Card:** `bell.badge` symbol, "Know when to leave" (headline), "Get a reminder 10 minutes before you need to set
    off for your next plan." (subheadline), then two buttons:
    - **"Turn On"** (`leave-prompt-on`):
      - iOS: `NotificationService.shared.requestAuthorizationIfNeeded()`, then a refresh.
      - Android: `NotificationPrompt.asking()`, the `POST_NOTIFICATIONS` launcher (as `SettingsSheet.kt:331`),
        `answered(allowed)`, then `nowNext.refresh()`.
    - **"Not Now"** (`leave-prompt-dismiss`): sets `clearlist.trip.leavePromptDismissed = true` (Android
      `AppSettings.LEAVE_PROMPT_DISMISSED`, not backed up).
    - Card id `leave-prompt`.
  - **Android state:** a small `@HiltViewModel` `LeavePromptViewModel` in the same file, so `TripViewModel` isn't
    touched.
  - **Debug:** `-clearlist.uiTestLeavePrompt show` forces `notAskedYet = true` (`#if DEBUG`, in the card's file).
- **The Live Activity** has its own system permission (Settings ▸ Clearlist ▸ Live Activities). The ongoing
  notification follows its channel. The widget shows whenever it's placed.

### 2.7 iOS wiring (`NowNextService`)

`NowNextService.shared.refresh(in context: ModelContext, accountScope: String, isActive: Bool, now: Date = .now) async`:
1. `collect`. If `isActive`, ask for the legs (§2.2).
2. Write the snapshot and reload the widget kind if it changed (§2.5).
3. `TripNowNextActivityService.shared.sync(target:)` (§2.3).
4. `await LeaveReminderScheduler.shared.refresh(plans, now)` (§2.6).

It is called:
- from `ContentView.refreshCompanionData` (`:317-344`), right after the event-countdown sync, as
  `Task { await NowNextService.shared.refresh(in: modelContext, accountScope: accountScope, isActive: scenePhase == .active) }`;
- from `.onChange(of: TravelETAStore.shared.revision)` in `ContentView`, which calls a new
  `scheduleNowNextRefresh()` (a 1 s debounced `Task`, like `scheduleCompanionRefresh` `:291-298`);
- from the existing `UserDefaults.didChangeNotification` observer (`:175-181`) when
  `clearlist.trip.leaveReminders` changed;
- after the prompt card's "Turn On".

### 2.8 Opening the day from a tap, and the M3 overlap

**Day link.**
- **iOS:**
  - `handleOpenListLink` (`ContentView.swift:778-783`) reads `stop` and `day`. When `TripDayLink.parse(stop:day:)`
    (pure, `UtilitiesNowNext.swift`: a UUID and a real `yyyy-MM-dd` via `TripTime.parseDay`) succeeds, it sets
    `UserDefaults "clearlist.openTripDay" = "<stop lowercase>|<day>"` before `openListID = id`.
  - `ClearlistApp.userNotificationCenter(_:didReceive:)` (`:44-52`) does the same from
    `tripStopID` and `tripDay`.
  - `TripRootView` (`ViewsTripRootView.swift:41-54`) gains `@AppStorage("clearlist.openTripDay")` and
    `.task(id: openTripDay)`. When the stop is in this tree it sets
    `@State requestedDay: TripDayRequest? = .init(stop, day)` and clears the key. It then uses
    `.navigationDestination(item: $requestedDay) { TripDayView(stopID:rootID:initialDay:readOnly:) }`.
    `TripDayRequest` is a distinct `Hashable & Identifiable` type, so it can't clash with the
    `navigationDestination(for: TripRoute.self)`.
  - `HomeView.requestedList` (`ViewsHomeView.swift:1423-1428`) already opens roots only, and the link names the root.
- **Android:**
  - `DeepLink.OpenList` (`DeepLink.kt:23-27`) gains `tripDay: String?`, from `stop` and `day` with the same check.
  - `AppLinkRouter.open` (`AppLinks.kt:155-158`) sets `AppSetting.OPEN_TRIP_DAY` =
    `text("clearlist.openTripDay", "", backedUp = false)` before `OPEN_LIST_ID`.
  - `TripViewModel` exposes `openTripDay: StateFlow<Pair<UUID, String>?>` for this root and `consumeOpenTripDay()`.
    `TripScreen` (`TripScreen.kt:103-149`) pushes `TripRoute.Day(stop, day)` once.

**Trip roots leave M3's event countdown.** A trip root's `eventDate` is local noon of day 1 (M5 §5), so M3's "Starts
soon · Spring tour" counted down to an arbitrary noon. With Now and next it would also double the first plan's
activity.
- iOS `ContentView.swift:324-329` and Android `EventCountdownNotices.events` (`:99-104`) skip `isTripNode` lists.
- Now and next covers trips from their first timed plan.

### 2.9 Strings and identifiers (iOS verbatim; Android copies)

| iOS text | Where | Android |
|---|---|---|
| `Next · \(name) · \(time)` | `NowNextText.caption` (the M5 `nextLine` wording) | `NowNextText.caption` literal in `NowNext.kt` (as `TripNowNext` is) |
| `\(duration) \(mode words)` ("14 min walking") | `TravelText.journey` | `TravelText.journey` |
| `Leave in \(duration) for \(name)` | `NowNextText.leaveTitle` | `NowNextText.leaveTitle` |
| `\(journey) · starts \(time)` | `NowNextText.leaveBody` | `NowNextText.leaveBody` |
| `Leave in ` / `Starts in ` / `Time to leave` / `Starting now` | Live Activity and widget | `now_next_leave_in` / `now_next_starts_in` / `now_next_time_to_leave` / `now_next_starting_now` (`widget` module; the platform module copies the last two as `NowNextText` literals) |
| `Then · \(name) · \(time)` | medium widget | `now_next_then` = `Then · %1$s · %2$s` |
| `No plans coming up` / `During a trip, your next plan shows here.` | widget | `now_next_empty_title` / `now_next_empty_message` |
| `Now and Next` / `Your trip's next plan and when to leave.` | widget gallery | `now_next_widget_name` / `now_next_widget_description` |
| `Next plan: \(name)` | island minimal label | not ported (no island) |
| `Leave Reminders` / footer paragraph / `Turn on notifications for Clearlist in Settings to get them.` | Settings | `settings_leave_reminders` / appended to the Lists footer string / `settings_leave_reminders_off` (settings) |
| `Know when to leave` / `Get a reminder 10 minutes before you need to set off for your next plan.` / `Turn On` / `Not Now` | prompt card | `leave_prompt_title` / `leave_prompt_message` / `leave_prompt_on` / `leave_prompt_not_now` (trip) |
| **Android only:** `Time to leave for %1$s` (a late alarm) | n/a | `NowNextText.timeToLeaveTitle` |
| **Android only:** the ongoing text: leaveIn `Leave by \(clock) · \(journey)` (M6 `TravelText.leaveBy`), timeToLeave `Time to leave · \(journey)`, startsIn the place name, else `\(emoji) \(trip)` | n/a | `NowNextText.ongoingText` |
| **Android only:** channels `Now and next` / `Your trip's next plan and when to leave, while a trip is on.`; `Leave reminders` / `A reminder 10 minutes before you need to set off for your next plan.` | n/a | `channel_trip_now_next(_description)`, `channel_trip_leave(_description)` (platform) |

**Identifiers** (Android testTags identical): `settings-leave-reminders`, `settings-leave-reminders-off`,
`leave-prompt`, `leave-prompt-on`, `leave-prompt-dismiss`. Glance has `now-next-widget` (root) and
`now-next-countdown`.

**Accessibility.** The Live Activity, the widget and the card each read as one element. Timer texts read themselves.
The card's buttons are real buttons with 44 pt / 48 dp targets. At Dynamic Type accessibility sizes the card stacks
its buttons (`ViewThatFits`) and the widget truncates the caption first.

**States.**

| State | Live Activity / ongoing | Widget | Reminder |
|---|---|---|---|
| no travel (no place on either end, no cached ETA, signed out on Android, `maps_unconfigured`) | "Starts in" | "Starts in" | none |
| ETA stale | used as is | used as is | used |
| offline | last cached values | same | same |
| trip over / nothing upcoming | ended / cancelled | empty state | none pending |
| notifications refused | ongoing not posted (Android) | unaffected | none, footnote in Settings |
| Live Activities off (iOS) | none | unaffected | unaffected |

### 2.10 `NowNextVectors.json`

The fixture is Europe/London, 2 June 2026. These are the reference values; they are checked by the reference
implementation in this design's task brief (§11, T2a).

`plans` (one shared list; each object has every `NowNextPlan` field except the trip and stop ids, and `zone` is
`Europe/London`):

| id | name | start (epoch s) | travelSeconds | flags |
|---|---|---|---|---|
| p1 | British Museum | 1780392600 (09:30Z) | 840 | |
| p2 | Tower of London | 1780401600 (12:00Z) | 1330 | |
| p3 | Dinner | 1780423200 (18:00Z) | null | |
| p4 | Crossed out | 1780394400 | 300 | crossedOut |
| p5 | Done | 1780393500 | 300 | checked |
| p6 | Idea | 1780393200 | 300 | onDay false |
| p7 | Sam's | 1780412400 (15:00Z) | 600 | remindsHere false |

leaveBy: p1 1780391760 (840 s is 14 min); p2 1780400220 (1330 s rounds up to 23 min); p3 none; p7 1780411800.

`moments` (`ongoing` is read by Android only):

| now | upcoming (3) | phase | activity | ongoing (Android) | notices `[plan, fireAt]` |
|---|---|---|---|---|---|
| 1780358400 (00:00Z) | p1, p2, p7 | leaveIn 1780391760 | none (9.5 h) | none, open 1780388160 | [p1, 1780391160], [p2, 1780399620] |
| 1780372800 (04:00Z) | p1, p2, p7 | leaveIn 1780391760 | p1 | none, open 1780388160 | same |
| 1780390800 (09:00Z) | p1, p2, p7 | leaveIn 1780391760 | p1 | p1 leaveIn; leave 1780391760, start 1780392600 | same |
| 1780392000 (09:20Z) | p1, p2, p7 | timeToLeave 1780392600 | p1 | p1 timeToLeave; start 1780392600 | [p2, 1780399620] |
| 1780392660 (09:31Z) | p2, p7, p3 | leaveIn 1780400220 | p2 | none, open 1780396620 | [p2, 1780399620] |
| 1780400400 (11:40Z) | p2, p7, p3 | timeToLeave 1780401600 | p2 | p2 timeToLeave; start 1780401600 | [] |
| 1780401600 (12:00Z, p2 starts) | p7, p3 | leaveIn 1780411800 | p7 | none, open 1780408200 | [] |
| 1780425000 (18:30Z) | (none) | none | none | none, no alarms | [] |

`notices`:
1. **fired:** at 09:00Z with `fired {p2: 1780401600}` the result is [p1].
2. **fired for an old start:** with `{p2: 1780398000}` it is [p1, p2].
3. **cap:** q(i+1) starts at 1780394400 + i·3600 for i = 0…7, each with travel 600, at now 1780390800. The result is
   q1…q6.
4. **horizon:** f1 starts 2026-06-03T09:30Z (1780479000) with travel 60, so leaveBy is 1780478940 and fireAt is
   1780478340, after now + 86400 = 1780477200. The result is [].
5. **too late to warn:** s1 starts 09:20Z with travel 900; fireAt 08:55Z < now (09:00Z). The result is [].
6. **exactly 5 s ahead:** e1 starts 1780392005 with travel 600; fireAt = now + 5. The result is [e1].

`minutesLeft` (leaveBy 1780391760): at 1780391160 → 10; at 1780391550 (09:12:30Z) → 4; at 1780391760 → 0; at
1780391790 → 0.

`dayLinks`:

| stop | day | valid |
|---|---|---|
| lowercase uuid | 2026-06-02 | yes |
| (none) | 2026-06-02 | no |
| uuid | 2026-02-30 | no |
| "abc" | 2026-06-02 | no |

Texts are pinned in unit tests, not JSON, for en_GB (ICU and the JDK differ elsewhere):
- "Leave in 10 min for British Museum";
- "14 min walking · starts 10:30";
- "23 min by public transport · starts 13:00";
- "Next · Tower of London · 13:00".

---

## 3. Day map

### 3.1 Android: which map (decision)

| Option | Verdict |
|---|---|
| **Google Maps SDK / Maps Compose** | Rejected. Dynamic maps on Android cost nothing per load, but Google Maps Platform requires a billing account on the project for any API key, and the plan allows Google "only if it's free without billing" (`:592-594`). It also needs an API key in the manifest and Play services. Nothing in the repo sets either up. |
| **osmdroid + `tile.openstreetmap.org`** | Rejected. The OSM Foundation's tile usage policy treats distributing an app that uses its tiles as heavy use, which needs the Operations Working Group's prior permission. Those servers run on donations. (osmdroid's library user-agent was blocked for this in 2019.) |
| **osmdroid + another raster source** | Rejected. No well-known raster OSM source is free, keyless and open to commercial apps: CARTO, Stadia, Thunderforest and MapTiler need keys and/or limit commercial use on free tiers. osmdroid's maintenance is also uncertain. |
| **Apple Maps Web Snapshots** (signed static images) | Rejected. It needs server-side URL signing (a backend change), and Apple's terms describe web pages, not Android apps. It's listed for the owner (§8). |
| **MapLibre Native Android + OpenFreeMap vector tiles** | **Chosen.** OpenFreeMap serves OpenStreetMap vector tiles and styles with no key, no registration and no usage limits, and allows commercial use. It asks for attribution. MapLibre (BSD-2) renders them, has no telemetry, and supports minSdk 21. It gives pins, a route line and pan and zoom like iOS's MapKit. The owner re-checks OpenFreeMap's terms at release (§8). |

**Tile policy and caching (Android).**
- **Style:** `https://tiles.openfreemap.org/styles/liberty` (`DayMapStyle.URL`, one constant). It's light in both
  themes: a deviation, as iOS's MapKit follows the theme.
- **No prefetch:** no `OfflineManager` regions and no background loads. The map loads only while the sheet is open,
  for the visible viewport.
- **Cache:** MapLibre's ambient cache honours HTTP caching. Set it once to
  `OfflineManager.getInstance(context).setMaximumAmbientCacheSize(32 MB)`.
- **Camera:** max zoom 18, min zoom 3.
- **Attribution:**
  - always visible: a text overlay at the bottom start, "OpenFreeMap © OpenMapTiles © OpenStreetMap contributors"
    (10 sp on `surface.copy(alpha = 0.85f)`, id `day-map-attribution`). Tapping it opens
    `https://www.openstreetmap.org/copyright` through `Context.openLink` (`core/platform/…/LinkOpener.kt:17`).
  - MapLibre's own logo and attribution button are off (`uiSettings.isLogoEnabled = false`,
    `isAttributionEnabled = false`), because ours replaces them.
  - Credits (Android) gains "Map data © OpenStreetMap contributors (ODbL); map tiles by OpenFreeMap © OpenMapTiles."
- **Fallback, `RouteSchematic`:** a Compose `Canvas` that projects the pins (Web Mercator, §3.4) into the box and
  draws the same line and badges on `surface`, with a 48 dp grid at 6% `textSecondary`. It's used when:
  - the style fails (`addOnDidFailLoadingMapListener`);
  - the device is offline before the style has loaded once;
  - in JVM tests (§3.4).
  - As a fallback it carries the footnote "The map couldn't load. Your stops are listed below." (id
    `day-map-fallback`).
- **Size:** MapLibre adds native code, roughly 5-8 MB per device. Pick a version whose `.so` files are 16 KB-aligned
  (Play's requirement for targetSdk ≥ 35); `./gradlew :app:bundleRelease` plus AGP's alignment check, or
  `zipalign -c -P 16`. Record the size change in STATUS.md, and add it to the owner steps.

**iOS** uses SwiftUI `Map` (MapKit; free; Apple's legal link and logo are built in; tiles cached by the system). The
deployment target is iOS 26.2 (`project.pbxproj:950`), so `Map(position:selection:)`, `Annotation`, `MapPolyline`
and `.mapStyle` are all available.

### 3.2 The rules (pure; iOS `Clearlist/UtilitiesDayMap.swift`, Android `core/features-logic/…/DayMap.kt`)

```swift
nonisolated struct DayMapPlan: Equatable { var id: String; var name: String; var point: TravelPoint?; var start: Int?
                                           var checked: Bool; var crossedOut: Bool; var travelModeToNext: String? }
nonisolated struct DayMapPin: Equatable { var id: String; var number: Int; var name: String; var point: TravelPoint
                                          var start: Int?; var checked: Bool; var modeIn: TravelMode }
nonisolated enum DayMap {
    /// The day's placed, not crossed-out plans in DayOrder, numbered from 1. modeIn = the previous pin's
    /// travelModeToNext (else `defaultMode`); the first pin's is `defaultMode`.
    static func pins(_ plans: [DayMapPlan], defaultMode: TravelMode) -> [DayMapPin]
    /// Plans that aren't crossed out and have no place.
    static func unplacedCount(_ plans: [DayMapPlan]) -> Int
    /// The map button shows when there is at least one pin.
    static func isAvailable(_ plans: [DayMapPlan]) -> Bool
    /// The next stop: on today (in the stop's zone), the first unchecked pin after the last pin whose start ≤ now,
    /// else the first unchecked pin, else the first pin. On another day: the first unchecked pin, else the first pin.
    static func nextStop(_ pins: [DayMapPin], isToday: Bool, now: Int) -> String?
    /// "Next stop" (today and the selection is nextStop) or "Stop n of total".
    static func caption(_ pin: DayMapPin, pins: [DayMapPin], isToday: Bool, now: Int) -> String
    /// From the current location (no saddr): https://maps.apple.com/?daddr=<lat>,<lng>&dirflg=<w|d|r> (6 dp, %.6f, POSIX).
    static func appleMaps(to: TravelPoint, mode: TravelMode) -> URL?
    /// https://www.google.com/maps/dir/?api=1&destination=<lat>,<lng>&travelmode=<walking|driving|transit>
    static func googleMaps(to: TravelPoint, mode: TravelMode) -> URL?
}
```
Android also has, in `DayMap.kt`:
- `DayMapGeoJson.pins(pins, selected): String`, a FeatureCollection of Points, `[lng, lat]`, properties `id`,
  `number`, `selected`, `checked`;
- `DayMapGeoJson.route(pins): String`, a LineString in pin order, or an empty collection under 2 pins;
- `WebMercator` and `SchematicFit`:
  - `worldPx(lat, lng)` at zoom 0 on a 256 px world: `x = (lng + 180) / 360 × 256`,
    `y = (0.5 − ln((1 + sin φ) / (1 − sin φ)) / (4π)) × 256`, with φ clamped to ±85.05113°;
  - `SchematicFit.fit(points, widthPx, heightPx, paddingPx)` returns the scale and offset that centre the bounding
    box, with a minimum span of 0.002° so one pin sits centred.

All number formatting uses `Locale.ROOT` / POSIX.

**Vectors** (`DayMapVectors.json`):

`pins`: plans A (09:00, placed, done, mode `drive`), B (untimed, placed), X (untimed, no place), C (14:00, placed),
D (placed, crossed out), E (untimed, placed, mode `transit`), F (16:00, placed); the default mode is `walk`.
- **Pins:** A 1 `walk`, B 2 `drive`, C 3 `walk`, E 4 `walk`, F 5 `transit`.
- **unplacedCount:** 1.

`nextStop`, on the same pins:

| case | now | result |
|---|---|---|
| today | 11:00 | B (A started) |
| today | 14:30 | E (C started) |
| today | 17:00 | B (nothing after F: the first unchecked) |
| another day | any | B (A is done) |
| all checked, another day | any | A |

`links`: to (51.508112, −0.075949):
- walk: `https://maps.apple.com/?daddr=51.508112,-0.075949&dirflg=w` and
  `https://www.google.com/maps/dir/?api=1&destination=51.508112,-0.075949&travelmode=walking`;
- drive: `…dirflg=d` / `…travelmode=driving`;
- transit: `…dirflg=r` / `…travelmode=transit`.

`fit` (Android only): one pin at (51.5, −0.1) in 400×300 px with 48 px padding is centred at (200, 150); two pins
(51.50, −0.10) and (51.52, −0.08) map inside the padded box with the larger span filling it.

### 3.3 iOS: `DayMapSheet` (`Clearlist/ViewsDayMapSheet.swift`, new; `import MapKit`, no UIKit)

**Entry.** The Day screen's toolbar "Map" button (`ViewsTripDayView.swift:100-103`) sets `showMap = true`.
`TripFeatures.dayMap` becomes `true` in this tier. The button shows only when
`DayMap.isAvailable(current day's plans)`; it's hidden otherwise. It presents
`.sheet(isPresented: $showMap) { DayMapSheet(stop:lists:day:) }` with `.presentationDetents([.large])`.

**Layout** (`NavigationStack`, id `day-map-sheet`, title `TripText.dayTitle(...)`, inline; toolbar "Done",
`.confirmationAction`, id `day-map-done`):
1. **Map** (id `day-map-view`), height `min(360, 45% of the sheet)`:
   ```swift
   Map(position: $position, selection: $selection) {
       ForEach(pins) { pin in
           Annotation(pin.name, coordinate: pin.coordinate, anchor: .center) {
               DayMapBadge(number: pin.number, accent: accent, selected: pin.id == selection, done: pin.checked)
           }
           .tag(pin.id)
       }
       if pins.count >= 2 {
           MapPolyline(coordinates: pins.map(\.coordinate))
               .stroke(accent.opacity(0.7), style: StrokeStyle(lineWidth: 3, lineCap: .round, lineJoin: .round, dash: [6, 6]))
       }
   }
   .mapStyle(.standard(pointsOfInterest: .excludingAll))
   .mapControls { MapCompass(); MapScaleView() }
   ```
   - The initial `position` is `.automatic`, which fits everything.
   - No user location is shown or asked for.
   - `DayMapBadge`: a 28 pt circle, accent fill and a white 2 pt ring; the number in 13 pt bold white,
     `.monospacedDigit()`. Selected, it's 36 pt with a 3 pt ring. Done, it's at 55% opacity with a checkmark.
   - Each badge has `.accessibilityLabel("Stop \(n), \(name)")` and id `day-map-pin-<uuid>`.
2. **Selected stop card** (id `day-map-card`, `surface`, 12 pt corners):
   - the caption, from `DayMap.caption` (12 pt semibold secondary);
   - the name (17 pt semibold, 2 lines);
   - the details: `TripText.planTime(...) ?? "Any time"` plus `" · " + placeName` when it differs from the name
     (15 pt secondary);
   - the primary button "Open in Maps" (`arrow.triangle.turn.up.right.diamond.fill`, id `day-map-open`). It calls
     `TravelOpener.openAppleMaps(DayMap.appleMaps(to:mode: pin.modeIn))` (`ServicesTravelOpener.swift:15-28`).
   - Its `.contextMenu` holds "Directions in Google Maps" (id `day-map-google`, M6's string), which calls
     `TravelOpener.openGoogleMaps`.
3. **Stops list:** a `List` of rows (id `day-map-row-<uuid>`). Each row has the badge, the name, and the details line.
   - Tapping a row sets `selection` and moves the camera to
     `.region(MKCoordinateRegion(center:, latitudinalMeters: 1200, longitudinalMeters: 1200))`.
   - The camera move uses `withAnimation` unless Reduce Motion is on.
   - Accessibility: one element, "Stop \(n), " + `TripText.planLabel(...)`, with the `.isSelected` trait.
4. **Unplaced footnote** (id `day-map-unplaced`) when `unplacedCount > 0`: "1 plan without a place isn't on the map."
   or "\(n) plans without a place aren't on the map.".

**Selection.** It starts at `DayMap.nextStop` and survives plan edits while its pin exists, else it goes back to
`nextStop`. Tapping a pin selects it without moving the camera.

**Empty.** If the plans change to no pins while the sheet is open, the map and list give way to "No places on this
day" (headline) and "Add a place to a plan to see it on the map." (id `day-map-empty`).

**Offline.** MapKit shows cached tiles or its grid. The pins, the line, the list and Open in Maps all work.

### 3.4 Android: `DayMapSheet` (`feature/trip/…/DayMapSheet.kt`, new)

- **Entry:** the Day screen's top bar (`TripScreen.kt:488-491`) gains a `StyleIconButton("map", "Map")` (tag
  `day-map`) before Previous Day, under the same `DayMap.isAvailable` rule. `TripFeatures.DAY_MAP` becomes `true`.
- **Sheet:** a `ModalBottomSheet(skipPartiallyExpanded = true)` (tag `day-map-sheet`) with `SheetBar` (the title,
  then "Done" with tag `day-map-done`) and the same three blocks as iOS, plus the attribution overlay on the map.
- **Rendering:** `LocalDayMapRenderer` is a `staticCompositionLocalOf<DayMapRenderer>` that defaults to
  `MapLibreDayMap`.
  ```kotlin
  internal fun interface DayMapRenderer {
      @Composable fun Render(pins: List<DayMapPin>, selected: String?, accent: Color, onSelect: (String) -> Unit, modifier: Modifier)
  }
  ```
  - **`MapLibreDayMap.kt`** (new) is an `AndroidView(factory = { MapView(it) })`:
    - lifecycle forwarding through a `LifecycleEventObserver` (start, resume, pause, stop and destroy, plus
      `onLowMemory`);
    - `MapLibre.getInstance(context)` called lazily the first time;
    - `setStyle(Style.Builder().fromUri(DayMapStyle.URL))`;
    - sources `day-route` (`DayMapGeoJson.route`) and `day-pins` (`DayMapGeoJson.pins`);
    - layer `LineLayer("day-route-line")`: `lineColor(accent @ 0.7)`, `lineWidth(3f)`, `lineDasharray(2f, 2f)`,
      `lineCap(ROUND)`;
    - layer `SymbolLayer("day-pins-badges")`: `iconImage(concat("pin-", get("number"), selected ? "-on" : ""))`,
      `iconAllowOverlap(true)`. Badges are bitmaps drawn once per number with Android `Canvas` in the app's typeface,
      matching the iOS badge, then `style.addImage`. So there's no dependency on the style's glyph fonts.
    - camera: `newLatLngBounds(bounds, 48 dp)`, or `newLatLngZoom(point, 15.0)` for one pin;
    - `addOnMapClickListener`: `queryRenderedFeatures(screenPoint, "day-pins-badges")`, then the `id` property, then
      `onSelect`;
    - row taps call `easeCamera` to the pin at zoom 15 (`moveCamera` when animations are off:
      `Settings.Global.ANIMATOR_DURATION_SCALE == 0`).
  - **`RouteSchematic.kt`** (new) is the fallback renderer (§3.1). Tests provide it through `LocalDayMapRenderer`.
- **Map semantics:** `contentDescription` = plurals `day_map_description` ("Map of %d stops"); the list is the
  accessible path.
- **Buttons:**
  - "Open in Maps" (tag `day-map-open`) calls `context.openGoogleMapsDirections(DayMap.googleMaps(to, modeIn))`
    (`LinkOpener.kt:59`). That is Google Maps, the platform's maps app, so there's no Apple option on Android.
  - The `day-map-google` tag isn't used on Android.
- **Dependencies:**
  - `gradle/libs.versions.toml`: `maplibre = "<latest stable on Maven Central at build time, 16 KB-aligned>"`,
    `maplibre-android = { module = "org.maplibre.gl:android-sdk", version.ref = "maplibre" }`;
  - `feature/trip/build.gradle.kts`: `implementation(libs.maplibre.android)`;
  - `OpenSourceNoticesTest` gains `org.maplibre.gl:android-sdk` in its expected list.

### 3.5 Strings and identifiers

| iOS text | Android |
|---|---|
| `Map` (toolbar; exists) | `day_map` |
| `Done` | `day_map_done` |
| `Next stop` / `Stop \(n) of \(total)` | `day_map_next_stop` / `day_map_stop_of` = `Stop %1$d of %2$d` (`DayMap.caption` returns a key and numbers on Android, resolved in the screen) |
| `Open in Maps` | `day_map_open` |
| `Directions in Google Maps` (exists, M6) | not used |
| `Any time` (exists, M5) | `plan_any_time` |
| `Stop \(n), \(name)` (pin label) / `Stop \(n), \(plan label)` (row) | `day_map_pin_label` = `Stop %1$d, %2$s` |
| `\(n) plan without a place isn't on the map.` / `\(n) plans without a place aren't on the map.` | plurals `day_map_unplaced` |
| `No places on this day` / `Add a place to a plan to see it on the map.` | `day_map_empty_title` / `day_map_empty_message` |
| **Android only:** `OpenFreeMap © OpenMapTiles © OpenStreetMap contributors` | `day_map_attribution` |
| **Android only:** `The map couldn't load. Your stops are listed below.` | `day_map_fallback` |
| **Android only:** `Map of %d stops` | plurals `day_map_description` |
| **Android only:** the Credits line (§3.1) | `credits_map_data` (settings) |

**Identifiers:** `day-map`, `day-map-sheet`, `day-map-done`, `day-map-view`, `day-map-pin-<uuid>`, `day-map-card`,
`day-map-open`, `day-map-google` (iOS only), `day-map-row-<uuid>`, `day-map-unplaced`, `day-map-empty`. Android only:
`day-map-attribution`, `day-map-fallback`.

**Accessibility.** Every pin has a label. The list rows mirror the pins, so VoiceOver and TalkBack users never need
the map. At accessibility sizes the card stacks its button under the text, and the map's height shrinks to 35%.

**Icons (Android).** `arrow.triangle.turn.up.right.diamond.fill` goes into `tools/generate_icons.py` `SYMBOLS`, and
the icons are regenerated. `map` already exists.

---

## 4. Optimise my day

### 4.1 The problem

The input is the day's plans in `DayOrder` (`OptimisePlan`):
```swift
nonisolated struct OptimisePlan: Equatable, Sendable {
    var id: String; var point: TravelPoint?; var start: Int?; var end: Int?   // end = planEnd
    var checked: Bool; var crossedOut: Bool
    var mode: TravelMode     // TravelMode.effective(travelModeToNext, fallback: default): the mode of the leg leaving it
}
```
- **Movable:** `start == nil && point != nil && !checked && !crossedOut`. Untimed plans that have a place and are still
  to do.
- **Waypoint:** `point != nil && !crossedOut`. Placeless and crossed-out plans are transparent: the walk goes past
  them.
- **Fixed:** every other plan. It keeps its index: timed plans (they hold their chronological slots, M5 §7.1), done
  plans (already visited) and placeless plans.
- An **assignment** places the k movable plans into the k indices movable plans hold now. Index i of the assignment
  is the i-th movable index, and its value is the movable plan's position in the current order, 0…k−1. The identity
  `[0, 1, …, k−1]` is the current order.
- **Cost** C(σ) is the sum of `matrix[a→b]` over consecutive waypoints (a, b) of the arranged day where **a or b is
  movable**.
  - Legs between two fixed waypoints are the same in every arrangement, so they're left out of both the matrix and
    the cost. The saving is unchanged.
  - The path is open: there's no hotel return, because there's no such data.
- **Leg mode** = the origin plan's `mode`. A moved plan takes its `travelModeToNext` with it. So C counts exactly what
  the gap rows show after Apply, except across placeless plans, where gap rows show nothing (TravelGaps,
  `UtilitiesTravel.swift:59-66`) and the cost still counts the walk.
- **Eligible:** 2 ≤ k ≤ `maxMovable` = 20. "Optimise Day" shows only then (§4.6).

### 4.2 The algorithm (pure; iOS `Clearlist/UtilitiesDayOptimise.swift`, Android `core/features-logic/…/DayOptimise.kt`)

```swift
nonisolated struct OptimisePair: Hashable, Sendable { var from: String; var to: String }   // wire/vector form "from>to"
nonisolated enum DayOptimise {
    static let bruteForceLimit = 8, maxMovable = 20, minSaving = 60, maxPasses = 1000
    static func isMovable(_ p: OptimisePlan) -> Bool
    static func isWaypoint(_ p: OptimisePlan) -> Bool
    static func isEligible(_ plans: [OptimisePlan]) -> Bool
    /// §4.3: the pairs the cost can read, sorted by (from's index, to's index).
    static func neededPairs(_ plans: [OptimisePlan]) -> [OptimisePair]
    static func cost(_ plans: [OptimisePlan], assignment: [Int], matrix: [OptimisePair: Int]) -> Int
    enum Method: String { case bruteForce, heuristic }
    struct Result: Equatable { var order: [String]; var assignment: [Int]; var before: Int; var after: Int; var saved: Int; var method: Method }
    /// Precondition: the matrix covers neededPairs (the matrix builder fills every gap with an estimate).
    static func solve(_ plans: [OptimisePlan], matrix: [OptimisePair: Int]) -> Result
    static func isWorthApplying(_ r: Result) -> Bool { r.saved >= minSaving }
}
```

**k ≤ 8: brute force.** Score every permutation of `0..<k`. Keep the lowest cost; among equal costs keep the
lexicographically smallest permutation. The identity is the smallest of all, so **a tie keeps the current order**.
8! = 40 320 permutations × at most 30 legs takes well under 50 ms. Any enumeration order is fine, because the
tie rule decides.

**9 ≤ k ≤ 20: repeated nearest neighbour, then 2-opt.**
1. `best = identity`, `bestCost = C(identity)`.
2. For s = 0…k−1, build NN(s):
   - slot 0 ← s;
   - for slot i = 1…k−1, `pred` = the waypoint just before slot i in the arranged day: the plan in slot i−1 when the
     two are adjacent among waypoints, else the fixed waypoint between them. (Slot i ≥ 1 always has one.) Choose the
     unused movable m with the smallest `matrix[pred→m]`, ties to the smallest m.
   - If C(NN(s)) < `bestCost` (strictly), take it. So ties prefer the identity, then the smaller s.
3. **2-opt, best improvement.** Loop:
   - for i in 0…k−2 and j in i+1…k−1 (ascending), the candidate is `best` with slots i…j reversed, and
     gain = `bestCost − C(candidate)`.
   - Keep the first candidate with the largest gain > 0, comparing strictly, so ties go to the smallest (i, j).
   - Apply it and repeat. Stop when no gain > 0, or after `maxPasses`.
   - Each candidate is costed in full, so asymmetric matrices are right. At k = 20 that is 190 candidates × ≤ 45
     legs per pass.
4. `Result`:
   - `order` is the full day's ids in the new order, fixed plans in place;
   - `before = C(identity)`, `after = C(best)`, `saved = before − after` (always ≥ 0).

**Reference implementation:** Appendix A. Every number in §2.10 and §4.7 was computed with it. Builders port it line
for line. No floating point is involved outside `TravelEstimate.meters`.

### 4.3 The matrix

**Needed pairs.** Walk the waypoint positions in the current order. Each is a *slot* (a movable plan is there) or a
*fixed* waypoint. For each consecutive pair of positions (u, v):

| u → v | pairs |
|---|---|
| slot → slot | every ordered pair (a, b) of distinct movable plans |
| fixed F → slot | (F, m) for every movable m |
| slot → fixed F | (m, F) for every movable m |
| fixed → fixed | none |

So with fixed waypoints on both sides, k movable plans need at most k + k(k−1) + k = k(k+1) pairs: 72 at k = 8 and
420 at k = 20.

**Sources, in order, per pair (both platforms):**
1. **The M6 cache.**
   - The request is `TravelRequests.of(from: a.point, to: b.point, mode: a.mode, departure: a.end, zone: stopZone)`,
     the gap row's own request, so both features share entries.
   - The value is iOS `TravelETAStore.value(for:)`, Android `TravelEtaStore.value`: the exact key, else the newest
     entry for the same journey at another hour. Stale entries count.
2. **The `places` `eta` op** for whatever is missing, batched as below. A null entry ("no route") becomes an
   estimate. Every fetched value is written into the M6 cache, so the gap rows get it.
3. **The straight-line estimate** for anything still missing, flagged.

**`TravelEstimate`** (pure, both platforms; integers after the distance):
- `meters = floor(R·c + 0.5)` with the haversine, R = 6 371 000 m:
  `c = 2·asin(min(1, sqrt(sin²(Δφ/2) + cos φ1 cos φ2 sin²(Δλ/2))))`. Kotlin uses `floor(x + 0.5)`, never
  `Math.round` / `roundToInt`, because of halves.
- walk: `(meters × 104 + 99) / 100` (×1.3 detour at 1.25 m/s);
- drive: `(meters × 168 + 999) / 1000 + 120` (×1.4 at 30 km/h, plus 2 min);
- transit: `(meters × 312 + 999) / 1000 + 300` (×1.3 at 15 km/h, plus 5 min).

**`MatrixPlan.batches(plans, missing:) -> (send: [Batch], estimate: [Batch])`**, with `maxCalls = 12` and
`maxDestinations = 10`:
1. Group the missing pairs by origin. Each origin has one mode and one departure, so a group is one `eta` request
   shape, as `TravelBatcher` groups (`UtilitiesTravel.swift:168-182`).
2. Sort each origin's destinations by `TravelEstimate.meters` ascending, ties to the destination's index in the day.
   Cut them into chunks of 10.
3. Order the chunks chunk-major: every origin's first chunk (by the origin's index in the day), then every second
   chunk, and so on. So at k = 11…20 each origin gets its 10 nearest before anyone gets more.
4. `send` is the first 12 chunks; `estimate` is the rest.

**Fetching, quotas and running out mid-matrix.** Chunks are sent one at a time, in order, within a **15 s deadline**
from the sheet opening. Before each chunk:

| Condition | Effect |
|---|---|
| signed out / gate closed (`503`, `ServiceGate` on Android; an in-memory gate on iOS) / `maps_unconfigured` hiding / a 429 pause in force | stop; the rest are estimated |
| the client quota's wait (Android `TravelQuota` 100/h, 500/day, persisted; iOS the same numbers in `EtaCallQuota`, `Caches/travel-eta-quota-v1.json`, a port of `TravelCache.kt:131-193`) is longer than the deadline left | stop; the rest are estimated |
| the per-minute budget (Android `TravelBudget` 15, shared with the gap rows; iOS a separate `TravelBudget(limit: 15)` for `eta` calls, as MKDirections keeps its own 20) wait > deadline left | stop; the rest are estimated |
| otherwise | wait for the budget if needed, record the quota, send |

After each chunk:

| Reply (Android `EtaOutcome` `PlacesReply.kt:59-84`; iOS `PlacesETAReply.parse(status:data:expected:)`, the same rules with `WeatherReplies` clamps `ServicesWeatherService.swift:162-170`) | Effect |
|---|---|
| `etas` | cache every entry (null = no route, which becomes an estimate) |
| 429 `retryAfter` | pause every eta call for it (Android `pausedUntilMs`; iOS in memory); stop |
| 503 | close the gate for `retryAfter` (`unconfigured` also hides gap times on Android, as now); stop |
| 422 | skip this chunk (estimated) and continue |
| failed / offline | stop; the rest are estimated |

The worst case is 12 calls per run, within every limit: 15 a minute, 100 an hour and 500 a day on the client; 20, 120
and 600 on the server. A second run on the same day is mostly cache hits.

**Estimate flags.**
- `usesEstimates` = any leg of the identity or of the result order (legs with a movable end) is an estimate.
- `allEstimated` = every needed pair is an estimate.

**iOS client** (`Clearlist/ServicesDayOptimise.swift`, new):
```swift
protocol TravelMatrixProviding: Sendable {
    func etas(from: TravelPoint, to: [TravelPoint], mode: TravelMode, departAt: Int?) async -> MatrixReply
}
nonisolated enum MatrixReply: Equatable {
    case etas([TravelETA?]), retryAfter(TimeInterval), unavailable(TimeInterval, unconfigured: Bool), invalid, failed, offline
}
struct PlacesMatrixProvider: TravelMatrixProviding        // SupabaseManager.shared.places(_:) + PlacesETAReply.parse
```
- `SupabaseManager` gains `func places(_ body: [String: Any]) async throws -> (status: Int, data: Data)`. It is
  `edgeFunction("places", body:, timeout: 15)` (`ServicesSupabaseManager.swift:1122-1137`), and the comment at `:1117`
  is corrected.
- The body is Android's `PlacesReply.etaBody` (`PlacesReply.kt:121-133`):
  `{"op":"eta","from":{lat,lng},"to":[…],"mode":…,"departAt"?}`. `departAt` is sent only when the mode isn't walk and
  `now < departure ≤ now + 365 days`, as whole-second UTC `Z` (`TravelEtaStore.kt:241-247`).
- `TravelETAStore` gains `func absorb(_ request: TravelRequest, _ eta: TravelETA?)`. It runs `cache.put` and
  `revision += 1`, so the fetched values reach the gap rows.

**Android** (`core/data/…/TravelEtaStore.kt`) gains:
```kotlin
/** Sends [batches] in order, now (no debounce), under the same gate, pauses, quota and budget; stops at [deadlineMs]
 *  (monotonic). Caches every answer. Returns what it fetched, by request key; null = no route. */
public suspend fun fetchMatrix(batches: List<List<TravelRequest>>, deadlineMs: Long): Map<String, Long?>
```
It reuses `send`'s request building and outcome handling, refactored into one private function so the two paths
can't drift. `core/data/…/TravelMatrix.kt` (new) builds the matrix: cache, then `fetchMatrix`, then estimates, with
the flags.

### 4.4 Apply, undo, sync

- **New sort orders:** `DayOptimise.sortOrders(order: [String], current: [String: Int]) -> [String: Int]` gives
  `sortOrder = index in order` for each plan whose value changes. `DayOrder.normalize` then leaves the day as it is:
  timed plans keep their chronological slots, and untimed plans keep their new positions.
- **iOS:**
  - `DayOptimiseEdits.apply(result, day:, stop:)` (`ServicesDayOptimise.swift`) writes `item.sortOrder` only where it
    differs, then `stop.markAsUpdated()` and `try? context.save()`. That is the same write path as
    `TripPlanEdits.reorder` (`ServicesTripPlanEdits.swift:111-117`), so shared trips sync through the item journal as
    a reorder does.
  - Times aren't touched, so no re-flow runs.
- **Android:**
  - `TripViewModel.applyOptimised()` builds `after = DayOptimise.applyOrder(before, day, order)` (pure, in
    `DayOptimise.kt`) and calls the existing `write(stop, before, after)` (`TripViewModel.kt:173-183`).
- **Changed while open.** Before applying, the plans are read again. If the day's movable set or any fixed plan's
  index differs from when the sheet computed, nothing is written and an alert shows (§4.6).
- **Undo.**
  - The undo state is `OptimiseUndo { stopID, day, sortOrders: [id: Int], saved: Int }`, holding the old sort orders
    of every plan on the day.
  - The Day screen shows `TripUndoToast`, "New order saves about \(duration)", with Undo, for 5 s (the shrink toast's
    timing, `ViewsTripRootView.swift:241-249`).
  - Undo writes the old values back for plans still on that day, only where they differ, then normalises and saves.
  - iOS keeps `@State optimiseUndo` in `TripDayContent`. Android keeps it in the VM `Overlay`
    (`TripViewModel.kt:588-593`, a new `optimiseUndo` field).

### 4.5 Opening hours: skipped

M4's `Place` stores name, address, coordinates, Apple Maps id and time zone, and nothing else
(`Clearlist/ModelsPlace.swift:17-23`). The `places` function maps only those from Apple
(`supabase/functions/places/maps.ts` `toPlace`, `toSuggestion`). So there is no opening-hours data, and per the plan
(`:610-611`) **the warning is skipped**: no hook, no string, no column. If a later milestone stores hours, the warning
belongs beside `optimise-estimates` in §4.6.

### 4.6 UI

**Entry.** The Day screen's toolbar gains "Optimise Day" (`wand.and.stars`, id `day-optimise`), after Map and before
Previous Day.
- It shows only when `access.canEdit && DayOptimise.isEligible(plans of the current day) && day ≥ today` (in the
  stop's zone).
- Android puts the same `StyleIconButton` in `TripScreen.kt`'s top bar. `wand.and.stars` and `arrow.up.arrow.down`
  go into `generate_icons.py`.

**Sheet** (iOS `Clearlist/ViewsOptimiseDaySheet.swift`, new; Android `feature/trip/…/OptimiseSheet.kt`, new):
- Container: `NavigationStack`, title "Optimise Day", id `optimise-sheet`, `.presentationDetents([.medium, .large])`.
  Android uses a `ModalBottomSheet` with `SheetBar`.
- **Loading** (`optimise-loading`): a `ProgressView` with "Checking travel times…".
  - The toolbar's "Cancel" (`optimise-close`) cancels the fetch task and dismisses. It shows only while loading: once
    the result is back, "Keep Current Order" or "Done" is the way out and Cancel would do the same (house style §6, §14).
  - The run starts in `.task` on appear. iOS runs `DayOptimiseRunner.run(...)` in `ServicesDayOptimise.swift`;
    Android calls `TripViewModel.optimise(stopId, day)`, which exposes `optimise: StateFlow<OptimiseUiState?>`.
- **Result, worth applying:**
  - "Saves about \(TripText.duration(minutes: saved / 60)) of travel" (headline, `.isHeader`, id `optimise-saving`).
    The minutes are floored, so it never overclaims.
  - Section "New order": the day in the new order, one row per plan (`optimise-row-<uuid>`).
    - Each row shows the number (1-based among waypoints; placeless and crossed-out rows have no number), the name and
      `TripText.planTime(...) ?? "Any time"`.
    - Moved movable plans end with `arrow.up.arrow.down` (secondary) labelled "Moved" (`optimise-moved-<uuid>`).
    - Fixed plans' text is secondary.
  - Buttons: "Use This Order" (`.borderedProminent`, id `optimise-apply`) and "Keep Current Order" (id
    `optimise-cancel`).
- **Result, not worth it** (saved < 60 s): "Your plans are already in the quickest order." (`optimise-already`) and
  "Done" (`optimise-done`).
- **Footnotes, always** (13 pt secondary):
  - "Only plans without a time move. Plans with a time, done plans and plans without a place stay where they are."
    (`optimise-rules`);
  - with `usesEstimates`: "Some travel times are estimates." (`optimise-estimates`);
  - with `allEstimated`, instead: "Travel times aren't available right now, so this order uses straight-line
    estimates." (same id).
- **Changed alert:** title "The Day Changed", message "Plans on this day changed while you were looking. Try again.",
  "OK" (`optimise-changed`).
- **Toast** after Apply: "New order saves about \(duration)" with Undo (`trip-undo-message`, `trip-undo`).

**Strings** (iOS verbatim; Android `feature/trip` strings with comments citing the Swift lines):

| iOS | Android |
|---|---|
| `Optimise Day` (button and title) | `optimise_day` |
| `Cancel` | `optimise_close` |
| `Checking travel times…` | `optimise_loading` |
| `Saves about \(duration) of travel` | `optimise_saving` = `Saves about %1$s of travel` |
| `New order` | `optimise_new_order` |
| `Moved` | `optimise_moved` |
| `Any time` (exists) | `plan_any_time` |
| `Use This Order` / `Keep Current Order` / `Done` | `optimise_apply` / `optimise_keep` / `optimise_done` |
| `Your plans are already in the quickest order.` | `optimise_already` |
| `Only plans without a time move. Plans with a time, done plans and plans without a place stay where they are.` | `optimise_rules` |
| `Some travel times are estimates.` / `Travel times aren't available right now, so this order uses straight-line estimates.` | `optimise_some_estimates` / `optimise_all_estimates` |
| `The Day Changed` / `Plans on this day changed while you were looking. Try again.` / `OK` | `optimise_changed_title` / `optimise_changed_message` / `optimise_changed_ok` |
| `New order saves about \(duration)` | `optimise_undo_message` = `New order saves about %1$s` |

**Identifiers:** `day-optimise`, `optimise-sheet`, `optimise-close`, `optimise-loading`, `optimise-saving`,
`optimise-row-<uuid>`, `optimise-moved-<uuid>`, `optimise-apply`, `optimise-cancel`, `optimise-already`,
`optimise-done`, `optimise-rules`, `optimise-estimates`, `optimise-changed`; the toast's `trip-undo-message` and
`trip-undo`.

**Accessibility.**
- Each row is one element: "\(n), \(name), \(time or 'any time')" + ", moved".
- The saving is a header.
- At accessibility sizes the buttons stack full width.
- Reduce Motion turns off the list's reorder animation; the new order appears without animation.

**Offline / errors.** Never a dead end: whatever arrives is used, and estimates fill the rest with the footnote. A
signed-out iOS user, or any user before the owner configures Maps, gets an estimates-only result, labelled.

### 4.7 `OptimiseVectors.json`

Every number below comes from the reference implementation. Plans with `"place": true` use (51.5, −0.1); the matrix
is given explicitly, and the solve tests also assert `neededPairs(plans) == keys(matrix)`.

**`estimate`:**

| from | to | meters | walk | drive | transit |
|---|---|---|---|---|---|
| (51.519413, −0.126957) British Museum | (51.508112, −0.075949) Tower | 3747 | 3897 | 750 | 1470 |
| Tower | British Museum | 3747 | 3897 | 750 | 1470 |
| British Museum | (51.503324, −0.119543) London Eye | 1861 | 1936 | 433 | 881 |
| London Eye | (51.513845, −0.098351) St Paul's | 1876 | 1952 | 436 | 886 |
| British Museum | British Museum | 0 | 0 | 120 | 300 |

**`needed`** (pairs sorted by the from index, then the to index). In the plans column, "untimed" means a movable
plan; A, B and F have a start.

| name | plans | pairs |
|---|---|---|
| anchors both sides | A, u1, u2, B | A>u1, A>u2, u1>u2, u1>B, u2>u1, u2>B |
| no anchors | u1, u2, u3 | u1>u2, u1>u3, u2>u1, u2>u3, u3>u1, u3>u2 |
| placeless is transparent | A, u1, x (no place), u2 | A>u1, A>u2, u1>u2, u2>u1 |
| fixed between slots | u1, F, u2 | u1>F, F>u1, F>u2, u2>F |
| crossed out and done | u1, c (crossed out), d (done), u2 | u1>d, d>u1, d>u2, u2>d |
| two fixed in a row add nothing | A, B, u1, u2 | B>u1, B>u2, u1>u2, u2>u1 |

**`solve`.** "untimed" plans are movable; A, B and F have a start.

| name | plans | matrix (seconds) | order | before | after | saved | method |
|---|---|---|---|---|---|---|---|
| swap two between anchors | A, u1, u2, B | A>u1 900, A>u2 300, u1>u2 600, u2>u1 600, u1>B 300, u2>B 900 | A, u2, u1, B | 2400 | 1200 | 1200 | bruteForce |
| a tie keeps the current order | A, u1, u2, B | A>u1 300, A>u2 300, u1>u2 600, u2>u1 600, u1>B 300, u2>B 300 | A, u1, u2, B | 1200 | 1200 | 0 | bruteForce |
| already the quickest | u1, u2, u3 | u1>u2 120, u1>u3 900, u2>u1 120, u2>u3 120, u3>u1 900, u3>u2 120 | u1, u2, u3 | 240 | 240 | 0 | bruteForce |
| a placeless plan keeps its place and is passed through | A, u1, x, u2 | A>u1 1200, A>u2 240, u1>u2 600, u2>u1 600 | A, u2, x, u1 | 1800 | 840 | 960 | bruteForce |
| crossed out and done plans stay put | u1, c✗, d✓, u2 | u1>d 900, u2>d 120, d>u1 120, d>u2 900 | u2, c, d, u1 | 1800 | 240 | 1560 | bruteForce |
| one way streets: asymmetric times | u1, u2, u3 | u1>u2 600, u1>u3 60, u2>u1 60, u2>u3 600, u3>u1 600, u3>u2 60 | u1, u3, u2 | 1200 | 120 | 1080 | bruteForce |
| saves under a minute | A, u1, u2, B | A>u1 330, A>u2 300, u1>u2 600, u2>u1 600, u1>B 300, u2>B 315 | A, u2, u1, B | 1245 | 1200 | 45 (not worth applying) | bruteForce |
| a fixed plan between slots | u1, F, u2, u3 | u1>F 900, u2>F 100, u3>F 500, F>u1 200, F>u2 900, F>u3 700, u1>u2 400, u1>u3 300, u2>u1 400, u2>u3 800, u3>u1 300, u3>u2 800 | u2, F, u1, u3 | 2600 | 600 | 2000 | bruteForce |

Three generated cases are written out in full in the JSON (every needed pair):
1. **"eight on a line from the hotel (brute force)":**
   - plans H (timed) then s1…s8 untimed, with line positions s1 3, s2 7, s3 1, s4 6, s5 0, s6 4, s7 2, s8 5, and H at
     −1;
   - matrix = |pos(a) − pos(b)| × 300;
   - result: order H, s5, s3, s7, s1, s6, s8, s4, s2; before 10200, after 2400, saved 7800, bruteForce.
2. **"nine on a line from the hotel (heuristic)":**
   - H then n1…n9 at 4, 8, 0, 6, 2, 7, 1, 5, 3 (H at −1), ×300;
   - result: order H, n3, n7, n5, n9, n1, n8, n4, n6, n2; before 13200, after 2700, saved 10500, heuristic.
3. **"ten round a block between two anchors (heuristic)":**
   - A (0,0) timed, r1…r10 untimed, B (0,1) timed;
   - grid: r1 (3,3), r2 (0,3), r3 (2,0), r4 (1,3), r5 (3,1), r6 (1,0), r7 (3,0), r8 (2,3), r9 (3,2), r10 (0,2);
   - matrix = Manhattan × 120;
   - result: order A, r6, r3, r7, r5, r9, r1, r8, r4, r2, r10, B; before 4440, after 1320, saved 3120, heuristic.

**`fetchPlan`:**
1. **"eleven untimed after the hotel":**
   - H timed at (51.5, −0.1), then m1…m11 at (51.5 + 0.001·i, −0.1), nothing cached, maxCalls 12.
   - `send`, 12 batches: [H, m1…m10]; [m1, m2…m11]; [m2, m1, m3…m11]; [m3, m2, m4, m1, m5…m11]; … (each origin's ten
     nearest, ties by day index).
   - `estimate`: [[H, [m11]]].
2. **"three between anchors, two cached":**
   - A (51.5, −0.1) timed; u1 (51.503), u2 (51.501), u3 (51.502), all −0.1; B (51.51, −0.1) timed;
   - cached: A>u1 and u2>u3;
   - `send`: [A, [u2, u3]], [u1, [u3, u2, B]], [u2, [u1, B]], [u3, [u1, u2, B]]; `estimate`: [].

**`lcg`** (the property tests' generator, so both platforms build the same instances):
- `state = state × 1664525 + 1013904223 mod 2³²`, as UInt32 (Swift `&*`, `&+`; Kotlin `Int` arithmetic, with values
  read as unsigned through `toUInt()`/`toLong() and 0xFFFFFFFF`).
- Seed 42 gives 1083814273, 378494188, 2479403867, 955863294, 1613448261.

**Instance generator** (property tests; identical on both platforms):
```
rnd = lcg(seed); k = minK + rnd() % (maxK − minK + 1)
plans = []; if rnd() % 2 == 1: plans += F0 (timed)
plans += m0…m(k−1) (untimed, placed)
if rnd() % 2 == 1: plans += F1 (timed)
if rnd() % 2 == 1: insert x (no place) at index rnd() % (plans.count + 1)
for each pair in neededPairs(plans) (in order): matrix[pair] = 60 + rnd() % 3541
```
Check values pin the generator and solver across platforms:

| bounds | seed | k | plans | before | after | order |
|---|---|---|---|---|---|---|
| 2…8 | 1 | 7 | F0, x, m0…m6 | 10916 | 3914 | F0, x, m3, m6, m1, m4, m2, m5, m0 |
| 2…8 | 2 | 2 | m0, m1, F1 | 3754 | 3754 | unchanged |
| 2…8 | 3 | 4 | F0, m0, x, m1, m2, m3 | 7224 | 4229 | F0, m0, x, m3, m1, m2 |
| 2…8 | 4 | 6 | m0…m5, F1 | 9502 | 4292 | m2, m0, m3, m4, m5, m1, F1 |
| 2…8 | 5 | 8 | F0, m0, m1, m2, x, m3…m7 | 12558 | 4668 | F0, m3, m4, m5, x, m6, m0, m2, m1, m7 |
| 9…12 | 1 | 9 | F0, m0, m1, x, m2…m8 | 13459 | 5014 | heuristic |
| 9…12 | 2 | 10 | m0…m9, F1 | 13074 | 5396 | heuristic |
| 9…12 | 3 | 11 | F0, m0…m7, x, m8…m10 | 23755 | 8266 | heuristic |

---

## 5. Tests per tier (by name)

iOS uses Swift Testing (`@Suite`, `@MainActor` where models are touched). Android names copy iOS's in backticks. Pure
Android tests also run on ART through `:compat:device` (`android/CLAUDE.md`).

### 5.1 Now and next
- **iOS `ClearlistTests/NowNextTests.swift`** (vectors):
  - `upcomingSkipsDoneCrossedOutAndIdeas`;
  - `momentsFollowTheVectors` (upcoming, phase, activity);
  - `leaveByRoundsTravelUpToWholeMinutes`;
  - `leaveNoticesFollowTheVectors`, `leaveNoticesSkipPlansForSomeoneElse`, `leaveNoticesAreNeverLate`,
    `leaveNoticesStayWithinADay`, `leaveNoticesKeepTheSixSoonest`;
  - `aFiredNoticeIsNotRepeatedForTheSameStart`, `aMovedPlanIsRemindedAgain`, `firedLedgerForgetsOldPlans`;
  - `minutesLeftFollowTheVectors`, `tripDayLinksNeedAStopAndARealDate`;
  - `remindersFollowAssigneesOnSharedTripsOnly`, `promptShowsOnlyWhenItCanHelp`, `textsReadInBritishEnglish`.
- **iOS `ClearlistTests/NowNextServiceTests.swift`** (in-memory SwiftData, fake center, stub travel store):
  - `collectsPlansOfLiveTripsOnly` (archived root, template, other account, an Idea with a time, a deleted stop);
  - `travelLegIsThePreviousPlaceInDayOrder`, `aCrossedOutPlanIsPassedForTheLeg`;
  - `asksForTheNextThreeLegsOnlyInTheForeground`;
  - `schedulerReplacesChangedRemindersAndRemovesStaleOnes`, `turningRemindersOffRemovesThemAll`,
    `refusedNotificationsScheduleNothing`;
  - `dueRemindersLeaveRoomForLeaveReminders`, `tripRootsLeaveTheEventCountdown`;
  - `snapshotHoldsTheNextEightWithin36Hours`.
- **iOS `ClearlistTests/NowNextPresentationTests.swift`** (shared files):
  - `phaseFollowsLeaveByAndStart`;
  - `widgetBoundariesAreEveryLeaveByAndStart`, `currentAndFollowingEntriesAtADate`;
  - `activityPlannerUpdatesInPlaceAndRestartsForAnotherTrip`, `activityPlannerEndsWithoutATarget`;
  - `staleDateIsLeaveByElseStart`.
- **iOS `ClearlistUITests/NowNextUITests.swift`** (`-clearlist.uiTestSeedTrip YES -clearlist.uiTestSeedTripToday YES
  -clearlist.uiTestSeedTravel stub`):
  - `testLeavePromptNotNowHidesIt` (with `-clearlist.uiTestLeavePrompt show`);
  - `testLeaveRemindersToggleInSettings`;
  - `testTripDayLinkOpensTheDay` (`XCUIApplication.open(URL)`).
- **Android `core/features-logic` `NowNextTest`:** the same names; plus `` `the ongoing notification follows the
  vectors` `` and `` `widget content follows the phase` ``.
- **Android `core/data`:**
  - `NowNextNoticesTest`: `` `the ongoing notification opens an hour before leaving` ``, `` `it posts again at leave
    by and hands over at the start` ``, `` `leave alarms are armed and recorded` ``, `` `a late alarm says how long
    is left` ``, `` `turning reminders off disarms them` ``, `` `the next three legs are asked for in the foreground
    only` ``;
  - `NowNextFeedTest` (Room): `` `collects plans of live trips only` ``, `` `travel leg is the previous place in day
    order` ``;
  - `EventCountdownNoticesTest` + `` `trip roots leave the event countdown` ``.
- **Android `core/platform` `NowNextNotificationTest`** (Robolectric): channels; ongoing with chronometer and
  promotion; the leave notice's title at delivery; nothing when the app may not post.
- **Android `core/network` `DeepLinkTest`** + `` `a trip day link names its stop and day` ``.
- **Android `widget`:** `TripNowNextWidgetTest` (`runGlanceAppWidgetUnitTest`: phases, empty, link) and
  `TripNowNextWidgetScreenshotTest` (small and medium, light and dark, font 2.0).
- **Android `feature/trip`:** `LeavePromptCardTest` (Robolectric: shows, Not Now, Turn On launches the permission) and
  `NowNextSourcesTest` (every §2.9 string and id against the iOS files).
- **Android `feature/settings`:** `SettingsSourcesTest` / `IosSettingsSourcesTest` follow the toggle.

### 5.2 Day map
- **iOS `ClearlistTests/DayMapTests.swift`:** `pinsFollowTheVectors`, `unplacedCountIgnoresCrossedOut`,
  `nextStopFollowsTheVectors`, `captionSaysNextStopOnlyToday`, `linksFollowTheVectors`,
  `mapButtonNeedsAPlacedPlan`.
- **iOS `ClearlistUITests/DayMapUITests.swift`:**
  - `testDayMapOpensFromTheDayAndSelectsAStop`: open day 1, `day-map`, rows, tap row 2, the card's name, `day-map-open`
    exists (not tapped);
  - `testMapButtonHiddenWithoutPlaces`: Paris's day without places.
- **Android `core/features-logic` `DayMapTest`:** the same names, plus `` `geojson is lng lat with numbers and
  selection` `` and `` `the schematic fits and centres the pins` ``.
- **Android `feature/trip`:**
  - `DayMapSheetTest` (schematic renderer): rows, selection, Open in Maps calls the opener with the vector URL, the
    attribution shows and opens the copyright page, the fallback footnote, the empty state;
  - `DayMapScreenshotTest`: light, dark, font 2.0, RTL;
  - `DayMapSourcesTest`.
- **Device only (owner):** `MapLibreDayMap` rendering, tapping, panning and its cache. It is listed under
  "Unverified Android code" in STATUS.md until checked.

### 5.3 Optimise
- **iOS `ClearlistTests/DayOptimiseTests.swift`:**
  - vectors: `estimatesFollowTheVectors`, `neededPairsFollowTheVectors`, `solveFollowsTheVectors`,
    `fetchPlanFollowsTheVectors`, `lcgFollowsTheVectors`, `generatedInstancesMatchTheCheckValues`;
  - properties, 200 seeds at 2…8 and 50 seeds at 9…16:
    - `resultIsAPermutationOfTheMovablePlans`, `fixedPlansNeverMove`, `neverWorseThanTheCurrentOrder`,
      `savedIsBeforeMinusAfter`;
    - `bruteForceMatchesAnIndependentSearch` (a separate recursive enumerator in the test);
    - `heuristicIsTwoOptLocallyOptimal`;
    - `aTieKeepsTheCurrentOrder` (a symmetric matrix with all costs equal);
    - `sameInputSameOutput` (twice, and with the matrix built in reversed insertion order);
    - `renamingPlansKeepsPositions`.
- **iOS `ClearlistTests/TravelMatrixTests.swift`** (fake provider, in-memory cache):
  - `cachedPairsAreNotFetched`, `aBatchIsOneCallOfUpToTenDestinations`, `atMostTwelveCallsARun`;
  - `quotaRunningOutMidMatrixEstimatesTheRest`, `a429StopsAndEstimatesTheRest`, `a422SkipsOnlyThatBatch`;
  - `unconfiguredUsesEstimatesOnly`, `signedOutUsesEstimatesOnly`, `noRouteIsEstimated`, `deadlineStopsFetching`;
  - `fetchedTimesReachTheGapRows`, `etaRepliesParseLikeAndroid`, `departAtIsSentOnlyForAFutureDriveOrTransit`;
  - `applyWritesOnlyChangedSortOrders`, `undoRestoresTheOrder`, `applyRefusesWhenTheDayChanged`.
- **iOS `ClearlistUITests/OptimiseUITests.swift`:**
  - `testOptimiseDayShowsSavingAndUndo`: the seeded optimise day; signed out, so the estimates footnote shows; Use This
    Order; toast; Undo restores the order.
- **Android `core/features-logic` `DayOptimiseTest`:** the same names (vectors and properties), also on ART.
- **Android `core/data` `TravelMatrixTest`:** the same names as iOS's `TravelMatrixTests` that apply. `fetchMatrix`
  runs against the scripted `fetch`, with a fake clock and sleeper, as `TravelStoreTest` does.
- **Android `feature/trip`:**
  - `TripViewModelRoomTest` + `` `optimise applies and undoes the order` `` and `` `optimise refuses when the day
    changed` ``;
  - `OptimiseSheetTest`;
  - `OptimiseScreenshotTest`: loading, result, already, estimates; font 2.0; RTL;
  - `OptimiseSourcesTest`.
- **Backend:** none. The existing `places-handler` tests already cover 10-destination `eta` and the limits.

---

## 6. Mutation targets

Each tier's builder reports a table like M5's (the overnight report, M5 second review). Each mutation must fail at
least one named test.

| Tier | Mutation |
|---|---|
| Now and next | `eligible` without `!checked`; without `onDay`; `upcoming` `>` → `≥`; tie order by id reversed; `leaveBy` minutes rounded down; `activityWindow` `≤` → `<`; `phase` `<` → `≤` at leaveBy; `LeaveNotices` `minAhead` `≥` → `>`; horizon `≤` → `<`; the fired check removed; `maxPending` 6 → 7; `remindsHere` ignoring the share; `minutesLeft` ceil → floor; the Android `ongoing` window −3600 → −1800; no "leave" alarm; trip roots back in the event countdown; due-reminder room not reserving 6 |
| Day map | pins keep crossed-out plans; numbering from 0; `modeIn` from the pin itself; `nextStop` using `<` for started; `nextStop` not skipping checked pins; Apple `dirflg` for transit `t`; Google coordinates `%.4f`; GeoJSON `[lat, lng]` |
| Optimise | `isMovable` without `!checked` / `!crossedOut`; placeless plans not transparent; the cost includes fixed→fixed legs; `neededPairs` missing slot→fixed; the brute-force tie rule removed; the limit 8 → 7; NN ties to the largest m; 2-opt `>` → `≥`; 2-opt stopping after one pass; estimate constants (104 → 100, +120 → +0); `meters` via `round`; batches origin-major instead of chunk-major; `maxCalls` 12 → 13; destinations not sorted by distance; 429 continuing; 422 stopping; `minSaving` `≥` → `>`; Apply writing unchanged sort orders; Undo restoring plans moved off the day |

---

## 7. Docs to update (in the same commits)

- `android/docs/API_CONTRACT.md` §3.15 (`places` eta):
  - iOS calls it too, for Optimise;
  - ≤ 10 destinations per call, ≤ 12 calls per run, 15 s;
  - the client quotas on both platforms;
  - the `departAt` rule;
  - no wire change. Cite `ServicesDayOptimise.swift` and `TravelEtaStore.fetchMatrix`.
- `android/docs/IOS_FEATURE_INVENTORY.md`: the new screens (Day map sheet, Optimise sheet, prompt card), the Live
  Activity and widget, the strings and ids from §2.9, §3.5 and §4.6.
- `android/STATUS.md`:
  - a dated line per Android commit that finishes a tier;
  - "Unverified Android code: MapLibreDayMap (device)";
  - the APK size change.
- `supabase/BACKEND_REVIEW.md`: a short entry that iOS now calls `places` `eta` for Optimise, with the worst case
  per run. No server change.
- `supabase/ROLLOUT.md`: no migration, and a smoke check for a 9-call optimise run under the per-account limits.
- `web/src/pages/Legal.tsx` and `android/docs/PLAY_DATA_SAFETY.md` (haiku drafts, flagged for the owner):
  - Android's day map loads map tiles from OpenFreeMap, which receives the device's IP address and the map area
    viewed; nothing is stored by Clearlist.
  - On iPhone, Optimise sends the day's plan coordinates to Clearlist's server for travel times, as Android already
    does for travel gaps.
  - Leave reminders, the Live Activity and widgets are local.
- `docs/IOS_RECOMMENDED_CHANGES.md`:
  - Android's ongoing notification changes phase at leave-by without the app; iOS would need ActivityKit push;
  - Android words a late reminder "Leave in 4 min" / "Time to leave".
- `docs/plans/2026-11-overnight-report.md` (the conductor): the decisions in §9 and the deviations in §10.

## 8. Owner steps

1. **Device checks** (record them in the report):
   - **Live Activity:** the lock screen and Dynamic Island in all four phases, and that it goes stale at leave-by.
   - **Leave reminder:** that it arrives 10 minutes before leave-by on both platforms.
   - **Android ongoing notification:** promoted to a Live Update on Android 16; exact alarms on and off.
   - **Widgets:** both platforms, through a plan's start.
   - **Day map:** MapKit, and MapLibre rendering, taps, pan, offline and the fallback.
   - **Optimise:** with real ETAs once the Maps key is deployed.
2. **OpenFreeMap:** confirm its terms at release (free, no key, commercial use, the attribution wording), and consider
   sponsoring it. If the owner prefers another source, `DayMapStyle.URL` is one constant.
3. **APK size:** accept MapLibre's size, and check Play's pre-launch report for 16 KB page-size compliance.
4. **Privacy:** review the privacy-policy and Data Safety drafts (§7).
5. **Optional:** the Time Sensitive notifications entitlement, if leave reminders should break through Focus. It is
   off by design.
6. **Nothing else.** No migration or Edge function deploy; no CloudKit schema change (no new SwiftData fields); no
   new secret.

## 9. Decisions

| # | Decision | Why |
|---|---|---|
| D1 | "Next plan" = the soonest eligible timed plan (not done, not crossed out, on a day) with start > now, across the account's live trips | A started plan is "now", so the surfaces move on to what you must leave for |
| D2 | Leave-by = start − M6 travel minutes (rounded up) for the leg into the plan; stale values are used; no travel → "Starts in" and no reminder | Same numbers as the gap row's "Leave by" |
| D3 | iOS Live Activity: started at app runs when the next plan is ≤ 8 h ahead; stale at leave-by, else start; moved or ended at the next run | ActivityKit's limits (M3's rule); no push |
| D4 | Android ongoing notification: the final hour before leave-by (or start), re-posted at leave-by, handed over at start | M3's deviation kept: Android can post on time from the background |
| D5 | Assignees affect reminders only, not what the surfaces show | The surfaces are the trip's agenda; an alert is personal |
| D6 | ETAs: read from the M6 caches; only the next 3 legs within 12 h are asked for, only in the foreground | §9 "don't pre-fetch", with the one fetch that serves visible surfaces |
| D7 | Reminder: one per plan per start, 10 min before leave-by, never late (≥ 5 s ahead), ≤ 24 h ahead, ≤ 6 pending; iOS interval trigger; Android exact or a centred 10-minute window with the minutes worked out at delivery | Dedupe without a server; zone-proof; honest when Android is late |
| D8 | "Leave Reminders" setting (default on); permission asked only from a Day-screen card | Never an unprompted system prompt |
| D9 | Trip roots leave M3's event countdown | A root's eventDate is local noon of day 1 (an arbitrary target), and it would double Now and next |
| D10 | Taps open the Day screen through `clearlist://list?id&stop&day` and `clearlist.openTripDay` | The `openBillID` pattern; old links keep working |
| D11 | iOS widget from a pre-formatted App Group snapshot with a timeline at every leave-by and start; Android Glance from Room with a Chronometer and WorkManager redraws | The widget extension compiles no trip code, and `project.pbxproj` can't change |
| D12 | Android map: MapLibre + OpenFreeMap; Google, OSMF tiles, osmdroid and Apple snapshots rejected (§3.1) | Free, keyless, no billing, within tile policies |
| D13 | The route is straight dashed segments in day order | No quota, works offline, same on both platforms |
| D14 | The selection starts at the next stop; "Open in Maps" is Apple Maps on iOS (Google in a menu) and Google Maps on Android, from the current location, in the leg's mode | Each platform's maps app |
| D15 | Optimise moves only untimed, placed, to-do plans, within the positions they hold; the rest are fixed; placeless and crossed-out plans are transparent; open path | Times and done plans are commitments; placeless plans have no position in space |
| D16 | Leg mode = the origin's `travelModeToNext`, which moves with the plan; Apply writes only `sortOrder` | The cost matches the gap rows afterwards; minimal sync |
| D17 | k ≤ 8 brute force (ties → current order); 9…20 repeated NN + best-improvement 2-opt (ties → smallest (i, j)); > 20 not offered | The plan's split, made deterministic |
| D18 | Matrix: cache → `places` `eta` on both platforms → straight-line estimates; ≤ 12 calls of ≤ 10, chunk-major nearest-first, 15 s; anything that stops fetching estimates the rest, labelled | MKDirections has no matrix call; never a dead end |
| D19 | No backend change | `eta` already batches 10; a matrix op saves no Apple calls |
| D20 | Apply only when saving ≥ 60 s; 5 s Undo; refuse if the day changed | Don't churn for seconds; safe on shared trips |
| D21 | The opening-hours warning is skipped | M4 stores no hours |
| D22 | Three vector files on the TravelVectors pattern, one `:app` sources test | Parity that can't drift |

## 10. Deviations from the plan

- **Android's ongoing notification** shows the final hour before leave-by rather than the whole trip, as M3 did. It
  updates at leave-by without the app; iOS can't.
- **Android's reminder text** is worked out at delivery ("Leave in 4 min for …", "Time to leave for …"), because an
  inexact alarm may fire within its 10-minute window.
- **iOS calls the `places` function's `eta` op** for Optimise, although M6 uses MKDirections on iOS. MKDirections has
  no many-destination call, and 72 single calls at 20 a minute would take over 3 minutes.
- **Android's map** is MapLibre with OpenFreeMap, not osmdroid with OSM's own tiles. It is light in dark mode, and has
  an always-visible attribution and a fallback schematic (Android-only strings).
- **"Open next stop in Maps"** is the selection card's "Open in Maps", whose selection starts at the next stop.
- **No opening-hours warning** (no data).

---

## 11. Task breakdown (dependency order)

Models follow plan §4: maths `opus`; iOS and Android implementation and tests `sonnet`; docs `haiku`; reviews `opus`.
Run at most one xcodebuild and one Gradle build at a time (overnight report, infrastructure notes). Each task runs its
platform's unit tests. iOS UI tests run only in T2b, T3 and T4, with Gradle idle. Commit per platform per task
(`feat(ios): …`, `feat(android): …`, `test(…)`, `docs: …`).

| Task | Model | Depends on | Parallel with | Files (new **N** / edited **E**) |
|---|---|---|---|---|
| **T1** Optimise maths, both platforms: `OptimisePlan`, `DayOptimise` (§4.1-4.2), `TravelEstimate`, `MatrixPlan` (§4.3 pure parts), `sortOrders` / `applyOrder`; vectors §4.7; property tests §5.3 (pure); `M9VectorsSourcesTest` with "Optimise" | opus | none | T2a | iOS **N** `Clearlist/UtilitiesDayOptimise.swift`, `ClearlistTests/DayOptimiseTests.swift`, `ClearlistTests/OptimiseVectors.json`. Android **N** `core/features-logic/…/DayOptimise.kt`, `core/features-logic/src/test/…/DayOptimiseTest.kt`, `…/OptimiseVectors.kt`, `app/src/test/…/M9VectorsSourcesTest.kt`; **E** `app/build.gradle.kts` (one inputs block for all three `*Vectors` pairs) |
| **T2a** Now-and-next rules and shared types, iOS: `NowNextPlan`, `NowNext`, `LeaveNotices`, `LeavePrompt`, `TripDayLink`, `NowNextText`, `NowNextActivityPlanner`; `TripNowNextAttributes`; `NowNextEntry`, `NowNextPhase`, `AppGroupService.writeNowNext/readNowNext`; `TravelRequests.of` / `.gap`, `TravelText.journey`; vectors §2.10 | sonnet | none | T1 | **N** `Clearlist/UtilitiesNowNext.swift`, `ClearlistTests/NowNextTests.swift`, `ClearlistTests/NowNextPresentationTests.swift`, `ClearlistTests/NowNextVectors.json`. **E** `Clearlist/ModelsShoppingActivity.swift`, `Clearlist/UtilitiesAppGroup.swift`, `Clearlist/UtilitiesTravel.swift`, `Clearlist/ViewsTravelGap.swift` (`TravelGapSlot.request` via `.gap`) |
| **T2b** iOS Now and next, app side: `ServicesNowNext.swift` (collector, service, activity service, scheduler); ContentView wiring and event-countdown exclusion; deep link and `TripRootView`; due-reminder room; Settings toggle and footnote; prompt card + its `DayPage` row; seeds (`uiTestSeedTripToday`, the optimise day); `NowNextServiceTests`, `NowNextUITests` | sonnet | T2a | T2c, T5 | **N** `Clearlist/ServicesNowNext.swift`, `Clearlist/ViewsLeavePromptCard.swift`, `ClearlistTests/NowNextServiceTests.swift`, `ClearlistUITests/NowNextUITests.swift`. **E** `Clearlist/ContentView.swift`, `Clearlist/ClearlistApp.swift`, `Clearlist/ViewsTripRootView.swift`, `Clearlist/ServicesNotificationService.swift`, `Clearlist/ViewsSettingsView.swift`, `Clearlist/ViewsTripDayView.swift` (DayPage prompt row only), `Clearlist/ServicesTripSeed.swift` |
| **T2c** iOS widget extension: Live Activity UI, Now and Next widget, bundle registration | sonnet | T2a | T2b, T5 | **N** `ClearlistWidget/TripNowNextLiveActivity.swift`, `ClearlistWidget/TripNowNextWidget.swift`. **E** `ClearlistWidget/ClearlistWidgetBundle.swift` |
| **T3** iOS Day map: rules, vectors §3.2, sheet, toolbar wiring, flag on; tests §5.2 | sonnet | T2b (shares `ViewsTripDayView.swift`) | T5, T6 | **N** `Clearlist/UtilitiesDayMap.swift`, `Clearlist/ViewsDayMapSheet.swift`, `ClearlistTests/DayMapTests.swift`, `ClearlistTests/DayMapVectors.json`, `ClearlistUITests/DayMapUITests.swift`. **E** `Clearlist/ViewsTripDayView.swift` (toolbar Map + sheet), `Clearlist/UtilitiesTripText.swift` (`TripFeatures.dayMap = true`) |
| **T4** iOS Optimise integration: `ServicesDayOptimise.swift` (provider, `PlacesETAReply`, `EtaCallQuota`, runner, apply/undo), sheet, toolbar button + undo toast; `SupabaseManager.places`; `TravelETAStore.absorb`; tests §5.3 (`TravelMatrixTests`, `OptimiseUITests`) | sonnet | T1, T3 (shares `ViewsTripDayView.swift`), T2b (seed) | T6, T7 | **N** `Clearlist/ServicesDayOptimise.swift`, `Clearlist/ViewsOptimiseDaySheet.swift`, `ClearlistTests/TravelMatrixTests.swift`, `ClearlistUITests/OptimiseUITests.swift`. **E** `Clearlist/ViewsTripDayView.swift`, `Clearlist/ServicesSupabaseManager.swift`, `Clearlist/ServicesTravelETA.swift` |
| **T5** Android Now-and-next rules: `NowNext.kt` (incl. `ongoing`, `NowNextWidgetContent`, `NowNextText`, `LeaveNotices`, `LeavePrompt`, `TripDayLink`), `TravelRequests.gap`, `TravelText.journey`; vectors copy; add "NowNext" to `M9VectorsSourcesTest` | sonnet | T2a, T1 (sources test file) | T2b, T2c, T3 | **N** `core/features-logic/…/NowNext.kt`, `core/features-logic/src/test/…/NowNextTest.kt`, `…/NowNextVectors.kt`. **E** `core/features-logic/…/TravelLogic.kt`, `feature/trip/…/TravelGap.kt` (`:107` via `.gap`), `app/src/test/…/M9VectorsSourcesTest.kt` |
| **T6** Android Now and next, platform side: `ListStore.tripTrees` + `RoomListStore` + DAO; `NowNextFeed`, `NowNextNotices`; `AndroidNowNext` + channels; DI, receiver, manifest, startup/follow/rearm; `AppSettings` (`LEAVE_REMINDERS`, `LEAVE_PROMPT_DISMISSED`, `OPEN_TRIP_DAY`); DeepLink and AppLinks; Settings toggle; `LeavePromptCard` + its `DayPage` row; `TripViewModel.openTripDay` + `TripScreen` push; event-countdown exclusion; `TripSeed.kt` seeds; tests §5.1 | sonnet | T5, T2b | T3, T4 | **N** `core/data/…/NowNextFeed.kt`, `core/data/…/NowNextNotices.kt`, `core/platform/…/AndroidNowNext.kt`, `app/…/di/NowNextModule.kt`, `app/…/startup/NowNextReceiver.kt`, `feature/trip/…/LeavePromptCard.kt` + tests. **E** `core/data/…/ListStore.kt`, `core/database/…/RoomListStore.kt` (+ DAO), `core/data/…/EventCountdownNotices.kt`, `core/data/…/AppSettings.kt`, `core/data/…/AppLinks.kt`, `core/network/…/DeepLink.kt`, `core/platform/…/ClearlistNotifications.kt` (+ strings), `app/…/ClearlistApp.kt`, `app/…/startup/AppStartupSteps.kt`, `app/…/startup/RearmRemindersReceiver.kt`, `app/src/main/AndroidManifest.xml`, `feature/settings` (toggle, strings), `feature/trip/…/TripDayScreen.kt` (prompt row), `feature/trip/…/TripViewModel.kt`, `feature/trip/…/TripScreen.kt`, `feature/trip/…/TripSeed.kt`, `feature/trip/build.gradle.kts` (iOS inputs), `feature/trip/src/main/res/values/strings.xml` |
| **T7** Android widget: `TripNowNextWidget`, receiver, info xml, `NowNextWidgetUpdates`, entry point; tests | sonnet | T6 (feed), T2c (iOS words) | T4 | **N** `widget/…/TripNowNextWidget.kt`, `widget/…/NowNextWidgetUpdates.kt`, `widget/src/main/res/xml/trip_now_next_widget_info.xml` + tests. **E** `widget/src/main/AndroidManifest.xml`, `widget/…/WidgetEntryPoint.kt`, `widget/…/WidgetViews.kt` (Chronometer helper internal), `widget/src/main/res/values/strings.xml`, `widget/build.gradle.kts` (iOS inputs) |
| **T8** Android Day map: `DayMap.kt` + vectors copy (add "DayMap" to the sources test); `DayMapSheet`, `MapLibreDayMap`, `RouteSchematic`; toolbar button; flag on; MapLibre dependency; Credits; icons; tests §5.2 | sonnet | T3, T6 (shares `TripScreen.kt`, `feature/trip/build.gradle.kts`, strings) | T4 | **N** `core/features-logic/…/DayMap.kt`, `…/test/…/DayMapTest.kt`, `…/DayMapVectors.kt`, `feature/trip/…/DayMapSheet.kt`, `feature/trip/…/MapLibreDayMap.kt`, `feature/trip/…/RouteSchematic.kt` + tests. **E** `core/features-logic/…/TripText.kt` (`DAY_MAP = true`), `feature/trip/…/TripScreen.kt`, `feature/trip/build.gradle.kts`, `feature/trip/src/main/res/values/strings.xml`, `gradle/libs.versions.toml`, `feature/settings/…/Credits.kt` (+ strings, `CreditsTest`), `app/src/test/…/OpenSourceNoticesTest.kt`, `app/src/test/…/M9VectorsSourcesTest.kt`, `tools/generate_icons.py` (+ regenerated icons) |
| **T9** Android Optimise integration: `TravelEtaStore.fetchMatrix` (shared `send` refactor), `TravelMatrix.kt`, `TripViewModel` optimise / apply / undo, `OptimiseSheet`, toolbar button + toast; icons; tests §5.3 | sonnet | T1, T4, T8 (shares `TripScreen.kt`, `TripViewModel.kt`, strings, icons) | none | **N** `core/data/…/TravelMatrix.kt`, `feature/trip/…/OptimiseSheet.kt` + tests. **E** `core/data/…/TravelEtaStore.kt`, `feature/trip/…/TripViewModel.kt`, `feature/trip/…/TripScreen.kt`, `feature/trip/build.gradle.kts`, `feature/trip/src/main/res/values/strings.xml`, `tools/generate_icons.py` |
| **T10** Docs §7 | haiku | T4, T9 | T11 | `android/docs/API_CONTRACT.md`, `android/docs/IOS_FEATURE_INVENTORY.md`, `android/STATUS.md`, `supabase/BACKEND_REVIEW.md`, `supabase/ROLLOUT.md`, `web/src/pages/Legal.tsx`, `android/docs/PLAY_DATA_SAFETY.md`, `docs/IOS_RECOMMENDED_CHANGES.md` |
| **T11** Adversarial review per §8.5: parity, the mutation tables, quota maths, the notification dedupe, tests that would pass on broken code | opus | each tier's iOS and Android tasks (run after T2c+T7, T3+T8, T4+T9) | T10 | read-only, then fixes by the owning task's model |

**Suggested waves:**
1. T1 ∥ T2a.
2. T2b ∥ T2c ∥ T5. Stagger the two xcodebuilds; T5 uses Gradle.
3. T3 (iOS) ∥ T6 (Android).
4. T4 (iOS) ∥ T7 (Android).
5. T8.
6. T9.
7. T10 ∥ T11, then fixes and the §8 gate.

**Collision notes.**
- The in-flight bills-on-trips work (header) owns `ViewsTripRootView.swift`, `ServicesSupabaseManager.swift`,
  `TripViewModel.kt`, `TripScreen.kt`, `TripState.kt` and `feature/trip`'s build file and strings until it's
  committed. T2b, T4, T6, T8 and T9 wait for it.
- `ViewsTripDayView.swift` is edited by T2b, T3 and T4, in that order.
- `TripScreen.kt`, `TripViewModel.kt`, `feature/trip/build.gradle.kts` and `feature/trip`'s `strings.xml` are edited
  by T6, T8 and T9, in that order.
- `M9VectorsSourcesTest.kt` is edited by T1, T5 and T8, in that order.
- `ServicesTripSeed.swift` and `TripSeed.kt` are edited only by T2b and T6, which also add the optimise day that T4
  and T9 use.

**T1's and T2a's briefs** point at Appendix A. They first reproduce every table in §2.10 and §4.7 with it (run it
with `node`), then write the Swift and the Kotlin.

---

## Appendix A. Reference implementation (JavaScript; not shipped)

This is the code that produced §2.10 and §4.7. To check: save it as `ref.mjs`, build the vectors' inputs, and compare.
Swift and Kotlin follow it line for line; the names match §2.1, §4.2 and §4.3. Plans use
`{id, place: {lat, lng} | null, start: int | null, checked, crossedOut}`; matrices use `"from>to"` keys.

```js
export const R = 6371000;
const rad = d => d * Math.PI / 180;

// TravelEstimate
export function haversineMeters(a, b) {
  const dLat = rad(b.lat - a.lat), dLng = rad(b.lng - a.lng);
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(rad(a.lat)) * Math.cos(rad(b.lat)) * Math.sin(dLng / 2) ** 2;
  return Math.floor(R * 2 * Math.asin(Math.min(1, Math.sqrt(h))) + 0.5);
}
export function estimateSeconds(meters, mode) {
  switch (mode) {
    case "walk": return Math.floor((meters * 104 + 99) / 100);
    case "drive": return Math.floor((meters * 168 + 999) / 1000) + 120;
    case "transit": return Math.floor((meters * 312 + 999) / 1000) + 300;
  }
}

// DayOptimise
export const isWaypoint = p => p.place != null && !p.crossedOut;
export const isMovable = p => p.start == null && p.place != null && !p.checked && !p.crossedOut;

export function waypointPositions(plans) {          // [{index, kind: "slot" | "fixed", id}] in day order
  const out = [];
  plans.forEach((p, index) => { if (isWaypoint(p)) out.push({ index, kind: isMovable(p) ? "slot" : "fixed", id: p.id }); });
  return out;
}

export function neededPairs(plans) {
  const pos = waypointPositions(plans), movables = plans.filter(isMovable).map(p => p.id), set = new Set();
  for (let i = 0; i + 1 < pos.length; i++) {
    const u = pos[i], v = pos[i + 1];
    if (u.kind === "slot" && v.kind === "slot") { for (const a of movables) for (const b of movables) if (a !== b) set.add(`${a}>${b}`); }
    else if (u.kind === "fixed" && v.kind === "slot") { for (const m of movables) set.add(`${u.id}>${m}`); }
    else if (u.kind === "slot" && v.kind === "fixed") { for (const m of movables) set.add(`${m}>${v.id}`); }
  }
  const index = Object.fromEntries(plans.map((p, i) => [p.id, i]));
  return [...set].map(k => k.split(">")).sort((x, y) => index[x[0]] - index[y[0]] || index[x[1]] - index[y[1]]);
}

export function arrange(plans, assignment) {         // movables into the movable indices, in assignment order
  const movables = plans.filter(isMovable); let next = 0;
  return plans.map(p => (isMovable(p) ? movables[assignment[next++]] : p));
}

export function cost(plans, assignment, matrix) {    // legs with at least one movable end
  const movable = new Set(plans.filter(isMovable).map(p => p.id));
  const seq = arrange(plans, assignment).filter(isWaypoint);
  let total = 0;
  for (let i = 0; i + 1 < seq.length; i++) {
    const a = seq[i].id, b = seq[i + 1].id;
    if (movable.has(a) || movable.has(b)) total += matrix[`${a}>${b}`];
  }
  return total;
}

const lexLess = (a, b) => { for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return a[i] < b[i]; return false; };
function permutations(k) {
  const out = [];
  const rec = (prefix, rest) => rest.length ? rest.forEach((x, i) => rec([...prefix, x], [...rest.slice(0, i), ...rest.slice(i + 1)])) : out.push(prefix);
  rec([], [...Array(k).keys()]);
  return out;
}

export function solve(plans, matrix) {
  const movables = plans.filter(isMovable), k = movables.length, identity = [...Array(k).keys()];
  const before = cost(plans, identity, matrix);
  let best = identity, bestCost = before, method;
  if (k <= 8) {
    method = "bruteForce";
    for (const perm of permutations(k)) {
      const c = cost(plans, perm, matrix);
      if (c < bestCost || (c === bestCost && lexLess(perm, best))) { best = perm; bestCost = c; }
    }
  } else {
    method = "heuristic";
    const pos = waypointPositions(plans), slotPred = [];   // per slot: null | {kind:"slot"} | {kind:"fixed", id}
    let slot = 0;
    for (let i = 0; i < pos.length; i++) if (pos[i].kind === "slot") {
      const prev = i > 0 ? pos[i - 1] : null;
      slotPred[slot++] = prev == null ? null : prev.kind === "slot" ? { kind: "slot" } : { kind: "fixed", id: prev.id };
    }
    for (let s = 0; s < k; s++) {                        // repeated nearest neighbour
      const a = [s], used = new Set([s]);
      for (let i = 1; i < k; i++) {
        const pred = slotPred[i].kind === "slot" ? movables[a[i - 1]].id : slotPred[i].id;
        let pick = -1, pickCost = Infinity;
        for (let m = 0; m < k; m++) if (!used.has(m)) {
          const c = matrix[`${pred}>${movables[m].id}`];
          if (c < pickCost) { pick = m; pickCost = c; }
        }
        a.push(pick); used.add(pick);
      }
      const c = cost(plans, a, matrix);
      if (c < bestCost) { best = a; bestCost = c; }
    }
    for (let pass = 0; pass < 1000; pass++) {            // 2-opt, best improvement, ties to the smallest (i, j)
      let move = null, gain = 0;
      for (let i = 0; i < k - 1; i++) for (let j = i + 1; j < k; j++) {
        const cand = [...best.slice(0, i), ...best.slice(i, j + 1).reverse(), ...best.slice(j + 1)];
        const g = bestCost - cost(plans, cand, matrix);
        if (g > gain) { gain = g; move = cand; }
      }
      if (!move) break;
      best = move; bestCost -= gain;
    }
  }
  return { order: arrange(plans, best).map(p => p.id), assignment: best, before, after: bestCost, saved: before - bestCost, method };
}

// MatrixPlan.batches
export function fetchPlan(plans, cachedKeys, maxCalls = 12, maxDestinations = 10) {
  const index = Object.fromEntries(plans.map((p, i) => [p.id, i])), byId = Object.fromEntries(plans.map(p => [p.id, p]));
  const origins = new Map();
  for (const [a, b] of neededPairs(plans).filter(([a, b]) => !cachedKeys.has(`${a}>${b}`))) {
    if (!origins.has(a)) origins.set(a, []);
    origins.get(a).push(b);
  }
  const chunks = [];
  for (const [o, dests] of origins) {
    const sorted = [...dests].sort((x, y) =>
      haversineMeters(byId[o].place, byId[x].place) - haversineMeters(byId[o].place, byId[y].place) || index[x] - index[y]);
    for (let c = 0; c * maxDestinations < sorted.length; c++) chunks.push({ origin: o, chunk: c, to: sorted.slice(c * maxDestinations, (c + 1) * maxDestinations) });
  }
  chunks.sort((x, y) => x.chunk - y.chunk || index[x.origin] - index[y.origin]);
  return { send: chunks.slice(0, maxCalls).map(c => [c.origin, c.to]), estimate: chunks.slice(maxCalls).map(c => [c.origin, c.to]) };
}

// Property-test generator
export function lcg(seed) { let s = seed >>> 0; return () => (s = (Math.imul(s, 1664525) + 1013904223) >>> 0); }

// NowNext (plans: {id, start, travelSeconds, checked, crossedOut, onDay, remindsHere})
export const minutes = s => Math.max(1, Math.floor((Math.max(s, 0) + 59) / 60));          // TravelMath.minutes
export const eligible = p => !p.checked && !p.crossedOut && p.onDay;
export const upcoming = (plans, now, limit = Infinity) =>
  plans.filter(p => eligible(p) && p.start > now).sort((a, b) => a.start - b.start || (a.id < b.id ? -1 : a.id > b.id ? 1 : 0)).slice(0, limit);
export const leaveBy = p => (p.travelSeconds == null ? null : p.start - minutes(p.travelSeconds) * 60);
export function phase(p, now) {
  const l = leaveBy(p);
  if (l != null) return now < l ? { kind: "leaveIn", until: l } : now < p.start ? { kind: "timeToLeave", until: p.start } : { kind: "startingNow" };
  return now < p.start ? { kind: "startsIn", until: p.start } : { kind: "startingNow" };
}
export function leaveNotices(plans, now, fired = {}) {    // lead 600, minAhead 5, horizon 86400, maxPending 6
  const out = [];
  for (const p of upcoming(plans, now)) {
    const l = leaveBy(p);
    if (!p.remindsHere || l == null) continue;
    const fireAt = l - 600;
    if (fireAt < now + 5 || fireAt > now + 86400 || fired[p.id] === p.start) continue;
    out.push({ id: `clearlist.leave.${p.id}`, plan: p.id, fireAt, leaveBy: l });
  }
  return out.sort((a, b) => a.fireAt - b.fireAt || (a.plan < b.plan ? -1 : 1)).slice(0, 6);
}
export function activityTarget(plans, now) { const n = upcoming(plans, now, 1)[0]; return n && n.start - now <= 8 * 3600 ? n.id : null; }
export function ongoing(plans, now) {                      // Android only
  const n = upcoming(plans, now, 1)[0];
  if (!n) return { show: null, alarms: {} };
  const l = leaveBy(n), open = (l ?? n.start) - 3600, alarms = {};
  if (now < open) { alarms.open = open; return { show: null, alarms }; }
  if (l != null && l > now) alarms.leave = l;
  alarms.start = n.start;
  return { show: n.id, phase: phase(n, now).kind, alarms };
}
export const minutesLeft = (leaveByAt, now) => Math.max(0, Math.ceil((leaveByAt - now) / 60));
```

# Overnight build plan: holidays, itineraries, bill splitting

Written for a Claude Code session that will run this unattended overnight in
`/Users/xav/VS Code/Clearlist`. Read it all once before starting. The owner
has already answered the product questions (§3), so don't stop to ask them
again. When something here is ambiguous, pick the option that fits the iOS
reference app and the repo's CLAUDE.md files, and record the decision in your
final report.

---

## 1. Ground rules

- **Read first:** `CLAUDE.md`, `ios/CLAUDE.md`, `android/CLAUDE.md`,
  `android/PLAN.md` (skim), `android/docs/API_CONTRACT.md` (the sections you
  touch) and `supabase/BACKEND_REVIEW.md`.
- **iOS is the reference product.** Build each feature on iOS first, then port
  it to Android feature for feature: same strings, accessibility identifiers
  (Android testTags) and behaviour. Android comments cite iOS `file:line`.
- **Backend:** every wire change gets a new migration in
  `supabase/migrations/` (never edit an existing one), tests in
  `supabase/tests/`, and an update to `android/docs/API_CONTRACT.md` in the
  same commit. List each new migration in `supabase/ROLLOUT.md`, as earlier
  migrations are.
- **Branch:** create `feature/holiday-planning` from `main` (which now has
  everything from `android/app-build`) and work only there. Never commit to
  `main`.
- **Commits:** Conventional Commits with the platform in the scope
  (`feat(ios): …`, `feat(android): …`, `feat(supabase): …`, `feat(web): …`,
  `test(…)`, `docs(…)`). Commit per platform. End every commit message with
  `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Update
  `android/STATUS.md` (a dated line at the top of `## Log`) in each Android
  commit that finishes a milestone.
- **Pushing:** after a milestone passes every check in §8, push
  `feature/holiday-planning`, so progress survives the night. Don't open or
  merge PRs.
- **Never:**
  - deploy migrations or Edge functions, or call any real Supabase project;
  - call Apple's live APIs from tests, or put any secret in git;
  - skip, disable or weaken a test, or re-record a screenshot just to get green;
  - change the uncommitted owner files: `android/gradle.properties`,
    `android/gradle/gradle-daemon-jvm.properties`, the Watch `.xcscheme`,
    `ios/Clearlist.xcodeproj/xcshareddata/xcodecloud/`, `.claude/` and
    `Clearlist/`. Leave them unstaged.
- **Wire format** (android/CLAUDE.md):
  - lowercase UUIDs; whole-second UTC `Z` timestamps;
  - never send `updated_at` and the other server-owned columns;
  - send related fields together;
  - explicit `null` when clearing a field;
  - new optional columns stay out of full rows until they're set;
  - run `ServerBounds` on every new text field.
- **Older app versions must keep working.** Personal lists sync between a
  user's Apple devices through CloudKit (SwiftData), so a new value an older
  build can't decode will crash that build.
  - Add only optional fields, or fields with defaults.
  - Don't add cases to enums stored in SwiftData models. In particular, don't
    add a `ListType` case; use a new optional `String` field instead.
  - Shared lists decode unknown `list_type` values as `.general` on both
    platforms already. Keep it that way.
- **Money:** store every amount as integer minor units (pence) plus an ISO
  4217 currency code, never `Double`. (The existing `estimatedPrice: Double`
  stays as it is.)

## 2. Environment facts, verified on this machine

- **Android:**
  - No system JDK. Run Gradle with
    `JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"`
    (JDK 25) from `android/`.
  - `./gradlew check --console=plain --continue` is the full gate. Warnings
    are errors; ktlint_official, max 140 columns (`./gradlew <module>:ktlintFormat`).
  - **Known baseline failure:** `:app` `RightToLeftScreensTest` (5 screenshots:
    analytics, shopping, home, list, item details) fails on the unchanged code
    under JDK 25 (ar-XB digits render as Latin). Ignore exactly those 5. Every
    other screenshot diff is a real change.
  - Copy the git-ignored `android/local.properties` and
    `android/app/google-services.json` into any worktree you make.
- **iOS:**
  - Unit tests:
    `xcodebuild test -project ios/Clearlist.xcodeproj -scheme Clearlist -destination 'platform=iOS Simulator,id=C9BF7EC7-EDD6-4459-ABC0-C47230F278C7' -only-testing:ClearlistTests -derivedDataPath ios/build/dd`
    (544 pass today).
  - Full gate: `bash ios/scripts/check.sh` (unit tests, 9 UI tests, release
    build, Watch build).
  - **If the Xcode app is open it holds the project's file-coordination lock,
    and `xcodebuild` hangs with no output.** If a run prints nothing past its
    command line for 2 minutes, check `pgrep -fl Xcode.app/Contents/MacOS/Xcode`,
    note it in the report and carry on with other work. Don't kill the
    owner's Xcode.
  - Run iOS UI tests only while Gradle is idle; they flake under CPU load.
    `testArchivedListOpensReadOnlyThenRestoresAndDeletes` is intermittent at a
    long-press step: rerun it alone before calling it a failure.
    `WideLayoutUITests` fails on baseline (not in the gate).
  - The project enables `MemberImportVisibility`: import the module that
    defines any member you use (e.g. `import SwiftUI` in tests that use
    `TimelineSchedule` modes).
  - Follow `ios/CLAUDE.md`: no `import UIKit` in views, no
    `Color(.systemX)`, platform guards for iOS-only modifiers.
- **Backend:**
  - `npm ci --prefix supabase/tests --ignore-scripts` once, then
    `node --test --test-concurrency=1 supabase/tests/*.test.mjs` (63 pass).
  - `cd supabase/functions && deno check */index.ts`.
  - Tests use PGlite and stubbed `fetch`. No network.
- **Website:** `npm test --prefix web && npm run build --prefix web` (12 pass).
- **Shared Edge helpers already exist; use them:**
  - `supabase/functions/_shared/http.ts`: `json`, `error`, `postHandler`,
    `readJson`, `BodyError`.
  - `_shared/auth.ts`: `authenticate`, `jwtUser`, `ServiceClient`.
  - `_shared/jwt.ts`: `signES256`, `signRS256`, `base64url`, `pemBytes`.
  - `_shared/supabase.ts`: `serviceClient`, `serviceAdapter`; import these
    only from `index.ts`.
  - Handlers stay SDK-free so the node tests can import them.
- **Subagent worktrees** (`isolation: "worktree"`) are created from
  `origin/main`, not from your branch. Inside one, run
  `git reset --hard feature/holiday-planning` before starting. Afterwards,
  cherry-pick or merge the worktree's commits back.
- **AI receipt scans:** `parse-receipt` reserves one of 4 free AI scans per
  calendar month (`clearlist_reserve_receipt_scan`), and every failure gives
  the scan back. Bill scans and booking imports use the same allowance (§3).

## 3. Product decisions already made by the owner

1. **Weather and maps:** use **Apple WeatherKit REST** and the **Apple Maps
   Server API**. They're free with the owner's Apple Developer account, and
   both apps reach them through new Edge functions. The owner creates the keys
   after the run (§10). Until those secrets exist, the functions answer
   `503 {code:"weather_unconfigured"}` / `{code:"maps_unconfigured"}`, and the
   apps hide those features quietly.
   - On iPhone, place search and travel times may use MapKit on the device
     (free, no quota): `MKLocalSearchCompleter` and `MKDirections`.
   - Android uses the Edge function for both.
   - Weather goes through the Edge function on both platforms (one cache, no
     entitlement change).
2. **Days in itineraries:** shown as sections inside each stop, and each day
   can also be opened as its own screen. The UX is specified in M5.
3. **Crossing out:** synced on shared lists. The user chooses the gesture in
   Settings: **Double tap** (default) or **Long-press menu**.
4. **Bill scans count toward the 4 free AI scans a month.** So do booking
   imports (M9).
5. **Order:** your call. Use the milestone order below.

## 4. How to use models (spend the expensive model where mistakes are expensive)

Run the main session on **Opus 5.5** as the conductor. It owns this plan,
integration, merges and the final report. Delegate with the Agent tool and
these `model` values:

| Work | Model | Why |
|---|---|---|
| Each milestone's design: data model, wire contract, RLS, sync behaviour, UX details beyond this plan | `opus` | A wrong design costs every later step |
| SQL migrations, RLS policies, SECURITY DEFINER functions, security review of each milestone's backend | `opus` | Data exposure and money |
| Money maths: bill split, pro-rata extras, rounding to the penny, debt simplification, currency conversion | `opus` (core + tests) | Correctness-critical algorithms |
| Shared-list sync engine changes (nested sharing, new item fields in journals) | `opus` | Subtle concurrency and ordering |
| iOS feature implementation from an Opus design | `sonnet` | Well-specified UI and service code |
| Android port of a finished iOS feature | `sonnet` | Mechanical port, iOS as reference |
| Edge functions from a spec (weather, places, link preview, FX) | `sonnet` | Clear, testable |
| Writing tests from a spec, fixing failing tests | `sonnet` | |
| Docs: API_CONTRACT tables, ROLLOUT, BACKEND_REVIEW, STATUS.md lines, copying strings into `strings.xml`, privacy-policy text drafts | `haiku` | Mechanical, cheap |
| Adversarial review of each milestone before you push (read the diff, try to break it, check parity and the wire rules) | `opus` | Catches what the builders missed |

Rules:
- Give every subagent a self-contained brief: the goal, the files, the design,
  the commands, and what not to touch. Don't use `fable` (untested here).
- Run backend and iOS subagents in parallel when their files don't overlap.
  Run each Android port after its iOS feature is done.
- Never run Gradle and iOS UI tests at the same time.
- Don't use a subagent for anything that's a few tool calls; do it yourself.

## 5. Shared foundations (build these in the milestone that first needs them)

- **Place** (one value type on both platforms, stored on lists and items):
  `name`, `address?`, `latitude`, `longitude`, `appleMapsID?`,
  `timeZoneID?` (IANA).
  - Shared lists: matching nullable columns (`place_name`, `place_address`,
    `place_lat`, `place_lng`, `place_maps_id`, `place_tz`), sent together.
  - Bound names and addresses with ServerBounds.
- **Edge function `places`** (POST, authenticated with `authenticate`):
  - `{op:"autocomplete", q, near?}`, `{op:"geocode", q}` and
    `{op:"eta", from, to:[≤10], mode}`. Modes are walk, drive and transit,
    where Apple supports them.
  - Signs an Apple Maps auth JWT with `signES256`, exchanges it at
    `https://maps-api.apple.com/v1/token`, and caches the access token until
    shortly before it expires (`providerToken` in `list-notify/apns.ts` is the
    pattern).
  - Results are cached for 24 hours, keyed by request, in a small table or in
    memory.
  - Rate-limited per user, the way `parse-receipt` limits attempts.
- **Edge function `weather`** (POST, authenticated): `{lat, lng, from, to}`
  returns one entry per day: condition code, high and low (°C), chance of
  rain, and whether it's a `forecast` or a `typical` value.
  - Forecasts cover up to 10 days ahead.
  - **Typical days** average the same calendar dates over the last 3 years,
    from WeatherKit's historical daily data.
  - Signs a WeatherKit JWT with `signES256`; results are cached for 3 hours
    for forecasts and 30 days for typical values, keyed by rounded coordinates
    and date.
  - Apple's attribution (the  Weather mark and a link to the legal page) is
    required wherever weather shows. Add it on both platforms.
- **Time:** itinerary times are local times at the stop's place. Store the
  instant (UTC) plus the place's `timeZoneID`, and display in that zone, so a
  London itinerary reads the same from any phone.
- **Settings toggles** (stored and synced like the existing ones):
  - "Cross out with": Double tap / Long-press menu (M2).
  - Temperature unit: follows the locale, with an override (M4).
  - Default travel mode (M6).
- **Feature parity checks:** each milestone adds Android source tests that pin
  the iOS strings and identifiers, as the existing `*SourcesTest` files do.

## 6. Milestones (in order)

Each milestone lists its scope, the files likely involved, its tests and the
models to use. Finish one completely before starting the next: iOS, then
backend, then Android, then docs, then the §8 checks, then commit and push.

### M0. Notes stay above the keyboard (bug)
- **Problem:** in Item Details, the notes field
  (`ios/Clearlist/ViewsItemDetailSheet.swift` ~:536-549,
  `TextField(axis: .vertical).lineLimit(3...6)`) grows as you type, but the
  sheet doesn't scroll, so the keyboard covers the text.
- **Fix:**
  - Wrap the sheet's scroll content in a `ScrollViewReader`, give the notes
    field an id, and scroll to it with `anchor: .bottom` when it gains focus
    and on every change while focused.
  - Lift the 6-line cap so the field grows and the page scrolls.
  - Find every other multi-line field (event notes, list notes, comments,
    Bulk Add) and fix any with the same problem.
- **Android:** check `feature/itemdetail` and the equivalents. They need
  `imePadding` and a `BringIntoViewRequester` request on every text change.
- **Tests:**
  - iOS UI test: type 15 lines into notes, then assert the field's frame
    bottom is above the keyboard top.
  - Android Robolectric or Compose test for the same.
- **Models:** `sonnet` (iOS, then Android).

### M1. Links on items
- **UX:**
  - Item Details gets a Link row (paste, edit, open, remove).
  - Pasting a URL into the add bar creates an item named after the page's
    title. If no preview arrives within 3 seconds, the item is named after
    the host.
  - The item row shows a small link chip (favicon, then domain) that opens
    the page: SFSafariViewController on iOS, Custom Tabs on Android.
  - Item Details shows a preview card: title, image and price (from
    schema.org `Offer` or `og:price:amount`).
  - Accept `https` only.
- **Data:** `ListItem.link: String?`; preview data is cached locally only.
  - Shared lists: new column `list_items.link text` with a CHECK on length
    (≤2048) and an `https://` prefix.
  - ServerBounds plus API_CONTRACT.
- **Backend:** Edge function `link-preview` (authenticated, rate-limited).
  - Reuse the recipe importer's safe fetch: https only, redirects re-checked,
    5 MB cap; `core/network` `RecipePageFetcher` and the iOS equivalent show
    the rules. Mirror them server-side, and block private and loopback
    addresses (SSRF).
  - Parse `og:title`, `og:image`, `twitter:*`, JSON-LD `Product/Offer` price
    and currency.
  - Returns `{title, imageURL?, price?: {amountMinor, currency}}`.
- **Tests:** link validation; preview parsing fixtures; the Edge handler with a
  stubbed fetch; SSRF cases; Android parity.
- **Models:** design `opus` (short); Edge function and iOS `sonnet`; Android
  `sonnet`; docs `haiku`.

### M2. Cross out (double tap, or the long-press menu)
- **UX:**
  - A crossed-out item stays in place, struck through at about 45% opacity.
  - It isn't checked and doesn't move to Collected.
  - Crossing out again restores it.
  - Shared lists show who crossed it out on the second line, as
    `checked_by` is shown.
  - **Settings ▸ Lists ▸ "Cross out with":** Double tap (default) or
    Long-press menu.
    - With Double tap, a row's single tap waits for the double-tap window
      (SwiftUI `onTapGesture(count: 2)` composed before count 1;
      `combinedClickable(onDoubleClick)` on Android).
    - With Long-press menu, single tap is instant and "Cross out" appears in
      the row's context menu.
  - The context menu always offers Cross out / Restore, and so do the
    accessibility actions.
  - Shopping mode ignores crossed-out items in its counts but still shows them.
- **Data:**
  - `ListItem.crossedOutAt: Date?` and `crossedOutBy: String?` (who and when),
    sent together.
  - Shared lists: columns `crossed_out_at timestamptz` and
    `crossed_out_by text`, written by the same offline journal and conflict
    rules as `is_checked`. Port the matching iOS sync tests (SYNC_SPEC style)
    to Android.
- **Tests:**
  - gesture setting both ways;
  - sync round trip and conflicts;
  - counts and widgets ignore crossed-out items in "remaining";
  - Android parity.
- **Models:** design and sync `opus`; UI `sonnet`; Android `sonnet`.

### M3. Flip-clock countdown
- **UX:** replace `CountdownPill` (`ios/Clearlist/ViewsListEventSheet.swift`
  ~:76-140, `CountdownSchedule`) on the list header with a split-flap clock.
  - Units: days, hours, minutes, seconds. Hide days below 1, and show
    "HH:MM:SS" in the final day.
  - Each digit card flips about its middle (top half falls, about 0.35 s,
    ease-in, with a slight shadow sweep).
  - Unit labels sit under each pair.
  - Optional soft haptic each minute, and a light pulse through the final 10
    seconds.
  - At zero, the existing celebration plays.
  - Reduce Motion: cross-fade the digits.
  - Card colours come from the theme, in all five styles.
- **Elsewhere:**
  - Home cards and widgets keep a compact form: widgets use
    `Text(timerInterval:)`, since they can't flip per second.
  - Add a Live Activity in the final hour, reusing the `ShoppingLiveActivity`
    patterns.
  - Trips (M5) show the flip clock counting down to departure.
- **Android:** Compose port using `AnimatedContent` or `graphicsLayer`
  rotationX per digit, with the same timings. Update the screenshots that
  show the countdown deliberately, and record the reason in the commit.
- **Tests:** the digit-diff logic (which cards flip each second); the schedule;
  Reduce Motion; screenshot tests for each style.
- **Models:** `sonnet` (both platforms); a short `opus` review of the motion
  and design before porting.

### M4. Places, dates and weather on holiday lists
- **Applies to:**
  - packing lists;
  - kinds `holiday`, `travel` and `camping`;
  - the new trips (M5);
  - any list whose event has a place.
- **UX:**
  - The event sheet gets a place picker (search as you type: MapKit on iOS,
    the `places` function on Android) and a date range (start and end).
  - The existing `eventDate` becomes the start date; the new `eventEndDate`
    is the end.
  - The existing `eventPlace` text stays readable: show it if no structured
    place exists.
  - The list header shows a weather strip with one chip per day: icon,
    high/low, rain %, and a "typical" badge on days beyond 10.
  - Tapping a chip opens a day detail with hourly data, if available.
  - Apple's attribution shows under the strip.
  - Packing suggestions (`PackingListGenerator`; Android `TravelDetection`
    and `PackingListGenerator` in `core/features-logic`) take the weather
    category from the real forecast when it exists.
- **Data:**
  - List gets `eventEndDate: Date?` and the Place fields from §5.
  - Shared lists get matching columns; ServerBounds; API_CONTRACT.
- **Backend:** the `places` and `weather` Edge functions from §5, each with
  its handler tests: stubbed Apple responses, token caching, 503 when
  unconfigured, rate limits.
- **Tests:**
  - weather mapping;
  - "typical" averaging;
  - the date-range UI;
  - unconfigured services hide the strip;
  - Android parity.
- **Models:** design `opus`; Edge functions `sonnet` plus an `opus` security
  review; iOS `sonnet`; Android `sonnet`.

### M5. Trips and itineraries (nested lists, with days you can open)

**Structure.** A list can be a **Trip**: new optional field
`layout = "itinerary"`, with `listType` left as it is. A trip can contain
child lists, called stops, up to 3 levels deep (trip, stop, sub-stop).
- Each trip or stop has a Place and a date range.
- Days are derived from the date range. They are not stored lists.
- Itinerary items ("plans") have:
  - `startAt` (instant) and optionally `endAt` or `durationMinutes`;
  - an optional Place and an optional link (M1);
  - `bookingRef?`;
  - `costMinor?` and `currency?`;
  - notes;
  - `dayDate` (local date). If `dayDate` is null, the plan sits in the
    stop's Ideas.

**UX.** Owner's request: days as sections, and each day can be opened. Design:
1. **Trip overview** (the trip list):
   - the flip-clock countdown to departure (M3) and the weather summary;
   - a vertical timeline of stop cards, each showing name, dates, weather
     icons and how many plans it has;
   - "+ Add stop" (place and dates).
   - A trip without stops behaves like a single stop.
2. **Stop screen:**
   - **Top:** a horizontal day strip. Each chip shows the weekday, the date
     and a weather icon. Tapping a chip scrolls to that day.
   - **Body:** one continuous agenda with sticky day headers ("Day 2 · Sun
     2 Jun · ☀️ 22°"). Under each header are that day's plans in time order,
     with the travel gaps between them (M6).
   - **Ideas** comes first: plans without a day. Drag a plan onto a day
     header, or onto a day chip, to schedule it.
   - Each day header has an open button.
3. **Day screen** (opened from a header or by long-pressing a chip):
   - a full-screen timeline for one day: time rail, plan cards, gaps;
   - quick add with a time picker;
   - drag to reorder, and the times re-flow (§ re-flow rules);
   - a "Now and next" banner during the trip;
   - a map button (M9);
   - swipe left or right between days.
   - It behaves like a list: plans can be checked (done) or crossed out (M2).
4. **Adding a plan:** the add bar parses
   "10:30 British Museum @ Great Russell St" into time, name and place. It
   uses on-device parsing first; AI is used only if the owner enables it,
   since it would count as a scan.

Why sections plus an openable day, rather than separate day lists: a
continuous agenda lets you scan the whole stop and drag plans between days,
while the day screen gives the focused view on the day itself. Because days
are derived, they never get out of step with the dates, and nothing extra
has to sync.

**Re-flow rules:**
- Moving a plan keeps its start time if one is set. Unless the user turns
  the toggle off, later plans on that day shift by the change, only when they
  would overlap.
- Untimed plans keep their position in the order.
- Shortening a date range moves plans on removed days into Ideas, with an
  undo toast.

**Sharing:**
- Sharing a trip shares its whole tree.
- Access to a child is derived from the root: add `parent_list_id` and
  `root_list_id` columns, and have RLS check membership on `root_list_id`.
  Opus should decide whether to use a helper function or denormalised share
  rows, and document the choice.
- Members of the root can read and edit children with their root role.
- Unsharing the root removes access to the whole tree.
- Old app versions see child lists as ordinary lists. Opus must decide how
  to hide orphaned child lists in old clients (e.g. the server returns them
  only to clients that send a capability header), or accept the behaviour and
  document why.
- Moving a list into or out of a tree (re-parenting) is owner-only.

**Data:**
- Lists get `layout?`, `parentListID?`, `rootListID?` and
  `sortOrderInParent`.
- Items get `startAt?`, `endAt?`, `durationMinutes?`, Place fields,
  `bookingRef?`, `costMinor?`, `currency?` and `dayDate?`.
- Sync engine: journals, pulls and realtime for the new fields and for child
  lists. Port the iOS sync tests to Android.

**Tests:**
- deriving days from ranges, including time zones and DST;
- re-flow;
- moving plans when a range shrinks;
- RLS: a member of the root can reach a child, a non-member can't, and
  unsharing the root cuts off the whole tree;
- nested sharing sync;
- old-client decoding;
- UI tests for the stop agenda, opening a day, and dragging from Ideas;
- Android parity, including screenshots of the new screens.

**Models:**
- data, sharing and RLS design and SQL: `opus`;
- sync engine on both platforms: `opus`;
- iOS screens: `sonnet`;
- Android port: `sonnet`;
- docs: `haiku`;
- adversarial review: `opus`.

### M6. Travel time between plans, and "leave by"
- **Gaps:** between consecutive plans on a day that both have a Place, show a
  gap row: a mode icon and the time ("🚶 14 min", "🚇 22 min", "🚗 9 min").
  - Tapping it changes the mode for that gap (stored on the earlier plan as
    `travelModeToNext`) or opens directions in Apple Maps or Google Maps.
  - The default mode comes from the trip setting.
- **Warnings:**
  - When the travel time is longer than the free time between the end of
    plan A (start plus duration, else start) and the start of plan B, show
    "⚠️ 8 min late" in amber.
  - Otherwise show "Leave by 10:42" during the trip.
- **ETA source:** MKDirections on iOS; the `places` function's `eta` on
  Android. Both ask for ETAs at the plan's departure time where the provider
  supports it.
  - ETAs are cached per (from, to, mode, hour-of-week).
  - They're refreshed when a place or time changes, debounced and batched
    (up to 10 destinations per call).
  - Offline: show the last value, greyed.
- **Tests:** the gap and lateness maths; the cache; batching; mode
  persistence; Android parity.
- **Models:** `sonnet`; a short `opus` review of quota use and caching.

### M7. Scan and split bills
- **Scanning:**
  - "Scan bill" is available in any list's More menu and in the Receipts tab
    ("Split a bill").
  - It extends `parse-receipt` with `mode: "bill"`, which returns lines
    (name, quantity, unit and line price in minor units), plus service charge,
    tip, tax, discounts, total, currency and merchant.
  - It reserves the same monthly AI scan (owner decision 4).
  - Keep the existing grocery path byte-for-byte unchanged when `mode` is
    absent.
  - Manual entry is always possible (add lines by hand).
- **Bill model** (new):
  - `Bill`: id, `listID?`, createdBy, payer (member id or guest name), mode
    (`onePaid` or `payAtTable`), currency, merchant, date, extras (service,
    tip, tax, discount in minor units, each with a distribution: `proRata` or
    `equal`), status.
  - `BillLine`: id, billID, name, quantity, unitPriceMinor, totalMinor.
  - `BillParticipant`: id, billID, userID? or guestName.
  - `BillClaim`: lineID, participantID, units (decimal; fractions allow
    "share this").
  - `Settlement`: from, to, amountMinor, currency, settledAt?, `billID?` or
    `tripID?`.
- **Where bills live:**
  - **In a shared list:** stored in Supabase with RLS for list members only.
    Realtime updates, so claims appear live. A list-notify kind `bill` sends
    "Sam scanned a receipt at Dishoom — pick what you had".
  - **Personal or outside a list:** stored locally (SwiftData with CloudKit
    on iOS; Room on Android). Guests are names only. Share a summary as text
    or an image.
- **Claim UX:**
  - Each line shows "3 × Peroni · £5.50". Tap to claim 1 unit, tap again for
    more, long-press for "Share among…" (choose people, split evenly).
  - Unclaimed lines are highlighted, with a progress bar "£84 of £118
    claimed".
  - Each person sees "Your total £31.20" with a breakdown of items, service
    and tip.
  - The payer or creator can claim for guests and close the bill.
- **Maths** (Opus writes the core and its tests first):
  - **Per-person subtotal:** for each claim, units ÷ the line's quantity ×
    the line total. Fractions across sharers use exact rationals or minor
    units with remainder tracking.
  - **Extras** go to each person in proportion to their subtotal, or equally,
    per extra.
  - **Rounding:** the largest-remainder method, so the per-person amounts add
    up exactly to the receipt total. Don't let rounding favour the same
    person every time: break ties in a stable order.
  - **Validation:** claims on a line can't exceed its quantity. Unclaimed
    amounts are shown, not silently spread. "Split the rest evenly" is an
    explicit action.
  - **Modes:**
    - `onePaid`: everyone owes the payer their share.
    - `payAtTable`: each person's amount to put in, plus suggested rounding
      for cash.
- **Tests:**
  - property-based tests: sums always equal the total, no negatives, the
    rounding is fair across permutations;
  - fixtures from real-looking receipts;
  - RLS: non-members can't read bills, and only the claimer or the bill's
    owner edits a claim;
  - realtime sync;
  - the notification;
  - the scan allowance is shared and refunded on failure;
  - Android parity.
- **Models:** design, maths, SQL and RLS `opus`; `parse-receipt` changes
  `sonnet` plus an `opus` review; iOS UI `sonnet`; Android `sonnet`; docs
  `haiku`.

### M8. Balances, settle up, payment links, currencies, quick expenses
- **Trip and list balances:**
  - Net every bill and settlement in a shared list, or in a whole trip tree,
    per currency, then convert to the viewer's home currency for display.
  - Simplify the debts: a greedy match of the largest creditor with the
    largest debtor, and the result checked to be minimal for small groups.
  - Show "You owe Sam £23.40" and "Alex owes you £12.00", with "Mark as paid",
    which creates a Settlement that both sides see.
- **Payment links:**
  - Each user can add **their own** payment link in Settings ▸ Payments.
  - Only these https hosts are allowed: `monzo.me`, `paypal.me`,
    `revolut.me`. Store the handle only. Stored on `clearlist_profiles` and
    readable by people they share a list with.
  - "Pay Sam £23.40" opens Sam's link with the amount where the provider
    supports it (`monzo.me/<handle>/23.40`, `paypal.me/<handle>/23.40GBP`,
    `revolut.me/<handle>`).
  - ClearList never handles the money (see the compliance notes in §9).
  - Show the destination domain before opening.
  - Never let anyone set someone else's link.
- **Multi-currency:**
  - Each bill keeps its own currency.
  - Display conversion uses daily ECB reference rates from a new Edge
    function `fx`, which caches `https://api.frankfurter.app/latest`
    (free, no key) once a day.
  - Show the rate's date and source.
  - Balances are settled per currency, or converted only when the user
    chooses.
- **Quick expense:** "I paid £40 for the taxi, split between Sam, Alex and
  me" without a receipt. Same Bill model, one line.
- **Recurring shared bills:** for a flat or house list, monthly rent or
  utilities, split by fixed shares. Reuse `RecurringInterval`.
- **Tests:**
  - debt simplification (minimality on small sets, sums preserved);
  - currency display;
  - the allow-list on payment links;
  - privacy (links are visible only to co-members);
  - settlement sync;
  - Android parity.
- **Models:** maths and RLS `opus`; the rest `sonnet`; docs and privacy-policy
  draft `haiku`.

### M9. Extras (the owner wants all of these; build them in this order as time allows)
1. **Now and next:**
   - During a trip, a Live Activity (iOS) or ongoing notification (Android),
     plus a widget, showing the next plan, travel time and a "leave by"
     countdown.
   - A local notification "Leave in 10 min for Tower of London".
2. **Day map:**
   - A map of the day's plans with the route in order (MapKit on iOS; Google
     Maps Compose on Android only if it's free without billing; otherwise
     static pins on an OSM tile layer such as osmdroid, with attribution).
   - "Open next stop in Maps".
3. **Import bookings with AI:**
   - Paste or share a confirmation email, or scan a ticket or PDF.
   - New `parse-receipt` `mode: "booking"`, which uses the scan allowance.
   - It extracts flights, trains, hotels and events into plans: times, places
     and the booking reference.
   - The user reviews before anything is added.
4. **Ideas board voting:**
   - Members 👍 plans in Ideas, and the board sorts by votes.
   - Votes are a small shared table, with RLS for members only.
5. **Optimise my day:**
   - Reorder the untimed plans to minimise travel. Brute force is fine up to
     8 stops; above that, nearest-neighbour then 2-opt, with an ETA matrix
     fetched in batches of 10.
   - Show the time saved, and undo.
   - Warn when a place is closed at the planned time, if the place data
     includes opening hours. Skip the warning if it doesn't.
6. **Calendar export:** an `.ics` file of a trip or a day, through the share
   sheet.
7. **Read-only trip page on the website:**
   - Uses a tokenised share link, modelled on invites:
     `web/public/invite.html` and the `join` function show the pattern.
   - The owner can revoke the link at any time.
   - Build it behind a flag. The owner deploys the website.
8. **Time zones and offline:**
   - Plans display in the stop's time zone, with a "your time" hint when it
     differs from the device's zone.
   - The trip tree, its weather and its ETAs are cached for offline use.
9. **Automatic grocery splits:**
   - When a grocery receipt is scanned on a shared list, offer to split it.
   - Matched items go to whoever they're assigned to (existing assignees),
     otherwise to whoever added them.
   - Anything else stays unclaimed.
10. **"I didn't have any":** on a shared line, opt out with one tap.
11. **Price check on links:**
    - On-device "Check price now" in Item Details re-fetches the preview and
      shows the change since it was added.
    - Do **not** build scheduled background price tracking or price-drop
      alerts. That needs the owner's legal sign-off on retailers' terms and
      scraping (§9). Leave a short design note instead.

Each extra goes through the same flow as a milestone: design, iOS, backend,
Android, tests and review.

## 7. Wire contract and docs checklist (every milestone)
- [ ] New migration with RLS on every new table, grants matching the existing
      ones, comments in the existing style, and an entry in
      `supabase/ROLLOUT.md`.
- [ ] `android/docs/API_CONTRACT.md` updated: tables, columns, RPCs, Edge
      functions, request and reply shapes, citations.
- [ ] ServerBounds for every new text field, on both platforms.
- [ ] `supabase/BACKEND_REVIEW.md` entry for security-relevant changes.
- [ ] `android/STATUS.md` log line.
- [ ] Strings: iOS first, then copied verbatim into Android `strings.xml`.
      Parity tests pin them.
- [ ] Accessibility: VoiceOver and TalkBack labels; Dynamic Type and font
      scale 2.0 screenshots for new screens.
- [ ] The privacy policy (`web/src/pages/Legal.tsx`) and Play Data Safety
      notes (`android/docs/PLAY_DATA_SAFETY.md`) gain any new data
      collected: places, bills, payment handles. Draft them with `haiku` and
      flag them for the owner.

## 8. Checks before each push (all must pass)
1. Backend: `node --test --test-concurrency=1 supabase/tests/*.test.mjs` and
   `deno check */index.ts`.
2. Website (if touched): `npm test --prefix web && npm run build --prefix web`.
3. iOS:
   - the unit tests (command in §2);
   - then, with Gradle idle, `bash ios/scripts/check.sh`.
   - Re-run a single UI test alone before treating it as a failure.
4. Android: `./gradlew check --console=plain --continue`. Only the 5 known
   `RightToLeftScreensTest` screenshots may fail.
5. An `opus` reviewer subagent reads the milestone's diff:
   - the wire rules (§1);
   - RLS;
   - money maths;
   - iOS/Android parity;
   - tests that would pass on broken code.
   Fix what it finds, then re-run the affected checks.

If a milestone can't reach green after 3 serious attempts:
- commit the work in progress to a branch `wip/<milestone>` (and push it);
- reset `feature/holiday-planning` to the last green commit;
- record why in the report;
- carry on with the next milestone that doesn't depend on the stuck one.

## 9. Compliance guardrails (build these in, and don't go beyond them)
- **Payments:**
  - ClearList only calculates who owes what and opens the payee's own link.
    It never holds money, starts payments or stores card or bank details.
    Don't add in-app payments, Open Banking payment initiation or wallets:
    those are regulated activities (FCA authorisation in the UK).
  - Payment links: https only, allow-listed hosts, set only by the owner of
    the link, the domain shown before opening.
  - Label the amounts "calculated from the receipt; check before paying".
- **App Store and Play:**
  - Person-to-person settling through third-party links isn't digital
    content, so it doesn't need in-app purchase.
  - Use providers' names in text only, with no logos.
  - Note for the owner to review Google Play's financial-features declaration
    and update the Data Safety and App Privacy forms.
- **Personal data (UK GDPR):**
  - Bills, claims, places, itineraries and payment handles are personal data.
  - They're visible only to list members; deleted with the account (extend
    `delete-account`'s cleanup and its tests); and listed in the privacy
    policy.
  - Guests named on personal bills stay on the device or in the user's own
    iCloud, never on the server.
- **Apple services:**
  - Show the WeatherKit attribution wherever weather appears.
  - Stay within the free quotas: cache, debounce and batch. Don't
    pre-fetch.
- **Price tracking:** on demand only, triggered by the user, until the owner
  approves anything scheduled.

## 10. Owner steps (don't attempt these; list them in the final report)
- In the Apple Developer portal:
  - create a **WeatherKit** key (Service ID and private key);
  - create a **Maps** ID and private key for the Maps Server API.
- Set the Supabase secrets: `APPLE_TEAM_ID`,
  `WEATHERKIT_SERVICE_ID`, `WEATHERKIT_KEY_ID`, `WEATHERKIT_PRIVATE_KEY`,
  `MAPS_KEY_ID`, `MAPS_PRIVATE_KEY`.
- Deploy the new migrations and Edge functions in the ROLLOUT order.
- Review the privacy-policy and Data Safety drafts, and the Play
  financial-features question.
- Test on a real device: haptics, Live Activities, flip-clock smoothness and
  the payment links opening the providers' apps.

## 11. Final report (write to `docs/plans/2026-11-overnight-report.md` and commit it)
- Each milestone: done, partial or not started, with its commit SHAs.
- Every check's actual result (counts, and any failures with reasons).
- Decisions you made where the plan left a choice.
- Deviations from the plan, and why.
- Open questions for the owner, and the §10 owner steps.
- Tokens and time spent per milestone, if you can tell.

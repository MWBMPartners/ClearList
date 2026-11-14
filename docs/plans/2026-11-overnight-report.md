# Overnight report: holidays, itineraries, bill splitting

This is the running report for `docs/plans/2026-11-holidays-itineraries-bills.md`, on branch
`feature/holiday-planning`, which was cut from `main` at `cba637b4`.

## Environment (how this Mac differs from plan §2)
- **Repository location:** `/Users/xavim/ClearList`, not `/Users/xav/VS Code/Clearlist`.
- **Android JDK:** Homebrew JDK 21 (`/opt/homebrew/opt/openjdk@21`). Under JDK 21 the 5
  `RightToLeftScreensTest` screenshots pass, so there are no known baseline failures.
- **iOS simulator:** iPhone 17, `C0D8ABBC-A813-4A8A-82BC-40E056F5DC15`. The plan's simulator doesn't
  exist on this Mac.
- **Xcode:** the Xcode app was open (pid 87799) throughout. `xcodebuild` still ran and didn't hang.
- **Website:** `web/` had no `node_modules`, so `npm ci --prefix web` was needed first.
- **Owner's uncommitted files:** `ios/Clearlist.xcodeproj/project.pbxproj` and `ios/Clearlist/Info.plist`
  hold the owner's uncommitted Info.plist-key move. They were left unstaged throughout. The files in
  plan §1 are already committed on `main` (PR #7) or don't exist here.

## Baselines on `cba637b4`
| Check | Result |
|---|---|
| Backend `node --test` | 63 pass |
| `deno check */index.ts` | OK |
| Website | 12 tests pass, build OK |
| iOS unit tests | 544 pass |
| Android `./gradlew check` | **1 failure:** `ComponentSourcesTest > the countdown pill matches the iOS source`, out of 5023 tests |

The Android failure is a parity gap left by PR #3. iOS moved `CountdownPill` to `glassPill` and
`CountdownSchedule`, and Android didn't follow. It's fixed in `f8657963`; afterwards 5024 tests pass.

## Milestones

### M0. Notes stay above the keyboard: done, pushed (281e83ec)
- **Commits:**
  - iOS: f190d964, and the review fix 4c98000e.
  - Android: 959c1de7, and the review fix 281e83ec.
- **First version:** the field had no line cap and the sheet scrolled to the notes field's bottom.
  The Opus review found a regression: a note taller than the screen could only be edited at its end.
- **Now:** both apps follow the caret.
  - iOS scrolls to a marker at the bottom of the field, by the minimum amount, only while the caret is at
    the end of the text.
  - Android brings the caret's rectangle into view.
- **Android fix:** `imePadding` moved outside the scroll, so the keyboard now shortens the scrolling area.
  Before, the notes could come to rest under the keyboard.
- **Tests:**
  - iOS `testItemNotesStayAboveKeyboard` fails with the old 3…6 cap.
  - iOS `testItemNotesEditingTheMiddleKeepsPosition` fails with the first version's scrolling.
  - Android `ItemNotesKeyboardTest` fails with `maxLines = 6`. Its caret test can't tell the two
    behaviours apart under Robolectric, because `BasicTextField`'s own caret scroll wins; the iOS UI test
    covers that behaviour.
- **Also fixed in review**, the Android countdown pill (3c31f3de):
  - it ticks at the scheduled second, not one second behind iOS;
  - waits are capped at 60 s and the loop runs only while the screen is started, so "It's time!" no
    longer lingers after a sleep;
  - the confetti and haptic at zero are now ported.
- **§8 checks on 281e83ec:**

  | Check | Result |
  |---|---|
  | Backend | 106 pass; deno check OK |
  | iOS unit | 567 |
  | iOS UI | 9/9 |
  | iOS release and Watch builds | OK |
  | Android | 5029 tests, 0 failures |

### M1. Links on items: done, pushed (5d4080e3)
- **Backend:** 6bc59f20, with review fixes c096afa9 and eab097e8.
  - The `link` column and its CHECK.
  - The `link-preview` function, with:
    - an SSRF guard that connects to the vetted address;
    - linear-time parsing;
    - memory caps;
    - favicons of at most 256 px a side.
  - A rate-limit RPC.
- **iOS:**
  - Data and sync: ab9c5c56.
  - The bulk-upsert fix (`columnGroups`): in ab9c5c56.
  - UI: 9af65a8a.
  - Review fixes: 1f2f8e1e and a05431b4.
- **Android:**
  - Data and sync: 4c714b02.
  - UI: 5de27dbf.
  - Review fixes: in 5de27dbf and 5d4080e3.
- **Docs:** fda56c11.
- **Reviews:** two Opus passes found these, all fixed:
  - in the server: regexes that slowed down quadratically on hostile HTML, an out-of-memory risk from 1-byte chunks, and hex-ending IPv4 hosts;
  - in the UI: the iOS preview picture never loaded, images decoded at full size, the late rename didn't check the list still existed or could be edited, and "Open Link" didn't check the link.
- **§8 checks on 5d4080e3:**

  | Check | Result |
  |---|---|
  | Backend | 166 pass; deno check OK |
  | iOS unit | 572 |
  | iOS UI | all passed |
  | iOS release and Watch builds | OK |
  | Android | 5109 tests, 0 failures |

  The `:app` result comes from a rerun after a hung test worker was stopped.
- **Not verified:** a real preview against the deployed function. It needs a deploy and the smoke checks in ROLLOUT.

### M2. Cross out: done, on the branch (to be pushed with M4)
- **Commits:**
  - backend 6acdaddb;
  - iOS e31dd343, d20f0a64 and 09c3dcd0, which merges cross out with links on rows;
  - Android 8383df61 and 25c3657e.
- **Review fixes:**
  - iOS UI fba4c0eb. This was a blocker: a VoiceOver, Voice Control or Switch Control activation did nothing on any row outside Double Tap mode.
  - Sync a8242175 (iOS), 28a363a1 (Android), e41594de (backend test) and 875328cd (docs).
- **Sole-writer rows:** the first share and the personal backup now send every optional column, as `null`
  when unset.
  - Before, a value cleared on a personal list came back on the server after sharing. This applies to a
    cross-out, link, due date, assignee, event, end or place.
  - Shared lists' other full rows still send only what is set.
  - This makes it a hard rule that **the migrations must be deployed before any build of this release
    ships**, TestFlight included. ROLLOUT says so.
- **Remote tick:** when a remote tick wins, the local cross-out yields, so the server never stamps the wrong
  person as the last writer.

### M3. Flip-clock countdown: done, on the branch (to be pushed with M4)
- **Commits:** iOS 82571ef1, with the review fix c754a111; Android 78d27974, whose pins follow the fix in
  7c27fcbc.
- **The clock:** a split-flap clock on the list's event card.
  - Days, hours and minutes a day or more out; HH:MM:SS in the final day.
  - Each digit flips over 0.35 s. A pulse runs through the final 10 s, and Reduce Motion cross-fades
    instead.
  - Digits are darkened to at least 3:1 contrast against the card, and the clock always runs left to right.
  - VoiceOver and TalkBack read the units in full ("Countdown: 5 hours, 12 minutes, 3 seconds").
- **iOS Live Activity:** it starts whenever the app is left with the soonest event within 8 h, and ends at
  the event.
- **Android:** a final-hour ongoing notification set by an alarm at T-60 min.
- **Not built:** the per-minute haptic. The plan makes it optional, and there's no setting for it.

### M4. Places, dates and weather: done, being gated and reviewed
- **Commits:**
  - backend fc9301d1, with the security fix b0246d19;
  - iOS 707e4c2a and 3029dfd2;
  - Android 885f0d71 and 7c27fcbc.
- **Security review of the backend** found:
  - rate limits counting requests rather than Apple calls, and no global budget;
  - a breaker that turned one 429 into an hour-long outage;
  - cache keys that could be traced back to users.

  All were fixed (b0246d19): cost-weighted, per-minute and global budgets, cache hits served while Apple is
  paused, and HMAC keys.
- **Not verified:** nothing has touched Apple's live services. The owner's smoke checks are in ROLLOUT,
  "typical" days included.
- **Client review (M3 Android and M4)** found a blocker: on Android every flip-clock digit was drawn
  doubled, and the screenshot baselines had been recorded with the fault. It also found:
  - digits scaled twice with font size;
  - the T-60 alarm able to fire after the event, and no handover to the next event;
  - a place search that could spin forever;
  - contrast of the flip digits and the rain chance;
  - parity of the sync for stale places.

  All were fixed in 57eb3485 (iOS) and 78a80212 (Android). A pixel test now compares each card's halves
  with the whole digit.
- **Flaky tests:**
  - The backend's flood test measured process memory and failed about one run in three. It now checks that
    an accepted flood comes back whole (a5018e4c). Its guard against a part kept per chunk now rests on code
    review, not on a test.
  - Android's `VoiceInputFlowTest` had a real race, which is fixed. Its rare timeout didn't reproduce in
    about 20 runs.

### Late fix found by a loaded test run (ef4bad97)
- **The bug:** in iOS `LinkPreviews.within`, the preview's task cancelled the timer and then answered. A
  cancelled timer's sleep throws at once, and it then answered `nil`. Under load the add bar could
  therefore name a page after its host although its preview had arrived.
- **Fix:** the preview now answers first, and a cancelled timer stays silent.
- **Test:** a stress test couldn't force the ordering on an idle machine, so none is kept as a guard. The
  bug showed up in `concurrentLoadsOfOneLinkFetchOnce` during a loaded run.
- **Android:** uses `withTimeoutOrNull` on the shared load, so it never had this bug.

### M5. Trips and itineraries: done, pushed with M6
- **Commits:**
  - backend d9cf7714;
  - pure logic: iOS 9241c1c6, Android 8891cc37;
  - iOS model and tree sync f54b12b6, with fixes 8472ae8d, 911a6a50 and 5d73a191;
  - iOS screens bb7d6cb1, with fix af1ccc2a;
  - Android model and sync 94fe2a5c, with fix a4b510bc;
  - Android screens 888935b9.
- **First sync review: two data-loss blockers, fixed.**
  - An owner's other device could delete a sub-stop whose parent iCloud hadn't delivered yet.
  - Tree pulls were capped at 100 rows with tombstones included, so live stops dropped out after about 51
    deletions.
  - Six should-fixes were fixed too: share clean-up, pull/upload races, new stops reaching members empty,
    zombie stops, an upload pulling a moved-out stop back in, and stale backups.
- **Second review:**
  - The engine glue had no tests. An engine harness now covers it, and a mutation table shows each of
    23 lines and branches is caught by a test.
  - UI: the add bar could file plans on the wrong day; a late place lookup could overwrite the person's
    pick; rezoning picked the wrong sub-stops; VoiceOver couldn't reorder plans; a white cloud didn't show
    on white cards.
  - All fixed on both platforms.
- **Gate on 888935b9:**
  - Green: backend 215, Android 5689, iOS unit 809, release and Watch builds.
  - Three iOS UI tests failed on the iPhone 17 Pro but passed on the Pro Max: the kind picker, an idea drag
    and weather hours. They were fixed in d619c17a, test-only.
  - The drag's stalls came from the card's context menu winning the long press. While the menu was open,
    XCUITest never saw the app idle. A 0.45 s press fixes it. No app change: instrumenting the agenda showed
    no render loop.

### M6. Travel time and leave by: done, pushed
- **Commits:** iOS 19781eee, with review fix 525465b1; Android 844b4b38.
- **iOS:** MKDirections at the earlier plan's end.
- **Android:** the places function's eta op, batched up to 10 destinations per call.
- **Shared rules and vectors:** `TravelVectors.json`, identical on both platforms. Cache keys use 4 dp
  coordinates and the hour of week, and walking has one key all week.
- **Quotas:** a 1 s dwell per row, with requests taken back when a row leaves the screen. iOS makes at most
  20 MKDirections calls a minute. Android makes at most 15/100/500 eta calls (per minute, hour and day),
  honours 429s and the 503 gate, and never prefetches.
- **Decision:** the default travel mode is per device (Settings ▸ Lists), because the M5 schema has no
  trip-level default.
- **Not verified:** real MKDirections, especially transit with a departure time, and the real eta op. Both
  are device and smoke checks.

### Gate for M5 and M6 (d619c17a)
| Check | Result |
|---|---|
| Backend | 215 pass; deno check OK |
| Android | 5829 tests, 0 failures |
| iOS unit | 836 |
| iOS UI | all suites (the original ones, cross out, trips, travel, weather, flip clock) |
| iOS release and Watch builds | OK |

### M7. Scan and split bills: done, pushed (17346465)
- **Commits:**
  - design 8f9a0182; maths iOS 5290c8b4, Android c9943070; d33cb900 (`MinorUnits.parse` rounds, M5's plan cost
    uses `parseExact`).
  - backend: the bills migration a0349a2e, bill scans and the bill alert e4c18791, review fixes c2271bde,
    stamps 7397ad08.
  - iOS: data 9950f30f, probe a3fa29d9, screens 4ff0dcbe, review fixes 627cd241 and 97e26e6e, double save
    7e3e7e0a.
  - Android: data 11b2d2ae, screens 38e4224d, sync fixes b4e8f08e, the test-runner freeze 354a4e66, review
    fixes fa788151.
- **What it does:**
  - Scan a restaurant bill (or type it in), then everyone taps what they had. A unit can be shared exactly
    among up to 16 people.
  - Service, tip, tax and discount split by the bill's rules. Each person's total and who owes whom are
    exact to the penny; unclaimed money is shown apart.
  - Shared lists' bills are server rows, with an offline outbox and live updates on the list's (or trip's)
    channel. Personal bills stay on the device.
  - The bill scan uses one of the 4 free scans a month and is refunded on any failure. The first person to
    add a shared bill gets an alert out to the others ("Sam scanned a receipt at Dishoom — pick what you
    had"), once per bill.
- **Backend review (no blockers):**
  - Fixed: a close racing a line, claim or join; a returning person over-claiming a removed line; scan
    replies the table would refuse; invisible characters in alerts; refused writes taking row locks.
  - Also fixed: the apps' "does this server have bills" probe scanned every bill on the server. It's now a
    primary-key lookup.
- **iOS review:**
  - Blocker, fixed: Edit Bill saved the whole form, so it silently undid other managers' changes made
    while it was open. It now applies only the user's own changes, field by field, against the bill as
    loaded.
  - Sync fixes:
    - Offline close, reopen and delete are never merged with edits.
    - Rows are ordered by the server's `updated_at`, not by who wrote them. The server now stamps it with
      `clock_timestamp()` under the row lock, so stamps follow commit order.
    - A re-join pulls the server's trimmed claims.
  - Others fixed: the wrong "owes you" line, 142 s row builds at the caps (now 0.016 s), warning text
    contrast (2:1 → 4.6:1), same-name guests, and refusals shown on every bill screen.
  - 31 mutations of the sync layer are all caught.
- **Android review:**
  - Blocker, fixed: Save Bill tapped twice made two bills. iOS had the same hole, fixed in 7e3e7e0a.
  - Also fixed:
    - closed screens clearing refusals unseen;
    - TalkBack reading a row twice;
    - the unclaimed bar not drawn;
    - cached bills not shown offline;
    - a slow editor at 300 lines (~300 ms → ~10 ms a keystroke).
- **Test-runner freeze (Android, all milestones):** `:app` tests could freeze the JVM for hours.
  - The cause: macOS's `tmpfile()` changes the signal mask of every thread. Robolectric's SQLite calls it,
    so two concurrent Room queries left the JVM with SIGSEGV blocked.
  - A test-only shadow now serialises those calls (354a4e66).
- **Gate on fa788151, pushed (origin 17346465):**

  | Check | Result |
  |---|---|
  | Backend | 278 pass, run after the app checks so it isn't load-starved; deno check OK |
  | Android | 6042 tests, 0 failures |
  | iOS unit | 943 |
  | iOS UI | all suites, including BillUITests |
  | iOS release and Watch builds | OK |

  The first Android run failed in `:feature:sharing`: "no tests discovered". A test-class transform had been
  restored from a cache entry stored while two Gradle builds overlapped. Re-running that transform
  (`--rerun`) fixed it: 116 tests passed, then the whole check.

### After M7: seams, M8 and M9 in progress (13 November)
- **Trips × bills seams.** A review of where M5 and M7 meet found that bills were unreachable on trips and stops: "Make This a Trip" hid a list's bills from every member.
  - Fixed on the backend in `5a1c193b`:
    - a stop that has bills can't change trips (23514, hint `has_bills`);
    - muting a stop mutes the trip;
    - a sub-stop restored under a deleted stop shows no bills.
  - Fixed on iOS in `1a1752b1`: bills, the pick banner, mute and alerts on every trip screen; a stop's bills name the trip's people; leftover bills are forgotten.
  - Fixed on Android's sync side in `5fabb176`.
  - Android's trip screens are done (`283345b3`). An existing iOS bug, where Back from a stop closed the whole trip, is fixed in `ec18f8a4`; Android didn't have it.
  - **Gate on `ec18f8a4`, pushed:** backend 300/300 and deno OK; Android 6085 tests, 0 failures; iOS 963 unit tests, 40 UI tests, release and Watch builds.
- **Designs:** M8 (`ae493047`) and all four M9 designs (`f0f73b78`, `2621b3cd`, `cffa0b39`, `17346465`) are committed.
- **M8 (ClearList-m8, local/m8), status at 23:00 on 13 November:**
  - Backend: `fx` (`0dab3398`), the migration (`23ea559c`), then two-sided settlements and the review fixes (`c4099a53`).
  - iOS:
    - maths: `bb364d63` and `dcb8b23a`;
    - data and sync: `fffc283e`, 57/57 mutants;
    - screens: `f8b33d4a`;
    - review fixes: `35dccef3` and `d2ac8c6b`. The high one: a recurring bill over 62 days old couldn't be edited.
    - Tests: 1073 unit tests and BalancesUITests 5/5.
  - Android:
    - maths: `d813c626`;
    - data and sync: `1401e588`, Room v7, 76 mutants. Its mutation pass found and fixed a real bug: recurring-bill realtime changes weren't routed.
    - screens: in progress.
  - The feature branch was merged in (`9cd1f812`). Two tests that collided on merge were fixed (`d2972637`). Backend 386/386.
  - Since then:
    - Android screens: `ffb3dbfb`.
    - Milestone review fixes: `9d5b5894`, `4d3080a4` and `a0933dc3`. The high one: Android's personal Balances screen didn't update after Settle Up.
    - Docs: `ac9dc3fc`. The privacy and Data Safety paragraphs are drafts for the owner.
    - The feature branch (with M9c) was merged in: `f4c412d4`.
    - The icon sheet was re-recorded once, owner-approved: `1c66bb3b`, 270 symbols, checked old against new.
    - A gate failure was fixed in `94f20cc0`. At the largest text size on the 6.3-inch iPhone, the More menu is a scrolling popover and Add Expense sits below the fold. The app is right; the UI test now scrolls, with the same assertion.
  - **Gated and pushed, `94f20cc0`:**
    - At `1c66bb3b`:
      - Android `./gradlew check` passed.
      - `deno check`: OK.
      - Backend: 404 of 404 passed.
      - Website: passed.
    - iOS `check.sh` at `94f20cc0`:
      - 1113 unit tests and 51 UI tests passed.
      - The Release and Watch builds built.
    - The fix commit touched one UI test only, so the other tiers' results stand.
- **M9:** parts are built ahead of order, in their own worktrees; this is a deviation, listed below.
  - **Dropped by the owner on 13 November:** the website trip page (M9.7) and the link price check (M9.11). Link previews no longer show a price.
  - **M9c, votes (local/m9c):**
    - backend `434d01cb`;
    - iOS: logic `8e9e645d`, sync `06303d1b`, screens `a7b73c0a`;
    - Android: logic `5f2f1470` and `d97ab77a`, sync `5db3229d`, screens `567fac41`;
    - review fixes `08d47e24` and `1bec2b7e`: four untested iOS rules, and a double tap that sent a vote twice on both platforms.
    - Docs: `fe3dcef3`. The privacy-policy votes paragraph in `Legal.tsx` is a DRAFT for the owner, and Play Data Safety marks votes "Shared: No"; both need the owner's check.
    - **Merged (`3aea8779`), gated and pushed:**
      - Android `./gradlew check` passed.
      - iOS `check.sh`: 999 unit tests and 46 UI tests passed, and the Release and Watch builds built.
      - `deno check`: OK.
      - Backend: 313 of 313 passed.
      - Website: 13 tests passed, and the build succeeded.
  - **M9b, bookings, calendar export, zones and offline (local/m9b):**
    - backend `3eb10f35` and `1080062b`;
    - pure logic: iOS `65482a33` and `fec9970a`, Android `63b13816`;
    - iOS: booking import `f3ce6279`, share-sheet PDF `1a14857e`, zones and offline `bc4a74dc`, calendar export `e50988b6`;
    - Android: booking import `0a92a8d1`;
    - iOS review in progress. The owner approved its first fix: one wrong-typed field in a booking place dropped that endpoint's date and time.
    - Left: Android zones and calendar export, the Android review, docs and the gate.
  - **M9a, now and next, day map, optimise (local/m9a):**
    - optimise maths, both platforms;
    - iOS: now-next rules, app side `48f3f01f`, Live Activity and widget `489b18fb`;
    - Android: now-next rules `b62fe7c1`, platform side `77dca483`, widget `c68ad19a`;
    - iOS day map in progress.
    - Left: Android day map, optimise on both platforms, docs, reviews and the gate.
  - **M9d, grocery splits and "I didn't have any":** backend on the branch (`ef3a6613`). The iOS maths are paused, uncommitted, in ClearList-m9d.
  - At most 3–4 agents run at once (owner's limit). The usage limit paused all agents three times; each was resumed where it stopped.
- **Screenshots re-recorded this afternoon:** all inspected by the conductor, old against new, before acceptance:
  - 35 Android Settings captures (`77dca483`): the only change is the new Leave Reminders row and footer sentence.
  - The Android icon sheet (`567fac41`): the only change is the two thumbs-up icons.

### Older note: M5 backend first (d9cf7714)
- **Access model:** access to a stop comes from its trip root through one helper. The policies' answers for
  every list outside a tree are proven unchanged.
- **The build found a hole in the design's guard:** it judged the owner from the request, so another owner
  could have planted a list in someone's trip. It now judges the stored owner, and a test covers it.
- **Tests:** 215 backend tests pass, and 28 weakenings of the migration each fail a test.
- **Left to build:**
  - the iOS and Android sync engines, with nested sharing;
  - the trip, stop and day screens.

## Decisions where the plan left a choice
- **M1:** the link-preview function connects to the address it has already checked, with TLS verified
  for the hostname, rather than using `fetch`. This closes the DNS-rebinding gap. It relies on
  `Deno.resolveDns`, `Deno.connect` and `Deno.startTls` being allowed on Supabase Edge; that's a smoke
  check in ROLLOUT. If they aren't allowed, previews fail closed and the apps quietly show none.
- **M1:** favicons are fetched by the server and returned inside the preview (≤ 32 KiB). Viewing a
  shared list never contacts the linked sites.
- **M1:** previews are cached on each device in its Caches folder, never in SwiftData or Room. Nothing
  syncs.
- **M1 and M2:** an existing bug is fixed. PostgREST refuses a bulk insert whose rows have different keys
  (`PGRST102`). The first share of a list and the personal backup send several rows at once, so a list
  where only some items have a due date or assignee already fails. Both apps now send one request per
  group of rows with the same keys.
  - The M2 design had proposed filling the missing keys with `null`.
  - I rejected that: a merge-upsert would then erase values other devices had set, and it breaks the
    rule that optional columns stay out of full rows until they are set.
- **M2:** the iOS row keeps its Button, and a single tap waits 300 ms for a possible double tap
  (`RowTapGate`). The plan's `onTapGesture(count: 2)` is not used.
  - This keeps VoiceOver, UI-test lookups and the checkbox and assign controls unchanged.
  - It matches Android's 300 ms double-tap window.
  - VoiceOver's activate action opens the item without the wait.
- **M2:** "Cross out with" is stored like the other settings: per device, and in the backup. No setting
  syncs across devices on either platform today, despite the plan's wording.
- **M2:** ticking an item clears its cross-out (a server trigger enforces this for every app version),
  and a ticked item can't be crossed out.

- **M4:** a place is stored as seven flat optional list fields plus `eventEndDate`.
  - A structured place counts only while `event_place` equals its name. A server trigger, and the
    same rule in both apps, drop a stale place, so older apps that edit the place text can't leave
    wrong coordinates behind.
- **M4:** time zones. Apple's Maps Place has no time zone, so:
  - iPhone takes it from MapKit;
  - Android and the server use a vendored CC0 lookup (`@photostructure/tz-lookup`).
- **M4:** caching and limits.
  - The server cache is a service-only table holding no user ids, plus a small in-memory cache.
  - One WeatherKit call serves the strip and the day sheet for 3 h.
  - Weather coordinates are rounded to 0.01° (about 1 km) on the device.
  - Per-account limits: places 240/h, eta 120/h, weather 120/h. A global breaker trips when Apple answers 429.
- **M4:** when a function isn't configured, it answers 503 with `retryAfter` 6 h. Each device then
  stops asking until then and hides the feature.
- **M7:** claims are whole-number parts, 720,720 per unit (the smallest number divisible by 1–16). Splits
  among up to 16 people are exact, and it's one integer column.
- **M7:** rounding is by largest remainder, applied per step: each line, then service, tip, tax and
  discount.
  - Ties go to the larger remainder, then to whoever has had fewer extra pennies on this bill, then by
    a SHA-256 of (bill, participant).
  - Unclaimed money is its own bucket, so everyone's totals plus the unclaimed amount always equal the
    bill total.
- **M7:** all bill access on the server goes through one internal function, `clearlist_bill_list_role`.
  M5 can point a trip's child lists at their root by replacing just that function.
- **M7:** shared bills are server rows. The apps keep a read cache and an outbox, and don't mirror them into
  SwiftData or Room. Personal bills are local (SwiftData+CloudKit, Room), and their guests never reach
  the server.

- **M5:** access to a stop comes from its trip root through one helper,
  `clearlist_tree_role(list)`, rather than copied share rows.
  - Memberships and invites exist only on roots. Sharing a stop is refused with "Share the whole trip
    instead."
  - Stop Sharing on the root cuts the whole tree in one `DELETE`, and realtime follows with no change.
- **M5:** the structure is owner-only: creating, moving, reordering and deleting stops, and changing a
  list's layout. Editors edit a stop's details and its plans.
  - A trigger enforces a depth of at most 3, no cycles (a list can move only while it has no children),
    one owner per tree, no shared list joining a tree, and at most 50 lists per trip.
- **M5:** old clients. I rejected the capability header the plan suggested.
  - Old member clients never see stops anyway, because they find shared lists through their own
    membership rows, which exist only on roots.
  - Realtime carries no headers, so a header couldn't work there.
  - On the owner's older iPhones, CloudKit stores every stop with `isArchived = true` ("In a trip").
    Older builds then show stops only in their Archive, read-only, and keep them out of widgets, Siri,
    the Watch, reminders and backup.
  - No code deletes archived lists automatically (checked).
- **M5:** stop dates are stored at local noon in the stop's time zone. Plan times are UTC instants shown
  in that zone.
- **M5:** re-flow never shifts a plan earlier or across midnight. The design gives 18 worked vectors.
- **M5:** "Trip" is a new kind in New List, and "Make This a Trip" is in a list's More menu. The
  add-bar parser runs on the device only; the AI hook is defined and off.

- **M8 (owner, 13 November):** the same payment recorded twice within **5 minutes** is refused (was 10). The aim is to stop both people recording one transfer.
- **M8 (owner, 13 November):** settlements are **two-sided**.
  - The payer's "I've sent it" waits for the recipient to confirm. The recipient's own record counts at once, and so does one to a guest or former member.
  - Balances count confirmed payments only.
  - The recipient can decline and the payer can cancel. A confirmed payment is undone only by the recipient or the list owner.
  - A pending payment goes to the recipient as an alert; confirmed or declined goes back to the payer.
- **M9.11 (owner, 13 November):** the price check on links is dropped. Links stay for opening; nothing records or compares prices.
- **M9.7 (owner, 13 November):** the read-only web trip page is dropped (the website part is removed in 5ec6de88; the trip-page function and the web-links migration built on local/m9c are discarded). M9c keeps ideas voting.
- **M1 (owner, 13 November):** the link preview no longer shows the page's price; links keep their title, image and tap-to-open.
- **Trips × bills:** a stop with bills can't move to another trip (its bills would reach the other trip's members). Muting is per trip.

## Deviations from the plan
- **M2:** the iOS double tap uses a 300 ms tap gate on the row's Button rather than
  `onTapGesture(count: 2)`. The reasons are under the decisions above.
- **M4:** WeatherKit REST has no statistics data set. "Typical" days ask for past dates through the
  daily data set, which may return nothing. If it does, the strip shows forecast days only, and a
  server switch (`WEATHERKIT_TYPICAL=off`) turns typical days off. This needs a smoke test with the real
  key.
- **M7:** "Share among…" and "Split the rest evenly" are for bill managers only. They write other people's
  claims, which the plan's rule ("only the claimer or the bill's owner edits a claim") forbids for anyone
  else. Everyone else gets Claim all, Claim part (½ ⅓ ¼) and Unclaim.
- **M7:** "Split a bill" sits on the Receipts screen (Analytics ▸ Receipts). Neither app has a Receipts tab.
- **M7:** a summary can be shared only for personal bills.
- **M9 order:** extras 7, 9 and 10 (website, bill extras; the website trip page and extra 11, the link price check, were later dropped) and parts of 1, 3 and 4 were built before M8 finished, to use parallel capacity the owner asked for on 12 November. All are still built and reviewed milestone by milestone before pushing.
(filled in as they arise)

## Infrastructure notes
- **Shared simulators:** unit tests on a shared simulator kill a UI test's app mid-run. The gates used
  their own simulator (iPhone 17 Pro), agents' UI tests another (Pro Max), and unit tests the iPhone 17.
- **CPU load:** three xcodebuilds at once pushed the 8-core Mac's load average to 250–666. After that I
  ran at most one iOS build and one Gradle build at a time where I could.
- **Frozen test JVMs (M7, fixed):** `:app` test workers froze at 100% CPU for hours and ignored SIGTERM.
  The cause is the macOS `tmpfile()` and signal-mask problem fixed in 354a4e66 (see M7). The owner allowed
  killing hung processes, and `Bash(kill *)` is now allowed in their user settings.
- **Load-sensitive test:** `link-handler` "a flood of one-byte chunks is refused by wire size, quickly"
  answers `timeout` instead of `too_large` when the backend suite runs alongside the iOS and Android gates
  (744 s instead of ~100 s). It passes on its own, so the gates now run the backend after the others.
- **Hung test worker:** an `:app` test worker JVM hung at start-up (0% CPU, 10 MB resident, couldn't
  attach), as it had once in the earlier build loop. It was my own gate's worker, so I stopped it and
  reran `:app`.
- **Xcode update:** Xcode updated itself from 27.1 to 27.2 at 10:19 on 12 November, mid-run (the system did
  this, not anything this run started).
  - Until `xcodebuild -runFirstLaunch` finished, simulators failed with "CoreSimulator is out of date" and
    `simctl` hung.
  - The UI-test fixes from that window were re-verified on 27.2.
- **Stale screenshots:** Gradle's build cache restored screenshots from tests deleted on main
  (`receipt-detected-*`, `settings-delete-apple-*`) into `src/test/screenshots`. They're untracked, and
  `.git/info/exclude` keeps them out of commits.

- **Parallelism:** about 16 agents at once burned a 5-hour usage window in 4–5 h and pushed the load past 900. The owner then capped it at 3–4 agents.
  - iOS builds run in two lanes, each with its own lock and unit-test simulator.
  - A full Gradle check never overlaps iOS UI tests.
  - Agents never run `./gradlew --stop`, which kills every agent's daemon.
- **Durable notes:** contracts and porting notes are copied to `~/.claude/projects/-Users-xavim-ClearList/run-notes/`, because the /tmp scratchpad is wiped after 3 days.

## Open questions for the owner
- **M4:**
  - Do Apple's terms allow a 24 h cache of Maps results and 3 h / 30 day caches of weather?
  - Do places count as "Location" in Play Data Safety and App Privacy?
  - What size should the  Weather mark be (14 pt chosen)?
- **M4 quota:** limits are per account and accounts are free. About 25 accounts at their daily cap
  could use up Maps' 25,000 calls a day, and Apple's 429 then trips the breaker for everyone. A global
  daily cap would be a follow-up.
- **Advisory locks:** the RPCs' advisory locks (link previews and Apple calls) need a two-connection
  check on staging. PGlite serialises connections, so the local tests can't prove them. This is listed
  in ROLLOUT.
- **Local stack only (production is fine):** `supabase/bootstrap/bootstrap.py:77` re-creates the
  realtime publication with the snapshot's fixed `list_items` column list. On a local stack built with
  it, realtime leaves out `assignee_*`, `due_at`, `link` and the cross-out pair. Production published the
  table with no column list. Fixing the bootstrap script was out of scope tonight.
- **M2:** `crossed_out_by`, like `checked_by`, is a name the client supplies (design D6). A follow-up
  could stamp both from the writer's profile on the server.
- **M7:** keeping an anonymised "Former member" share on other people's bills after an account is
  deleted, so their totals stay right. Is that acceptable under UK GDPR?
- **M7 → M8 inputs (decided in the M8 design):**
  - A bill's total can reach 4×10⁹ minor units (lines plus extras), but a settlement is capped at 10⁹.
  - A settlement's currency isn't tied to its bill's.
  - Either party can delete the other's settlement record.
  - The owner can record any amount between two made-up guest names.
- **M7:** a viewer whose place is the payer manages that bill (design §1.1). The access table now says
  so; restricting it to editors would need a change on all three tiers.
- **M8: a payment to someone who has left the list.** The design keeps it waiting, and the recipient can
  still confirm it through the RPC while they hold a bill place. But neither app shows a list you've left,
  and list-notify doesn't alert people who have left, so in practice it waits until they rejoin or the
  recorder cancels it. Should a payment to someone who has left count at once, as one to a guest or
  former member does? (M8 milestone review, finding 14.)

## Owner steps (§10, plus the ones found along the way)
- **CloudKit:** before the iOS build ships, deploy the CloudKit schema to Production. It gains new
  optional fields on `CD_ListItem` (`CD_link`, `CD_crossedOutAt`, `CD_crossedOutBy`, …).
  M7 adds five record types for personal bills: `CD_Bill`, `CD_BillLine`, `CD_BillParticipant`,
  `CD_BillClaim` and `CD_BillSettlement`.
- **M7 rollout order** (supabase/ROLLOUT.md has the detail):
  1. Apply `20261107160000_bills.sql`.
  2. Deploy `parse-receipt` and `list-notify`.
  3. Ship the app builds.

  Why this order: against an older parse-receipt, a bill scan is read as a grocery scan and uses up one of
  the month's scans. Older app builds are unaffected by the migration.
- **M7 smoke checks on staging:**
  - two-connection races: a close against a line, claim or join, and two people claiming the last unit;
  - realtime delivery of the five bill tables on a trip's channel;
  - the bill alert arriving once on both platforms.
- **Store listings:** bill photos go to Anthropic for reading, as receipt photos already do. Check that the
  Play Data Safety and App Privacy entries cover bills.
- **M9b share sheet (iOS), on a device:**
  - Text from Notes, a Safari page and a PDF in Files must show ClearList, and a photo must not.
  - Share a PDF booking from Mail.
  - Unit tests evaluate the activation rule (`1a14857e`), but only iOS itself can show how the share sheet applies it.
- **M9b booking smoke checks:** check that the live Claude API accepts booking's plain-text document block and the
  `count_tokens` preflight. The design's §8 gives a fallback form if it refuses them.
- **Device checks found by the M9a review:**
  - A Live Activity on a day of plans longer than 8 hours restarts at the next app run.
  - The Android Now and Next widget's countdown between a boundary and its redraw.
  - A leave reminder while the app is open around its minute, on Android with both exact and inexact alarms.
- **Android app size:** MapLibre (the day map) adds 8–11 MB per ABI (arm64 11.0 MB). This needs the owner's acceptance.
- **Store forms and privacy drafts to approve:**
  - `Legal.tsx` holds draft paragraphs for M8 (balances, payment handles, fx), M9b (booking text and PDFs go to Anthropic) and
    M9c (votes). M9a's is commented out until approved.
  - Play Data Safety drafts:
    - whether shared or pasted email text counts as "Emails";
    - the OpenFreeMap row;
    - the exact-alarm wording for leave reminders;
    - votes and payment handles marked "Shared: No".
  - How long Anthropic keeps booking inputs.
- **Owner decisions on 13 November (evening):**
  - The M9b booking fix above is approved.
  - Six new Android icons are approved: bus, ferry, filled hotel and ticket, a two-way arrow and repeat. The icon-sheet screenshot is
    re-recorded once on the feature branch after the merges, and inspected old against new.

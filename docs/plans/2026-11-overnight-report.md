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

### Trips × bills seams: done, pushed (ec18f8a4)
- A review of where M5 and M7 meet found that bills were unreachable on trips and stops: "Make This a Trip" hid a
  list's bills from every member.
  - Backend `5a1c193b`:
    - a stop that has bills can't change trips (23514, hint `has_bills`);
    - muting a stop mutes the trip;
    - a sub-stop restored under a deleted stop shows no bills.
  - iOS `1a1752b1`: bills, the pick banner, mute and alerts appear on every trip screen.
  - Android: the sync side in `5fabb176`, the trip screens in `283345b3`.
  - An iOS bug where Back from a stop closed the whole trip is fixed in `ec18f8a4`; Android didn't have it.
- **Gate:**
  - backend 300/300 and deno OK;
  - Android 6085 tests;
  - iOS 963 unit and 40 UI tests, with the Release and Watch builds.

### M8. Balances, settle up, expenses, recurring bills: done, pushed (94f20cc0)
- **Owner's rule (13 November):** a settlement is two-sided.
  - One side records "I've sent it", the other confirms or declines, and it counts only when both agree.
  - Guests, former members and accounts being deleted count at once.
  - A group is answered whole, enforced by a deferred trigger; a group holds at most 20.
  - One live pending record per identical payment, with a 5-minute backstop.
- **Backend:** `0dab3398` (`fx`), `23ea559c` (migration), `c4099a53` (two-sided settlements and review fixes),
  `9d5b5894` (tests).
- **iOS:**

  | Part | Commits |
  |---|---|
  | Maths | `bb364d63`, `dcb8b23a` |
  | Data and sync | `fffc283e` |
  | Screens | `f8b33d4a` |
  | Review | `35dccef3`, `d2ac8c6b` |
  | Milestone review | `4d3080a4` |

  - The high review finding: a recurring bill whose first date was more than 62 days old couldn't be edited at all.
- **Android:**

  | Part | Commits |
  |---|---|
  | Maths | `d813c626` |
  | Data and sync (Room v7) | `1401e588` |
  | Screens | `ffb3dbfb` |
  | Milestone review | `a0933dc3` |

  - Android's mutation pass found that recurring-bill realtime changes weren't routed.
  - The milestone review found that a personal Balances screen didn't refresh after Settle Up in the real app.
- **Docs:** `ac9dc3fc`. The privacy and Data Safety text is a DRAFT for the owner.
- **Gate:**
  - At `1c66bb3b`: Android passed, deno OK, backend 404/404, website passed.
  - At `94f20cc0`: iOS 1113 unit and 51 UI tests, with the Release and Watch builds.
- The first gate failed one UI test. At the largest text on the 6.3-inch iPhone, the More menu becomes a scrolling
  popover with Add Expense below the fold. The app was right, so the test now scrolls (`94f20cc0`, then `8f3bbfd8`).

### M9 extras
**Dropped by the owner on 13 November:** the website trip page (M9.7) and the link price check (M9.11). Link previews no
longer show a price (`f94a4a4d`, `04f0bf3c`).
**Reinstated by the owner on 14 November:** the link price check (M9.11), with the price back on link previews. The
backend is restored on local/m9e (`20261107200100_item_link_price`, unchanged) and the design is
`docs/plans/designs/M9e-link-price-check.md`. Built, gated and pushed on 15 November (M9e below, `dd91daaf`).

#### M9c. Ideas-board votes: done, pushed (3aea8779)
- **Backend:** `434d01cb`.
- **iOS:** `8e9e645d` (logic), `06303d1b` (sync), `a7b73c0a` (screens).
- **Android:** `5f2f1470` and `d97ab77a` (logic), `5db3229d` (sync), `567fac41` (screens).
- **Review fixes:** `08d47e24` and `1bec2b7e`.
  - Four iOS rules had no test.
  - On both platforms, a double tap sent the vote twice.
- **Gate:**
  - Android passed.
  - iOS 999 unit and 46 UI tests.
  - Backend 313/313.
  - Website passed.

#### M9b. Booking import, calendar export, time zones and offline: done, pushed (d4f86a7d)
- **Backend:** `3eb10f35`, plus the security fixes in `1080062b` (links, phones, the scrub cut, PDF cost, hidden
  characters).
- **iOS:**

  | Part | Commits |
  |---|---|
  | Logic | `65482a33`, `fec9970a` |
  | Import screens | `f3ce6279` |
  | Share-sheet PDF | `1a14857e` |
  | Zones and offline | `bc4a74dc` |
  | Calendar export | `e50988b6` |

- **iOS review fixes:** `64b1b39c` (owner-approved), `0f7c7991`, `1bb154a9`, `4aa069f5`, `3462c187`, `cf644575`.
  - High: a shared PDF last saved more than a week earlier was swept at the next launch.
  - Medium: a race on "Add to" could write one trip's review into another trip.
- **Android:**

  | Part | Commits |
  |---|---|
  | Logic | `63b13816` |
  | Booking import | `0a92a8d1` |
  | Calendar, zones and offline | `feff8c5d`, `38bc563b`, `a6d8f87c`, `311352ad` |
  | `DeviceZone` beyond trips | `3fd2037d` |

  - Trip screens had read the UTC clock's zone instead of the phone's; `DeviceZone` fixes that.
- **Android review fixes:** `0f2c97a7`, `bafbb46d`, `c0ac153c`, `2304670e`, `fca2e20d`.
  - Security: a shared PDF could name the app's own provider by putting a user id in the URI.
  - Licence: the stop agenda now carries Apple Weather attribution.
  - `:compat:device` on the API 37 emulator: 1807 of 1808 passed. The one failure is an unrelated load timeout, which
    passed alone.
- **Docs:** `e03d6b22`.
- **Screenshots:** 162 Android baselines were re-recorded (`2f00ae83`). Each was checked old against new with a pixel
  diff:
  - Day screens changed only in the toolbar band.
  - Booking rows changed only in the icon column.
  - The weather row gained one band for the attribution.
  - The trip menu changed only in the menu area.
- **Gate:** green except one UI test, the Trip Details dates toggle. It was tapped while the sheet was still sliding.
  - Settle-before-tap, `21ecaf07`: 42/42 over three runs on the Pro.
  - The rest of the gate: Android, iOS 1229 unit tests with the Release and Watch builds, backend 441/441, website.

#### M9a. Now and next, day map, optimise my day: done, pushed (e01f8dd7)
- **Optimise maths:** both platforms.
- **iOS:**

  | Part | Commits |
  |---|---|
  | Now-and-next app side | `48f3f01f` |
  | Live Activity and widget | `489b18fb` |
  | Day map | `b761c1ad` |
  | Optimise | `5597e528` |

- **Android:**

  | Part | Commits |
  |---|---|
  | Now-and-next rules | `b62fe7c1` |
  | Platform side | `77dca483` |
  | Widget | `c68ad19a` |
  | Day map (MapLibre with OpenFreeMap) | `5aeb3a26` |
  | Optimise | `1e742564` |

- **Review fixes:** `116f5ccc`, `5702df55`.
  - High, both platforms: a refresh cancelled a leave reminder that was about to fire.
  - Medium:
    - Android's inexact alarm window;
    - a Live Activity that the system ends after 8 h was never replaced;
    - Optimise could exceed its quota while waiting.
- **Docs:** `9a06cf22`.
- **Screenshots:** 189 Android baselines were re-recorded after merging with M9b (`a5dd3678`), checked with a pixel diff.
  - Every Day screen changed only in the toolbar band, where Map, Optimise and Export Day now sit in iOS's order.
- **Gate fixes:**
  - At accessibility text sizes the Optimise sheet showed no rows and truncated its labels, a real bug fixed in
    `015eced6`.
  - Test-side fixes in `f9cc52cf`, `ac480da3` and `e01f8dd7`.
- **Gate:**
  - Android, backend 441 and website passed at `08afa8f4`.
  - iOS at `ac480da3`: 1400 unit tests and 77/80 UI tests, with the Release and Watch builds.
  - The three UI failures came in a load spike (load average about 350). Two passed 3/3 alone; the Bills test was
    hardened and passed 21/21.
- **Known gap at the push:** an Android source pin (`OptimiseSourcesTest`) reads iOS's sheet and went stale after
  `015eced6`.
  - Because some Android modules didn't declare the iOS files they read as test inputs, it wasn't caught before the
    push.
  - Fixed on M9d's branch: `623cb44e` ports the full-height rule, and `c51166d0` declares every module's iOS inputs. It
    shipped with M9d (`25f74b23`).

#### M9d. Grocery splits and "I didn't have any": done, pushed (25f74b23)
- **Backend:** on the branch since `ef3a6613`.
- **iOS:**

  | Part | Commits |
  |---|---|
  | Maths | `b3ba2df6` |
  | Stores and sync | `b4d4d18f` |
  | "I didn't have any" | `9bb2a7b4` |
  | Grocery split | `bcbcab12` |

- **iOS review fixes:** `5dbb500b`, `7a889a6f`, `965c7fb9`, `2005e66a`, `473400aa`.
  - High: Receipt details froze at 100% CPU.
  - High: the split UI test leaked receipts.
  - Medium: the refused-split dialog; Who Had What rows as buttons.
- **Android:**

  | Part | Commits |
  |---|---|
  | Maths | `61bab241` |
  | Data (Room v8) | `7101f26d` |
  | "I didn't have any" | `c9f6cfa7` |
  | Grocery split | `2b0d82a1` |

- **Android review fixes:** `446c69ee`, `3378528f`. `:compat:device` passed 70/70.
- **Merged with everything pushed:** `0c9921a0`.
  - `DeviceZone` routing: `75724076`, `e25e16a5`.
  - Docs: `907c6f4c`.
  - Icon sheet: 277 symbols (`bdb1ae42`).
- **Gate** at `bdb1ae42`, on the fresh gate simulator with no agents running:
  - Android passed, deno OK, backend 441/441, website 13/13 and the build.
  - iOS: 1454 unit tests, with the Release and Watch builds. UI tests: 83/84.
  - The red UI test was `testEventDetailsAndDueDates`. Its recording shows the tap on Due came while the half-height
    item sheet was still rising, and the scroll XCUITest makes to reach Due closed the sheet. The sheet's code is
    unchanged since the gates where this test passed.
  - Test fix `5c6b7153`: the test waits for the sheet to settle before tapping. The whole `ClearlistUITests` class then
    ran three times (the due-date test 3/3, 38/39 in all), and the Android check passed again.
  - The one failure in that rerun was the first launch of the run. It's explained under "First launch of a test run"
    in the infrastructure notes; the same test passed on the next two launches.

#### M9e. Link price check (reinstated): done, pushed (dd91daaf)
The owner reinstated M9.11 on 14 November, with link previews showing the price again. Design:
`docs/plans/designs/M9e-link-price-check.md`. The client work started after the F1 branches merged (`07d3414f`,
`e44d67f5`). Merged onto the feature branch as `dd91daaf` and pushed on 15 November.
- **Backend:** `5a6a2716` (migration `20261107200100_item_link_price.sql`, byte for byte the one `ef3a6613` added;
  test, full schema, ROLLOUT, BACKEND_REVIEW, API_CONTRACT); `203074c6` (the design, the M1 scope line, the M9d stub).
  No Edge function changes.
- **iOS:**

  | Part | Commits |
  |---|---|
  | Data, rules, check and sync (T1) | `fff33557` |
  | Interface, card price back, add bar (T2) | `e3a826a8` |

- **Android:**

  | Part | Commits |
  |---|---|
  | Data, rules, Room 9 and sync (T3) | `70cd45d7` |
  | Tests follow iOS T1, source pins (T3) | `def74b26` |
  | Personal backup fingerprint test (T3) | `3e06c1fa` |
  | Interface, card price back, view model (T4) | `c4efb938` |
  | Arrow takes its line's colour, as iOS (T4 fix) | `05277a4e` |
  | Captures: link captures show the price, new price-check captures (T4) | `6bd884ac` |

- **Adversarial review (T5, 15 November; notes `m9e-review.md`), four commits:**
  - `12e4d3f6` fix(ios): "Checked at" uses the shared `TripText.time` (it was the locale's short style, "0:17"), the
    result is announced whole through `LinkPriceText.announcement`, the doubled full stop is gone, the arrow colours
    follow design §5.3 (accent for a drop, warningText for a rise), and the add bar's late task moved to
    `ListDetailView.applyLatePreview` with a new test.
  - `c083c27f` fix(android): the same time, announcement and arrow fixes on Android; `price-check-down` re-recorded (arrow box only).
  - `7b4e6811` fix(android): the price block uses `TextDirection.Content` (the RTL capture showed a leading full stop); new `price-check-first` font-2 and RTL captures.
  - `c67bad95` test(ios): the captures raise the sheet to full height and bring Check Price Now on screen;
    `link-card-price` asserts the baseline line and no button (signed out).
- **Tests (final, from the review):**
  - Backend: `node --test` 444/444; `deno check */index.ts` exit 0.
  - iOS unit: 1497 tests in 181 suites passed. Release build OK, with no DEBUG stub strings in the binary.
  - iOS UI on ui-2: `ClearlistUITests` 19/19; `CrossOutUITests` 3/3 (first run on this branch);
    `StylesAndKindsUITests` 8/10. The two notes-above-keyboard tests fail on the Pro Max only, as at base `4853a246`.
  - Android: `./gradlew check` 7508 tests, 0 failures, 0 errors, 0 skipped (4m 15s, at `c67bad95`).
  - Mutants (review): the Android late price dropped and the committed-link guard bypassed were both killed; the iOS
    `.shortened` formatter was killed by the "00:17" pin. Earlier backend, iOS and Android mutant runs (T1, T3) stand.
- **Screenshots re-recorded (deliberate, the card shows its price again, design §5.1):** the five `link` captures
  (compact, ledger, native, soft, tint; light). `price-check-down` (new at T4, five styles) re-recorded in compact, native, soft and
  tint (only the arrow's box changed). `price-check-first` (new at T4, five styles) gained native-light-font-2 and
  native-light-rtl. Not yet checked on a device.
- **Deviations from the design (the builders' notes):**
  - iOS `ServicesSharedListSyncEngine.swift:2603`: the echo hash includes the baseline. Not in the design's file list. Without
    it, a baseline saved on an item last written by a pull never pushes. Test: `ItemLinkTests.aBaselineSavedOnAPulledItemIsPushed`.
  - `ServerBounds.linkPrice`: `at` is nil (not clamped) outside 1970…9999, kept in whole seconds. Android matches.
  - Android: the bounds rule lives in `core/model` `LinkPriceBaseline.bounded` (`core/model` has no dependencies), and
    `ServerBounds.linkPrice` delegates to it (the reverse of iOS).
  - Android: `ListItem.fitServerBounds` bounds the group in `core/sync/ServerBoundsFitting.kt` (not in the file list; iOS's `fitServerBounds` does the same).
  - Android: `compare` and `toSave` take the amount and code, since `features-logic` can't see `core/network`.
  - Android: a check's request runs in the app scope, so a caller who is cancelled still records the answer (iOS does the same implicitly).
  - Android's arrow icon is `ic_sym_sync` (`arrow.triangle.2.circlepath`); there is no `arrow.clockwise` in the Android icon set.
  - Room version 9 (`MIGRATION_8_9`); the migration name keeps `20261107200100`, which still sorts last on every branch
    (decision P11).
  - Debug launch flag for the iOS UI tests: `-clearlist.uiTestLinkPriceReplies` (iOS only, `ServicesLinkPreviewService.swift:710`).
- **Gate** at `aafa3021`, on the gate simulator ("iPhone 17 Pro gate", `B0ADA6AF`) with no agents running:
  - Android `./gradlew check`, deno, backend and website passed. iOS: the unit tests, the Release and Watch builds
    passed, and 95 of 96 UI tests passed.
  - The one failure was `BookingUITests.testReviewAtLargestTextSize`, which passed in the six earlier gates that ran
    it, and M9e doesn't touch booking import. The recording showed why. The import form has
    `.scrollDismissesKeyboard(.interactively)`, so the helper's upward swipes scroll it but leave the keyboard up.
    XCUITest calls an element under the keyboard hittable, so when a swipe stopped with Read behind the keyboard,
    the tap landed on a key. In the passing runs a third swipe had carried Read above the keyboard.
  - Run alone at `aafa3021`, BookingUITests passed 10/10.
  - **Fix `7badb88d`** (test only): `scrollTo` swipes until Read is hittable and above the keyboard, and asserts it.
    With the fix BookingUITests passed 10/10 twice. The Android check stayed green and was up to date, since no Gradle
    test input covers `ios/ClearlistUITests`.
  - The merge's tree is the gated `7badb88d`'s.
- **Not run:** the device checks in the design's §13 step 6 (a price check on a JSON-LD retailer page on both platforms,
  and a second member seeing the same item).
- **Owner steps (before any build of this release ships):**
  1. Push `supabase/migrations/20261107200100_item_link_price.sql` with ROLLOUT step A (`supabase/ROLLOUT.md`), TestFlight
     included. The sole-writer rows send the four columns, so a server without them refuses the first share and every backup.
  2. Deploy the CloudKit fields `CD_linkPriceMinor` (Int64), `CD_linkPriceCurrency` (String), `CD_linkPriceAt` (Date/Time)
     and `CD_linkPriceKey` (String) on `CD_ListItem` to Production before the iOS build ships.
  3. Room needs nothing: version 9 migrates on the device.
  4. Review the privacy sentence (`web/src/pages/Legal.tsx`, commented out) and the Play Data Safety draft (PLAY_DATA_SAFETY §9 D-o).

### F1. The owner's first round of UI feedback: done, pushed (a733db49)
The owner reviewed the 61 iPhone screenshots on 14 November.
- **Verdicts:** 57 good, 2 unmarked, and 2 change requests.
- **Their choices** (AskUserQuestion): "Ideas and All as chips" and "Rename prompt + clearer field".
- **Design:** `docs/plans/designs/F1-owner-ui-feedback.md` (`05720bbf`).

**Stop screen, day by day:**
- **What changed:** the strip is Ideas · days · All. A stop opens on today, in the stop's zone, or else on its first day, and shows only that day.
  - Ideas shows only the ideas. The Ideas chip is a drop target that moves plans back to Ideas.
  - All is the old continuous agenda.
  - The add bar follows the chip. The chips all have the same height.
- **iOS:** `6f2c8ad4`, `8ab277c5`.
- **Android:** `f39479f7`, `d3cdd3e4`, `54f98a19`.

**Renaming a link item:**
- **What changed:** after a link is added, a "Named from the link · Rename" toast shows for 6 s, or 15 s with a screen reader on.
  - Item Details has a pencil beside the name, with a 44-point tap target on iOS.
  - The row's long-press menu has Rename.
  - Rename opens the name focused with all of it selected.
- **iOS:** `f31472fa`, `b0655810`, `4853a246`.
- **Android:** `fba0859e`, `b109f1a2`, `5881add5`.

**Review** (`run-notes/f1-review.md`): `a67442d8`, `c894c5d8`, `836f9f4b`, `8d20cce1` (Android), `10d3ee1f` (iOS).
- **High:** on Android, the chosen view was lost under a pushed Day screen.
- **Medium:**
  - The RTL placeholder was cut to "Add a plan to 15".
  - The iOS strip didn't scroll to the opening chip.
  - The iOS cross-fade shared the column's height.
- **Captures:** the Android Ideas, All and votes captures had recorded the day view. That was the test clock: a semantics click needs `waitForIdle` before a stopped clock advances. TalkBack itself works, and `testEachChipsClickActionShowsItsView` now proves it.
- **Found by me:** two parts of one agent's amend had landed on another agent's commit. I split them back into one commit per platform.

**Crash found by the gate:** `7e390c1d`, `3d86a4b8`.
- **What happened:** SwiftData asserts when a view reads `ClearList.listType` on a list whose deletion was saved before that enum was ever read. A Lists row (`ListMarker`) drawn in the frame before Lists drops the list crashed.
- **How it surfaced:** the receipt-split seed hit it. Real users can hit it too, though rarely:
  - `removeCloudKitDuplicates` on every reconcile;
  - `removeDeletedAccountData`;
  - an iCloud import of a delete.
- **The fix:** the rows and `HomeView.isShown` check `ListViewSafety.isAvailable` first. A unit test reproduces the fatal on the old code.

**Gates:**
- **The first, at `4853a246`:** Android passed, deno OK, backend 441/441, website 13/13 plus the build. iOS ran 1466 unit tests with the Release and Watch builds, and 92 UI tests passed. The only red was that crash.
- **The re-gate, at `3d86a4b8`:** Android passed. iOS ran 1467 unit tests, 94 UI tests passed with 0 failures, and the Release and Watch builds passed.

**Follow-ups (low, not fixed):**
- On iOS, a late page title can replace the name while a rename is open but nothing has been typed yet.
- The voice "Added N items" toast doesn't hide the link toast.
- The All chip's content sits about 2 px high.
- The rename focus waits are fixed delays: 800 ms on iOS, 400 ms on Android.
- Two `StylesAndKindsUITests` keyboard tests fail on the Pro Max simulator, with or without F1. They pass on the gate's Pro.
- `TripTreeReader` and `ListViewSafety.uniqueByID` filter on `!isDeleted`, which misses a saved deletion.

### Screenshots re-recorded
Every re-record was checked by the conductor, old against new, before it was accepted.
- **35 Android Settings captures** (`77dca483`): the new Leave Reminders row.
- **The icon sheet**, re-recorded per merge (owner-approved): 268 → 270 → 275 → 276 → 277 symbols.
- **The M9b and M9a Day-screen sets** above.
- **F1, Android:** the stop-agenda captures in 5 styles, light and dark, with their font-2, RTL, zone, votes and weather variants.
  - These now show the day view; the Ideas and All captures are new.
  - Also: the Item Details captures with the pencil, and the RTL travel captures with the full add-bar placeholder.
  - Each was checked with shotdiff, and the changed boxes sit below the toolbar.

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
- **M9.11 (owner, 14 November):** M9.11 reinstated by the owner on 14 November; link previews show the price again. This
  reverses the two 13 November entries above for M9.11 and M1. The migration keeps its name, `20261107200100`: it still
  sorts last and nothing from `20261027120000` on has been released.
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
- **M9 order:** extras 7, 9 and 10 (the website and the bill extras; the website trip page and extra 11, the link price
  check, were later dropped; extra 11 was reinstated on 14 November) and parts of 1, 3 and 4 were built before M8
  finished. This used the parallel capacity the owner asked for on 12 November. Each milestone was still reviewed and
  gated on its own before it was pushed.
- **Merge order:** the milestones were pushed in the order M9c, M8, M9b, M9a, M9d. Each was first merged with everything
  already pushed, in its own worktree, then gated, then fast-forwarded or merged onto the feature branch.
- **M8:** "Settle up" became two-sided at the owner's request (design §TWO-SIDED), and the duplicate window is 5 minutes,
  not 10.
- **M9d task 14** was split in two: "I didn't have any" first, the grocery split second. This let the Android work start
  before the iOS grocery-split UI landed.
- **New icons:** the owner approved six new Android icons. Three more turned out to be required by the designs and went
  into the same single re-record per merge: `calendar.badge.plus`, the directions diamond and `minus.circle`.
- **UI-test hardening:** several UI tests tapped sheets and menus while they were still animating. Under load they
  failed. They now wait for the element to settle first (shared helper `UITestSettle.swift`), and no assertion was
  changed.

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
- **Durable notes:** contracts and porting notes are copied to `~/.claude/projects/-Users-xavim-ClearList/run-notes/`,
  because the /tmp scratchpad is wiped after 3 days.
- **The gate's smaller iPhone mattered:** agents ran UI tests on the 6.9-inch Pro Max, and the gate on the 6.3-inch Pro.
  The Pro caught three real layout problems the Pro Max hid:
  - the scrolling More menu;
  - the Optimise sheet at accessibility sizes;
  - fewer rows in a half-height sheet.

  UI work now runs on both devices.
- **First launch of a test run:** from about 12:20 on 14 November, the first app launch of a UI-only test run showed
  the sign-in screen despite `-clearlist.skippedAuth YES`.
  - It happened on the old Pro simulator (`373DAC04`) and then on a fresh one ("iPhone 17 Pro gate", `B0ADA6AF`), so
    the simulator wasn't the cause.
  - The cause is a race with the install. The recording of a failed run shows the Home screen still labelling ClearList
    "Installing…" after the test had asked to launch it. That launch opens without the test's launch arguments, and
    every later launch in the run has them.
  - Real users never pass these arguments, so the app's behaviour isn't affected.
  - The full gate runs the unit tests first, and their launch takes the hit, so the gate never sees it. UI-only reruns
    need one launch before the tests that matter.
  - A durable fix would be a one-time warm-up launch in the UI-test bundle. It wasn't done in this run.
- **Android pins read iOS files:** an iOS-only change can turn an Android test red. Two rules follow:
  - after any iOS change, the Android check runs again;
  - since `c51166d0`, every module declares the iOS files its tests read as test inputs, so Gradle can't skip them as
    up to date.
- **Usage limits:** the 5-hour limit paused every agent three times. Each was resumed where it stopped, with no lost work.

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
- **CloudKit for M9d:** before the iOS build ships, deploy the new optional field `CD_hadNone` on `CD_BillClaim`.
- **CloudKit for M9e (the link price check):** before the iOS build with it ships, deploy four new optional fields on
  `CD_ListItem`: `CD_linkPriceMinor`, `CD_linkPriceCurrency`, `CD_linkPriceAt` and `CD_linkPriceKey`.
- **Rollout order for M8 and M9.** `supabase/ROLLOUT.md` lists every step. In short:
  1. Apply the migrations in timestamp order:
     - `20261107170000_balances`;
     - `20261107190000_plan_votes`;
     - `20261107200000_bill_extras`;
     - `20261107200100_item_link_price` (M9e: before any build of this release, TestFlight included).
  2. Deploy the Edge functions:
     - `fx`;
     - `parse-receipt`, now with booking mode;
     - `list-notify`, now with settlement alerts;
     - `places`, now with the `eta` op for Optimise.
  3. Ship the app builds. Older builds keep working: every feature is behind its own probe.
- **More device checks:**
  - A settlement alert tap opens Balances on the payment.
  - A large Receipt details screen scrolls smoothly; the freeze fixed in `2005e66a` showed only on device-sized layouts.
  - The day map draws its tiles on Android. `MapLibreDayMap` is device-only and has no automated test.
- **Follow-ups noted, not done:**
  - Android: on an account switch, the opened trip day (`openTripDay`) isn't cleared.
  - iOS: `forgetList` doesn't forget payment links; Android does.
  - Android: exporting a trip whose name is about 60 emoji goes over the 255-byte file-name limit.
  - Both platforms: after the server's PDF-too-long fallback, the booking review never says that only page 1 was read.

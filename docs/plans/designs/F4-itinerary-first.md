# F4. Itinerary first (9 December 2026)

The owner asked for the app's UI and UX to "focus on the itinerary aspect", with as few taps as possible. F2
(`F2-fewer-taps-itineraries.md`) shortened starting a trip, getting to today, putting ideas on a day and editing plans and
stops. This note covers the two moments F2 left as they were: **using the trip on the day** (what's now, what's next,
how to get there) and **filling an empty day** while planning.

Both platforms change together: iOS first, then the Android port (CLAUDE.md, "Working across platforms"). Nothing here
touches the backend, the wire contract, the SwiftData/CloudKit or Room schemas, or any synced value: UI plus one pure
rule. Older app versions are unaffected.

Tap counts are read from the code on this branch (`5ae3b8fa`). A "tap" is a touch; opening the trip itself is not
counted, because F2 §2.2 already opens a trip under way on today's stop and today's day.

| Flow | Before | After |
|---|---|---|
| See what's on now and next, on a trip day | 1 (Open Day on today's header) | 0 |
| Directions to your next plan, from where you are | 3 (Open Day, Map, Open in Maps) | 1 (Directions) |
| Same, from the Day screen | 2 (Map, Open in Maps) | 1 |
| Put an idea on an empty day | 2 (the add bar, a suggestion) or 3 (long press, Move to Day…, the day) | 1 |

## 1. Now and next where the trip opens

Before, "Now · British Museum · until 12:00" and "Next · Lunch at Dishoom · 13:00" showed only on the Day screen
(`NowNextBanner`, M9a §2), one tap past the stop's agenda, which is where a trip under way opens.

After:
- **The stop's agenda shows the same card** at the top of today's day section (in the stop's zone), under the day's
  sticky header. That covers the selected day being today, and today's section in All. Other days and Ideas don't
  show it, and nor does a today with no live plan that has a time, since nothing on it can be now or next (no
  empty row there, §8).
- **The Day screen keeps it** where it was (above the plans, under "Know when to leave").
- **It is the same view with the same identifier,** `day-now-next`. The agenda and the Day screen are never on screen
  together, so the identifier stays unique.

## 2. Directions to what's next

Before, directions from where you are took the Day map: Open Day, Map (the next stop is selected), Open in Maps. The
travel gap row's menu gives directions only between two placed plans, from the earlier plan's place.

After, the card has a **Directions** button when the "Next" plan has a place:
- **It opens Apple Maps on iOS and Google Maps on Android,** from the current location, as the Day map's Open in Maps
  does on each platform (`DayMap.appleMaps(to:mode:)` on iOS, `DayMap.googleMaps(to, mode)` on Android).
- **The mode** is the leg's: the previous placed plan's mode to the next, else the default (Settings ▸ Lists). That is
  the pin's `modeIn`, the same mode the map uses.
- **Label and identifier:** "Directions" with `arrow.triangle.turn.up.right.diamond.fill`; read as "Directions to
  Lunch at Dishoom"; identifier `now-next-directions`. At least 44 points (48 dp) tall.
- **Layout:** the button sits beside the lines, or under them at accessibility text sizes. The lines stay one
  accessibility element; the button is a second one.
- **No button** when there is no "Next" line or its plan has no place. A plan under way gets none either: you are
  already there.

**The rule** (pure, the same name on both platforms): `TripNowNext.directions(result, pins)` returns the day's map pin
whose id is the "Next" plan's, or nil. Ids are compared without case: iOS `TimedPlan` ids are `uuidString`
(uppercase) and `DayMapPlan` ids are lowercase. The pins are `DayMap.pins(plans, defaultMode)`, so crossed-out and
unplaced plans are never targets. Test `directionsGoToWhereTheNextPlanIs` (iOS `TripViewModelTests`; Kotlin
`TripViewModelTest`, "directions go to where the next plan is"):
- The next plan's pin, with its mode, while a plan is under way.
- Nil when the next plan has no place.
- Nil when nothing is next.
- An uppercase plan id finds a lowercase pin.

**The UI tests' clock (iOS debug build only):** `-clearlist.uiTestNowNextClock <minute>` sets the card's clock to
that minute of today in London (the seeded trip's zone), as `-clearlist.uiTestLeavePrompt show` fixes the leave
card's. Android's screen tests already have a clock (`LocalTripNow`).

## 3. Ideas on an empty day

Before, an empty day said "Nothing planned". Its ideas showed above the add bar only once the bar had focus (F2 §3).

After, under "Nothing planned", **up to three ideas** sit as the same lightbulb chips. One tap plans the idea on that
day: it keeps its remembered time of day and re-flows (F2 §3.3's move). The chips:
- **Which ideas:** `IdeaSuggestions.pick(query: "")`, so the first three live ideas in the screen's Ideas order (votes
  first where votes show). Crossed-out ideas never show.
- **Where:**
  - in the agenda, only when a single day is selected. In All, every empty day would repeat the same three chips, so
    All keeps "Nothing planned".
  - on every empty page of the Day screen.
- **Who:** only people who can edit, and only when the stop has live ideas.
- **Identifiers:** the row is `day-ideas-<day>` and each chip `day-idea-<day>-<lowercase uuid>`. The day is in them
  because the Day screen draws its neighbouring pages too, and the add bar's own row keeps `idea-suggestions`.
- **Label and haptic:** the same as the add bar's chips ("Plan Thames walk on Thu 12 Jun") and the same success haptic.

## 4. Android

The same three changes:
- `NowNextBanner` stays in `TripDayScreen.kt`, now `internal` so the agenda reaches it. It gains a `modifier` (the
  Day screen passes its bottom padding, the agenda its side padding) and the day's `pins`. Directions opens Google Maps
  through the Day map's opener (`LocalDayMapOpener`, else `rememberDayMapOpener()`, now `internal`), so a test sees the
  link. Its button is one TalkBack node (`clearAndSetSemantics`, as the idea chips), 48 dp tall; at font scale 1.5 and
  up it goes under the lines (`DayMapLayout.isAccessible`, the Day map's own threshold).
- The agenda's row model gains `AgendaRow.NowNext(day)` after today's header and `AgendaRow.DayIdeas(day, ideas)`
  after an empty single day's "Nothing planned" (`agendaRows(…, offered)`, so the rule stays a pure function the
  agenda's row tests can call).
- `IdeaSuggestionRow` takes its tags (`tag`, `chipTag`) and its side `inset` as parameters, so the empty day's chips
  have their own tags and sit flush inside the Day screen's padded page.

Strings copied verbatim: `now_next_directions` "Directions" and `now_next_directions_to` "Directions to %1$s".

## 5. Tests

**Unit:** `directionsGoToWhereTheNextPlanIs` on both platforms (§2).

**iOS UI** (`ItineraryFirstUITests`, added to `ios/scripts/check.sh`):
- `testATripUnderWayShowsNowNextAndDirectionsOnItsStop`: the seeded trip today, the card's clock at 08:00. The trip
  opens on London; the card reads "Next · British Museum …"; Directions is there, labelled "Directions to British
  Museum", hittable and at least 44 points tall.
- `testAnEmptyDayOffersItsIdeasInOneTap`: the seeded trip before it starts; London's third day (no plans without the
  travel seed). Its chips offer Borough Market and Thames walk; tapping Thames walk puts it on the day, and the chips
  and "Nothing planned" go.

**Android screen tests** (Robolectric, in the new `ItineraryFirstScreenTest`; the same names as iOS):
- `testATripUnderWayShowsNowNextAndDirectionsOnItsStop`, which also taps Directions and checks the Google Maps link a
  recording opener got (`…destination=51.519400,-0.127000&travelmode=walking`).
- `testAnEmptyDayOffersItsIdeasInOneTap`, on the gallery's trip harness (its actions apply the same pure rules).

**Source pins** (`TripSourcesTest`): both strings against their Swift text, the `now-next-directions` identifier, and
a new case, "the itinerary-first pieces are iOS's", that pins the Swift snippets the port copies.

## 6. Review checklist (the team's sign-offs)

None is given here. The checklists:
- **QA:**
  - The unit test passes on both platforms.
  - Both UI tests pass on the gate's iPhones.
  - Android `check` passes once the captures that change are re-recorded: the ten `leave-prompt/<style>-<mode>.png`
    (`NowNextScreenshotTest`: today's Day screen at 05:21, whose next plan has a place, so the card now has
    Directions). No other capture shows today's card or an empty selected day (§8). iOS's captures are attachments,
    not compared.
- **Lean:**
  - One rule.
  - The Day map's links and opener are reused, not copied.
  - No new setting, stored field or dependency.
- **Compliance:**
  - No new data. Directions open the same Maps links as the Day map, with the same coordinates.
  - The current location stays with the Maps app, never with ClearList.
- **UX:**
  - Is the card at the top of today's section the right place? It moves the day's plans down by its height.
  - Should the chips on an empty day carry a caption ("From your ideas")? It is left out here to stay quiet.
  - 44-point and 48 dp targets.
  - TalkBack and VoiceOver order: the lines, then Directions.

## 7. As built (9 December 2026)

Written in a container with no Xcode, no Android SDK and no Maven Central:
- **Ran here:** the Kotlin rule and its test with the rest of `:core:features-logic`'s trip tests, compiled with the
  Kotlin compiler against a small `kotlin.test` shim (105 tests, 0 failures); the port map (1,851 iOS cases, 0 gaps);
  import order and the 140-column limit on the changed Kotlin files.
- **Not run:** the Swift build and every iOS test; Gradle `check` (the trip module's compile, Robolectric, ktlint,
  lint); screenshots. The Android UI code is listed under "Unverified Android code" in `android/STATUS.md`.
- **Owed before merging:** `bash ios/scripts/check.sh` (it now runs `ItineraryFirstUITests`), `./gradlew check`, and
  re-recording the captures §6 names (`./gradlew recordRoborazziDebug -Proborazzi.test.verify=false`), each checked
  with shotdiff.

## 8. Review fixes (9 December 2026)

An independent review of the uncompiled diff found no compile or ktlint problem and every source pin verbatim. It
found four things, all fixed or recorded:
1. **A test that would have failed:** `TripSourcesTest`'s identifier check looked for
   `accessibilityIdentifier("idea-suggestion-` in the Swift, which §3 had turned into a parameter
   (`var chipPrefix = "idea-suggestion-"`). The prefix is now pinned on its own, on both sides.
2. **Captures that would have failed `check`:** the ten `leave-prompt` captures, not the agenda's as §6 first said.
   §6 and STATUS name them; they need the SDK to re-record.
3. **A UI test that could flake:** after switching to day 2, the iOS test read the card's absence at once, while
   the day switch still fades (0.15 s). It now waits for the card to go, as `TripUITests` does.
4. **An empty row:** Android added today's card row even when it draws nothing, leaving the list's 8 dp gap under
   the header. Both platforms now add it only when today has a live plan with a time (§1); after the day's last plan
   ends the row stays until the agenda redraws.

## 9. First Android compile and run (11 December 2026)

The ten `leave-prompt` captures owed since §8 were re-recorded and checked by eye: Directions on today's card, the plan times as buttons. `NowNextSourcesTest` (the Settings toggle's footnote) follows iOS's "ClearList" spelling (see F5 §11).

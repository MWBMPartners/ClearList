# F2. Fewer taps in itineraries (4 December 2026)

The owner asked for every itinerary flow to take "as few clicks as possible", and chose all four flows below
(AskUserQuestion, 4 December): starting a trip, getting to today, putting ideas on a day, and editing plans and stops.

Both platforms change together: iOS first, then the Android port (CLAUDE.md, "Working across platforms"). Nothing
here touches the backend, the wire contract, the SwiftData/CloudKit or Room schemas, or any synced value: every
change is UI plus pure rules. Older app versions are unaffected.

Tap counts are read from the code on `main` (`d7d97707`). A "tap" is a touch the person makes; typing a name counts
as none.

| Flow | Before | After |
|---|---|---|
| Start a trip with a place and dates, ready to type the first plan | 15 | 8 |
| Open a multi-stop trip during it and see today | 2 | 1 (0 when opened from Home) |
| Put an idea on the day you're looking at | 4 (Ideas chip, long press, Move to Day…, the day) | 2 (the add bar, the suggestion) |
| Change a plan's time | 5 (card, scroll to Plan, Starts, wheel, close) | 2 (the time, outside the popover) |
| Add a stop with a place | 4 (Add Stop, Find on Map, a result, Add) | 3 (Add Stop, a result, Add) |
| Change a stop's dates | 7 (First Day, a day, close, Last Day, a day, close, Done) | 3 (first day, last day, Done) |

## 1. Starting a trip

Before: New list (1) → Type ▸ Trip (2) → Create List (1) → "Add Dates and Place" (1) → Find on Map (1) → search field
(1) → a result (1) → First Day (1) → a day (1) → close (1) → Last Day (1) → a day (1) → close (1) → Done (1) → the
add bar (1). After: New list (1) → Trip (2) → Where (1) → a result (1) → first day (1) → last day (1) → Create (1);
the add bar already has the keyboard.

### 1.1 New List

When the selected kind is Trip (`ListKind` id `trip`) and no template is chosen, two rows appear right under the name
row, in the sheet's field style:

| Row | Empty | Filled | Identifier | Tap |
|---|---|---|---|---|
| Where | `mappin.and.ellipse`, "Add a place" | the place's name, then an `xmark.circle.fill` button "Remove Place" (`new-trip-place-remove`) | `new-trip-place` | pushes Find a Place with the name typed so far as its query |
| When | `calendar`, "Add dates" | `TripText.dayRange(first:last:)` | `new-trip-dates` | shows or hides the range calendar (§4.3) under the row |

- Picking a place sets it, and if the name is still empty the name becomes the place's name. `canCreate` is unchanged
  (a name is needed), so a trip can be made from a place alone.
- Dates are local days. The calendar's "today" is the device's day; the days are stored by `saveDetails` at local
  noon in the place's zone (else the device's), as Trip Details does.
- The rows go away if another kind or a template is chosen; what they held is kept until the sheet closes, in case
  the person picks Trip again.

### 1.2 Create

`TripTreeEdits.newTrip`, then, when a place or dates were given, `TripPlanEdits.saveDetails(trip, name:, place:,
firstDay:, lastDay:, lists: [trip], in:)`: the same edit Trip Details makes, so zones, noon storage and bounds behave
identically.

The new trip is marked fresh (`TripStart.markFresh(id)`, in memory only). The first time its agenda appears it takes
the mark (`TripStart.takeFresh(id)`) and focuses the add bar, so the first plan is typed with no tap. The mark is
never persisted and is taken once.

## 2. Getting to today

### 2.1 Which stop is today's

`TripToday.stop(rootID:lists:now:)` (pure): among the trip's stops and sub-stops (not the root), those whose days
(`TripTree.days`, in the stop's own zone) contain today's date in that zone; of those, the deepest (a sub-stop beats
its stop); of equally deep ones, the first in the overview's order (each stop, then its sub-stops). Nil when the
trip has no stops or none is on today.

### 2.2 Opening the trip

When a trip with stops is opened, not read-only, with no day link waiting (`clearlist.openTripDay` empty), and
`TripToday.stop` names a stop, that stop is pushed once, after the same 600 ms settle `TripDayLinkOpener` uses (a push
during the push that brought the trip on screen is dropped). Its agenda then opens on today (F1 §1.3). Back returns
to the overview, which doesn't push again; opening the trip from Home again does.

### 2.3 The overview's "Today" row

During the trip the header's "Day 3 of 7" line becomes a row when `TripToday.stop` names a stop:

- "Day 3 of 7" (unchanged, semibold), then "Today in Rome" (secondary), then a chevron.
- A navigation link to that stop. Identifier `trip-today`; one accessibility element: label "Day 3 of 7, Today in
  Rome", hint "Opens today's stop".
- Without a stop for today it stays the plain line (`trip-progress`).

## 3. Ideas onto a day

### 3.1 Where

The stop agenda's add bar when it adds to a day (the selection is a day, or All with a day as the target), and the
Day screen's quick add. Never when the bar adds to Ideas.

### 3.2 What shows

While the bar's field has focus and the stop has live ideas, a row of up to 3 suggestion chips sits right above the
bar (`idea-suggestions`). `IdeaSuggestions.pick(query:ideas:limit:)` (pure):

- **The query** is the parser's name for the text (`PlanTextParser.parse(text)?.name`), so "10:30 colos" looks for
  "colos"; empty text is an empty query.
- **Empty query:** the first 3 ideas, in the Ideas order the screen uses (votes first where votes show).
- **Otherwise,** names are folded (canonical decomposition, combining marks dropped, then lowercased; so "cafe"
  finds "Café"). An idea whose folded name has a word starting with the folded query comes first; one whose name
  merely contains it comes next; others don't show. Each group keeps the Ideas order.
- **Crossed-out ideas never show.**

Each chip: `lightbulb` then the idea's name on one line (truncated). Label "Plan Colosseum on Tue 16 Jun"
(`TripText.shortDate`). Identifier `idea-suggestion-<lowercase uuid>`.

### 3.3 Tapping one

The idea moves to the bar's day (`TripPlanEdits.move(_:toDay:)`, which keeps its remembered time of day and
re-flows). If the typed text had a time ("10:30 colos"), the plan takes that time (§4.1's `setTime`). The text
clears, focus stays, and a success haptic plays.

## 4. Editing plans and stops

### 4.1 A plan's time

- **The time on a card is a button** for a plan on a day that has a start, when the person can edit
  (`plan-time-<uuid>`, label "Change time, 10:30"). Ideas and viewers keep plain text.
- **The card's menu gains "Set Time…"** (`clock`), right after Cross Out, for editable plans on a day, timed or not.
- **Both open the time popover:**
  - an hour-and-minute picker in the stop's zone, starting at the plan's time (else 09:00, as the Time toggle does);
  - "No Time" (`plan-time-none`), which clears the time.
  - The picked time is applied once, when the popover closes; not on every turn of the wheel.
- `TripPlanEdits.setTime(_:minute:in:zone:)` is the one rule, also used by Item Details' Time toggle and Starts:
  - on a timed plan, it keeps the plan's day and its end offset, then re-flows (`before` = the old span);
  - on an untimed plan, it starts the plan at that minute of its day (else the anchor day) and re-flows;
  - `nil` clears the start, end and duration, then normalises the day.

### 4.2 Add Stop opens on Find a Place

In the add mode, Stop Details pushes Find a Place as it appears. Picking a result fills the place (and the name, if
empty) and returns to the form with its dates already proposed; Add saves. Back from Find a Place leaves the form to
fill by hand. The edit modes open on the form, as before.

Find a Place focuses its search field when it opens with an empty query (every caller). With a query (an existing
place, or a typed name) it shows that query's results with the keyboard down, so the first result is one tap.

### 4.3 The range calendar

It replaces the two date pickers in Stop Details and Trip Details, and is the When row's calendar in New List.

**Layout:**
- A header with the month ("June 2026") between Previous Month (`range-previous-month`) and Next Month
  (`range-next-month`).
- Weekday initials, starting on the locale's first weekday.
- One button per day (`range-day-yyyy-mm-dd`).
- Days from first to last are filled with the accent colour; the first and last days are solid with white text.
- Under the grid: "Tap the last day" while only the first day is set, else `TripText.dayRange` and the day count
  ("4 days").

**Taps** (`DateRangePick.tap`, pure):
- With a whole range, or nothing, the tap starts a new range: first = the day, last unset.
- With only a first day:
  - a day before it becomes the new first day;
  - the same day or a later one becomes the last day.

**Saving:** an unset last day is the first day (one day).

**Opening:** the calendar opens on the month of the first day, else today's month.

**Weeks:** `CalendarMonth.weeks(year:month:firstWeekday:)` (pure) lays out a month as rows of 7 slots, with blank slots
before the 1st and after the last day.

**Accessibility:** each day is a button labelled with `TripText.longDate`, with the selected trait inside the range and
the value "First day" or "Last day" at the ends. VoiceOver can also step the months.

## 5. Android

Port §1–§4 under the run's parity rules: strings verbatim, citing the Swift file:line; testTags equal to the iOS
identifiers; tests named after the iOS tests. The pure rules (`TripToday`, `IdeaSuggestions`, `DateRangePick`,
`CalendarMonth`, `TripStart`) go in `:core:features-logic` beside `StopAgendaSelection`.

| Part | Where |
|---|---|
| New List rows | `feature/newlist` `NewListSheet.kt`, with the place and dates in `NewListViewModel`, which saves the trip's details through `TripRepository` |
| Opening on today | `TripScreen`: once loaded, routes still `[root]`, no `openTripDay`, then push `TripRoute.Node(today)` once (a saveable flag) |
| Today row | `TripOverviewScreen` header (`trip-progress`) |
| Idea suggestions | above `PlanAddBar` in `StopAgendaScreen` and `TripDayScreen` (`DayQuickAddBar`) |
| Time on a card | `PlanCard` time text, and Material 3 `TimePicker` in an `AlertDialog`, as `DayQuickAddBar` has |
| Add Stop on Find a Place | `StopDetailsSheet`: in add mode the place page shows first |
| Range calendar | a Compose grid in `StopDetailsSheet` and `NewListSheet`, over the same pure rules |

Find a Place (`PlaceSearchPage`) requests focus for its field when its query starts empty.

## 6. Tests

**Unit tests (both platforms, same names):**
- `TripTodayTests`:
  - none before or after the trip;
  - a stop on today;
  - a sub-stop beats its stop;
  - the first of two overlapping stops;
  - today read in the stop's zone;
  - a trip without stops.
- `IdeaSuggestionsTests`:
  - an empty query takes the first 3 in order;
  - word prefix before contains;
  - accents and case folded;
  - crossed out never shows;
  - the limit;
  - no match.
- `DateRangePickTests`:
  - first tap starts;
  - an earlier day moves the start;
  - the same day makes one day;
  - a tap after a whole range starts again;
  - an unset last day saves as the first.
- `CalendarMonthTests`:
  - leading blanks for Monday and Sunday starts;
  - a 28-day February that fills 4 rows exactly;
  - a 6-row month;
  - leap years.
- `TripStartTests`: a fresh mark is taken once.
- `TripPlanEditsSetTimeTests` (iOS, SwiftData in memory):
  - a timed plan keeps its day and end offset;
  - an untimed plan starts on its day;
  - nil clears all three and normalises.

**UI tests owed** (written and run on the Mac, where the simulators are):
- New List ▸ Trip ▸ Where ▸ a result ▸ two days ▸ Create lands on day 1 with the add bar focused.
- During a seeded trip, opening it shows today's stop.
- A suggestion chip moves an idea to the day.
- Tapping a time opens the popover, and "No Time" clears it.
- Add Stop opens on Find a Place.
- Two taps set a stop's range.

**Screenshots** change on purpose:
- Stop Details and Trip Details (the calendar);
- New List with Trip (the rows);
- the trip overview during a trip (the Today row);
- the agenda with a focused add bar (the chips).

Re-record only those, and check each with shotdiff.

## 7. Review checklist (the team's sign-offs)

- **QA:**
  - every rule above has a unit test on both platforms;
  - the UI tests in §6 are written and pass on the gate's iPhone 17 Pro and on the Pro Max;
  - Android `check` passes with only the deliberate screenshot changes.
- **Lean:**
  - one `setTime` rule (Item Details now uses it too);
  - one range calendar for three places;
  - no new settings, no new stored fields, no new dependencies.
- **Compliance:**
  - no new data collected, stored or sent;
  - the fresh-trip mark stays in memory;
  - place search is the existing on-device MapKit (iOS) and `places` function (Android);
  - nothing changes in the privacy policy or the store forms.
- **UX:**
  - every new control has a 44-point target, an accessibility label and an identifier;
  - Reduce Motion: no new animation beyond a cross-fade;
  - at accessibility text sizes the suggestion row and the calendar wrap or scroll rather than truncate dates.

## 8. As built (4 December 2026)

Built on `claude/gallant-faraday-dqickt`. Where the code differs from §1–§6 above, the code is right and this list says
why. The UI on both platforms is **unverified**: it was written in a Linux container with no Xcode, no Android SDK and
no Maven Central (429s), so no Swift file and no Android UI module has been compiled or run (§8.3).

### 8.1 Both platforms

- **The 92-day limit.** `DateRangePick.canTap(day)`: while the last day is awaited, a day `TripTime.dayLimit` (92) or
  more days after the first is disabled, because a stop reads at most that many days. Test
  `theLastDayStaysWithinTheDayLimit`.
- **A time on its own.** `IdeaSuggestions.typed(text)` returns the query *and* the typed time. "10:30" (on its way to
  "10:30 Colosseum") searches for nothing, so the first ideas show, and keeps 10:30 for the picked idea. The parser
  reads a lone time as a name, so `typed` reads the text again with a probe word after it. Test
  `aTimeAloneSearchesForNothingAndKeepsItsTime`.
- **The calendar's caption** is "Tap the first day" while nothing is picked (§4.3 gave only "Tap the last day").
- **The chip's label** uses `TripText.headerDate` ("Plan Colosseum on Tue 16 Jun"), the date style the day headers
  use, through `TripText.planIdeaOn`. §3.2 said `shortDate`. Test `theChipReadsAsAnAction`.
- **The time on a card** is drawn in the list's accent colour (crossed-out plans stay tertiary), so it reads as a
  control. **For UX:** on iOS its hit area is the text plus padding, about 30 points tall rather than 44, so that the
  card's row height doesn't change. On Android, Compose widens a touch target smaller than 48 dp around a pointer
  input without changing the layout; this is unverified. The card's menu ("Set Time…") stays the full-size way in.
- **Find a Place** focuses its field only when it opens with an empty query, on both platforms (§4.2, now built).
- **Extra tests** beyond §6:
  - `monthsStepAcrossYears`, `theCalendarsWords`, `weekdaysCountFromSunday` (CalendarMonth);
  - `theQueryIsTheParsersName` (IdeaSuggestions);
  - `aTimedPlanReflowsLaterPlans` (setTime).

### 8.2 Platform differences

| | iOS | Android |
|---|---|---|
| `TripToday.stop` | no fallback-zone parameter (`TripTree.zone(of:in:)` falls back to the device's zone) | `fallback: ZoneId = ZoneId.systemDefault()` (`TripTree.zone` needs it passed) |
| Add Stop opens on Find a Place | always (MapKit search is on the device) | only when `TripState.canFindPlace` is true (`PlaceSearch.isAvailable`: signed in and the `places` function's gate open, as "Find on Map" already needs); otherwise it opens on the form, as before |
| The time picker | a popover that applies the time once, as it closes | an `AlertDialog` with Material 3 `TimePicker` that applies it on OK; Cancel (untimed) or dismissing changes nothing; "No Time" (timed) clears it |
| Weekday initials | `Calendar.veryShortStandaloneWeekdaySymbols` | `CalendarMonth.weekdayInitials(firstWeekday, locale)` (`TextStyle.NARROW_STANDALONE`), with an Android-only JVM test `weekdayInitialsFollowTheFirstWeekday` (ART parity rule) |
| The range calendar | `ViewsRangeCalendar.swift` | `core/designsystem` `RangeCalendar.kt`, the same identifiers and strings |
| The Day screen's chips | the quick add on the Day screen | `DayQuickAddBar` in `TripDayScreen.kt` |
| New List's Where row | always on (MapKit) | off, dimmed, while place search is unavailable (`places.availability`, re-read as it changes) |
| Click-label hints | `.accessibilityHint("Opens today's stop")` etc. | the module's TalkBack style for `onClickLabel`, "open today's stop" ("Double-tap to open today's stop") |

### 8.3 What was and wasn't run

**Ran here:**
- every Kotlin pure rule, from a fresh compile with `-Xexplicit-api=strict` on Kotlin 2.4.10 (the compiler that Gradle
  9.8.2 bundles): `TripTodayTest`, `IdeaSuggestionsTest`, `DateRangePickTest`, `CalendarMonthTest` and
  `TripPlanEditsSetTimeTest`, 35 of 35 passing;
- `android/tools/test_port_map.py --check`: 1,840 iOS cases, 0 real gaps;
- a replay of every new source-pin assertion (strings, identifiers, Swift snippets) against the files: no failures;
- a check of the Swift diff against `ios/CLAUDE.md`'s rules.

**Not run** (owed on the owner's Mac):
- any Swift compile, the iOS unit and UI tests, and screenshots (`bash ios/scripts/check.sh`);
- `cd android && ./gradlew check`: Compose compile, Robolectric screen tests, `NewListViewModelTest`, ktlint,
  `:compat:lint`, Roborazzi.

**Screenshots that should change** (re-record only these, then check each with shotdiff):
- iOS: Stop Details and Trip Details (the calendar); New List with Trip; the overview during a trip; the agenda with a
  focused add bar; every plan card with a time (now accent-coloured); and `TripUITests.testCreatingATripFromNewList`'s
  "Empty trip" capture, which now has the keyboard up (§1.2).
- Android `feature/trip`: every capture showing a timed plan card (stop-agenda\*, trip-day\*, travel-day\*,
  travel-late\*, travel-menu\* and any others that diff only in the time's colour); Stop Details; the overview during
  a trip.
- Android `feature/newlist`: the Trip kind.
- Android `core/designsystem`: none. `RangeCalendar` has no capture in `ComponentScreenshotTest` yet; adding one (and
  recording its baseline) is owed.

## 9. Follow-ups (5 December 2026)

### 9.1 Move to Today

During a stop, a plan's menu (and an idea's) starts its move entries with **"Move to Today"** (`sun.max`) when today,
in the stop's zone, is one of the stop's days and the plan isn't already on it.
- **iOS:** 2 taps (long press, Move to Today) where the day submenu takes 3 (long press, Move to Day…, the day).
- **Android:** the day rows are already flat (2 taps), so here it's for parity and for finding today without reading
  dates.
- **The rule:** `TripToday.day(in:zone:now:)` (Kotlin `TripToday.day(days, zone, now)`): today's date in the zone if
  the days hold it, else nil. Test `todayIsADayOnlyWhenTheStopHasIt` on both platforms, including the zone case.
- **VoiceOver and TalkBack** already have one "Move to <date>" action per day, so no action is added.
- **Android string** `plan_move_to_today`, "Move to Today", pinned to the Swift in `TripSourcesTest`.

### 9.2 Considered and not done

- **Opening a sub-stop through its stop.** When today's stop is a sub-stop, the trip opens on the sub-stop and Back
  returns to the overview, not to its parent stop. To push both screens at once, the iOS opener needs the stack's
  path. Home's detail column is a `NavigationStack` with no path (`ViewsHomeView.swift` `openListColumn`), so this
  would mean changing Home's navigation. Pushing them one after another means two animations and a second 600 ms
  settle. The parent stays one tap away on the overview, so neither cost is worth it now.
- **A 44-point time button on iOS.** The card has 12 points above the time. Reaching 44 means covering about 14
  points of the plan's name, the card's main tap target, which would send taps on the name to the time picker.
  Left for UX (§8.1). "Set Time…" and the VoiceOver action are full-size ways in.
- **Undo after a suggestion chip.** `TripPlanEdits.Undo` restores only a range shrink: a stop's dates and the plans
  sent to Ideas. Undoing a move with a time would also need to restore the plans that `setTime` re-flowed. That is a
  new snapshot mechanism, too much to build without a compiler. The menu's "Move to Ideas" puts the idea back.

### 9.3 Review fixes (5 December 2026)

Two independent reviews read the uncompiled code against the existing definitions. Neither found a compile error. What
they found, and what changed:

**Both platforms:**
- **Today's stop is decided once, as the trip loads** (§2.2). Before, a trip opened with no stops decided nothing, so
  its first stop (Stop Details proposes today to today + 2 for a trip without dates) was pushed over the overview
  600 ms after Add. On iOS, a tap that left the overview during the 600 ms also postponed the push to the next return.
  Android test `testAStopAddedDuringTheTripIsNotOpened`.
- **New List focuses the name once.** Coming back from Find a Place no longer brings the keyboard up over the When
  row's calendar (iOS `appeared`; Android `nameFocused`, saved).
- **The time picker has a Done** (`plan-time-done`; Android's OK carries the identifier). Done applies the time shown,
  so an untimed plan takes the 09:00 it opens on in 2 taps (the time, Done). Tapping outside still applies a turned
  wheel on iOS.

**iOS:**
- **The fresh-trip focus is one-shot.** It no longer comes back on each return from a Day screen.
- **The time button is an overlay after the card's accessibility element.** Inside it, `plan-time-<uuid>` and "Change
  time, 10:30" were children the card ignores, so VoiceOver and UI tests couldn't reach them. The card keeps the text's
  place (hidden), so nothing moves.
- **The calendar's selection haptic follows taps only.** Loading a stop's dates is silent.
- **UI tests leave Find a Place through `leavePlaceSearch()`.** It ends the focused search (the bar's own Cancel, never
  the form's), then taps Back, instead of racing the 350 ms focus.

**Android:**
- **The time's taps are its own frame, grown into the card's top padding, the gap above the name and 20 dp to its
  end.** Compose's widening of small targets to 48 dp is off for it, because it reached over the plan's name (§9.2).
- **Three tests that would have failed:**
  - `NewListViewModelTest` named the grocery kind `"grocery"` (its id is `"groceries"`);
  - `NowNextScreenTest.openLondonDay` expected the overview during the trip (now `duringTrip`, as on iOS);
  - `PlanSourcesTest` pinned `minute: 540`, which the Swift now reads as `minute: on ? 540 : nil`.
- **Lint:** import order (NewListSheet, StopAgendaScreen, PlanCard), a one-line chained `if` in `RangeCalendar`
  (`when`, with no empty state description inside the range), and a line over 140 characters.

## 10. First Android compile and run (11 December 2026)

The Android screens were compiled and run for the first time (`./gradlew check`, JDK 25). What it found in F2's code:

- `TripScreenTest.testAStopAddedDuringTheTripIsNotOpened` expected no `stop-agenda` before the stops synced in. A trip with no stops is its own agenda (iOS shows `StopAgendaView` for a node without children), so the test now expects that one agenda; the rest of it (stops arriving are not pushed over the screen) is unchanged.
- The trip captures (`stop-agenda*`, `trip-day*`, `travel-*`, `trip-more-export`, `optimise-*`) were re-recorded: a plan's time is now the accent-coloured button (§4.1), checked by eye.

## First compile (Xcode, iOS simulator)

This branch's iOS code was written without Xcode. The first build failed in one place: `PlanCard.detailsButton` chained
`.modifier(PlanAccessibilityActions(... setTime: canSetTime ? beginTimeEdit : nil))` and `.overlay` after eight other
modifiers, and the compiler gave up ("failed to produce diagnostic"). The chain is now split (`detailsCard` holds the
button, `detailsButton` adds the time overlay) and the optional time action is an explicit closure (`setTimeAction`).
Nothing else in the app, tests or Watch targets needed a change to compile; the unit tests (1873) pass.

`leavePlaceSearch()` (the UI-test helper for Add Stop's Find a Place) also taps Close: iOS 27's active search shows Close
and keeps the bar's Back hidden until it is pressed.

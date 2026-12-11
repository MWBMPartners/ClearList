# F5. Set up a whole trip quickly (9 December 2026)

The owner asked that setting up a holiday be "extremely easy" with minimal taps: a trip made of legs (stops), with each
leg's dates, several hotels at different points, and what happens each day at each place at each time. The example:
South Africa, 1–15 March, a week in Johannesburg (two hotels) and a week in Cape Town (one hotel).

F2 (`F2-fewer-taps-itineraries.md`) shortened New List's trip rows, Add Stop and the range calendar. F4 put now and next
on the day. This note reviews the set-up end to end. Two read-only reviews of the iOS code (the reference) counted the
taps; their counts are re-checked against the code here. iOS first, then the Android port. Nothing here touches the
backend, the wire contract, the SwiftData/CloudKit or Room schemas, or any synced value: plans and stops are written
by the writers that already exist (`TripTreeEdits.addStop`, `TripPlanEdits.addImported`, `TripPlanEdits.addPlan`).

## 0. The review: where set-up was longer than it needs to be

A tap is a touch; typing is not counted, but what must be typed is listed. Today is 9 December, so March is three
"Next Month" taps away on every calendar (unchanged here; §10).

| Step (the example) | Taps before | What made it long |
|---|---|---|
| The trip with its dates, then Johannesburg 1–8 and Cape Town 8–15 as stops | 21 (trip 10, Johannesburg 6, Cape Town 5) | New List takes one place; each stop is a separate Add Stop; Add Stop proposes 3 days, so every stop needs both its days tapped again |
| Three hotels, check-in and check-out each | 19, and 6 lines typed with their times and "@ place" | no notion of a stay: each check-in and check-out is typed as a plan on its own day, after moving to that day |
| One day: four plans (9 March, Cape Town) | 11 | the add bar drops the keyboard after every plan (the list's add bar doesn't) |
| A plan typed in natural order ("Lunch 12:30 @ V&A Waterfront", "Dinner at 19:30", "Cableway 9-11:30") | +3 each afterwards | the parser reads a time only at the start, and "9-11:30" not at all; "11-1pm" became 23:00 for 14 hours (a bug) |
| A name with "holiday" or "trip" in it | (a packing list, not a trip) | "holiday" and "trip" are packing kinds' keywords; only "itinerary", "road trip", "city break", "interrail" and "tour" pick Trip. Left to the owner (§9) |

## 1. Several places in New List: one stop each

**Before:** New List's Where row takes one place for the whole trip. Each city is then added with More ▸ Add Stop (6
taps) or the overview's Add Stop (5), with its dates tapped again.

**After:**
- **Several places.** Once a place is picked, a row "Add another place" (`plus.circle`, `new-trip-place-add`) sits
  under it and opens Find a Place with an empty query. Each place has its own row (tap to change it) and remove button
  ("Remove Place"). The first keeps F2's identifiers (`new-trip-place`, `new-trip-place-remove`); the second and later
  are `new-trip-place-<n>` and `new-trip-place-remove-<n>`, counting from 2.
- **The days are shared out as you watch.** With two or more places and dates, each row shows its share under its name
  (`TripText.dayRange`, e.g. "Mon 1 – Mon 8 Mar"), and a note under the rows reads "Each place becomes a stop, with
  the days shared between them." (`new-trip-places-note`).
- **The calendar opens by itself** after the first place is picked while no dates are set (one tap fewer, any number
  of places).
- **Create** with one place (or none) is as before: the trip itself gets the place and days. With two or more, the trip
  gets the name and the whole range, no place, and one stop per place in order, through `TripTreeEdits.addStop` (as Add
  Stop), each with its share of the days, or none when no dates were picked.

**The rule** (pure, the same name on both platforms): `TripSplit.ranges(first, last, count)`. The stops follow each
other, each starting on the day the one before ends (a travel day both share, as the seeded trip and booking import
already do). With `d` days and `n` places each stop is `(d + n − 1) / n` days long, the earlier ones a day longer when
that doesn't divide; the last ends on the trip's last day. 1–15 March over two places is 1–8 and 8–15. Tests
`splitDaysShareTheTravelDays`, `splitDaysGiveTheSpareDayToTheEarlierStops`,
`splitDaysPutEveryPlaceOnADayWhenThereAreMorePlacesThanDays`.

## 2. Add Stop proposes the rest of the trip

**Before:** Add Stop proposed 3 days from where the last stop ends (or the trip's first day). A tap on any day started
a new range, so a week took 2 taps even when the first day was right.

**After:**
- **The proposal runs to the parent's last day** (when it has days on or after the proposed first day), else 3 days
  as before.
- **A proposal is a draft:** while it is untouched, a tap on a later day than its first sets the last day (1 tap); a
  tap on its first day or earlier starts a new range, as before. After any tap the calendar behaves as F2's.
- Editing a stop's dates is unchanged (a tap starts a new range), so moving a stop later never surprises.

Adding a third city after the first two: Add Stop, a result, Add (3 taps; 5 before). The first stop of a trip: More,
Add Stop, a result, its last day, Add (5; 6 before).

**The rule:** `DateRangePick` gains `proposed`; `tap` keeps the first day and takes a later one as the last while
`proposed`. Tests `aProposalTakesALaterDayAsItsLastDay`, `aProposalStartsAgainOnItsFirstDayOrEarlier`,
and the old rule's `aTapAfterAWholeRangeStartsAgain`, kept.

## 3. Add Stay: a hotel and its nights in one sheet

**Before:** no notion of a stay. Check-ins and check-outs were typed as plans, each on its own day: for the example's
three hotels, 19 taps and six lines like "15:00 Check in: Hotel A @ Hotel A".

**After:** **Add Stay…** (`bed.double`) in a stop's More menu (`trip-add-stay`, for a stop or a trip without stops
that has days, to people who can edit) and in the overview's stop card menu. It opens the stop sheet in a stay mode:
- **Find a Place first** (as Add Stop), then the name (the hotel's, editable) and the nights on the range calendar.
- **The nights are proposed:** from the stop's latest check-out day (where its last stay ends) or its first day, to
  its last day (§2's draft: one tap on a later day sets check-out). Johannesburg's first hotel: tap 4 March. The
  second: already 4–8. Cape Town's: already 8–15.
- **Add** (`stop-save`) writes two plans, exactly as booking import names a hotel: "Check in: {name}" at 15:00 on the
  first day and "Check out: {name}" at 11:00 on the last, with the picked place, through `TripPlanEdits.addImported`.
  The footer says "Adds a check-in on the first day and a check-out on the last." (`stay-note`).
- **Add is off** until there's a name and at least one night inside the stop's days ("Pick nights within this stop's
  days." shows when the range leaves them).
- The sheet's title is "Add Stay" (`stop-details-sheet`, as the stop sheet).

**The rule:** `TripStay` (pure): `checkInName`, `checkOutName` (booking import now uses them too), `checkInMinute`
900, `checkOutMinute` 660, `proposal(stopDays, plans)`, `canAdd(pick, stopDays)` and `drafts(name, place, first, last,
zone)`. Tests `aStayIsACheckInAndACheckOutAsImportNamesThem`, `aStayIsProposedFromTheLastCheckOut`,
`aStayNeedsANightInsideTheStop`.

Hotels in the example: Johannesburg's card menu, Add Stay, a result, 4 March, Add (5); its menu, Add Stay, a result,
Add (4); Cape Town's the same (4): **13 taps, three hotel names typed** (19 and six timed lines before).

## 4. Each day: the keyboard stays, and times can come last

**The add bar keeps the keyboard** after a plan is added, as the list's add bar does (F3), on the stop's agenda and on
the Day screen. Only a successful add keeps it: Return on an empty bar still closes the keyboard. Four plans in a day:
8 taps (11 before).

**The parser reads a time at the end too** (`TripVectors.json`, both platforms):
- "Dinner 19:30", "Dinner at 7pm", "Table Mountain 9:00-11:30": when the text doesn't start with a time, a time or
  range at its end (after a space, optionally after "at") is the plan's time.
- With a place: "Lunch 12:30 @ V&A Waterfront" (the time ends the name) and "Lunch @ V&A Waterfront at 12:30" (the
  time ends the text) both give Lunch at 12:30 at the V&A Waterfront.
- A time at the end must be written as a time: with ":" minutes, "h" and minutes, "Uhr", or am/pm. "Taxi 12.50"
  (money), "Hike 2h" (a length), "Gate 12" and "Apollo 13" stay names.
- A time at the start still wins: "10:30 Lunch 13:00" is Lunch at 10:30.

**Ranges are read more kindly:**
- A bare hour next to a side with minutes is a 24-hour time: "9-11:30" is 09:00–11:30. If that would run past
  midnight ("11:30-1") the range isn't read, as before.
- An am/pm taken from the other side flips when it would make the range run backwards: "11-1pm" is 11:00–13:00 (it was
  23:00 for 14 hours), "11pm-1" is 23:00–01:00.

## 5. Android

The same four changes, the same rules (Kotlin, same names), strings and tags:
- `feature/newlist`: `NewListTrip.places` (a list), the rows and note in `NewListSheet.kt`; `NewListViewModel` gets
  `TripRepository` and adds the stops through `TripRepository.addStop`.
- `feature/trip`: `StopDetailsSheet.kt` gets the stay mode and the proposal; the More menu and the overview's stop
  card menu get Add Stay…; the add bars keep focus after an add.
- `core/features-logic`: `PlanTextParser.kt`, `DateRange.kt` (`TripSplit`, `DateRangePick.proposed`),
  `BookingImport.kt` (`TripStay`); `TripVectors.kt` copies the JSON line for line.

Strings, verbatim: "Add another place", "Each place becomes a stop, with the days shared between them.", "Add
Stay…", "Add Stay", "Adds a check-in on the first day and a check-out on the last.", "Pick nights within this stop's
days.".

## 6. Tests

- **Unit, both platforms, same names:** §1–§3's tests; the new parser vectors.
- **iOS UI** (`TripSetupUITests`, in `ios/scripts/check.sh`), with the canned place search (`-clearlist.uiTestSeedPlaces
  YES`: "Sagrada Família" and "Sagrada Família Metro"):
  - `testSeveralPlacesMakeAStopEach`: New List, Trip, two places, the calendar open by itself, two days, Create: the
    overview has two stop cards whose days meet on the shared day.
  - `testAddStayWritesACheckInAndACheckOut`: the seeded trip's London stop, More ▸ Add Stay…, a result, Add: London's
    first day has "Check in: Sagrada Família" and its last day "Check out: Sagrada Família".
  - `testTheAddBarKeepsTheKeyboardForTheNextPlan`: two plans typed one after the other with no tap between.
- **Android screen tests** (Robolectric), the same names: Add Stay and the add bar in `TripSetupScreenTest`; several
  places in `NewListViewModelTest.testSeveralPlacesMakeAStopEach` (the stops written) and `NewListSheetTest` (the rows).
- **Source pins:** the strings and identifiers against the Swift.

## 7. As built (9 December 2026)

**iOS** (the reference):
- `ViewsNewListSheet.swift`: `tripPlaces` (a list) and `tripPlaceIndex` (the row being changed) replace the one place;
  `tripRows` draws a row per place, "Add another place" and the note; `createList` writes the trip and then one stop per
  place through `TripTreeEdits.addStop`, passing the stops already made so each lands after the last.
- `ViewsStopDetailsSheet.swift`: the `stay(stop:)` mode, its title, its section (the range calendar and the footer),
  `canSave` and `saveStay`, which writes `TripStay.drafts` through `TripPlanEdits.addImported`, as the import's review
  does; Add Stop's proposal.
- `ViewsTripRootView.swift`: `TripSheet.addStay`, `TripSheet.offersStay` and the More menu item;
  `ViewsTripOverviewView.swift`: the stop card's menu item.
- `ViewsStopAgendaView.swift`, `ViewsTripDayView.swift`: the add bars' submit says whether a plan was added, and only
  then does the field keep focus.
- `ClearlistUITests/TripSetupUITests.swift` (in `ios/scripts/check.sh`): §6's three tests.

**Where it differs from §1–§4:**
- The note "Each place becomes a stop, …" shows as soon as there are two places, dates or not; the shares under each
  name show once there are dates.
- At most 49 places (`TripLayout.maxLists − 1`): a trip and its stops share the 50-list limit. "Add another place" goes
  at the limit.
- Add Stay is offered for a node without stops of its own that has a night (two days or more); a one-day stop has no
  night to stay.
- Hints: "Adds a stop to the trip" ("Add another place") and "Changes the place" (each place row); TalkBack reads
  "Double-tap to add a stop to the trip".
- A stay's plans are in the stop's zone (the zone its agenda reads), whatever zone the hotel's result names, so 15:00
  is 15:00 on the stop's days.
- "Pick nights within this stop's days." has its own identifier, `stay-outside`.
- Android: where Find a Place isn't offered (no places client), Add Stay opens on the form and the hotel's name is
  typed. Android's add bar already kept focus after Done (its own Done handler replaced the default, which hides the
  keyboard); an empty Done now lets go of the field, and so of the keyboard and the idea chips shown while it has
  focus, as iOS's Return ends editing.

**Review fixes** (an independent review of the uncompiled diff; it found no compile error, ktlint problem or wrong
signature):
- `testSeveralPlacesMakeAStopEach` (iOS) would have failed: Find a Place opens on the trip's typed name for its first
  place, so "Sagr" was typed after it and found nothing. The test clears the field first.
- The iOS keyboard test read `app.keyboards`, which is empty when the simulator uses a hardware keyboard; it reads the
  field's focus now.
- Android's empty Done hid the keyboard but kept the field focused, so the idea chips stayed above a bar with no
  keyboard (iOS's Return ends editing and they go). It clears focus now, and `TripSetupScreenTest` checks it (the old
  test couldn't tell the two apart).
- New List saves straight after writing the stops, as Add Stop does, rather than leaving them to the autosave.

**Verified here** (no Xcode and no Android SDK in this environment):
- The pure rules on the JVM: `TripSplitTest`, `DateRangePickTest`, `TripStayTest`, `PlanTextParserTest` (the 20 new
  vector rows), `BookingImportTest`, `TripTimeTest`, `CalendarMonthTest`, `DatesPortTest`, `TripPlanEditsTest`; the
  port map (1,859 cases, no gaps).
- The source pins (`TripSourcesTest`, `NewListSourcesTest`) were checked against the sources by script, and
  `StringResourcesTest`'s citation check, ported to a script, finds nothing new (it finds 15 strings on `main` too, where iOS
  now writes "ClearList" and Android "Clearlist"; not changed here). It found that F2's and F4's string
  comments named their Swift file without a line, and that new comments had taken over strings below them; both fixed
  here, with the reworded hints added to its table.
- **Not yet compiled or run:** the Swift views and `TripSetupUITests`, and the Android Compose code with its Robolectric
  tests (`TripSetupScreenTest`, `NewListSheetTest`, `NewListViewModelTest`). `android/STATUS.md` lists them under
  "Unverified Android code".

## 8. Review checklist (the team's sign-offs)

None is given here.
- **QA:** the unit tests pass on both platforms; the three UI tests on the gate's iPhones; Android `check`.
- **Lean:** no new model, setting or dependency; stays are the import's own plans, written by its own writer; stops by
  Add Stop's writer.
- **Compliance:** no new data. Place search is the existing one on each platform.
- **UX:** is "Add another place" clear enough that each place becomes a stop? Are 15:00 and 11:00 the right default
  check-in and check-out times (they are visible on the plans and two taps to change)? 44-point / 48 dp targets;
  VoiceOver and TalkBack read each place row with its days.

## 9. Left to the owner

**"South Africa holiday" makes a packing list.** "holiday", "vacation", "trip" and "travel" pick the Holiday and
Travel packing kinds, so the Where and When rows don't show until Trip is picked in the kind strip. Making those words
pick Trip would serve itinerary planners and surprise people who use them for packing lists. Not changed here.

## 10. Not done here (ideas)

- A month jump on the range calendar (three "Next Month" taps for a trip three months away).
- Copy a plan to other days ("breakfast every day": 24 taps today).
- An end time in the card's time popover; a "Change Place…" item on the card menu; retrying a place that wasn't found.
- Remembering the agenda's day per stop.
- A travel row between stops ("Johannesburg → Cape Town · 8 Mar") that writes the flight's departure and arrival.
- Booking import proposing city stops for a trip that has dates and no stops.

## 11. First Android compile and run (11 December 2026)

- iOS now writes "ClearList" where its sentences said "Clearlist" (75fe676e). The 15 strings that quote iOS (`widget_empty`, `settings_delete_title`, `settings_routes_empty`, `ai_meal_description`, `ai_meal_tag`, `ai_trip_description`, `settings_leave_reminders_off`, `stores_problem_denied`, `someone_else_message`, `schedule_note`, `emoji_message`, `share_target_title`, `share_no_lists`, `share_account_changed`) and `AiPermissionException`'s two refusals took the spelling, with the tests that pin the Android text and the captures that show it. Strings Android words itself keep "Clearlist".
- ktlint: `NewListSheet`'s divider and the chains in the New List and trip tests were wrapped.

## First UI run: the keyboard over Create List

`testSeveralPlacesMakeAStopEach` failed: back from Find a Place, the name field took the keyboard again and Find a Place's
search bar hung over Create List, so its tap never reached `createList`. New List now drops the name field's focus 400 ms
after Find a Place closes (and when a place is picked), so Create List is clear.

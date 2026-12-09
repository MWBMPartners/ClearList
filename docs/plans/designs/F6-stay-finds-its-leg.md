# F6. A stay finds its leg (9 December 2026)

The owner asked: when a trip's places and dates are in, and a hotel is added, can the app look at the hotel's location,
see which leg of the journey (or the trip's own place) it is in, and suggest the stay's dates from that leg?

F5 (`F5-trip-setup.md` §3) added **Add Stay…**: a stop's More menu or its card's menu opens a sheet that finds the hotel
and proposes the nights from *that* stop's days. The stop is the one the sheet was opened from, whatever the hotel is.
This note makes the hotel choose the stop. iOS first, then the Android port. Nothing here touches the backend, the wire
contract, a schema or a synced value: the plans are F5's two, written by the same writer.

## 0. Where it falls short today

| Case (the South Africa example: Johannesburg 1–8, Cape Town 8–15) | Today |
|---|---|
| A Cape Town hotel added from Johannesburg's screen | Johannesburg's nights are proposed and Add is on, so the Cape Town hotel is written on 1–8 March in Johannesburg. Putting it right: delete two plans, open Cape Town, add it again (about 12 taps) |
| Add Stay from the trip's own More menu, once the trip has stops | Not offered (only a node without stops offers it), so you first find the right stop's card |
| A city visited twice (Johannesburg 1–4 and 12–15) | Each visit's card works; which one to open is yours to work out |
| The wrong "Hilton" picked (another city's) | Nothing says so |

## 1. The rule: `TripStay.leg(for:among:current:)`

Pure, the same name and answers on both platforms.

- **The legs** are the trip's nodes a stay can go in: no stops of their own and at least two days (a night), as F5's
  `offersStay`. In the trip's order (first day, then tree order). Each has a point: its place's coordinates, else its
  parent's (as booking import reads a stop's place, `BookingPlans.Tree.coordinate`).
- **By distance:** the legs within **100 km** of the hotel (a city and its day trips: Stellenbosch is 45 km from Cape
  Town, Franschhoek 75 km). The nearest wins. Legs within **5 km** of the nearest's distance count as the same place
  (Johannesburg at the start and the end of a trip): of those, the one the sheet is on, else the first with nights left
  (its proposal has a last day), else the first.
- **By name, for legs without a place:** a leg whose name appears as whole words in the hotel's name or address, folded
  (case and accents ignored, `IdeaSuggestions.fold`; at least 3 letters): "Cape Town" in "Beach Rd, Mouille Point, Cape
  Town, 8005". A leg *with* a place never matches by name, so "Paris Hotel, Las Vegas" doesn't go to Paris.
- **No match:** the leg the sheet is on, else the first with nights left, else the first. The answer says it wasn't
  matched, and **far** when every leg has a point (so "not near any" is known, not guessed).
- Result: `TripStay.Match(leg, byPlace, far)`, over `TripStay.Leg(id, name, point, days, plans)`; nil with no legs.

Tests, both platforms: `aStayGoesToTheLegNearestTheHotel`, `aStayInATownVisitedTwiceGoesToTheVisitWithNightsLeft`,
`aStayMatchesALegWithoutAPlaceByName`, `aStayFarFromEveryLegStaysWhereItIsAndSaysSo`.

## 2. The sheet

- **Add Stay… is offered** wherever a leg can be reached: a leg itself (as F5), and now also a node with stops (the
  trip's More menu on the overview, a stop with sub-stops), when one of its legs has a night.
- **It opens on a leg:** the node itself when it's a leg; else the first of its legs with nights left.
- **Picking the hotel picks the leg.** When the match is another leg, the sheet moves to it, and the nights are proposed
  again from that leg (F5's proposal: from its last check-out, else its first day, to its last day), unless they have
  already been tapped.
- **A "Stop" row** (`stay-stop`; "Cape Town · Sun 8 – Mon 15 Mar") shows the leg, as a menu of the trip's legs, when the
  trip has two or more. Choosing one proposes its nights again. When the leg came from the hotel, the footer says
  "Chosen from where the hotel is." (`stay-stop-matched`).
- **Far:** "This hotel isn't near any of the trip's stops." (`stay-far`, in the footer, not red: a stopover hotel is
  fine). Add stays on.

## 3. Taps

| Case | Before | After |
|---|---|---|
| A hotel added from the leg's own card | 4 (menu, Add Stay…, a result, Add) | 4, the same |
| A hotel added from anywhere else in the trip (another stop, the overview's More menu) | wrong stop, about 12 to put right; or not offered | **4**, in the right leg with its nights |
| A second visit to the same city | 4, from the right card | 4 from anywhere; the visit with nights left |
| The wrong city's hotel | unnoticed | a note under the nights |

## 4. Android

The same rule in `:core:features-logic` (`TripStay.leg`, `TripStay.Leg`, `TripStay.Match`, in `BookingImport.kt`), its
four tests ported under the same names, and the sheet in `StopDetailsSheet.kt`. Strings verbatim: "Stop", "Chosen from
where the hotel is.", "This hotel isn't near any of the trip's stops.".

## 5. Tests

- **Unit:** §1's four, both platforms.
- **iOS UI** (`TripSetupUITests`): `testAStayFindsItsLegFromTheHotel`: the seeded trip (London, Paris) from the trip's
  own More menu, so it also checks Add Stay on a node with stops; the sheet opens on London (the first leg with nights
  left); the canned place search gets a Paris hotel ("Hôtel Plaza Athénée"); the sheet moves to Paris with Paris's
  nights, the Stop row shows Paris and the footer says why; Add puts the check-in on Paris's first day and the check-out
  on its last. `testAddStayWritesACheckInAndACheckOut` (F5) now also checks that its Barcelona hotel is far from both
  stops (`stay-far`) and stays in London.
- **Android** (`TripSetupScreenTest`): the same test, the harness's place search canned as iOS's.
- **Source pins:** the strings and identifiers against the Swift.

## 6. Review checklist (the team's sign-offs)

None is given here.
- **QA:** the unit tests on both platforms; the UI tests on the gate's iPhones; Android `check`.
- **Lean:** no new model, setting or dependency; the distance is booking import's; the words' folding is the ideas'.
- **Compliance:** no new data; the hotel's coordinates are the picked place's, compared on the phone.
- **UX:** is 100 km right for "the same leg"? Should a far hotel stop Add, or only say so (as here)?

## 7. As built

- **The rule**, both platforms, in `TripStay` (iOS `UtilitiesBookingImport.swift`, Android `BookingImport.kt`):
  `nearMeters` 100 km, `sameTownMeters` 5 km, `leg(for:among:current:)` and `containsWords` (whole words over Unicode
  scalars, a word scalar being `IdeaSuggestions.isWordScalar`'s, now shared on both platforms). The four tests pass on
  the JVM with the three F5 ones (`TripStayTest`, 7 of 7); port map 1,863 iOS cases, 0 gaps.
- **iOS:** `TripSheet.isStayLeg`, `offersStay` (a leg, or a node with one below), `stayLegs(under:in:)` and
  `stayLeg(_:in:)` (`ViewsTripRootView.swift`); `StopDetailsSheet` keeps the leg (`stayLegID`), opens on
  `TripStay.leg(for: nil, …)` over the node's own legs, moves with the hotel (`followHotel`), and shows the Stop picker
  (`stay-stop`, menu style) and the footers (`stay-far`, `stay-stop-matched`). The zone, the nights, Add's checks and
  the save are the chosen leg's. The canned search gains "Hôtel Plaza Athénée" (`UtilitiesUITestSeeds.swift`).
- **Android:** `TripState.isStayLeg`, `offersStay`, `stayLegs`, `stayLeg`, `stayNights` (`StopDetailsSheet.kt`); the
  sheet's `stayLegId`, `StayFooter` and `StayStopRow` (iOS's menu picker: the leg in the accent with ⌃⌄, a menu with the
  chosen one ticked); `StopForm.stayLeg` carries the leg to `TripActions.addStay`, so the view model is unchanged.
- **Also fixed:** a line of F5's booking import on Android was over ktlint's 140 characters.
- **Not verified here:** no Xcode and no Android SDK in this container, so the Swift and the Compose code are
  uncompiled and their UI tests unrun.
- **Review fixes** (an independent review of the uncompiled diff found no compile, logic or ktlint problem):
  - The trip's own More menu now offers Add Stay…, so Android's captures of that menu (`trip-more-export/*`,
    `trip-menu-bills`) and iOS's references of it change. They are owed a re-record (android/STATUS.md).
  - The iOS UI tests scroll the half-height sheet to its footer before reading it.
  - Android's Stop row has no TalkBack click label, which would have read "Double-tap to Stop".
  - Kept on purpose: "Chosen from where the hotel is." also shows when the hotel agrees with the leg the sheet opened
    on. It confirms the stop.

## 8. Not done here (ideas)

- Bias Find a Place toward the trip's legs (results near Johannesburg and Cape Town first).
- After Add, offer the next stay straight away ("Add another stay"), its nights already from the last check-out.
- When the hotel is far from every leg and the trip has days without a stop, offer to add a stop there.

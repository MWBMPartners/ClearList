# F6. A stay finds its leg (9 December 2026)

The owner asked: when a trip's places and dates are in, and a hotel is added, can the app look at the hotel's location,
see which leg of the journey (or the trip's own place) it is in, and suggest the stay's dates from that leg?

F5 (`F5-trip-setup.md` §3) added **Add Stay…**: a stop's More menu or its card's menu opens a sheet that finds the hotel
and proposes the nights from *that* stop's days. The stop is the one the sheet was opened from, whatever the hotel is.
This note makes the hotel *suggest* the stop; the user confirms it with a tap (§9: the app suggests, it never decides).
iOS first, then the Android port. Nothing here touches the backend, the wire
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
- **It opens on a leg:** the node itself when it's a leg (the user chose it by opening Add Stay there); else the first
  of its legs with nights left, as a **suggestion** (§9).
- **Picking the hotel suggests the leg.** When the match is another leg, the sheet shows it greyed, as a suggestion,
  and proposes its nights (F5's proposal: from its last check-out, else its first day, to its last day), unless they
  have already been tapped. Nothing is decided until the user taps it.
- **A "Stop" row** (`stay-stop`; "Cape Town · Sun 8 – Mon 15 Mar") shows the leg. A chosen leg is a menu of the trip's
  legs, when the trip has two or more; choosing one proposes its nights again. A suggested leg is greyed with an empty
  check (◯✓): a tap confirms it, touch and hold lists the trip's legs to pick another, and **Add waits** until one
  of the two. The footer says "Suggested from where the hotel is. Tap to confirm, or touch and hold to pick another."
  (the hotel's) or "Tap the suggested stop to confirm, or touch and hold to pick another." (the opening one), as
  `stay-stop-suggested`.
- **Far:** "This hotel isn't near any of the trip's stops." (`stay-far`, in the footer, not red: a stopover hotel is
  fine). The note doesn't hold Add back; only a suggested leg does (§9). A far hotel suggests nothing: the leg goes back
  to the user's choice.

## 3. Taps

| Case | Before | After (§9: suggested, a tap confirms) |
|---|---|---|
| A hotel added from the leg's own card | 4 (menu, Add Stay…, a result, Add) | 4, the same: the leg was chosen by opening it, and the hotel agrees |
| A hotel added from anywhere else in the trip (another stop, the overview's More menu) | wrong stop, about 12 to put right; or not offered | **5** (menu, Add Stay…, a result, tap the suggestion, Add), in the right leg with its nights |
| The suggestion is wrong (the user wants another leg) | about 12 | 6 (… touch and hold, pick the leg, Add) |
| A second visit to the same city | 4, from the right card | 5 from anywhere; the visit with nights left |
| The wrong city's hotel | unnoticed | a note under the nights |

The first version of this note (§7) moved the stay by itself, so the second row was 4. §9 trades that tap for the
user's say: one tap where the app has guessed, none where the user already chose.

## 4. Android

The same rule in `:core:features-logic` (`TripStay.leg`, `TripStay.Leg`, `TripStay.Match`, `TripStay.Pick`, in
`BookingImport.kt`), its tests ported under the same names, and the sheet in `StopDetailsSheet.kt`. Strings verbatim:
"Stop", the two suggestion footers, "This hotel isn't near any of the trip's stops.", and the hint "Confirms the
suggested stop" worded for TalkBack's "Double-tap to" ("confirm the suggested stop").

## 5. Tests

- **Unit:** §1's four and §9's `aStayLegIsASuggestionUntilTheUserConfirmsIt`, both platforms.
- **iOS UI** (`TripSetupUITests`): `testAHotelSuggestsItsStopAndATapConfirmsIt`: the seeded trip (London, Paris) from
  the trip's own More menu, so it also checks Add Stay on a node with stops; the sheet suggests London (the first leg
  with nights left); the canned place search gets a Paris hotel ("Hôtel Plaza Athénée"); the sheet suggests Paris with
  Paris's nights, the footer says how to confirm, and Add is off; a tap on the Stop row confirms Paris, Add comes on,
  and Add puts the check-in on Paris's first day and the check-out on its last. `testHoldingTheSuggestedStopPicksAnother`:
  the same hotel, touch and hold, London; the stay goes in London. `testAddStayWritesACheckInAndACheckOut` (F5) also
  checks that its Barcelona hotel is far from both stops (`stay-far`), stays in London and needs no confirming.
- **Android** (`TripSetupScreenTest`): the same two tests, the harness's place search canned as iOS's.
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
    on. It confirms the stop. (Superseded by §9: the note is gone.)

## 8. Not done here (ideas)

- Bias Find a Place toward the trip's legs (results near Johannesburg and Cape Town first).
- After Add, offer the next stay straight away ("Add another stay"), its nights already from the last check-out.
- When the hotel is far from every leg and the trip has days without a stop, offer to add a stop there.

## 9. Suggest, don't decide (10 December 2026)

> Later the same day, F7 §2 (`F7-suggest-dont-decide.md`) replaced the footer below: it now says *why* the stop is
> suggested, and a Pick Another Stop… row sits under the suggestion.

The owner, on the first version: the hotel's leg "should be a suggestion not a decision made by the app … prefill the
location … in grey so the user can have a simple UI to confirm … a subtle gesture like tapping the greyed suggestion …
the app should never make definitive decisions, it should make suggestive prefills".

- **The rule, `TripStay.Pick(leg, chosen, byHotel)`**, pure, both platforms: `leg` is the leg shown, `chosen` the one
  the user chose, `byHotel` whether the shown one is the hotel's. `isSuggestion` is a leg shown that the user hasn't
  chosen. `opening(from:legs:)`: a node that is a leg (or has one leg) has chosen it; otherwise the first leg with nights
  left is suggested. `hotel(_ match:)`: a match by place becomes the suggestion (a far or unmatched hotel leaves the leg
  as it was). `confirmed()`: the suggestion tapped. `choosing(_:)`: a leg picked from the menu. Test
  `aStayLegIsASuggestionUntilTheUserConfirmsIt` on both platforms.
- **What it looks like:** the Stop row's value in the secondary grey with an empty check (◯✓, `checkmark.circle`)
  instead of the accent and ⌃⌄. The nights under it are F5's proposal, already drawn as a draft. The footer says how to
  confirm. Add is off until the user confirms or picks.
- **The gesture:** iOS `Menu(content:label:primaryAction:)`, the system's own "tap does the obvious thing, touch and hold
  shows the choices" control: a tap confirms, touch and hold lists the legs. Android: `combinedClickable` with the same
  split and the same `ContextMenu` of legs. VoiceOver: label "Stop", value the leg, hint "Confirms the suggested stop",
  and each leg as an accessibility action; TalkBack: "Double-tap to confirm the suggested stop" and each leg as a custom
  action.
- **Unchanged:** a leg the user opened Add Stay on is theirs; a hotel that agrees with it shows no suggestion and Add is
  on, so the common case (adding the hotel from its own stop) is still 4 taps. A hotel that disagrees suggests the other
  leg and waits.
- **Not verified here:** as §7, no Xcode and no Android SDK; the rule's test passes on the JVM (`TripStayTest` 8 of 8
  with `BookingImportTest`, `TripSplitTest` and `IdeaSuggestionsTest`, 47 pass), the Swift and Compose are uncompiled.
- **Review fixes** (an independent review of the uncompiled diff found no compile or API problem):
  - A hotel's suggestion no longer outlives it. Picking a far hotel after one that suggested another leg, or Remove
    Place, sends the leg back to the user's choice (`Pick.hotel` with no match by place: `chosen ?? leg`; the sheets
    call it with no place on Remove Place). Two more assertions in `aStayLegIsASuggestionUntilTheUserConfirmsIt`.
  - Picking a leg from the menu keeps nights the user tapped when they fit that leg; untouched or outside, they are
    proposed again. (Turning down a suggestion is the path the row invites, so it mustn't eat the user's dates.)
  - Not by grey alone: VoiceOver's value and TalkBack's state say "Suggested" (`stay_suggested_state`).
  - The iOS UI test scrolls to the footer before checking the suggestion note is gone.
  - Kept: Android's touch and hold has no TalkBack long-click label; the legs are offered as custom actions instead.

## 10. First Android compile and run (11 December 2026)

The trip menu's capture (`trip-menu-bills`, with Add Stay…) owed since §7 was re-recorded and checked by eye.

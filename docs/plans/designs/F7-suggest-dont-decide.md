# F7. Suggest, don't decide (10 December 2026)

The owner, on F6: "the app should never make definitive decisions, it should make suggestive prefills". F6 §9 made the
stay's stop a greyed suggestion that a tap confirms. The owner then asked for the next place the app decided on its own
(a new trip's days per place) to become "the grey tap to adjust", and for all five improvement ideas from that review.
iOS first, then the Android port. Nothing here touches the backend, the wire contract, a schema or a synced value: the
places search sends the `near` hint `places` already takes (`android/docs/API_CONTRACT.md` §3.15).

## 0. The rule

**If it saves data, suggest it. If it only changes what you see, and Back undoes it, it can happen by itself.**

A suggestion is shown as one, not by grey alone (a dashed or greyed control, and "Suggested" for screen readers). It is
the starting value, so a tap accepts it, and changing it takes no more taps than it would without the suggestion. Where
the user has already set something, a suggestion never replaces it.

The places the app chose for the user, and what each became:

| Where | Before | Verdict |
|---|---|---|
| A new trip with several places (New List) | The trip's days split evenly per place, saved on Create, with nothing on screen saying so | **§1**: each place's share shows as a grey chip; a tap sets its own days |
| Add Stay's stop | The hotel's leg chosen (F6), then greyed (F6 §9) | **§2**: says why, another stop in plain sight, a light tap on confirm |
| "Dinner 19:30" in the add bar | The time read as the plan's time | Kept: the user typed it, and the plan shows its time at once, editable and undoable |
| "2 milk" | Read as milk ×2 | Kept: the same; the row shows ×2 at once |
| A trip opens on today's stop | Opens the stop | Kept: it only changes what you see, and Back undoes it |
| Booking import's stop per booking | Chosen per row | Kept: the review screen shows every row's stop before Add, and each can be changed there. F8 §2 points out a hotel near another stop than its dates, one tap from moving |

## 1. A new trip's days per place

New List with two places or more makes a stop for each and shares the trip's days between them (F5 §1). The shares
are now on screen before Create, as suggestions:

- Under each place, a chip with its days ("Mon 1 – Thu 4 Mar") and a chevron, dashed and grey while it is a
  suggestion (`new-trip-place-days`, VoiceOver/TalkBack value "Suggested", hint "Changes the place's days").
- A tap opens a range calendar under the place, on its shared days as a draft: one tap on another day moves the last
  day (as F5 §2's proposals), a tap on a first and a last day sets a new range. A whole range sets the place's **own**
  days: the chip turns the accent, and the calendar closes.
- **The others share the rest** (`TripSplit.ranges(first:last:count:pinned:)`): each run of places without their own
  days shares the days between the last set range before it (else the trip's first day) and the next set range's first
  day (else the trip's last day), as the plain split does. A place's own days outside the trip widen the trip.
- **Use Suggested Days** under an open calendar (`new-trip-place-days-reset`) gives a place back its share.
- Removing a place keeps the others' own days. Own days that fall outside a trip the user then shortens stop counting
  (that place is suggested again) but come back if the trip grows back.
- Footnote while any share is still a suggestion: "Grey days are a suggestion. Tap them to set a place's own."
  (`new-trip-days-note`).
- Create stays on: what is on screen is what is made, so there's nothing to confirm (unlike §2, where the suggestion
  can be wrong in a way the screen doesn't show).

Tests, both platforms: `splitDaysShareTheRestAroundTheUsersOwnDays` (the rule); iOS UI
`testSeveralPlacesMakeAStopEach` and Android `NewListSheetTest` (chips, a tap, the other's share);
`NewListViewModelTest` "a place's own days are kept and the others share the rest" (pins, widening, removal, Create).

## 2. The stay's suggestion says why

- **Why**, in the footer (`stay-stop-suggested`): "Suggested because the hotel is 3 km from Cape Town. Tap it to
  confirm." (distance from the leg's point, `TripStay.meters`: its own place, else the nearest one above it, the point
  the match itself used, so the sentence says what the app measured), or, for a leg matched by name, "Suggested because the
  hotel's name or address mentions Cape Town. Tap it to confirm." Opening on the trip: "A suggestion to start from. Tap
  it to confirm."
- **Distance** (`TripStay.distanceText`): whole kilometres, or whole miles where roads are signed in miles (US, GB,
  Liberia, Myanmar: `TripStay.usesMiles(region:)` on the device's region); never under 1.
- **Said in the row** (December 2026 readability audit, L4): the suggested stop is captioned "Suggested" under its
  name, so it isn't shown by grey alone; VoiceOver and TalkBack still hear it as the row's value.
- **Pick Another Stop…** (`stay-stop-other`): a row under the suggestion listing the other legs, so changing it needs no
  hidden gesture. Touch and hold on the suggestion still lists them all.
- **A light tap** when a suggestion becomes the user's, by a tap or a pick (iOS `.sensoryFeedback(.selection)` on the
  form, which outlives the suggested row; not on the section, whose modifiers a list may hand to each row; Android `ClearlistHaptic.LIGHT`, as `BillClaimScreen` maps iOS's
  `.selection`).

Tests, both platforms: `aStaySaysHowFarTheHotelIsFromItsLeg` (the rule); UI: the footer names the distance from Paris
(3.6 km: "4 km" or "2 mi") and `testPickAnotherStopIsInPlainSight`.

## 3. Hotel search near the stay's stop

Find a Place opened from Add Stay looks near the leg shown first (its place, else its parent's): iOS sets the MapKit
completer's region to 50 km around it (as `PlanPlaceResolver` does for a plan's `@ place`); Android sends the point as
`autocomplete`'s `near` hint (rounded to 1 decimal by the server) and remembers answers per query and tenth of a degree.
A bias, not a filter: a hotel elsewhere is still found. Other searches (Add Stop, an event's place) are unchanged.
On iOS the leg suggested on opening is picked in `StopDetailsSheet.init`, not in `load()`: Find a Place is pushed with
the sheet and keeps the `PlaceSearch` it was first made with, so a leg picked later would reach only the next push.

Tests: iOS `placeSearchLooksNearTheStaysStop`; Android `place search looks near the stay's stop` (the hint, and its
memory); Android UI: the search was asked near London, the stop suggested on opening (Android reads the leg when the
query is sent, so it has no such ordering).

## 4. Add Next Stay

After Add Stay writes a stay, the screen offers the next one for 6 seconds: "Stay added. Next: Cape Town" with **Add
Next Stay** (`trip-next-stay`, the undo toast's style). It shows only when some leg still has nights without a stay
(`TripStay.nextLeg(afterStay:in:checkOut:among:)`: the first leg, in the trip's order, with nights left, counting the
new check-out). A tap opens Add Stay on the trip, which suggests that leg, greyed (§2) with its nights from the last
check-out: the suggestion still waits for a tap. Ignored, it goes by itself.

Tests, both platforms: `aStayAddedSuggestsTheNextLegWithNightsLeft`; UI `testAddNextStaySuggestsTheNextStop`.

## 5. Taps (the South Africa example: Johannesburg 1–8, Cape Town 8–15, a hotel in each)

| Task | Before F7 | After |
|---|---|---|
| New trip, Johannesburg 1–4 instead of an even split | Create, open Johannesburg's details, set its days, open Cape Town's, set its days (about 10 taps) | Tap Johannesburg's chip, tap the 4th (2 taps); Cape Town takes 4–15 |
| See why the stay went where it did | Not said | Said under it |
| Put the hotel in another stop | Touch and hold (hidden), then the stop | Pick Another Stop…, then the stop (2 visible taps) |
| Find the Cape Town hotel by name | Results near the phone first | Results near Cape Town first |
| Second hotel after the first (taps, besides typing its name) | More, Add Stay…, the result, the suggestion, Add (5) | Add Next Stay, the result, the suggestion, Add (4) |

## 6. Android

The same rules in `:core:features-logic` (`TripSplit`, `TripStay`), with the iOS tests ported by name; Compose in
`feature/newlist` (`NewListSheet.kt` `TripShareChip`, `NewListViewModel.kt` pins) and `feature/trip`
(`StopDetailsSheet.kt` `OtherStayLegsRow`, `TripScreen.kt` next stay, `TripViewModel.placeQuery(text, near)`), and
`core/data` `PlaceSearch.setQuery(text, near)`. Strings copied from iOS and pinned by `NewListSourcesTest` and
`TripSourcesTest`.

## 7. Not done here (ideas)

- Show the suggested nights the same way (dashed) until a day is tapped, rather than only the stop.
- When the hotel's own time zone differs from the leg's, say so under the nights.
- Remember a place's own days in New List across a draft that is closed and reopened.
- Offer Add Next Stay from the trip's overview too, where a leg's card shows "No stay yet".

## 8. First Android compile and run (11 December 2026)

Android Lint's `NonObservableLocale` (an error) rejected `Locale.getDefault()` in the stay footer's distance text. It now reads `LocalConfiguration.current.locales[0]`, so the distance changes unit with the device's region.

## First UI run: Pick Another Stop's hit area

`testPickAnotherStopIsInPlainSight` failed because the "Pick Another Stop..." menu's label was only as wide as its words, so a
tap in the row's middle opened nothing. The label now fills the row (`frame(maxWidth: .infinity)` and a rectangle content shape).

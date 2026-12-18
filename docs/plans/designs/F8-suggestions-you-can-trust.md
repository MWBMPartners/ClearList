# F8. Suggestions you can trust (10 December 2026)

After F7 the owner asked for four of its follow-up ideas: "do 5, 6, 7, 8". They were:

- 5: one "Confirm All" for imports;
- 6: learn from corrections;
- 7: measure how often suggestions are kept;
- 8: Undo on confirm.

All four are about the same thing: a suggestion the user can trust, because they can see why it was made, put it right
in one tap, take a confirmation back, and know it gets better. iOS first, then the Android port.

Nothing here touches the backend, the wire contract, a schema or a synced value. Learning (§1) reads stays the user has
already saved. Counting (§3) stays on the device.

## 0. What changed from the ideas as written

- **5, Confirm All for imports.** Import already confirms everything in one tap: Review Booking writes nothing until
  **Add**, which takes every row as shown. What was missing is knowing which rows deserve a second look before that tap.
  A row's stop is chosen by its dates, and a hotel whose place is in another stop looks right on screen ("Johannesburg ·
  Day 3") when it isn't. §2 points those rows out and moves them in one tap. Add stays the one confirm.
- **6, learn from corrections.** Learning uses what the user saved (their stays), not a hidden model or counters. It can
  be explained ("2 km from Protea O.R. Tambo, your stay in Pretoria"), it syncs to both platforms with the trip, and
  nothing new is stored.
- **7, measure it.** Nothing leaves the device by itself. The counts go into Send Feedback's email as one line the user
  sees and can delete. Counting across all users would need a privacy decision (§8).
- **8, Undo on confirm.** In the sheet's footer, for 5 seconds, as the trip's undo toast lasts.

The F7 rule gains one clause, here and not in `CLAUDE.md` until the owner says so: **a suggestion may learn only from
what the user saved, and says what it learned from.**

## 1. A leg learns where it is from its stays (idea 6)

F6 matched a hotel to the leg whose place is nearest (100 km at most; legs within 5 km of the nearest count as equally
near). A leg's places are now its own place and, **while it has nights left**, the hotels of its stays: each
"Check in: …" plan with a place (`TripStay.stays(plans:)`). `TripStay.near(_:to:)` gives the nearest of them and,
when that is a stay, its hotel.

- **The airport night.** Johannesburg 1–4, Pretoria 4–8. The user put the Protea O.R. Tambo (20 km from Johannesburg,
  43 km from Pretoria) in Pretoria. The InterContinental next door is now suggested in Pretoria, not Johannesburg:
  "Suggested because the hotel is 1 km from Protea O.R. Tambo, your stay in Pretoria. Tap it to confirm."
- **A leg without a place.** "Safari" has none. Once Skukuza is a stay there, Lower Sabie (35 km away) is suggested in
  Safari by place, where before it matched nothing.
- **Why only while nights are left.** A full leg's hotels don't pull. Cape Town at the start and the end of a trip: the
  first stay's hotel would otherwise suggest the first, full Cape Town for the second stay's hotel, 6 km away. A full
  leg's own place still counts, as before.
- **Far** ("This hotel isn't near any of the trip's stops."): every leg now says where it is (its place, or a stay that
  counts), and none is near. A leg without a place but with a stay no longer makes "far" unknown.
- The stays come from the leg's plans when Add Stay reads the trip (`TripSheet.stayLeg`; Android's leg builder).
- **The reason says a distance only within 100 km.** A leg without a place can still be matched by its name; if its
  stays are all further than 100 km, the footer gives the name reason ("…the hotel's name or address mentions
  Scotland…"), not a long distance that didn't choose it.

Tests, both platforms: `aHotelNearAnEarlierStaySuggestsThatStaysLeg` (the pull, the distance and the stay named, a full
leg not pulling) and `aLegWithoutAPlaceLearnsItFromItsStays` (match by place, far, which plans are stays).

## 2. Import points out a hotel near another stop (idea 5)

`BookingPlans.build` sets `BookingFlags.nearStop` on a **hotel** row whose resolved place is near another stop than its
own: the nearest stop within 100 km, with stops within 5 km of it counting as equally near, unless the row's own stop
is among them. A row in no stop gets the flag too when a stop is near. A stop without a place is read at its parent's
place, as placement reads it. Other kinds (a dinner in Cape Town on a Johannesburg day) are day trips, not mistakes.

- **The row** shows an orange line, "Near Cape Town: check the stop" (`booking-near-stop-<i>`), as the other checks do.
  VoiceOver and TalkBack add ", near Cape Town: check the stop" and offer the action "Move to Cape Town".
- **The row's editor** shows **Move to Cape Town** (`booking-edit-near-stop`) under the Stop picker, with "The hotel is
  near Cape Town, not the stop its dates are in." One tap moves the check-in and the check-out together
  (`BookingReview.moveToNearStop`: every row of that booking flagged with that stop), as the person's own edit.
- **The person's choice wins.** A row the person moved anywhere is no longer pointed out (`BookingReview.nearStop`).
- **Add** is still the one confirm for everything (the "Confirm All" asked for).
- **The dates stay the booking's.** Moved rows keep their days when those are inside the stop's; otherwise they go to
  the stop's Ideas, and the row says so ("Cape Town · Ideas"). Nothing changes the stop's days (§8, question 4).

The flag isn't in the shared booking vectors (they list `duplicate` and `zoneGuessed`), so the vectors don't change.
Test, both platforms: `anImportedHotelNearAnotherStopIsPointedOutAndMovesInOneTap` (the flag, hotels only, the move of
both rows, a row the person moved).

## 3. Counting kept suggestions on the device (idea 7)

`SuggestionTally` counts, per kind, suggestions kept as offered and suggestions changed:

| Kind | Counted when | Kept means |
|---|---|---|
| `hotel-stop` | A stay is added after its hotel suggested the stop | The suggestion was tapped, or the same stop picked |
| `next-stop` | A stay is added after Add Stay opened on the trip suggested a stop | The same |
| `trip-days` | A trip with 2 places or more is created in New List | The place's days were left as suggested |

A stay's suggestions are counted only when it is added (a cancelled sheet counts nothing), and an undone confirmation
(§4) isn't counted.

- **Stored:** iOS UserDefaults `clearlist.suggestionTally`; Android's local preference store, under the same key. Not
  synced, not sent.
- **Seen:** Settings ▸ Send Feedback opens an email with room to write, then `---` and one line: "Suggestions kept as
  offered: hotel stops 9 of 12, next stops 4 of 5, trip days 3 of 4." Nothing is added before the first count. The
  person sees the line and can delete it before sending.
- **Encoding:** the body is percent-encoded byte by byte (RFC 3986 unreserved kept) by the same rule on both platforms,
  with no locale formatting.

Tests, both platforms: `suggestionsKeptAndChangedAreCountedPerKind` and `feedbackMailCarriesTheLineUnderRoomToWrite`.

## 4. Undo a confirmation (idea 8)

Tapping a suggested stop, or picking any stop from Pick Another Stop… while one is suggested, shows "Paris confirmed."
and **Undo** in the footer for 5 seconds (`stay-stop-confirmed`, `stay-stop-undo`; hint "Makes the stop a suggestion
again"). Undo brings back the suggestion as it was: the same stop greyed, its nights, and nothing counted. Add waits
for a tap again.

Undo goes away when its 5 seconds are up, or at the user's next change of stop, hotel or nights: a later choice is
theirs, and Undo never offers to replace it. A timer that ends just as a new confirmation starts leaves the new Undo in
place.

UI test, iOS: `testAConfirmedStopCanBeUndone` (Undo shows; it restores the suggestion and Add waits; Undo goes by itself
and the confirmation stays). Its steps between the confirmation and the Undo tap (a wait, a scroll, a screenshot) can
outlast 5 s on a slow runner, so it launches with `-clearlist.uiTestUndoWindow 12` (debug builds only, as
`-clearlist.uiTestTapWindow` is). Android: the same name in `TripSetupScreenTest`, which drives the test clock instead.

## 5. Taps

Example trip: Johannesburg 1–4, Pretoria 4–8, Cape Town 8–15.

| Task | Before F8 | After |
|---|---|---|
| Second airport hotel for Pretoria's night | Suggested Johannesburg; Pick Another Stop…, Pretoria, Add (3) | Suggested Pretoria; tap, Add (2), with the reason named |
| Spot an imported Cape Town hotel filed on Johannesburg's days | Read every row's stop and know where each hotel is | The row says "Near Cape Town: check the stop" |
| Move that hotel's check-in and check-out | Row, Stop, Cape Town, Done, twice (8) | Row, Move to Cape Town, Done (3) |
| Take back a mistaken confirm | Pick Another Stop… or the Stop menu, then the stop (2) | Undo (1), and the suggestion is back as it was |

## 6. Android

The rules are in `core/features-logic` (`TripStay.near`, `stays`, `hasNightsLeft`; `BookingFlags.nearStop`;
`BookingReview.nearStop`, `moveToNearStop`; `SuggestionTally`), with the same tests by name. The screens follow iOS:
- `feature/trip`: the stay footer's reason, Undo, the count at save, and the booking review's line, action and move.
- `feature/newlist`: the count at Create.
- `feature/settings`: Send Feedback's line.

The counts are stored under the same key, as one text (`hotel-stop.kept=3,trip-days.changed=1`) in an internal setting
outside `AppSetting.ALL`, read and written only by `SuggestionTallyStore`; `IosSettingsSourcesTest` lists the key as kept
there. Strings are copied from iOS and pinned by the sources tests.

Where Android differs:
- Undo isn't kept across a rotation (the pick and the counts are); iOS has no rotation case.
- The editor's Move to is a form action row in the text colour, as Android's other form buttons are.

## 7. Verification

Compiled and run here:
- JVM: `:core:features-logic:check` passes, with 1,147 tests, including the five new ones, plus ktlint.
- `:core:data`: `SuggestionTallyStoreTest` and `IosSettingsSourcesTest` pass (the module's two older failures are
  unchanged: `AtomicWriteOutcomesTest` when run as root, `IosIntentSourcesTest`'s brand spelling).
- Not run: Swift (no Xcode here), and the Android screens (no Android SDK). They are listed in `android/STATUS.md`.

An independent review of the iOS screens and the shared rules found, and this change fixes:
- the UI test could miss Undo on a slow runner (the window above);
- a leg matched by its name could be given a stay's long distance as its reason (§1);
- nights tapped after a confirmation could be put back by Undo (§4);
- a timer ending just as a new confirmation started could hide the new Undo early (§4);
- the tally key was listed as iOS-only in `IosSettingsSourcesTest`.

Owed, by hand on both platforms:
- the airport-hotel and safari cases;
- an import of a Cape Town hotel on Johannesburg's days;
- Send Feedback's email body with and without counts;
- Undo at 4 and 6 seconds;
- VoiceOver and TalkBack on the near-stop line, its action, and Undo.

## 8. Open questions for the owner

1. Should the clause "a suggestion may learn only from what the user saved, and says what it learned from" join the
   rule in `CLAUDE.md`?
2. Counting across users (anonymous totals sent to our backend) would show whether suggestions are right far better
   than feedback emails. It needs a privacy-policy and App Store privacy-label decision. Should we?
3. Should import's near-stop check also learn from stays (§1), as Add Stay does? Today it reads stops' places only.
4. When a moved hotel's dates are outside the stop's days, should the review also suggest moving the stop's days to
   the booking's (a greyed suggestion, one tap), rather than only putting the rows in Ideas?

## 9. Not done here (ideas)

- A "Move all" when several imported hotels are each near another stop.
- Learning a leg's place for the map and weather too, from its first stay, when the leg has none.
- Showing a short history ("You put 3 hotels near the airport in Pretoria") under the reason, on request.

## 10. First Android compile and run (11 December 2026)

- `StringResourcesTest` rejected `booking_near_stop_label` (", near %1$s: check the stop") as a piece to be joined to another string. It is one: iOS appends it to the row's spoken label (ServicesBookingImportService.swift:843), as it does ", already in the trip", so it joins the test's list of such pieces.
- `TripSetupScreenTest.testAConfirmedStopCanBeUndone` tapped Undo where the footer lies below the visible part of the sheet, and the tap missed; the test scrolls to it first.

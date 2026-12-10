package com.mwbm.clearlist.feature.newlist

import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A new trip's Where and When rows (F2 §1.1, docs/plans/designs/F2-fewer-taps-itineraries.md; several places, F5 §1,
 * docs/plans/designs/F5-trip-setup.md) against the Swift they come from (ViewsNewListSheet.swift `tripRows`), so a change on
 * iOS fails here until Android follows: each string, and each identifier in the Swift and as a testTag here.
 */
class NewListSourcesTest {
    private val strings: Map<String, String> by lazy { AndroidStrings.read() }
    private val swift: String by lazy { File(IosSources.clearlist, "ViewsNewListSheet.swift").readText() }
    private val kotlin: String by lazy {
        File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
    }

    @Test
    fun `the trip rows' strings are the iOS strings`() {
        for ((name, swiftText, android) in listOf(
            Triple("new_trip_add_place", "text: \"Add a place\"", "Add a place"),
            Triple("new_trip_place_hint", ".accessibilityHint(\"Finds the trip's place\")", "find the trip's place"),
            Triple("new_trip_remove_place", ".accessibilityLabel(\"Remove Place\")", "Remove Place"),
            Triple("new_trip_add_dates", "?? \"Add dates\"", "Add dates"),
            Triple("new_trip_dates_hide", "showTripCalendar ? \"Hides the calendar\"", "hide the calendar"),
            Triple("new_trip_dates_show", ": \"Shows the calendar\"", "show the calendar"),
            Triple("new_trip_add_another_place", "text: \"Add another place\"", "Add another place"),
            Triple("new_trip_add_another_place_hint", ".accessibilityHint(\"Adds a stop to the trip\")", "add a stop to the trip"),
            Triple("new_trip_change_place_hint", ".accessibilityHint(\"Changes the place\")", "change the place"),
            Triple(
                "new_trip_places_note",
                "Text(\"Each place becomes a stop, with the days shared between them.\")",
                "Each place becomes a stop, with the days shared between them.",
            ),
            // F7 §1: a place's days, a suggestion until tapped.
            Triple(
                "new_trip_days_note",
                "Text(\"Grey days are a suggestion. Tap them to set a place's own.\")",
                "Grey days are a suggestion. Tap them to set a place's own.",
            ),
            Triple("new_trip_days_suggested", ": Text(\"Suggested\"))", "Suggested"),
            Triple("new_trip_days_hint", ": \"Changes the place's days\")", "change the place's days"),
            Triple("new_trip_days_reset", "Button(\"Use Suggested Days\")", "Use Suggested Days"),
        )) {
            assertTrue("$name: $swiftText isn't in the Swift", swiftText in swift)
            assertEquals(name, android, strings[name])
        }
    }

    @Test
    fun `the trip rows' identifiers are iOS's and testTags here`() {
        for (id in listOf("new-trip-place", "new-trip-place-add", "new-trip-dates", "new-trip-places-note", "new-trip-days-note")) {
            assertTrue("$id isn't in the Swift", "accessibilityIdentifier(\"$id\")" in swift)
            assertTrue("$id isn't a testTag", ".testTag(\"$id\")" in kotlin)
        }
        // A picked place's row and its remove button: the first keeps F2's identifiers, the second and later count from 2.
        assertTrue("let suffix = index == 0 ? \"\" : \"-\\(index + 1)\"" in swift)
        assertTrue("val suffix = if (index == 0) \"\" else \"-${'$'}{index + 1}\"" in kotlin)
        for (id in listOf("new-trip-place", "new-trip-place-remove", "new-trip-place-days", "new-trip-place-days-reset")) {
            assertTrue("$id + suffix isn't in the Swift", ".accessibilityIdentifier(\"$id\" + suffix)" in swift)
            assertTrue("$id + suffix isn't a testTag", ".testTag(\"$id${'$'}suffix\")" in kotlin)
        }
        // The kind that shows them, and what Create does with them.
        assertTrue("ListKind.matching(emoji: selectedEmoji)?.id == \"trip\" && chosenTemplate == nil" in swift)
        assertTrue("TripStart.markFresh(newList.id)" in swift)
        val viewModel = File("src/main/kotlin/com/mwbm/clearlist/feature/newlist/NewListViewModel.kt").readText()
        assertTrue("TripStart.markFresh(made.id)" in viewModel)
        // F5 §1: two or more places make a stop each, with its share of the days.
        assertTrue("if tripPlaces.count >= 2 {" in swift && "if (details.places.size >= 2) {" in viewModel)
        assertTrue("TripSplit.ranges(first: days.first, last: days.last, count: tripPlaces.count, pinned: activeTripPins)" in swift)
        assertTrue("TripSplit.ranges(days.first, days.second, places.size, activePins)" in viewModel)
        // F7 §1: the days shown are what Create writes; a place's own days are kept, inside the trip's, and widen it.
        assertTrue("let shares = tripShares" in swift && "val shares = details.shares" in viewModel)
        assertTrue("guard !pick.proposed, pick.last != nil, let days = pick.saved else { return }" in swift)
        assertTrue("if (!pick.proposed && pick.last != null && picked != null) {" in kotlin)
        assertTrue("trip.first <= days.first && days.last <= trip.last" in swift)
        assertTrue("days.first <= pin.first && pin.second <= days.second" in viewModel)
        assertTrue("tripRange = DateRangePick(first: min(trip.first, days.first), last: max(trip.last, days.last))" in swift)
        assertTrue("DateRangePick(minOf(whole.first, days.first), maxOf(whole.second, days.second))" in viewModel)
        assertTrue("TripTreeEdits.addStop(named: place.name, place: place, firstDay: share?.first," in swift)
        assertTrue("trips.addStop(place.name, place, share?.first, share?.second, made)" in viewModel)
        // The calendar opens by itself once a place is picked while no days are set.
        assertTrue("if tripRange.saved == nil { showTripCalendar = true }" in swift)
        assertTrue("if (state.trip.range.saved == null) showCalendar = true" in kotlin)
        // F8 §3: Create counts each place's share on this device, kept as suggested or set by the user, when there were shares.
        assertTrue("if !shares.isEmpty {\n                    let own = activeTripPins" in swift)
        assertTrue("for index in tripPlaces.indices { SuggestionTally.recordOnDevice(.tripDays, kept: own[index] == nil) }" in swift)
        assertTrue("if (shares.isNotEmpty()) {\n                    val own = details.activePins" in viewModel)
        assertTrue(
            "SuggestionTallyStore.record(settings, details.places.indices.map { SuggestionTally.Kind.TRIP_DAYS to (it !in own) })" in
                viewModel,
        )
    }

    /** F3 §4: Return creates the list, except on a Trip, whose Where and When come next. */
    @Test
    fun `Return on the name creates the list, as iOS's does, but not on a trip`() {
        assertTrue(".submitLabel(makesTrip ? .done : .go)" in swift)
        assertTrue(".onSubmit { if !makesTrip { createList() } }" in swift)
        assertTrue("imeAction = if (state.makesTrip) ImeAction.Done else ImeAction.Go" in kotlin)
        assertTrue("onGo = { if (name.text.isNotBlank()) onGo() }" in kotlin)
    }
}

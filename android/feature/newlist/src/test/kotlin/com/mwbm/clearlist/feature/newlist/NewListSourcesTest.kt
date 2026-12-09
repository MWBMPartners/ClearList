package com.mwbm.clearlist.feature.newlist

import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A new trip's Where and When rows (F2 §1.1, docs/plans/designs/F2-fewer-taps-itineraries.md) against the Swift they come from
 * (ViewsNewListSheet.swift `tripRows`), so a change on iOS fails here until Android follows: each string, and each identifier in
 * the Swift and as a testTag here.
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
            Triple("new_trip_add_place", "tripPlace?.name ?? \"Add a place\"", "Add a place"),
            Triple("new_trip_place_hint", ".accessibilityHint(\"Finds the trip's place\")", "find the trip's place"),
            Triple("new_trip_remove_place", ".accessibilityLabel(\"Remove Place\")", "Remove Place"),
            Triple("new_trip_add_dates", "?? \"Add dates\"", "Add dates"),
            Triple("new_trip_dates_hide", "showTripCalendar ? \"Hides the calendar\"", "hide the calendar"),
            Triple("new_trip_dates_show", ": \"Shows the calendar\"", "show the calendar"),
        )) {
            assertTrue("$name: $swiftText isn't in the Swift", swiftText in swift)
            assertEquals(name, android, strings[name])
        }
    }

    @Test
    fun `the trip rows' identifiers are iOS's and testTags here`() {
        for (id in listOf("new-trip-place", "new-trip-place-remove", "new-trip-dates")) {
            assertTrue("$id isn't in the Swift", "accessibilityIdentifier(\"$id\")" in swift)
            assertTrue("$id isn't a testTag", ".testTag(\"$id\")" in kotlin)
        }
        // The kind that shows them, and what Create does with them.
        assertTrue("ListKind.matching(emoji: selectedEmoji)?.id == \"trip\" && chosenTemplate == nil" in swift)
        assertTrue("TripStart.markFresh(newList.id)" in swift)
        val viewModel = File("src/main/kotlin/com/mwbm/clearlist/feature/newlist/NewListViewModel.kt").readText()
        assertTrue("TripStart.markFresh(made.id)" in viewModel)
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

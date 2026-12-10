package com.mwbm.clearlist.core.featureslogic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** F8 §3 (docs/plans/designs/F8-suggestions-you-can-trust.md): iOS `SuggestionTallyTests`, case by case. */
class SuggestionTallyTest {
    @Test
    fun suggestionsKeptAndChangedAreCountedPerKind() {
        var tally = SuggestionTally()
        assertNull(tally.line)
        assertEquals("mailto:a@b.c?subject=Hi", tally.feedbackMail("mailto:a@b.c?subject=Hi"))
        repeat(9) { tally = tally.record(SuggestionTally.Kind.HOTEL_STOP, kept = true) }
        repeat(3) { tally = tally.record(SuggestionTally.Kind.HOTEL_STOP, kept = false) }
        tally = tally.record(SuggestionTally.Kind.TRIP_DAYS, kept = false)
        assertEquals(9, tally.kept(SuggestionTally.Kind.HOTEL_STOP))
        assertEquals(3, tally.changed(SuggestionTally.Kind.HOTEL_STOP))
        assertEquals(0, tally.kept(SuggestionTally.Kind.NEXT_STOP))
        assertEquals("Suggestions kept as offered: hotel stops 9 of 12, trip days 0 of 1.", tally.line)
        assertEquals(mapOf("hotel-stop.kept" to 9, "hotel-stop.changed" to 3, "trip-days.changed" to 1), tally.counts)
    }

    @Test
    fun feedbackMailCarriesTheLineUnderRoomToWrite() {
        val tally = SuggestionTally().record(SuggestionTally.Kind.NEXT_STOP, kept = true)
        assertEquals(
            "mailto:a@b.c?subject=Hi&body=%0A%0A%0A---%0ASuggestions%20kept%20as%20offered%3A%20next%20stops%201%20of%201.",
            tally.feedbackMail("mailto:a@b.c?subject=Hi"),
        )
        assertEquals("a-._~%20%C3%A9%E2%80%94", SuggestionTally.percentEncoded("a-._~ é—"))
    }
}

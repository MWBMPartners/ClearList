package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.SuggestionTally
import com.mwbm.clearlist.core.featureslogic.SuggestionTally.Kind
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** F8 §3: this device's suggestion tally, under iOS's key (iOS `SuggestionTally.onDevice` / `recordOnDevice`). */
class SuggestionTallyStoreTest {
    @Test
    fun `each suggestion resolved is counted under the iOS key, and the line says them`() =
        runTest {
            val settings = InMemoryAppSettings()
            assertNull(SuggestionTallyStore.tally(settings).line)
            SuggestionTallyStore.record(settings, Kind.HOTEL_STOP, kept = true)
            SuggestionTallyStore.record(settings, Kind.HOTEL_STOP, kept = false)
            SuggestionTallyStore.record(settings, Kind.TRIP_DAYS, kept = true)
            SuggestionTallyStore.record(settings, Kind.HOTEL_STOP, kept = true)
            assertEquals("clearlist.suggestionTally", AppSetting.SUGGESTION_TALLY.key)
            assertEquals("hotel-stop.changed=1,hotel-stop.kept=2,trip-days.kept=1", settings[AppSetting.SUGGESTION_TALLY])
            assertEquals(
                "Suggestions kept as offered: hotel stops 2 of 3, trip days 1 of 1.",
                SuggestionTallyStore.tally(settings).line,
            )
        }

    @Test
    fun `stored text it can't read is no counts, and counting starts again`() =
        runTest {
            val unreadable =
                listOf("hotel-stop.kept", "hotel-stop.kept=x", "hotel-stop.kept=-1", "a=1,,b=2", "a=1,a=2", "A=1", "a=99999999999")
            for (bad in unreadable) {
                val settings = InMemoryAppSettings().also { it.putRaw(SuggestionTally.KEY, bad) }
                assertEquals(SuggestionTally(), SuggestionTallyStore.tally(settings), bad)
                SuggestionTallyStore.record(settings, Kind.NEXT_STOP, kept = false)
                assertEquals("next-stop.changed=1", settings[AppSetting.SUGGESTION_TALLY], bad)
            }
            // Another kind of value reads as no counts too, as iOS's `as? [String: Int] ?? [:]`.
            val settings = InMemoryAppSettings().also { it.putRaw(SuggestionTally.KEY, 3) }
            assertEquals(SuggestionTally(), SuggestionTallyStore.tally(settings))
        }

    @Test
    fun `a stay's suggestions are counted together, and none writes nothing`() =
        runTest {
            val settings = InMemoryAppSettings()
            SuggestionTallyStore.record(settings, emptyList())
            assertEquals("", settings[AppSetting.SUGGESTION_TALLY])
            SuggestionTallyStore.record(settings, listOf(Kind.NEXT_STOP to false, Kind.HOTEL_STOP to true))
            assertEquals("hotel-stop.kept=1,next-stop.changed=1", settings[AppSetting.SUGGESTION_TALLY])
        }

    @Test
    fun `what it stores reads back the same`() {
        val tally = SuggestionTally(mapOf("trip-days.kept" to 4, "next-stop.changed" to 0, "hotel-stop.kept" to 12))
        assertEquals(tally, SuggestionTallyStore.decode(SuggestionTallyStore.encode(tally)))
        assertEquals(SuggestionTally(), SuggestionTallyStore.decode(""))
    }
}

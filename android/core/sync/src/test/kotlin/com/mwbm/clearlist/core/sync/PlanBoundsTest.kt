package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * `ServerBounds` for trips and plans (holiday plan M5, docs/plans/designs/M5-trips.md §1.6): the vectors both platforms
 * pin, so a value the app stores is a value the server's CHECKs take. Ports of iOS `PlanBoundsTests`
 * (ClearlistTests/PlanBoundsTests.swift), under the same names. The rules are code-point scans, no regex or locale, so
 * the JDK and ART give these answers alike.
 */
class PlanBoundsTest {
    private fun scalars(text: String?) = text?.codePointCount(0, text.length)

    /** iOS `bookingRefsAreOneTrimmedLine` (PlanBoundsTests.swift:16-32). */
    @Test
    fun `booking refs are one trimmed line`() {
        assertEquals("AB C 123", ServerBounds.bookingRef("  AB C\n123\u0007  "))
        assertEquals(200, scalars(ServerBounds.bookingRef("A".repeat(250))))
        // Every White_Space run is one space.
        assertEquals("A B C", ServerBounds.bookingRef("A\t\u0085 B\r\nC"))
        // A control doesn't break a run.
        assertEquals("A B", ServerBounds.bookingRef("A \u0007 B"))
        // C0 and C1 controls go.
        assertEquals("ABC", ServerBounds.bookingRef("A\u009FB\u0000C\u007F"))
        assertNull(ServerBounds.bookingRef(" \n\u0007 "))
        assertNull(ServerBounds.bookingRef(null))
        // A cut leaves no trailing space, and an emoji is never split.
        assertEquals("x".repeat(199), ServerBounds.bookingRef("x".repeat(199) + " yz"))
        assertEquals("a".repeat(199), ServerBounds.bookingRef("a".repeat(199) + "👍🏽"))
        // Idempotent, so a bounded value never looks like an edit.
        for (raw in listOf("  AB C\n123\u0007  ", "A \u0007 B", "Ž ".repeat(150), "PNR\u00857XK2")) {
            val once = ServerBounds.bookingRef(raw)
            assertEquals(once, ServerBounds.bookingRef(once), raw)
        }
    }

    /** iOS `costsNeedBothPartsWithinRange` (PlanBoundsTests.swift:34-44). */
    @Test
    fun `costs need both parts within range`() {
        assertEquals(1250L to "GBP", ServerBounds.cost(1250, "gbp"))
        assertEquals(0L to "EUR", ServerBounds.cost(0, "EUR"))
        assertEquals(1_000_000_000L to "JPY", ServerBounds.cost(ServerBounds.MAX_MINOR, "JPY"))
        assertNull(ServerBounds.cost(1250, "GB"))
        assertNull(ServerBounds.cost(-1, "GBP"))
        assertNull(ServerBounds.cost(1_000_000_001, "GBP"))
        assertNull(ServerBounds.cost(null, "GBP"))
        assertNull(ServerBounds.cost(1250, null))
        assertNull(ServerBounds.cost(1250, "GBPX"))
        assertNull(ServerBounds.cost(1250, "G8P"))
        // ASCII letters only.
        assertNull(ServerBounds.cost(1250, "ßbp"))
        assertNull(ServerBounds.cost(1250, "ＧＢＰ"))
    }

    /** iOS `dayDatesMustBeRealDates` (PlanBoundsTests.swift:46-55). */
    @Test
    fun `day dates must be real dates`() {
        assertNull(ServerBounds.dayDate("2026-02-29"))
        assertEquals("2028-02-29", ServerBounds.dayDate("2028-02-29"))
        assertEquals("2000-02-29", ServerBounds.dayDate("2000-02-29"))
        assertNull(ServerBounds.dayDate("1900-02-29"))
        // ASCII digits only.
        assertNull(ServerBounds.dayDate("٢٠٢٦-٠٦-٠٢"))
        assertNull(ServerBounds.dayDate("2026-06-31"))
        assertNull(ServerBounds.dayDate("2026-13-01"))
        assertNull(ServerBounds.dayDate("2026-6-2"))
        assertNull(ServerBounds.dayDate("2026-06-02T00:00"))
        assertNull(ServerBounds.dayDate("1969-12-31"))
        assertEquals("1970-01-01", ServerBounds.dayDate("1970-01-01"))
        assertEquals("9999-12-31", ServerBounds.dayDate("9999-12-31"))
        assertNull(ServerBounds.dayDate(null))
    }

    /** iOS `planTimesDropAnEndWithoutAStart` (PlanBoundsTests.swift:57-67). */
    @Test
    fun `plan times drop an end without a start`() {
        assertEquals(Triple(100L, null, 30), ServerBounds.planTimes(100, 50, 30))
        assertEquals(Triple(100L, 200L, null), ServerBounds.planTimes(100, 200, 30))
        assertEquals(Triple(null, null, 30), ServerBounds.planTimes(null, 200, 30))
        assertEquals(Triple(100L, 100L, null), ServerBounds.planTimes(100, 100, null))
        // Exactly a week.
        assertEquals(Triple(0L, 604_800L, null), ServerBounds.planTimes(0, 604_800, 5))
        assertEquals(Triple(0L, null, 5), ServerBounds.planTimes(0, 604_801, 5))
        assertEquals(Triple(100L, null, null), ServerBounds.planTimes(100, null, 0))
        assertEquals(Triple(100L, null, null), ServerBounds.planTimes(100, null, 10_081))
        assertEquals(10_080, ServerBounds.duration(10_080))
        assertEquals(1, ServerBounds.duration(1))
        assertNull(ServerBounds.duration(0))
    }

    /** iOS `layoutsAndTravelModesAreLowercaseWords` (PlanBoundsTests.swift:69-77). */
    @Test
    fun `layouts and travel modes are lowercase words`() {
        assertEquals("itinerary", ServerBounds.layout("itinerary"))
        assertEquals("board", ServerBounds.layout("board"))
        assertNull(ServerBounds.layout("Itinerary"))
        assertNull(ServerBounds.layout(""))
        assertNull(ServerBounds.layout("road trip"))
        assertNotNull(ServerBounds.layout("a".repeat(32)))
        assertNull(ServerBounds.layout("a".repeat(33)))
        assertEquals("walk", ServerBounds.travelMode("walk"))
        assertNull(ServerBounds.travelMode("Walk"))
        assertNotNull(ServerBounds.travelMode("a".repeat(16)))
        assertNull(ServerBounds.travelMode("a".repeat(17)))
        assertNull(ServerBounds.travelMode("métro"))
        assertNull(ServerBounds.travelMode(null))
        assertEquals(1_000_000, ServerBounds.sortOrderInParent(5_000_000))
        assertEquals(-1_000_000, ServerBounds.sortOrderInParent(-5_000_000))
    }

    /** iOS `fitServerBoundsCoversPlanFields` (PlanBoundsTests.swift:79-115). */
    @Test
    fun `fit server bounds covers plan fields`() {
        var item =
            ListItem(
                name = "Colosseum",
                place = Place("  Colosseum  ", null, 41.8902104567, 12.4922312345, "bad id", "Europe/Rome"),
                bookingRef = "  AB C\n123\u0007  ",
                costMinor = 1_800,
                currency = "eur",
                startAt = Instant.ofEpochSecond(1_780_389_000),
                // Before the start.
                endAt = Instant.ofEpochSecond(1_780_389_000 - 60),
                durationMinutes = 90,
                dayDate = "2026-02-30",
                travelModeToNext = "Walk",
            ).fitServerBounds()
        assertEquals(Place("Colosseum", null, 41.89021, 12.492231, null, "Europe/Rome"), item.place)
        assertEquals("AB C 123", item.bookingRef)
        assertEquals(1_800L, item.costMinor)
        assertEquals("EUR", item.currency)
        assertNull(item.endAt)
        assertEquals(90, item.durationMinutes)
        assertNotNull(item.startAt)
        assertNull(item.dayDate)
        assertNull(item.travelModeToNext)

        // A cost that can't be stored goes as a pair; an end with a duration drops the duration.
        item = item.copy(currency = "EURO", endAt = Instant.ofEpochSecond(1_780_389_000 + 3_600)).fitServerBounds()
        assertNull(item.costMinor)
        assertNull(item.currency)
        assertNotNull(item.endAt)
        assertNull(item.durationMinutes)
        // Fitting again changes nothing.
        val fitted = SyncedItemFields.from(item)
        assertEquals(fitted, SyncedItemFields.from(item.fitServerBounds()))

        // Lists: the layout and the order.
        val list = ClearList(name = "Trip", layout = "Itinerary", sortOrderInParent = 2_000_000).fitServerBounds()
        assertNull(list.layout)
        assertEquals(1_000_000, list.sortOrderInParent)
    }
}

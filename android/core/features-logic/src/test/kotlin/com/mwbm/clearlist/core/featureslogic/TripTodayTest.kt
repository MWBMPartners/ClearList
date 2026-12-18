package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS TripTodayTests and TripStartTests (ClearlistTests/TripTodayTests.swift, same names): which stop a trip opens
 * on during it (F2 §2.1), and the fresh-trip mark that focuses the first add bar (F2 §1.2).
 */
class TripTodayTest {
    private val rome = Place("Rome", null, 41.893, 12.483, null, "Europe/Rome")
    private val tokyo = Place("Tokyo", null, 35.6762, 139.6503, null, "Asia/Tokyo")
    private val london: ZoneId = ZoneId.of("Europe/London")

    private fun trip(): ClearList = ClearList(name = "Italy", emoji = "🧭", layout = TripLayout.ITINERARY)

    private fun stop(
        name: String,
        under: ClearList,
        order: Int,
        first: String,
        last: String,
        place: Place? = rome,
    ): ClearList {
        val zone = TripTree.zoneOf(place?.timeZoneId) ?: london
        return ClearList(
            name = name,
            layout = TripLayout.ITINERARY,
            parentListId = under.id,
            rootListId = under.treeRootId,
            sortOrderInParent = order,
            eventDate = TripTime.noon(first, zone),
            eventEndDate = if (last > first) TripTime.noon(last, zone) else null,
            place = place,
        )
    }

    private fun at(
        day: String,
        minute: Int,
        zone: ZoneId = ZoneId.of("Europe/Rome"),
    ): Instant = checkNotNull(TripTime.instant(day, minute, zone))

    @Test
    fun noneBeforeOrAfterTheTrip() {
        val root = trip()
        val lists = listOf(root, stop("Rome", root, 0, "2026-06-01", "2026-06-03"), stop("Florence", root, 1, "2026-06-04", "2026-06-07"))
        assertNull(TripToday.stop(root.id, lists, at("2026-05-31", 12 * 60), london))
        assertNull(TripToday.stop(root.id, lists, at("2026-06-08", 0), london))
    }

    @Test
    fun aStopOnToday() {
        val root = trip()
        val romeStop = stop("Rome", root, 0, "2026-06-01", "2026-06-03")
        val florence = stop("Florence", root, 1, "2026-06-04", "2026-06-07")
        val lists = listOf(root, romeStop, florence)
        assertEquals(romeStop.id, TripToday.stop(root.id, lists, at("2026-06-02", 10 * 60), london)?.id)
        assertEquals(romeStop.id, TripToday.stop(root.id, lists, at("2026-06-03", 23 * 60 + 59), london)?.id)
        assertEquals(florence.id, TripToday.stop(root.id, lists, at("2026-06-07", 0), london)?.id)
    }

    @Test
    fun aSubStopBeatsItsStop() {
        val root = trip()
        val romeStop = stop("Rome", root, 0, "2026-06-01", "2026-06-05")
        val vatican = stop("Vatican", romeStop, 0, "2026-06-03", "2026-06-03")
        val lists = listOf(root, romeStop, vatican)
        assertEquals(vatican.id, TripToday.stop(root.id, lists, at("2026-06-03", 9 * 60), london)?.id)
        assertEquals(romeStop.id, TripToday.stop(root.id, lists, at("2026-06-02", 9 * 60), london)?.id)
    }

    @Test
    fun theFirstOfTwoOverlappingStops() {
        val root = trip()
        val first = stop("Rome", root, 0, "2026-06-01", "2026-06-04")
        val second = stop("Florence", root, 1, "2026-06-04", "2026-06-07")
        assertEquals(first.id, TripToday.stop(root.id, listOf(root, second, first), at("2026-06-04", 9 * 60), london)?.id)
        // The overview's order decides, not the order the lists were fetched in.
        val earlier = second.copy(sortOrderInParent = -1)
        assertEquals(earlier.id, TripToday.stop(root.id, listOf(root, first, earlier), at("2026-06-04", 9 * 60), london)?.id)
    }

    @Test
    fun todayReadInTheStopsZone() {
        val root = trip()
        val tokyoStop = stop("Tokyo", root, 0, "2026-06-03", "2026-06-05", tokyo)
        val lists = listOf(root, tokyoStop)
        // 23:30 on 2 June in London (the phone) is already 07:30 on 3 June in Tokyo: the stop's zone decides.
        assertEquals(tokyoStop.id, TripToday.stop(root.id, lists, at("2026-06-02", 23 * 60 + 30, london), london)?.id)
        // 14:00 on 2 June in London is 22:00 the same day in Tokyo, before the stop.
        assertNull(TripToday.stop(root.id, lists, at("2026-06-02", 14 * 60, london), london))
        // A stop without a place reads in the fallback zone (the trip has none either).
        val noPlace = stop("Somewhere", root, 1, "2026-06-03", "2026-06-03", place = null)
        val both = listOf(root, noPlace)
        assertNull(TripToday.stop(root.id, both, at("2026-06-02", 23 * 60 + 30, london), london))
        assertEquals(noPlace.id, TripToday.stop(root.id, both, at("2026-06-03", 0, london), london)?.id)
    }

    @Test
    fun aTripWithoutStops() {
        val root =
            trip().copy(
                eventDate = TripTime.noon("2026-06-01", london),
                eventEndDate = TripTime.noon("2026-06-07", london),
            )
        assertNull(TripToday.stop(root.id, listOf(root), at("2026-06-02", 12 * 60, london), london))
        assertNull(TripToday.stop(UUID.randomUUID(), emptyList(), at("2026-06-02", 12 * 60, london), london))
    }

    @Test
    fun todayIsADayOnlyWhenTheStopHasIt() {
        val days = listOf("2026-06-01", "2026-06-02", "2026-06-03")
        val romeZone = ZoneId.of("Europe/Rome")
        assertEquals("2026-06-02", TripToday.day(days, romeZone, at("2026-06-02", 10 * 60)))
        assertNull(TripToday.day(days, romeZone, at("2026-05-31", 23 * 60 + 59)))
        assertNull(TripToday.day(days, romeZone, at("2026-06-04", 0)))
        // 23:30 on 31 May in London is 00:30 on 1 June in Rome: the stop's zone decides.
        assertEquals("2026-06-01", TripToday.day(days, romeZone, at("2026-05-31", 23 * 60 + 30, london)))
        assertNull(TripToday.day(emptyList(), romeZone, at("2026-06-02", 10 * 60)))
    }

    @Test
    fun aFreshMarkIsTakenOnce() {
        val id = UUID.randomUUID()
        assertFalse(TripStart.takeFresh(id))
        TripStart.markFresh(id)
        assertTrue(TripStart.takeFresh(id))
        assertFalse(TripStart.takeFresh(id))
        assertFalse(TripStart.takeFresh(UUID.randomUUID()))
    }
}

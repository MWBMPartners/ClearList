package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.util.UUID

/**
 * `TripState`'s days, zones and children are `TripTree`'s answers, for every node of a trip that crosses a DST change, has a
 * stop that reads in another zone, a stop without a place and a stop nested under the rezoned one (pins the cached reads).
 */
class TripStateTreeTest {
    private val london = ZoneId.of("Europe/London")
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val device = ZoneId.of("America/New_York")

    private fun place(
        name: String,
        zone: String,
    ) = Place(name = name, latitude = 1.0, longitude = 2.0, timeZoneId = zone)

    private val root =
        ClearList(
            name = "Autumn",
            layout = TripLayout.ITINERARY,
            place = place("London", "Europe/London"),
            eventDate = TripTime.noon("2026-10-23", london),
            eventEndDate = TripTime.noon("2026-10-27", london),
        )

    private fun child(
        name: String,
        parent: ClearList,
        order: Int,
        first: String?,
        last: String?,
        zone: String? = null,
        reading: ZoneId,
    ) = ClearList(
        name = name,
        layout = TripLayout.ITINERARY,
        parentListId = parent.id,
        rootListId = root.id,
        sortOrderInParent = order,
        place = zone?.let { place(name, it) },
        eventDate = first?.let { TripTime.noon(it, reading) },
        eventEndDate = last?.let { TripTime.noon(it, reading) },
    )

    /** Across the UK's clocks going back (25 October 2026), no place so it reads in the root's zone. */
    private val overDst = child("Over DST", root, 0, "2026-10-24", "2026-10-26", reading = london)
    private val rezoned = child("Tokyo", root, 1, "2026-10-27", "2026-10-30", "Asia/Tokyo", tokyo)
    private val nested = child("Shibuya", rezoned, 0, "2026-10-28", "2026-10-29", reading = tokyo)
    private val undated = child("Spare", root, 2, null, null, reading = london)
    private val lists = listOf(nested, undated, rezoned, root, overDst)

    private val state = TripState(rootId = root.id, lists = lists, deviceZone = device)

    @Test
    fun `trip state's days and zones match the tree's`() {
        for (node in lists) {
            assertEquals(node.name, TripTree.zone(node, lists, device), state.zone(node))
            assertEquals(node.name, TripTree.days(node, lists, device), state.days(node))
            assertEquals(node.name, TripTree.children(node.id, lists), state.children(node.id))
        }
        assertEquals(TripTree.tripDays(root.id, lists, device), state.tripDays())
    }

    @Test
    fun `the answers read as the trip says`() {
        assertEquals(london, state.zone(overDst))
        assertEquals(london, state.zone(undated))
        assertEquals(tokyo, state.zone(rezoned))
        assertEquals(tokyo, state.zone(nested))
        assertEquals(listOf("2026-10-24", "2026-10-25", "2026-10-26"), state.days(overDst))
        assertEquals(listOf("2026-10-28", "2026-10-29"), state.days(nested))
        assertTrue(state.days(undated).isEmpty())
        assertEquals(listOf(rezoned.id, overDst.id, undated.id).toSet(), state.children(root.id).map { it.id }.toSet())
        assertEquals(listOf(nested.id), state.children(rezoned.id).map { it.id })
        assertTrue(state.children(UUID.randomUUID()).isEmpty())
    }

    @Test
    fun `asking again, or after a copy, gives the same answers`() {
        val first = lists.map { state.days(it) to state.zone(it) }
        assertEquals(first, lists.map { state.days(it) to state.zone(it) })
        assertEquals(state.tripDays(), state.tripDays())
        val moved = state.copy(deviceZone = tokyo)
        assertEquals(TripTree.tripDays(root.id, lists, tokyo), moved.tripDays())
        assertEquals(state.tripDays(), moved.tripDays())
    }
}

package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.TripLayout
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.util.UUID

/** Port of iOS `ViewOrderTests.stopsKeepTheirOrderOnTies` (ViewsRuntimeTests.swift, IOS-E03). */
class StopOrderPortTest {
    /** Ids whose strings first differ at a digit against a letter, at the start, at the end and beside a dash, then some at random. */
    private val crafted: List<UUID> =
        listOf(
            "00000000-0000-4000-8000-00000000000A",
            "00000000-0000-4000-8000-000000000009",
            "00000000-0000-4000-8000-00000000000b",
            "A0000000-0000-4000-8000-000000000000",
            "90000000-0000-4000-8000-000000000000",
            "b0000000-0000-4000-8000-000000000000",
            "0000000a-0000-4000-8000-000000000000",
            "00000009-0000-4000-8000-000000000000",
            "00000000-a000-4000-8000-000000000000",
            "00000000-9000-4000-8000-000000000000",
            "00000000-0000-4000-F000-000000000000",
            "00000000-0000-4000-8000-F00000000000",
            "00000000-0000-4000-8000-100000000000",
            "FFFFFFFF-FFFF-4FFF-BFFF-FFFFFFFFFFFF",
            "ffffffff-ffff-4fff-bfff-fffffffffffe",
            "00000000-0000-0000-0000-000000000000",
        ).map(UUID::fromString) + List(24) { UUID.randomUUID() }

    /** A trip's stops: sort order in the parent, then the date, then the id. */
    @Test
    fun stopsKeepTheirOrderOnTies() {
        val trip = ClearList(name = "Trip", layout = TripLayout.ITINERARY)
        val day = Instant.ofEpochSecond(1_800_000_000)
        val stops =
            crafted.mapIndexed { index, id ->
                ClearList(
                    id = id,
                    name = "Stop $index",
                    layout = TripLayout.ITINERARY,
                    parentListId = trip.id,
                    rootListId = trip.id,
                    sortOrderInParent = if (index % 5 == 0) null else index % 2,
                    eventDate = if (index % 3 == 0) null else day.plusSeconds((index % 2) * 86_400L),
                )
            }
        val lists = listOf(trip) + stops
        val before =
            stops.sortedWith(
                compareBy<ClearList>({ it.sortOrderInParent ?: 0 }, { it.eventDate ?: Instant.MAX }, { it.id.toString().uppercase() }),
            )
        assertEquals(before.map { it.id }, TripTree.children(trip.id, lists).map { it.id })
        assertEquals(before.map { it.id }, TripTree.children(trip.id, lists.reversed()).map { it.id })
        assertEquals(listOf(trip.id) + before.map { it.id }, TripBills.scope(trip, lists).map { it.id })
    }
}

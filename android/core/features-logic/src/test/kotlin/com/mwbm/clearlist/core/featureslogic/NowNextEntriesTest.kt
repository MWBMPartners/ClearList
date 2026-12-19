package com.mwbm.clearlist.core.featureslogic

import java.time.Instant
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * What Today reads of the Now and Next feed (docs/widgets/DESIGN.md §5.2, §4.5): [NowNextEntries.of] makes iOS's `NowNextEntry`
 * from the feed's plans, and [NowNextEntries.phase] gives each its words at a moment, as `NowNextPhase(start:leaveBy:now:)` does.
 */
class NowNextEntriesTest {
    private val now = Instant.parse("2026-06-02T09:00:00Z")
    private val trip = "11111111-2222-3333-4444-555555555555"
    private val stop = "66666666-7777-8888-9999-aaaaaaaaaaaa"
    private val trips = mapOf(trip to NowNextTrip("Spring tour", "🧭", "#2DD4BF"))

    private fun plan(
        id: String,
        startsIn: Long,
        travel: Long? = null,
        trip: String = this.trip,
    ) = NowNextPlan(
        id = id,
        tripId = trip,
        stopId = stop,
        day = "2026-06-02",
        name = "Plan $id",
        start = now.epochSecond + startsIn,
        zoneId = "Europe/London",
        travelSeconds = travel,
        travelMode = if (travel == null) null else TravelMode.WALK,
    )

    @Test
    fun `the entries are the next plans of a trip the feed knows, with their words`() {
        val entries =
            NowNextEntries.of(
                listOf(plan("a", 3_600, travel = 840), plan("b", 7_200), plan("c", 1_800, trip = "unknown")),
                trips,
                now.epochSecond,
                Locale.UK,
                true,
            )
        assertEquals(listOf("a", "b"), entries.map { it.planID })
        val first = entries.first()
        assertEquals("Spring tour", first.tripName)
        assertEquals("🧭", first.tripEmoji)
        assertEquals("11:00", first.startText)
        assertEquals("Next · Plan a · 11:00", first.caption)
        // Leave by is the start less the walk, in whole minutes.
        assertEquals(first.start.minusSeconds(14 * 60), first.leaveBy)
        assertNull(entries[1].leaveBy)
        assertEquals("clearlist://list?id=$trip&stop=$stop&day=2026-06-02", NowNextEntries.link(first))
        assertNull(first.directionsLink, "No place with coordinates")
    }

    @Test
    fun `a plan with a place with coordinates has a directions link`() {
        val withPlace = plan("a", 3_600).copy(hasCoordinates = true)
        val entries = NowNextEntries.of(listOf(withPlace, plan("b", 7_200)), trips, now.epochSecond, Locale.UK, true)
        assertEquals("clearlist://directions?trip=$trip&plan=a", entries[0].directionsLink)
        assertNull(entries[1].directionsLink)
        assertEquals(
            "Next: Plan a 11:00",
            NowNextText.nextTitle("Plan a", withPlace.start, java.time.ZoneId.of("Europe/London"), Locale.UK, true),
        )
    }

    @Test
    fun `a plan more than thirty-six hours off is not an entry`() {
        assertEquals(emptyList(), NowNextEntries.of(listOf(plan("far", 37 * 3_600)), trips, now.epochSecond))
    }

    @Test
    fun `with a walk the words are Leave in, then Time to leave, then Starting now`() {
        val entry = NowNextEntries.of(listOf(plan("a", 3_600, travel = 840)), trips, now.epochSecond).single()
        assertIs<NowNext.Phase.LeaveIn>(NowNextEntries.phase(entry, now))
        val leave = checkNotNull(entry.leaveBy)
        assertEquals(leave.epochSecond, (NowNextEntries.phase(entry, now) as NowNext.Phase.LeaveIn).until)
        assertIs<NowNext.Phase.TimeToLeave>(NowNextEntries.phase(entry, leave))
        assertEquals(NowNext.Phase.StartingNow, NowNextEntries.phase(entry, entry.start))
    }

    @Test
    fun `without a walk it counts down to the start`() {
        val entry = NowNextEntries.of(listOf(plan("a", 3_600)), trips, now.epochSecond).single()
        assertEquals(NowNext.Phase.StartsIn(entry.start.epochSecond), NowNextEntries.phase(entry, now))
        assertEquals(NowNext.Phase.StartingNow, NowNextEntries.phase(entry, entry.start.plusSeconds(1)))
    }
}

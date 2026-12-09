package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.Place
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS TripStayTests (ClearlistTests/BookingImportTests.swift, same names): Add Stay's check-in and check-out
 * (F5 §3, docs/plans/designs/F5-trip-setup.md).
 */
class TripStayTest {
    private val johannesburg = ZoneId.of("Africa/Johannesburg")
    private val hotel =
        Place(
            name = "Hotel A",
            address = "Sandton, Johannesburg",
            latitude = -26.107,
            longitude = 28.057,
            appleMapsId = null,
            timeZoneId = "Africa/Johannesburg",
        )
    private val week =
        listOf("2027-03-01", "2027-03-02", "2027-03-03", "2027-03-04", "2027-03-05", "2027-03-06", "2027-03-07", "2027-03-08")

    @Test
    fun aStayIsACheckInAndACheckOutAsImportNamesThem() {
        val drafts = TripStay.drafts(" Hotel A ", hotel, "2027-03-01", "2027-03-04", johannesburg, "jnb")
        assertEquals(listOf("Check in: Hotel A", "Check out: Hotel A"), drafts.map { it.name })
        assertEquals(listOf(BookingRole.CHECK_IN, BookingRole.CHECK_OUT), drafts.map { it.role })
        assertTrue(drafts.all { it.kind == BookingKind.HOTEL && it.place == hotel && it.end == null && it.included })
        assertEquals(listOf("2027-03-01", "2027-03-04"), drafts.map { it.dayDate })
        // 15:00 and 11:00 in Johannesburg (UTC+2).
        assertEquals(listOf(1_803_906_000L, 1_804_150_800L), drafts.map { it.start })
        assertEquals(listOf(900, 660), drafts.map { it.minute })
        assertTrue(TripStay.drafts("  ", hotel, "2027-03-01", "2027-03-04", johannesburg, "jnb").isEmpty())
        assertEquals("Check in: Hotel A", TripStay.checkInName("Hotel A"))
        assertEquals("Check out: Hotel A", TripStay.checkOutName("Hotel A"))
    }

    @Test
    fun aStayIsProposedFromTheLastCheckOut() {
        assertEquals(DateRangePick("2027-03-01", "2027-03-08", proposed = true), TripStay.proposal(week, emptyList()))
        val plans =
            listOf(
                "Check in: Hotel A" to "2027-03-01",
                "Check out: Hotel A" to "2027-03-04",
                "Check out: Elsewhere" to "2027-03-20",
                "Check out: Untimed" to null,
                "Dinner" to "2027-03-06",
            )
        assertEquals(DateRangePick("2027-03-04", "2027-03-08", proposed = true), TripStay.proposal(week, plans))
        // A stay that checks out on the stop's last day leaves only that day: a tap on a later one is needed.
        assertEquals(
            DateRangePick("2027-03-08", null, proposed = true),
            TripStay.proposal(week, listOf("Check out: Hotel B" to "2027-03-08")),
        )
        assertNull(TripStay.proposal(emptyList(), emptyList()))
    }

    @Test
    fun aStayNeedsANightInsideTheStop() {
        assertTrue(TripStay.canAdd(DateRangePick("2027-03-01", "2027-03-04"), week))
        assertTrue(TripStay.canAdd(DateRangePick("2027-03-04", "2027-03-08", proposed = true), week))
        assertFalse(TripStay.canAdd(DateRangePick("2027-03-04", "2027-03-04"), week))
        assertFalse(TripStay.canAdd(DateRangePick("2027-03-04", null), week))
        assertFalse(TripStay.canAdd(DateRangePick("2027-03-07", "2027-03-10"), week))
        assertFalse(TripStay.isInside(DateRangePick("2027-03-07", "2027-03-10"), week))
        assertTrue(TripStay.isInside(DateRangePick("2027-03-04", null), week))
        assertFalse(TripStay.canAdd(DateRangePick("2027-03-01", "2027-03-04"), emptyList()))
    }
}

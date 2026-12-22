package com.mwbm.clearlist.feature.trip

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.BookedPlan
import com.mwbm.clearlist.core.featureslogic.BookingEdit
import com.mwbm.clearlist.core.featureslogic.BookingFieldChange
import com.mwbm.clearlist.core.featureslogic.StayPlanner
import com.mwbm.clearlist.core.featureslogic.StayTravel
import com.mwbm.clearlist.core.featureslogic.TripCopyCounts
import com.mwbm.clearlist.core.featureslogic.TripCopyLeftOut
import com.mwbm.clearlist.core.featureslogic.TripHubMoney
import com.mwbm.clearlist.core.featureslogic.TripHubPlan
import com.mwbm.clearlist.core.featureslogic.TripHubSpending
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.Locale

/** Ports of iOS `TripHubTextTests`: what V2's trip screens say and decide (P7-1 to P7-4). */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB")
class TripHubTextTest {
    private val gb = Locale.UK
    private val text = TripHubText(ApplicationProvider.getApplicationContext<Context>().resources, gb)

    private fun epoch(value: String): Long = Instant.parse(value).epochSecond

    @Test
    fun `cancel by names its zone and says when it was assumed`() {
        val now = epoch("2027-04-01T12:00:00Z")
        val later = checkNotNull(text.cancelBy("2027-05-01 18:00 Europe/Rome", now))
        assertTrue(later, later.startsWith("Cancel by Sat"))
        assertTrue(later, later.endsWith("18:00 (Rome time)"))
        val assumed = checkNotNull(text.cancelBy("2027-04-03 Europe/London assumed", now))
        assertTrue(assumed, assumed.endsWith("(London time, assumed): 2 days left"))
        val passed = checkNotNull(text.cancelBy("2027-03-01 Europe/London", now))
        assertTrue(passed, passed.startsWith("Cancel-by date passed"))
        assertNull(text.cancelBy(null, now))
        assertNull(text.cancelBy("soon", now))
    }

    @Test
    fun `a stay is one booking and cancelled ones stay listed`() {
        val plans =
            listOf(
                TripHubPlan(id = "c", name = "Check out: Hotel Roma", day = "2027-05-04", booking = true),
                TripHubPlan(id = "b", name = "Check in: Hotel Roma", day = "2027-05-01", booking = true),
                TripHubPlan(id = "a", name = "Flight BA 2490", day = "2027-05-01", start = 1, bookingRef = "XK42QP", cancelled = true),
                TripHubPlan(id = "d", name = "Walk", day = "2027-05-02"),
            )
        val bookings = TripHubText.bookings(plans)
        assertEquals(listOf("a", "b"), bookings.map { it.id })
        assertTrue(bookings[0].cancelled)
    }

    @Test
    fun `spending never adds bills to costs and says when over`() {
        val over =
            TripHubSpending(
                currency = "GBP",
                budgetMinor = 1000,
                bookedMinor = 1200,
                billedMinor = 300,
                leftAtMostMinor = -200,
                over = true,
            )
        assertEquals(
            listOf("Budget £10.00", "Costs on plans £12.00", "Bills £3.00", "Over budget by at least £2.00"),
            text.spending(over),
        )
        val none =
            TripHubSpending(currency = "GBP", budgetMinor = null, bookedMinor = 0, billedMinor = 500, leftAtMostMinor = null, over = false)
        assertEquals(listOf("Bills £5.00"), text.spending(none))
        assertNull(text.unknownAmounts(0))
    }

    @Test
    fun `typed travellers and budget`() {
        assertEquals(Typed(null), TripHubText.typedTravellers(""))
        assertEquals(Typed(4), TripHubText.typedTravellers(" 4 "))
        assertNull(TripHubText.typedTravellers("0"))
        assertNull(TripHubText.typedTravellers("100"))
        assertEquals(Typed(null), TripHubText.typedBudget("", "GBP", gb))
        assertEquals(Typed(TripHubMoney(1250, "GBP")), TripHubText.typedBudget("12.50", "GBP", gb))
        assertNull(TripHubText.typedBudget("0", "GBP", gb))
        assertNull(TripHubText.typedBudget("lots", "GBP", gb))
    }

    @Test
    fun `change values read as a person writes`() {
        assertEquals("£26.00", text.value("cost", "2600 GBP"))
        val start = text.value("start", "2027-05-01 15:40 Europe/Rome")
        assertTrue(start, start.endsWith("15:40 (Rome time)"))
        assertEquals("Not set", text.value("place", null))
        assertEquals("BA 2490", text.value("number", "BA 2490"))
    }

    /** Accepting one change can move another: the row shows what it replaces now, and who edited it as first told. */
    @Test
    fun `change rows follow the plan after an accept`() {
        val start = BookingFieldChange("start", "2027-05-01 10:00", "2027-05-01 11:00", "no")
        val end = BookingFieldChange("end", "2027-05-01 12:00", "2027-05-01 14:00", "no")
        val cost = BookingFieldChange("cost", "100 GBP", "200 GBP", "yes")
        val movedEnd = BookingFieldChange("end", "2027-05-01 13:00", "2027-05-01 14:00", "yes")
        val rows = TripHubText.rows(listOf(start, end, cost), listOf(movedEnd), mapOf("start" to ChangeState.UPDATED))
        assertEquals(listOf(ChangeState.UPDATED, ChangeState.OFFERED, ChangeState.ALREADY), rows.map { it.state })
        assertEquals("2027-05-01 13:00", rows[1].change.old)
        assertEquals("no", rows[1].change.byHand)
        val edit =
            BookingEdit(plan = BookedPlan(name = "x"), applied = listOf("start"), already = listOf("cost"), kept = listOf("end"))
        assertEquals(
            listOf(ChangeState.UPDATED, ChangeState.ALREADY, ChangeState.KEPT),
            listOf("start", "cost", "end").map { TripHubText.state(it, edit) },
        )
    }

    @Test
    fun `what a copy leaves behind`() {
        assertEquals(
            "1 booking reference (from the old booking)",
            text.leftOut(TripCopyLeftOut("bookingReferences", "oldBooking", 1)),
        )
        assertEquals("2 people (other people aren't copied)", text.leftOut(TripCopyLeftOut("members", "people", 2)))
        assertNull(text.leftOut(TripCopyLeftOut("providerIDs", "oldTrip", 3)))
        assertEquals(listOf("2 plans", "1 idea"), text.counts(TripCopyCounts(lists = 3, plans = 2, places = 1)))
    }

    @Test
    fun `typed times are read as 24 hour times`() {
        assertEquals("09:00", TripHubText.clock("9:00"))
        assertEquals("15:30", TripHubText.clock(" 15.30 "))
        assertNull(TripHubText.clock("3pm"))
        assertNull(TripHubText.clock("24:00"))
    }

    @Test
    fun `estimates take the quicker of walking and a ride`() {
        assertEquals(0, StayPlanner.estimatedMinutes(0.0, null))
        assertEquals(7, StayPlanner.estimatedMinutes(400.0, null)) // 520 m on foot
        assertEquals(45, StayPlanner.estimatedMinutes(10_000.0, null)) // 13 km: 40 min and 5
        assertEquals("45 min", text.duration(45))
        assertEquals("2 h", text.duration(120))
        assertEquals("2 h 15 min", text.duration(135))
        assertEquals(
            listOf("About 30 min of travel, estimated from straight-line distances", "1 journey's time is unknown"),
            text.travel(StayTravel(knownMinutes = 0, estimatedMinutes = 30, unknownLegs = 1)),
        )
    }
}

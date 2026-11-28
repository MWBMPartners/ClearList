package com.mwbm.clearlist.feature.itemdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * A plan's Item Details on its view model, over Room and the real engine (ViewsPlanDetailsSection.swift; design §6.3, §7): the
 * Plan section shows for an item of a trip's stop, and each setter stores the plan fields as iOS's setters do, re-flowing later
 * plans of the day.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class PlanDetailsViewModelTest : ItemDetailTestBase() {
    private val london = ZoneId.of("Europe/London")
    private val days = listOf("2026-06-01", "2026-06-02", "2026-06-03")
    private val place = Place("London", "England", 51.5, -0.12, null, "Europe/London")

    private val stop =
        ClearList(
            id = id(40),
            name = "London",
            layout = TripLayout.ITINERARY,
            eventDate = TripTime.noon(days.first(), london),
            eventEndDate = TripTime.noon(days.last(), london),
            place = place,
            eventPlace = "London",
            createdAt = t0,
            updatedAt = t0,
        )

    private fun at(
        day: String,
        minute: Int,
    ): Instant = checkNotNull(TripTime.instant(day, minute, london))

    private fun plan(
        n: Int,
        name: String,
        day: String?,
        minute: Int?,
        duration: Int? = null,
        order: Int = n,
    ) = ListItem(
        id = id(50 + n),
        name = name,
        sortOrder = order,
        dayDate = day,
        startAt = minute?.let { at(day ?: days.first(), it) },
        durationMinutes = duration,
        createdAt = t0,
    )

    private val museum = plan(1, "Museum", days[0], 540, 60, 0)
    private val lunch = plan(2, "Lunch", days[0], 600, 60, 1)
    private val idea = plan(3, "Walk", null, null)

    private suspend fun TestScope.plans(open: ListItem = museum): Sheet =
        sheet(stop, open, listOf(museum, lunch, idea).filter { it.id != open.id }).also { runCurrent() }

    private suspend fun Sheet.stored(item: ListItem): ListItem = store.items(stop.key).first { it.id == item.id }

    @Test
    fun `an item of a trip's stop is a plan, a list item is not`() =
        runTest {
            val sheet = plans()
            assertTrue(sheet.state.isPlan)
            assertEquals(
                3,
                sheet.state.trip!!
                    .items
                    .getValue(stop.id)
                    .size,
            )
            val plain = sheet(groceries, milk)
            assertFalse(plain.state.isPlan)
        }

    @Test
    fun `changing the day moves the plan there and reflows the day`() =
        runTest {
            val sheet = plans(idea)
            sheet.vm.setPlanTimed(true)
            runCurrent()
            sheet.vm.setPlanDay(days[0])
            runCurrent()
            val moved = sheet.stored(idea)
            assertEquals(days[0], moved.dayDate)
            // 09:00 on its day (Time on), then it takes the day's order; the museum (09:00-10:00) is not pushed.
            assertEquals(at(days[0], 540), moved.startAt)
            sheet.vm.setPlanDay(null)
            runCurrent()
            assertNull(sheet.stored(idea).dayDate)
        }

    @Test
    fun `a later start pushes the plans after it, and Time off clears the time`() =
        runTest {
            val sheet = plans()
            sheet.vm.setPlanStart(630)
            runCurrent()
            assertEquals(at(days[0], 630), sheet.stored(museum).startAt)
            // 10:30 to 12:00 starts after Lunch (10:00), which nothing pushes; the day reads in time order.
            assertEquals(at(days[0], 600), sheet.stored(lunch).startAt)
            sheet.vm.setPlanTimed(false)
            runCurrent()
            val untimed = sheet.stored(museum)
            assertNull(untimed.startAt)
            assertNull(untimed.durationMinutes)
        }

    @Test
    fun `length, end and duration are stored one at a time`() =
        runTest {
            val sheet = plans()
            sheet.vm.setPlanLength(1)
            runCurrent()
            assertEquals(at(days[0], 600), sheet.stored(museum).endAt)
            assertNull(sheet.stored(museum).durationMinutes)
            sheet.vm.setPlanEnd(570)
            runCurrent()
            assertEquals(at(days[0], 570), sheet.stored(museum).endAt)
            sheet.vm.setPlanLength(2)
            runCurrent()
            assertEquals(30, sheet.stored(museum).durationMinutes)
            assertNull(sheet.stored(museum).endAt)
            sheet.vm.setPlanDuration(90)
            runCurrent()
            assertEquals(90, sheet.stored(museum).durationMinutes)
            sheet.vm.setPlanLength(0)
            runCurrent()
            assertNull(sheet.stored(museum).durationMinutes)
        }

    @Test
    fun `place, booking reference and cost are stored as iOS bounds them`() =
        runTest {
            val noted = museum.copy(notes = "📍 Great Russell St")
            val sheet = sheet(stop, noted, listOf(lunch)).also { runCurrent() }
            val found = Place("British Museum", "Great Russell Street", 51.52, -0.127, null, "Europe/London")
            sheet.vm.setPlanPlace(found)
            sheet.vm.setPlanBookingRef("ABC123")
            sheet.vm.setPlanCost("24.50", "GBP")
            runCurrent()
            val saved = sheet.stored(noted)
            assertEquals("British Museum", saved.place?.name)
            // The "📍" note stood for the place not found yet; the place replaces it.
            assertNull(saved.notes)
            assertEquals("ABC123", saved.bookingRef)
            assertEquals(2450L, saved.costMinor)
            assertEquals("GBP", saved.currency)
            sheet.vm.setPlanCost("24.123", "GBP")
            runCurrent()
            assertEquals(2450L, sheet.stored(noted).costMinor)
            sheet.vm.setPlanCost("", "GBP")
            sheet.vm.setPlanBookingRef("")
            sheet.vm.setPlanPlace(null)
            runCurrent()
            val cleared = sheet.stored(noted)
            assertTrue(cleared.costMinor == null && cleared.currency == null && cleared.bookingRef == null && cleared.place == null)
        }

    @Suppress("unused")
    private val unused: UUID = id(0)
}

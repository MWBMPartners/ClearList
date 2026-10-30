package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.DetectedTrip
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.TravelDetection
import com.mwbm.clearlist.core.model.TripType
import com.mwbm.clearlist.core.model.WeatherCategory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Trips from the calendar (iOS `TravelDetectionService`) over a calendar and a trip store of the test's. */
class TravelDetectionServiceTest {
    private val london = ZoneId.of("Europe/London")
    private val now = Instant.parse("2026-10-30T12:00:00Z")
    private val calendar = FakeCalendarEvents()
    private val store = TripsInMemory()
    private val service = TravelDetectionService(calendar, store, { now }, { london })

    private fun event(
        id: String?,
        title: String,
        location: String? = null,
        daysAhead: Long = 13,
        allDay: Boolean = false,
    ) = CalendarEvent(
        id = id,
        title = title,
        location = location,
        notes = null,
        start = now.plusSeconds(daysAhead * 86_400),
        end = now.plusSeconds((daysAhead + 4) * 86_400),
        isAllDay = allDay,
    )

    /** The trips Home's card reads, kept in memory. */
    private class TripsInMemory : HomeCardsStore {
        val trips = MutableStateFlow<List<DetectedTrip>>(emptyList())

        override fun latestReceipt(): Flow<Receipt?> = flowOf(null)

        override fun pendingTrips(): Flow<List<DetectedTrip>> = trips.map { all -> all.filter { !it.isDismissed && !it.isConvertedToList } }

        override suspend fun saveTrip(trip: DetectedTrip) {
            trips.value = trips.value.filter { it.id != trip.id } + trip
        }

        override suspend fun addUnseenCalendarTrips(trips: List<DetectedTrip>): List<DetectedTrip> {
            val unseen =
                TravelDetection.unseenTrips(
                    trips,
                    this.trips.value
                        .mapNotNull { it.calendarEventId }
                        .toSet(),
                )
            this.trips.value += unseen
            return unseen
        }

        override suspend fun dismissTrip(id: UUID) {
            trips.value = trips.value.map { if (it.id == id) it.copy(isDismissed = true) else it }
        }

        override suspend fun markTripConverted(
            id: UUID,
            listId: UUID,
        ) {
            trips.value = trips.value.map { if (it.id == id) it.copy(isConvertedToList = true, convertedListId = listId) else it }
        }
    }

    @Test
    fun `without calendar access nothing is read or found`() =
        runTest {
            calendar.events += event("1", "Flight to Lisbon")
            assertEquals(emptyList(), service.scanCalendar())
            assertEquals(0, service.scanAndSave())
            assertTrue(calendar.windows.isEmpty())
        }

    @Test
    fun `the next sixty days' travel events become trips with iOS's guesses`() =
        runTest {
            calendar.access = true
            calendar.events += event("1", "Flight to Lisbon")
            calendar.events += event("2", "Dentist")
            calendar.events += event("3", "Ski trip to Chamonix", daysAhead = 40)

            val trips = service.scanCalendar()

            assertEquals(now..Instant.parse("2026-12-29T12:00:00Z"), calendar.windows.single())
            assertEquals(listOf("Lisbon", "Chamonix"), trips.map { it.destination })
            assertEquals(listOf("1", "3"), trips.map { it.calendarEventId })
            assertEquals(TripType.SKI, trips[1].tripType)
            assertEquals(WeatherCategory.COLD, trips[1].weatherCategory)
            assertTrue(trips.all { it.source == "calendar" && it.detectedAt == now })
        }

    /** iOS Cycle1HomeTests `dismissedAndConvertedTripsAreNotSuggestedAgain`, through the scan that saves. */
    @Test
    fun `each event is saved once, and dismissed or converted trips aren't suggested again`() =
        runTest {
            calendar.access = true
            calendar.events += event("1", "Flight to Lisbon")
            calendar.events += event("2", "Hotel in Paris")
            // A repeating event's occurrences share its id.
            calendar.events += event("2", "Hotel in Paris", daysAhead = 20)
            calendar.events += event(null, "Trip to Rome")

            assertEquals(2, service.scanAndSave())
            val saved = store.trips.value
            assertEquals(listOf("1", "2"), saved.map { it.calendarEventId })

            store.dismissTrip(saved[0].id)
            store.markTripConverted(saved[1].id, UUID.randomUUID())
            calendar.events += event("4", "Flight to Madrid")
            assertEquals(1, service.scanAndSave())
            assertEquals(0, service.scanAndSave())
            assertEquals(listOf("4"), store.pendingTrips().first().map { it.calendarEventId })
        }
}

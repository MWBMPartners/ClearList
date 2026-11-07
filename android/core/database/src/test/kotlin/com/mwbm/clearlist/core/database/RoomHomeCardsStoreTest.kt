package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.DetectedTrip
import com.mwbm.clearlist.core.featureslogic.Receipt
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Home's cards over Room: the newest receipt follows new receipts; a dismissed or converted trip stops being offered. */
@RunWith(AndroidJUnit4::class)
class RoomHomeCardsStoreTest : DatabaseTest() {
    private val store by lazy { RoomHomeCardsStore(db) }

    private suspend fun save(receipt: Receipt) = db.receiptDao().save(receipt.toEntity(), emptyList())

    @Test
    fun `the latest receipt is the one with the newest date, and follows new receipts`() =
        runTest {
            store.latestReceipt().test {
                assertNull(awaitItem())
                save(Receipt(id = id(1), storeName = "Tesco", receiptDate = T0, total = 5.0))
                assertEquals("Tesco", awaitItem()?.storeName)
                // Saved later but dated earlier: still Tesco.
                save(Receipt(id = id(2), storeName = "Aldi", receiptDate = T0.minusSeconds(60), total = 2.0))
                assertEquals(id(1), awaitItem()?.id)
                save(Receipt(id = id(3), storeName = "Lidl", receiptDate = T0.plusSeconds(60), total = 2.0))
                assertEquals("Lidl", awaitItem()?.storeName)
            }
        }

    @Test
    fun `a trip from a shared booking is kept as given, and saving it again updates it`() =
        runTest {
            val rome =
                DetectedTrip(
                    id = id(3),
                    destination = "Rome",
                    startDate = T0,
                    endDate = T0.plusSeconds(5 * 86_400),
                    tripTypeRaw = "city",
                    weatherCategoryRaw = "mild",
                    source = "shareSheet",
                    detectedAt = T0,
                    rawText = "Flight to Rome",
                )
            store.saveTrip(rome)
            assertEquals(listOf(rome), db.detectedTripDao().all().map { it.toDomain() })
            store.saveTrip(rome.copy(isConvertedToList = true, convertedListId = id(9)))
            assertEquals(
                id(9),
                db
                    .detectedTripDao()
                    .all()
                    .single()
                    .convertedListID,
            )
        }

    @Test
    fun `a dismissed or converted trip is no longer pending, and records the list made from it`() =
        runTest {
            val dao = db.detectedTripDao()
            val paris = DetectedTrip(id = id(1), destination = "Paris", startDate = T0, endDate = T0.plusSeconds(86_400), detectedAt = T0)
            val rome = paris.copy(id = id(2), destination = "Rome", startDate = T0.plusSeconds(3_600))
            dao.upsert(rome.toEntity())
            dao.upsert(paris.toEntity())
            store.pendingTrips().test {
                assertEquals(listOf("Paris", "Rome"), awaitItem().map { it.destination })
                store.dismissTrip(paris.id)
                assertEquals(listOf("Rome"), awaitItem().map { it.destination })
                store.markTripConverted(rome.id, id(9))
                assertTrue(awaitItem().isEmpty())
            }
            val stored = dao.all().associateBy { it.id }
            assertTrue(stored.getValue(paris.id).isDismissed)
            assertTrue(stored.getValue(rome.id).isConvertedToList)
            assertEquals(id(9), stored.getValue(rome.id).convertedListID)
        }

    /** iOS Cycle1HomeTests `dismissedAndConvertedTripsAreNotSuggestedAgain`, on Room. */
    @Test
    fun `dismissed and converted trips are not suggested again`() =
        runTest {
            fun trip(
                eventId: String?,
                dismissed: Boolean = false,
                converted: Boolean = false,
            ) = DetectedTrip(
                destination = "Paris",
                startDate = T0,
                endDate = T0,
                calendarEventId = eventId,
                isDismissed = dismissed,
                isConvertedToList = converted,
            )
            store.saveTrip(trip("dismissed", dismissed = true))
            store.saveTrip(trip("converted", converted = true))
            store.saveTrip(trip("pending"))

            val recurring = trip("new")
            val scanned = listOf(trip("dismissed"), trip("converted"), trip("pending"), recurring, trip("new"), trip(null))
            val unseen = store.addUnseenCalendarTrips(scanned)

            assertEquals(listOf(recurring), unseen)
            assertEquals(4, db.detectedTripDao().all().size)
            assertEquals(
                listOf("pending", "new"),
                db
                    .detectedTripDao()
                    .all()
                    .map { it.toDomain() }
                    .filter {
                        !it.isDismissed &&
                            !it.isConvertedToList
                    }.map { it.calendarEventId },
            )
            // Scanned again, nothing new.
            assertTrue(store.addUnseenCalendarTrips(scanned).isEmpty())
        }
}

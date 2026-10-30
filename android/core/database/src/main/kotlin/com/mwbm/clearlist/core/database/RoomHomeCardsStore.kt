package com.mwbm.clearlist.core.database

import com.mwbm.clearlist.core.data.HomeCardsStore
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import androidx.room3.withWriteTransaction
import com.mwbm.clearlist.core.featureslogic.DetectedTrip
import com.mwbm.clearlist.core.featureslogic.TravelDetection
import com.mwbm.clearlist.core.featureslogic.Receipt
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

/** Home's cards on Room: the newest receipt and the pending trips, as `Flow`s over their DAO queries. */
public class RoomHomeCardsStore(
    private val db: ClearlistDatabase,
) : HomeCardsStore {
    private val receiptDao = db.receiptDao()
    private val tripDao = db.detectedTripDao()

    override fun latestReceipt(): Flow<Receipt?> = receiptDao.observeLatestReceipt().map { it?.toDomain() }

    override fun pendingTrips(): Flow<List<DetectedTrip>> = tripDao.observePending().map { rows -> rows.map { it.toDomain() } }

    override suspend fun saveTrip(trip: DetectedTrip) {
        tripDao.upsert(trip.toEntity())
    }

    override suspend fun addUnseenCalendarTrips(trips: List<DetectedTrip>): List<DetectedTrip> =
        db.withWriteTransaction {
            val unseen = TravelDetection.unseenTrips(trips, tripDao.calendarEventIds().toSet())
            for (trip in unseen) tripDao.upsert(trip.toEntity())
            unseen
        }

    override suspend fun dismissTrip(id: UUID) {
        tripDao.dismiss(id)
    }

    override suspend fun markTripConverted(
        id: UUID,
        listId: UUID,
    ) {
        tripDao.markConverted(id, listId)
    }
}

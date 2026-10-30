package com.mwbm.clearlist.core.database

import com.mwbm.clearlist.core.data.HomeCardsStore
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.DetectedTrip
import com.mwbm.clearlist.core.featureslogic.Receipt
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

/** Home's cards on Room: the newest receipt and the pending trips, as `Flow`s over their DAO queries. */
public class RoomHomeCardsStore(
    db: ClearlistDatabase,
) : HomeCardsStore {
    private val receiptDao = db.receiptDao()
    private val tripDao = db.detectedTripDao()

    override fun latestReceipt(): Flow<Receipt?> = receiptDao.observeLatestReceipt().map { it?.toDomain() }

    override fun pendingTrips(): Flow<List<DetectedTrip>> = tripDao.observePending().map { rows -> rows.map { it.toDomain() } }

    override suspend fun saveTrip(trip: DetectedTrip) {
        tripDao.upsert(trip.toEntity())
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

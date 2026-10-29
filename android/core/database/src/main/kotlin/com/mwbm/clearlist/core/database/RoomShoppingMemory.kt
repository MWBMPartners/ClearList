package com.mwbm.clearlist.core.database

import androidx.room3.withWriteTransaction
import com.mwbm.clearlist.core.data.AisleMemoryStore
import com.mwbm.clearlist.core.data.PurchaseHistoryStore
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.AisleMemory
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.PurchaseHistory
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.featureslogic.ShoppingPath

/** The purchase history on Room (iOS `PurchaseHistory` rows). */
public class RoomPurchaseHistoryStore(
    db: ClearlistDatabase,
) : PurchaseHistoryStore {
    private val dao = db.purchaseHistoryDao()

    override suspend fun records(itemName: String): List<PurchaseRecord> = dao.records(PurchaseHistory.key(itemName)).map { it.toDomain() }

    override suspend fun all(): List<PurchaseRecord> = dao.all().map { it.toDomain() }

    override suspend fun save(record: PurchaseRecord) {
        dao.upsert(record.toEntity())
    }

    override suspend fun delete(record: PurchaseRecord) {
        dao.delete(record.id)
    }
}

/** The learned store routes on Room (iOS `AisleMemoryService`). */
public class RoomAisleMemoryStore(
    private val db: ClearlistDatabase,
) : AisleMemoryStore {
    private val dao = db.aisleMemoryDao()

    override suspend fun learnedLayout(storeName: String): LearnedStoreLayout? = dao.layout(AisleMemory.normalize(storeName))?.toDomain()

    /**
     * The trip, the pruning and the relearning in one write transaction (iOS `recordPath`, `pruneOldRecords` and
     * `rebuildLayout`): the store's layout row is updated in place, so it keeps one route.
     */
    override suspend fun recordPath(path: ShoppingPath) {
        val store = AisleMemory.normalize(path.storeName)
        if (store.isEmpty()) return
        db.withWriteTransaction {
            dao.upsertPath(path.copy(storeName = store).toEntity())
            dao.prunePaths(store, AisleMemory.TRIPS_KEPT)
            val learned = AisleMemory.learn(store, dao.paths(store).map { it.toDomain() }, path.recordedAt) ?: return@withWriteTransaction
            val existing = dao.layout(store)
            dao.upsertLayout(if (existing != null) learned.toEntity(existing.id) else learned.toEntity())
        }
    }
}

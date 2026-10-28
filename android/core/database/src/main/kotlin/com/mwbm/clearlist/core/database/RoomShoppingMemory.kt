package com.mwbm.clearlist.core.database

import com.mwbm.clearlist.core.data.AisleMemoryStore
import com.mwbm.clearlist.core.data.PurchaseHistoryStore
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.AisleMemory
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.PurchaseHistory
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord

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

/** The learned store routes on Room (iOS `AisleMemoryService.learnedLayout(for:)`). */
public class RoomAisleMemoryStore(
    db: ClearlistDatabase,
) : AisleMemoryStore {
    private val dao = db.aisleMemoryDao()

    override suspend fun learnedLayout(storeName: String): LearnedStoreLayout? = dao.layout(AisleMemory.normalize(storeName))?.toDomain()
}

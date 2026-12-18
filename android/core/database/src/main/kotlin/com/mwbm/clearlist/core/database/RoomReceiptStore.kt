package com.mwbm.clearlist.core.database

import com.mwbm.clearlist.core.data.ReceiptStore
import com.mwbm.clearlist.core.database.entity.itemEntities
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.Receipt
import kotlinx.coroutines.flow.first
import java.util.UUID

/** Receipts saved from the review screen, on Room (iOS inserts the `Receipt` and its `ReceiptItem`s and saves). */
public class RoomReceiptStore(
    db: ClearlistDatabase,
) : ReceiptStore {
    private val dao = db.receiptDao()

    override suspend fun save(receipt: Receipt) {
        dao.save(receipt.toEntity(), receipt.itemEntities())
    }

    override suspend fun contains(id: UUID): Boolean = dao.exists(id)

    override suspend fun receipt(id: UUID): Receipt? = dao.receipt(id)?.toDomain()

    override suspend fun all(): List<Receipt> = dao.observeReceipts().first().map { it.toDomain() }

    override suspend fun delete(id: UUID) {
        dao.delete(id)
    }

    override suspend fun setNutrition(
        id: UUID,
        estimatedTotalCalories: Double,
    ): Boolean = dao.setNutrition(id, estimatedTotalCalories) > 0
}

package com.mwbm.clearlist.core.database

import com.mwbm.clearlist.core.data.AnalyticsStore
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LoyaltyCard
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.util.UUID

/**
 * The Analytics tab's and Receipts screens' reads on Room. Each `Flow` re-reads only when its own tables change
 * (Room's invalidation tracker), so editing a list never recomputes the charts, as iOS refreshes only for saves that
 * touch analytics models (`AnalyticsService.touchesAnalyticsData`).
 */
public class RoomAnalyticsStore(
    db: ClearlistDatabase,
) : AnalyticsStore {
    private val receiptDao = db.receiptDao()
    private val cardDao = db.loyaltyCardDao()
    private val householdDao = db.householdMemberDao()
    private val basketDao = db.trackedBasketDao()
    private val historyDao = db.purchaseHistoryDao()

    override fun receipts(): Flow<List<Receipt>> =
        receiptDao
            .observeReceipts()
            .map { rows ->
                rows.map {
                    it.toDomain()
                }
            }.distinctUntilChanged()

    override fun receipt(id: UUID): Flow<Receipt?> = receiptDao.observeReceipt(id).map { it?.toDomain() }.distinctUntilChanged()

    override fun loyaltyCards(): Flow<List<LoyaltyCard>> =
        cardDao
            .observeOldestFirst()
            .map { rows ->
                rows.map {
                    it.toDomain()
                }
            }.distinctUntilChanged()

    override fun householdMembers(): Flow<List<HouseholdMember>> =
        householdDao.observeAll().map { rows -> rows.map { it.toDomain() } }.distinctUntilChanged()

    override fun trackedBasketCount(): Flow<Int> = basketDao.observeCount().distinctUntilChanged()

    override fun purchaseHistory(): Flow<List<PurchaseRecord>> =
        historyDao.observeAll().map { rows -> rows.map { it.toDomain() } }.distinctUntilChanged()

    override suspend fun receiptsBetween(
        from: Instant,
        to: Instant,
    ): List<Receipt> = receiptDao.receiptsBetween(from, to).map { it.toDomain() }

    override suspend fun deleteReceipt(id: UUID) {
        receiptDao.delete(id)
    }
}

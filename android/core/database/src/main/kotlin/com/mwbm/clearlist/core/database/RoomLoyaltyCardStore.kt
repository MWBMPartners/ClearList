package com.mwbm.clearlist.core.database

import com.mwbm.clearlist.core.data.LoyaltyCardStore
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.model.LoyaltyCard
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.UUID

/** The loyalty cards on Room (iOS `LoyaltyCard` rows), the table Analytics and the receipt review read too. */
public class RoomLoyaltyCardStore(
    db: ClearlistDatabase,
) : LoyaltyCardStore {
    private val dao = db.loyaltyCardDao()

    /** Room tells of every write to the table; the cards are told only when they change. */
    override fun cards(): Flow<List<LoyaltyCard>> = dao.observeAll().map { rows -> rows.map { it.toDomain() } }.distinctUntilChanged()

    override suspend fun save(card: LoyaltyCard) {
        dao.upsert(card.toEntity())
    }

    override suspend fun delete(id: UUID): Boolean = dao.delete(id) > 0
}

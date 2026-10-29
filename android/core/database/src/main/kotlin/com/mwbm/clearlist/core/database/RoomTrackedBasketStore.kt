package com.mwbm.clearlist.core.database

import com.mwbm.clearlist.core.data.TrackedBasketStore
import com.mwbm.clearlist.core.database.entity.itemEntities
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.TrackedBasket
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.UUID

/**
 * The tracked baskets on Room. A basket is saved with its items in one transaction (written in their order, which is
 * the order they read back in); deleting it deletes them (the foreign key's cascade, iOS's `.cascade` rule).
 */
public class RoomTrackedBasketStore(
    db: ClearlistDatabase,
) : TrackedBasketStore {
    private val dao = db.trackedBasketDao()

    override fun baskets(): Flow<List<TrackedBasket>> =
        dao.observeBaskets().map { rows -> rows.map { it.toDomain() } }.distinctUntilChanged()

    override fun basket(id: UUID): Flow<TrackedBasket?> = dao.observeBasket(id).map { it?.toDomain() }.distinctUntilChanged()

    override suspend fun save(basket: TrackedBasket) {
        dao.save(basket.toEntity(), basket.itemEntities())
    }

    override suspend fun delete(id: UUID) {
        dao.delete(id)
    }
}

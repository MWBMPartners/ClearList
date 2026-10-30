package com.mwbm.clearlist.core.database

import com.mwbm.clearlist.core.data.StoreLocationStore
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.StoreGeofences
import com.mwbm.clearlist.core.model.StoreLocation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.util.UUID

/** The saved stores on Room (iOS `StoreLocation` rows), in iOS's order: the most recently visited first, never-visited last. */
public class RoomStoreLocationStore(
    db: ClearlistDatabase,
) : StoreLocationStore {
    private val dao = db.storeLocationDao()

    /** Room tells of every write to the table; the stores are told only when they change. */
    override fun stores(): Flow<List<StoreLocation>> =
        dao
            .observeAll()
            .map { rows ->
                ordered(rows.map { it.toDomain() })
            }.distinctUntilChanged()

    override suspend fun all(): List<StoreLocation> = ordered(dao.all().map { it.toDomain() })

    override suspend fun store(id: UUID): StoreLocation? = dao.store(id)?.toDomain()

    override suspend fun add(store: StoreLocation) {
        dao.upsert(store.toEntity())
    }

    override suspend fun delete(ids: Collection<UUID>) {
        if (ids.isNotEmpty()) dao.delete(ids.toList())
    }

    override suspend fun setLinkedList(
        id: UUID,
        listId: UUID?,
    ) {
        dao.setLinkedList(id, listId)
    }

    override suspend fun markVisited(
        id: UUID,
        at: Instant,
    ) {
        dao.markVisited(id, at)
    }

    private fun ordered(stores: List<StoreLocation>) = stores.sortedWith(StoreGeofences.ORDER)
}

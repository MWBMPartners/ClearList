package com.mwbm.clearlist.core.database

import com.mwbm.clearlist.core.data.NutritionCacheStore
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.model.NutritionCache
import java.util.UUID

/** The Open Food Facts cache behind `NutritionRepository`, on Room. */
public class RoomNutritionCacheStore(
    db: ClearlistDatabase,
) : NutritionCacheStore {
    private val dao = db.nutritionCacheDao()

    override suspend fun row(name: String): NutritionCache? = dao.row(name)?.toDomain()

    /** The newest row for each name, read in batches within SQLite's parameter limit (999 before SQLite 3.32, i.e. API 26–29). */
    override suspend fun rows(names: Set<String>): Map<String, NutritionCache> {
        val found = HashMap<String, NutritionCache>()
        for (batch in names.chunked(MAX_PARAMETERS)) {
            // Newest first, so the first row of each name wins.
            for (row in dao.rows(batch)) found.putIfAbsent(row.normalizedItemName, row.toDomain())
        }
        return found
    }

    override suspend fun replace(
        name: String,
        fresh: NutritionCache,
    ) {
        dao.replace(name, fresh.toEntity())
    }

    override suspend fun contains(id: UUID): Boolean = dao.contains(id)

    override suspend fun deleteAll() {
        dao.deleteAll()
    }

    private companion object {
        const val MAX_PARAMETERS = 999
    }
}

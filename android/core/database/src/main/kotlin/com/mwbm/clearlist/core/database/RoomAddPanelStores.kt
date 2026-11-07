package com.mwbm.clearlist.core.database

import androidx.room3.withWriteTransaction
import com.mwbm.clearlist.core.data.ReceiptSuggestionStore
import com.mwbm.clearlist.core.data.UserCustomItemStore
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.featureslogic.UserCustomItem
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Instant

/** The learned "Your Items" on Room (iOS `UserCustomItem`). */
public class RoomUserCustomItemStore(
    private val db: ClearlistDatabase,
) : UserCustomItemStore {
    private val dao = db.userCustomItemDao()

    override suspend fun forListType(listType: ListType): List<UserCustomItem> = dao.forListType(listType.raw).map { it.toDomain() }

    override fun observeForListType(listType: ListType): Flow<List<UserCustomItem>> =
        dao.observeForListType(listType.raw).map { rows -> rows.map { it.toDomain() } }

    override suspend fun learn(
        name: String,
        emoji: String,
        category: AisleCategory,
        listType: ListType,
        now: Instant,
    ) {
        // The read and the write together, so two quick adds of one name count twice rather than make two rows.
        db.withWriteTransaction {
            val known = dao.forListType(listType.raw).map { it.toDomain() }
            UserCustomItem.learn(name, emoji, category, listType, known, now)?.let { dao.upsert(it.toEntity()) }
        }
    }
}

/** The receipts the add panel suggests from, on Room. */
public class RoomReceiptSuggestionStore(
    db: ClearlistDatabase,
) : ReceiptSuggestionStore {
    private val dao = db.receiptDao()

    override suspend fun linesContaining(
        key: String,
        limit: Int,
    ): List<ReceiptItem> = dao.itemsContaining(key, limit).map { it.toDomain() }

    override suspend fun receiptsBetween(
        from: Instant,
        to: Instant,
    ): List<Receipt> = dao.receiptsBetween(from, to).map { it.toDomain() }
}

package com.mwbm.clearlist.core.database

import com.mwbm.clearlist.core.data.RecentReceipts
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.featureslogic.Receipt

/** The newest receipts on Room, by receipt date (New List's suggested budget). */
public class RoomRecentReceipts(
    db: ClearlistDatabase,
) : RecentReceipts {
    private val receiptDao = db.receiptDao()

    override suspend fun newest(limit: Int): List<Receipt> = receiptDao.newestReceipts(limit).map { it.toDomain() }
}

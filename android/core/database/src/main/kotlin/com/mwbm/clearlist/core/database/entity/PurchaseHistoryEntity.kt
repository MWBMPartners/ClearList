package com.mwbm.clearlist.core.database.entity

import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import java.time.Instant
import java.util.UUID

/**
 * One purchase (iOS `PurchaseHistory`, `ModelsPurchaseHistory.swift`). Rows
 * without a [listName] come from older iOS receipt scans and are kept but
 * never read (see [PurchaseRecord]). Device-only.
 */
@Entity(tableName = "purchase_history", indices = [Index("itemName"), Index("purchasedAt")])
public data class PurchaseHistoryEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    /** Lowercased and trimmed. */
    val itemName: String = "",
    val quantity: Double = 1.0,
    val unit: String = "each",
    val purchasedAt: Instant = Instant.now(),
    val storeName: String? = null,
    val listName: String? = null,
    val emoji: String? = null,
    val category: String? = null,
)

public fun PurchaseHistoryEntity.toDomain(): PurchaseRecord =
    PurchaseRecord(
        id = id,
        itemName = itemName,
        quantity = quantity,
        unit = unit,
        purchasedAt = purchasedAt,
        storeName = storeName,
        listName = listName,
        emoji = emoji,
        category = category,
    )

public fun PurchaseRecord.toEntity(): PurchaseHistoryEntity =
    PurchaseHistoryEntity(
        id = id,
        itemName = itemName,
        quantity = quantity,
        unit = unit,
        purchasedAt = purchasedAt,
        storeName = storeName,
        listName = listName,
        emoji = emoji,
        category = category,
    )

package com.mwbm.clearlist.core.database.entity

import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.ShoppingPath
import java.time.Instant
import java.util.UUID

/** One trip's aisle check-off order at a store (iOS `ShoppingPathRecord`, `ModelsAisleMemory.swift`). Device-only. */
@Entity(tableName = "shopping_path_records", indices = [Index("storeName")])
public data class ShoppingPathRecordEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    /** Lowercased and trimmed. */
    val storeName: String = "",
    /** [com.mwbm.clearlist.core.model.AisleCategory] raw values, in the order they were ticked. */
    val categorySequence: List<String> = emptyList(),
    val recordedAt: Instant = Instant.now(),
    val itemCount: Int = 0,
)

/** A store's route learned from trips (iOS `LearnedStoreLayout`). Device-only. */
@Entity(tableName = "learned_store_layouts", indices = [Index("storeName")])
public data class LearnedStoreLayoutEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    /** Lowercased and trimmed. */
    val storeName: String = "",
    val learnedOrder: List<String> = emptyList(),
    val confidence: Double = 0.0,
    val tripCount: Int = 0,
    val lastUpdatedAt: Instant = Instant.now(),
)

public fun ShoppingPathRecordEntity.toDomain(): ShoppingPath =
    ShoppingPath(storeName = storeName, categorySequence = categorySequence, itemCount = itemCount, recordedAt = recordedAt)

public fun ShoppingPath.toEntity(id: UUID = UUID.randomUUID()): ShoppingPathRecordEntity =
    ShoppingPathRecordEntity(
        id = id,
        storeName = storeName,
        categorySequence = categorySequence,
        recordedAt = recordedAt,
        itemCount = itemCount,
    )

public fun LearnedStoreLayoutEntity.toDomain(): LearnedStoreLayout =
    LearnedStoreLayout(
        storeName = storeName,
        learnedOrder = learnedOrder,
        confidence = confidence,
        tripCount = tripCount,
        lastUpdatedAt = lastUpdatedAt,
    )

/** A row for this layout; pass the stored row's [id] to update it in place (one layout per store). */
public fun LearnedStoreLayout.toEntity(id: UUID = UUID.randomUUID()): LearnedStoreLayoutEntity =
    LearnedStoreLayoutEntity(
        id = id,
        storeName = storeName,
        learnedOrder = learnedOrder,
        confidence = confidence,
        tripCount = tripCount,
        lastUpdatedAt = lastUpdatedAt,
    )

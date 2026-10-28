package com.mwbm.clearlist.core.database.entity

import androidx.room3.Embedded
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import androidx.room3.Relation
import com.mwbm.clearlist.core.featureslogic.TrackedBasket
import com.mwbm.clearlist.core.featureslogic.TrackedBasketItem
import java.time.Instant
import java.util.UUID

/** A basket whose price is tracked over time (iOS `TrackedBasket`, `ModelsTrackedBasket.swift`). Device-only. */
@Entity(tableName = "tracked_baskets")
public data class TrackedBasketEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val name: String = "",
    val emoji: String = "🛒",
    val createdAt: Instant = Instant.now(),
)

/** One product in a basket, by product key (iOS `TrackedBasketItem`). Goes when its basket does (iOS cascade). */
@Entity(
    tableName = "tracked_basket_items",
    foreignKeys = [
        ForeignKey(
            entity = TrackedBasketEntity::class,
            parentColumns = ["id"],
            childColumns = ["basketId"],
            onDelete = ForeignKey.CASCADE,
            onUpdate = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("basketId")],
)
public data class TrackedBasketItemEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val basketId: UUID,
    val normalizedItemName: String = "",
    val displayName: String = "",
    val emoji: String = "📦",
)

/** A basket with its items, read in one transaction. */
public data class TrackedBasketWithItems(
    @Embedded val basket: TrackedBasketEntity,
    @Relation(parentColumns = ["id"], entityColumns = ["basketId"])
    val items: List<TrackedBasketItemEntity>,
)

public fun TrackedBasketWithItems.toDomain(): TrackedBasket =
    TrackedBasket(
        id = basket.id,
        name = basket.name,
        emoji = basket.emoji,
        createdAt = basket.createdAt,
        items =
            items.map {
                TrackedBasketItem(id = it.id, normalizedItemName = it.normalizedItemName, displayName = it.displayName, emoji = it.emoji)
            },
    )

/** The basket's row; its items are [TrackedBasket.itemEntities]. */
public fun TrackedBasket.toEntity(): TrackedBasketEntity = TrackedBasketEntity(id = id, name = name, emoji = emoji, createdAt = createdAt)

public fun TrackedBasket.itemEntities(): List<TrackedBasketItemEntity> =
    items.map {
        TrackedBasketItemEntity(
            id = it.id,
            basketId = id,
            normalizedItemName = it.normalizedItemName,
            displayName = it.displayName,
            emoji = it.emoji,
        )
    }

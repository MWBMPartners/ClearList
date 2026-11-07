package com.mwbm.clearlist.core.database.entity

import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.mwbm.clearlist.core.featureslogic.UserCustomItem
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListType
import java.time.Instant

/**
 * An item the user typed that the suggestion bank doesn't know (iOS
 * `UserCustomItem`, `ModelsUserCustomItem.swift`). Device-only. The id is
 * text, like [UserCustomItem.id] (a UUID string for every learned item).
 */
@Entity(tableName = "user_custom_items", indices = [Index("listTypeRaw")])
public data class UserCustomItemEntity(
    @PrimaryKey val id: String,
    val name: String = "",
    val emoji: String = "📦",
    /** [AisleCategory] raw value. */
    val category: String = AisleCategory.OTHER.raw,
    /** [ListType] raw value. */
    val listTypeRaw: String = ListType.GENERAL.raw,
    val useCount: Int = 0,
    val lastUsedAt: Instant = Instant.now(),
    val createdAt: Instant = Instant.now(),
)

public fun UserCustomItemEntity.toDomain(): UserCustomItem =
    UserCustomItem(
        id = id,
        name = name,
        emoji = emoji,
        category = AisleCategory.fromRaw(category) ?: AisleCategory.OTHER,
        listType = ListType.fromRaw(listTypeRaw),
        useCount = useCount,
        lastUsedAt = lastUsedAt,
        createdAt = createdAt,
    )

public fun UserCustomItem.toEntity(): UserCustomItemEntity =
    UserCustomItemEntity(
        id = id,
        name = name,
        emoji = emoji,
        category = category.raw,
        listTypeRaw = listType.raw,
        useCount = useCount,
        lastUsedAt = lastUsedAt,
        createdAt = createdAt,
    )

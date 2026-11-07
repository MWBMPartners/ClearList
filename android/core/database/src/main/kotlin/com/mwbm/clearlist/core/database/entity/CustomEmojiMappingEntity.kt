package com.mwbm.clearlist.core.database.entity

import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.mwbm.clearlist.core.featureslogic.CustomEmojiMapping
import java.time.Instant
import java.util.UUID

/** An emoji the user chose for an item name (iOS `CustomEmojiMapping`, `ModelsCustomEmojiMapping.swift`). Device-only. */
@Entity(tableName = "custom_emoji_mappings", indices = [Index("itemName")])
public data class CustomEmojiMappingEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    /** Lowercased and trimmed. */
    val itemName: String = "",
    val emoji: String = "",
    val updatedAt: Instant = Instant.now(),
)

public fun CustomEmojiMappingEntity.toDomain(): CustomEmojiMapping =
    CustomEmojiMapping(id = id, itemName = itemName, emoji = emoji, updatedAt = updatedAt)

public fun CustomEmojiMapping.toEntity(): CustomEmojiMappingEntity =
    CustomEmojiMappingEntity(id = id, itemName = itemName, emoji = emoji, updatedAt = updatedAt)

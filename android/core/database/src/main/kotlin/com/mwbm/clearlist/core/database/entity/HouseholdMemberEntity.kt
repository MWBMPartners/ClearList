package com.mwbm.clearlist.core.database.entity

import androidx.room3.Entity
import androidx.room3.PrimaryKey
import com.mwbm.clearlist.core.model.HouseholdMember
import java.time.Instant
import java.util.UUID

/** Someone in the household (iOS `HouseholdMember`, `ModelsHouseholdMember.swift`). Device-only on Android. */
@Entity(tableName = "household_members")
public data class HouseholdMemberEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val name: String = "",
    val emoji: String = "🧑",
    val colorHex: String = "#2DD4BF",
    val isCurrentUser: Boolean = false,
    val createdAt: Instant = Instant.now(),
)

public fun HouseholdMemberEntity.toDomain(): HouseholdMember =
    HouseholdMember(id = id, name = name, emoji = emoji, colorHex = colorHex, isCurrentUser = isCurrentUser, createdAt = createdAt)

public fun HouseholdMember.toEntity(): HouseholdMemberEntity =
    HouseholdMemberEntity(id = id, name = name, emoji = emoji, colorHex = colorHex, isCurrentUser = isCurrentUser, createdAt = createdAt)

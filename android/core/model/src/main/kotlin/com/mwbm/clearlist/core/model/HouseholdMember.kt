package com.mwbm.clearlist.core.model

import java.time.Instant
import java.util.UUID

/**
 * Someone in the user's household, with or without the app (iOS
 * `HouseholdMember`, `ModelsHouseholdMember.swift`). iOS syncs these through
 * CloudKit; on Android they stay on the device. Exactly one is the user ("You").
 */
public data class HouseholdMember(
    val id: UUID = UUID.randomUUID(),
    val name: String = "",
    val emoji: String = "🧑",
    val colorHex: String = "#2DD4BF",
    val isCurrentUser: Boolean = false,
    val createdAt: Instant = Instant.now(),
) {
    /** One of the household colours a member can pick. */
    public data class MemberColor(
        val hex: String,
        val label: String,
    )

    public companion object {
        /** The user's own member's name, as iOS's `ensureSingleCurrentUser` adds it (not localised there either). */
        public const val CURRENT_USER_NAME: String = "You"

        /** The household palette, in the order the Add Member sheet offers it. */
        public val memberColors: List<MemberColor> =
            listOf(
                MemberColor("#2DD4BF", "Teal"),
                MemberColor("#FF6B6B", "Coral"),
                MemberColor("#5856D6", "Indigo"),
                MemberColor("#FFCC00", "Amber"),
                MemberColor("#34C759", "Emerald"),
                MemberColor("#FF2D55", "Rose"),
                MemberColor("#AF52DE", "Violet"),
                MemberColor("#FF9500", "Orange"),
            )

        /** The avatars the Add Member sheet offers. */
        public val avatars: List<String> = listOf("👨", "👩", "🧑", "👦", "👧", "🧓", "👴", "👵", "🧒")

        /**
         * Which of several "You" rows to keep: the oldest, with the id as
         * tiebreak, so every device keeps the same one. Null when there are none
         * (the caller then adds a "You").
         */
        public fun currentUserSurvivor(members: List<HouseholdMember>): HouseholdMember? =
            members.filter { it.isCurrentUser }.minWithOrNull(compareBy<HouseholdMember> { it.createdAt }.thenBy { it.id.toString() })
    }
}

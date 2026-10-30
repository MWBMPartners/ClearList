package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.HouseholdMember
import java.time.Instant
import java.util.UUID

/**
 * The Add Member sheet's choices (iOS `AddHouseholdMemberSheet`, ViewsHouseholdView.swift:182-283): the name as typed,
 * the avatar (🧑 to start) and the colour (Coral to start), one of [HouseholdMember.avatars] and
 * [HouseholdMember.memberColors].
 */
public data class HouseholdMemberForm(
    val name: String = "",
    val emoji: String = DEFAULT_EMOJI,
    val colorHex: String = DEFAULT_COLOR,
) {
    /** Add is off until a name is typed (iOS `name.isEmpty`: a space counts). */
    val canAdd: Boolean get() = name.isNotEmpty()

    /** iOS `saveMember`: someone other than the user, named as typed. */
    public fun member(
        id: UUID = UUID.randomUUID(),
        createdAt: Instant = Instant.now(),
    ): HouseholdMember =
        HouseholdMember(id = id, name = name, emoji = emoji, colorHex = colorHex, isCurrentUser = false, createdAt = createdAt)

    public companion object {
        public const val DEFAULT_EMOJI: String = "🧑"

        /** Coral, the second of the palette (iOS `selectedColorHex = "#FF6B6B"`). */
        public const val DEFAULT_COLOR: String = "#FF6B6B"
    }
}

package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.HouseholdMember
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Add Member sheet (iOS `AddHouseholdMemberSheet`, ViewsHouseholdView.swift:182-283). */
class HouseholdMemberFormTest {
    @Test
    fun `opens on 🧑 in Coral with no name, Add off`() {
        val form = HouseholdMemberForm()
        assertEquals("🧑", form.emoji)
        assertEquals("#FF6B6B", form.colorHex)
        assertEquals("Coral", HouseholdMember.memberColors.single { it.hex == form.colorHex }.label)
        assertTrue(form.emoji in HouseholdMember.avatars)
        assertFalse(form.canAdd)
        // A space is a name to iOS's `isEmpty`.
        assertTrue(form.copy(name = " ").canAdd)
    }

    @Test
    fun `adds someone other than the user, as chosen and as typed`() {
        val id = UUID.fromString("00000000-0000-0000-0000-0000000000a1")
        val at = Instant.parse("2026-10-29T12:00:00Z")
        assertEquals(
            HouseholdMember(id = id, name = "Grandma ", emoji = "👵", colorHex = "#AF52DE", isCurrentUser = false, createdAt = at),
            HouseholdMemberForm(name = "Grandma ", emoji = "👵", colorHex = "#AF52DE").member(id, at),
        )
    }

    @Test
    fun `the avatars and colours are iOS's, in its order`() {
        assertEquals(listOf("👨", "👩", "🧑", "👦", "👧", "🧓", "👴", "👵", "🧒"), HouseholdMember.avatars)
        assertEquals(
            listOf("Teal", "Coral", "Indigo", "Amber", "Emerald", "Rose", "Violet", "Orange"),
            HouseholdMember.memberColors.map { it.label },
        )
    }
}

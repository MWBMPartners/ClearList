package com.mwbm.clearlist.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Raw values cross the wire or the iOS app's storage, so every one is pinned here. */
class EnumRawValuesTest {
    @Test
    fun `aisle categories match the server and iOS, with names, emoji, colours and the default walk`() {
        assertEquals(
            listOf(
                "produce",
                "meatSeafood",
                "dairy",
                "bakery",
                "cannedPantry",
                "frozen",
                "beverages",
                "snacks",
                "spicesCondiments",
                "household",
                "cleaning",
                "healthPharmacy",
                "other",
            ),
            AisleCategory.entries.map { it.raw },
        )
        assertEquals("Meat & Seafood", AisleCategory.MEAT_SEAFOOD.displayName)
        assertEquals("🧂", AisleCategory.SPICES_CONDIMENTS.emoji)
        assertEquals("#00C7BE", AisleCategory.CLEANING.colorHex)
        assertNull(AisleCategory.fromRaw("deli"), "An unknown category keeps the local one, so no fallback here")
        assertEquals(
            listOf(
                "produce",
                "bakery",
                "meatSeafood",
                "dairy",
                "frozen",
                "cannedPantry",
                "spicesCondiments",
                "snacks",
                "beverages",
                "household",
                "cleaning",
                "healthPharmacy",
                "other",
            ),
            AisleCategory.defaultAisleOrder.map { it.raw },
        )
        assertEquals(AisleCategory.entries.toSet(), AisleCategory.defaultAisleOrder.toSet())
    }

    @Test
    fun `units are case-sensitive and unknown ones stay unlabelled rather than rewritten`() {
        assertEquals(listOf("each", "kg", "lb", "g", "oz", "L", "ml", "pack", "bunch", "dozen"), ItemUnit.entries.map { it.raw })
        assertEquals(ItemUnit.L, ItemUnit.fromRaw("L"))
        assertNull(ItemUnit.fromRaw("l"))
        assertNull(ItemUnit.fromRaw(""))
        assertEquals("Liter", ItemUnit.L.displayName)
    }

    @Test
    fun `trip, weather and recurrence values match iOS`() {
        assertEquals(
            listOf("beach", "city", "business", "adventure", "ski", "camping", "roadTrip", "cruise", "family", "general"),
            TripType.entries.map { it.raw },
        )
        assertEquals("Road Trip", TripType.ROAD_TRIP.displayName)
        assertEquals(listOf("tropical", "warm", "mild", "cold", "arctic"), WeatherCategory.entries.map { it.raw })
        assertEquals("Every 2 Weeks", RecurringInterval.fromRaw("biweekly")?.displayName)
    }

    @Test
    fun `nutri-score reads either case and NOVA groups by number`() {
        assertEquals(NutriScore.B, NutriScore.fromApi("B"))
        assertEquals(NutriScore.UNKNOWN, NutriScore.fromApi("z"))
        assertEquals(NutriScore.UNKNOWN, NutriScore.fromApi(null))
        assertEquals(listOf(5, 4, 3, 2, 1, 0), NutriScore.entries.map { it.numericValue })
        assertEquals("🏭", NovaGroup.fromValue(4)?.emoji)
        assertNull(NovaGroup.fromValue(5))
    }

    @Test
    fun `collaboration values match the server's checks`() {
        assertEquals(listOf("owner", "editor", "viewer", "revoked"), ShareRole.entries.map { it.raw })
        assertEquals(listOf(false, false, true, true), ShareRole.entries.map { it.isReadOnly })
        assertEquals(listOf("Owner", "Editor", "Viewer", "Editor"), ShareRole.entries.map { it.memberLabel })
        assertEquals(listOf("Can add & check items", "View only"), InviteRole.entries.map { it.permissionLabel })
        assertEquals(listOf("editor", "viewer"), InviteRole.entries.map { it.raw })
        assertEquals(listOf("going", "maybe", "not_going"), RsvpStatus.entries.map { it.raw })
        assertEquals("Can't Go", RsvpStatus.NOT_GOING.label)
        assertEquals(listOf("collected", "given", "noted", "shopping", "reviewed", "progress"), ListAlertKind.entries.map { it.raw })
        assertEquals(
            listOf(
                "added",
                "checked",
                "unchecked",
                "deleted",
                "joined",
                "left",
                "claimed",
                "assigned",
                "unassigned",
                "admin_added",
                "admin_removed",
                "owner_changed",
                "became_owner",
                // List groups and item rules (docs/groups/DESIGN.md §4): the actions migration 20261219100100 adds to the CHECK.
                "cleared",
                "restored",
                "rules_changed",
                "tick_confirmed",
                "tick_rejected",
                "history_emptied",
            ),
            ActivityAction.entries.map { it.raw },
        )
        assertNull(ActivityAction.fromRaw("renamed"))
        assertEquals(listOf("apns", "fcm"), PushPlatform.entries.map { it.raw })
    }

    /** iOS CollaborationExtrasTests.eventCountdownAndRepliesReadSimply (RSVP part). */
    @Test
    fun `replies read simply`() {
        assertNull(RsvpStatus.summary(emptyList()))
        assertEquals("2 going · 1 maybe", RsvpStatus.summary(listOf("going", "going", "maybe", "not_going")))
        assertNull(RsvpStatus.summary(listOf("not_going")))
    }
}

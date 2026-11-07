package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Forgotten something?" after a shake (iOS `ListDetailView.handleShake` and the sheet's `onDismiss`,
 * ViewsListDetailView.swift:550-571, :1614-1652; `ShakeSuggestion`, ViewsShakeSuggestSheet.swift): what it suggests
 * (the person's usual buys not on the list, else the commonly forgotten), how long until the next shake counts (10 s,
 * 60 s after three dismissals without adding), and marking a chip added once.
 */
class ShakeSuggestTest {
    private val now = Instant.parse("2026-10-28T10:00:00Z")

    private fun bought(
        name: String,
        times: Int,
        daysAgo: Long = 1,
    ) = List(times) { PurchaseRecord.create(name, 1.0, "each", now.minusSeconds(daysAgo * 86_400 + it * 3_600L), listName = "Groceries") }

    @Test
    fun `with purchase history, it suggests the usual buys not on the list, capitalised, with the remembered emoji`() {
        val records = bought("milk", 3) + bought("eggs", 2) + bought("bread", 2) + bought("jam", 1) + bought("tea", 4, daysAgo = 60)
        val sheet = checkNotNull(ShakeSuggest.sheet(listOf("Bread", "Apples"), records, mapOf("eggs" to "🐣"), now, ZoneOffset.UTC))
        assertTrue(sheet.isPersonalized)
        assertEquals(listOf("Milk", "Eggs"), sheet.suggestions.map { it.name })
        assertEquals("🐣", sheet.suggestions[1].emoji)
        assertEquals(AisleCategory.DAIRY, sheet.suggestions[0].category)
        assertTrue(sheet.suggestions.none { it.isAdded })
    }

    @Test
    fun `without it, the ten commonly forgotten items not on the list, ignoring case`() {
        val sheet = checkNotNull(ShakeSuggest.sheet(listOf("milk", "Bin Bags", "eggs "), emptyList(), emptyMap(), now, ZoneOffset.UTC))
        assertFalse(sheet.isPersonalized)
        // iOS compares lowercased names without trimming: "eggs " is not Eggs.
        assertEquals(
            listOf("Butter", "Salt", "Toilet Paper", "Sponges", "Olive Oil", "Garlic", "Onions", "Eggs"),
            sheet.suggestions.map { it.name },
        )
        assertEquals(
            PurchaseHistory.commonlyForgotten.map { it.second }.filterIndexed {
                i,
                _,
                ->
                i !in setOf(4, 9)
            },
            sheet.suggestions.map { it.emoji },
        )
    }

    @Test
    fun `with all ten already on the list there's nothing to suggest, so no sheet`() {
        val all = PurchaseHistory.commonlyForgotten.map { it.first.uppercase() }
        assertNull(ShakeSuggest.sheet(all, emptyList(), emptyMap(), now, ZoneOffset.UTC))
    }

    @Test
    fun `a shake counts 10 s after the last, or 60 s once three sheets were dismissed without adding`() {
        val last = 1_000.0
        assertTrue(ShakeSuggest.isCoolingDown(now = last + 9.99, lastTrigger = last, dismissedWithoutAdding = 0))
        assertFalse(ShakeSuggest.isCoolingDown(now = last + 10, lastTrigger = last, dismissedWithoutAdding = 2))
        assertTrue(ShakeSuggest.isCoolingDown(now = last + 59.99, lastTrigger = last, dismissedWithoutAdding = 3))
        assertFalse(ShakeSuggest.isCoolingDown(now = last + 60, lastTrigger = last, dismissedWithoutAdding = 7))
        // Never shaken: the stored 0 is long ago.
        assertFalse(ShakeSuggest.isCoolingDown(now = 1_793_000_000.0, lastTrigger = 0.0, dismissedWithoutAdding = 3))
    }

    @Test
    fun `dismissing without adding counts up, and adding anything starts again`() {
        assertEquals(1, ShakeSuggest.dismissedWithoutAdding(added = 0, before = 0))
        assertEquals(4, ShakeSuggest.dismissedWithoutAdding(added = 0, before = 3))
        assertEquals(0, ShakeSuggest.dismissedWithoutAdding(added = 1, before = 3))
    }

    @Test
    fun `a chip is added once, and the button counts what was added`() {
        val sheet = checkNotNull(ShakeSuggest.sheet(emptyList(), emptyList(), emptyMap(), now, ZoneOffset.UTC))
        assertEquals(0, sheet.addedCount)
        val (marked, added) = checkNotNull(sheet.markingAdded(2))
        assertEquals("Toilet Paper", added.name)
        assertTrue(marked.suggestions[2].isAdded)
        assertEquals(1, marked.addedCount)
        assertNull(marked.markingAdded(2))
        assertNull(marked.markingAdded(10))
        assertEquals(2, checkNotNull(marked.markingAdded(0)).first.addedCount)
    }
}

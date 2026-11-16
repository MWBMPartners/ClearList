package com.mwbm.clearlist.core.catalog

import com.mwbm.clearlist.core.model.AccentColors
import com.mwbm.clearlist.core.model.ListType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of iOS StyleTests `ListIconTests` and `ListKindTests`. */
class ListKindTest {
    @Test
    fun `emoji map to their icons else the list's type`() {
        assertEquals("cart", ListIcon.symbol("🛒", ListType.GENERAL))
        assertEquals("heart", ListIcon.symbol("❤️", ListType.TODO)) // with the variation selector
        assertEquals("heart", ListIcon.symbol("❤", ListType.TODO))
        assertEquals("suitcase", ListIcon.symbol("🧳", ListType.GENERAL))
        assertEquals("suitcase", ListIcon.symbol("🦄", ListType.PACKING))
        assertEquals("gift", ListIcon.symbol("", ListType.GIFT))
        assertEquals("list.bullet.clipboard", ListIcon.symbol("🦄", ListType.GENERAL))
        // Legacy emoji with joiners still resolve (🧑‍🤝‍🧑 → person.2).
        assertEquals("person.2", ListIcon.symbol("🧑‍🤝‍🧑", ListType.GENERAL))
    }

    @Test
    fun `every kind is distinct`() {
        val kinds = ListKind.all
        assertEquals(37, kinds.size)
        assertEquals(kinds.size, kinds.map { it.id }.toSet().size)
        assertEquals(kinds.size, kinds.map { ListIcon.normalized(it.emoji) }.toSet().size)
        assertEquals(kinds.size, kinds.map { it.symbol }.toSet().size)
        val presetHexes = AccentColors.presets.map { it.hex }
        kinds.forEach { kind ->
            assertEquals(kind, ListKind.matching(kind.emoji), kind.name)
            assertEquals(kind.symbol, ListIcon.symbol(kind.emoji, ListType.GENERAL))
            assertTrue(kind.colorHex in presetHexes, kind.name)
        }
        ListType.entries.forEach { assertEquals(it, ListKind.standard(it).type) }
    }

    @Test
    fun `a list's name suggests its kind`() {
        assertEquals("wedding", ListKind.suggested("Sam & Alex's Wedding")?.id)
        assertEquals("funeral", ListKind.suggested("Grandad's funeral")?.id)
        assertEquals("activities", ListKind.suggested("Things to do with the LOML")?.id)
        assertEquals("dinner", ListKind.suggested("Friday dinner party")?.id)
        assertEquals("birthday", ListKind.suggested("Leo's 5th birthday party")?.id)
        assertEquals("groceries", ListKind.suggested("Weekly shop")?.id)
        assertEquals("christmas", ListKind.suggested("Christmas presents")?.id)
        assertEquals("todo", ListKind.suggested("Errands")?.id)
        // Whole words only: "cart" isn't "car", "pack" isn't in "backpack".
        assertNull(ListKind.suggested("Scarf"))
        assertNull(ListKind.suggested("Backpacking gear"))
        assertNull(ListKind.suggested(""))
    }

    @Test
    fun `an emoji between words reads as one space, as on iOS`() {
        assertEquals("dinner", ListKind.suggested("Dinner👨‍👩‍👧party")?.id)
        assertEquals("todo", ListKind.suggested("Big to-do")?.id)
    }

    @Test
    fun `type defaults match iOS`() {
        // The colour each type starts with in the New List sheet is its standard kind's (what iOS's
        // removed `defaultAccentHex(for:)` returned, and no live code read), and each is a preset.
        assertEquals(
            mapOf(
                ListType.GROCERY to "#34C759",
                ListType.TODO to "#007AFF",
                ListType.PACKING to "#5856D6",
                ListType.GIFT to "#FF2D55",
                ListType.GENERAL to "#636366",
            ),
            ListType.entries.associateWith { ListKind.standard(it).colorHex },
        )
        assertEquals(10, AccentColors.presets.size)
    }
}

package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ItemCatalog
import com.mwbm.clearlist.core.catalog.ItemEmoji
import com.mwbm.clearlist.core.catalog.SuggestionBank
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Ports of iOS Cycle1ListDetailTests (saved emoji), Cycle2ListDetailTests
 * (resolve, learned items), Round2ListDetailTests (chips bump, purchases,
 * remembered quantity, learning, Your Items), StyleTests' ItemEmojiTests and
 * QuickAddTests, Cycle3ListUXTests' recipe emoji/aisle, Cycle3CompanionUXTests'
 * OCR preview and packing-list emoji.
 */
class PersonalisationTest {
    private var mappings = listOf<CustomEmojiMapping>()

    private fun save(
        name: String,
        emoji: String,
    ) {
        mappings = EmojiMemory.saving(mappings, name, emoji)
    }

    private val remembered get() = EmojiMemory.remembered(mappings)

    // Saved emoji

    @Test
    fun `saved emoji beats suggestion and dictionary`() {
        assertEquals("🥛", EmojiMemory.resolve("Milk", remembered).first)
        assertEquals("🧃", EmojiMemory.resolve("Milk", remembered, suggested = "🧃").first)
        save("  Milk ", "🐄")
        assertEquals("🐄", EmojiMemory.resolve("milk", remembered).first)
        assertEquals("🐄", EmojiMemory.resolve("MILK", remembered, suggested = "🧃").first)
    }

    @Test
    fun `saving again updates the one mapping`() {
        save("Oat Milk", "🌾")
        save("oat milk", "🥣")
        save("   ", "❌")
        assertEquals(1, mappings.size)
        assertEquals("oat milk", mappings.single().itemName)
        assertEquals("🥣", EmojiMemory.customEmoji("Oat Milk", remembered))
    }

    @Test
    fun `resolve prefers saved then suggested then catalog`() {
        assertEquals("🥛" to AisleCategory.DAIRY, EmojiMemory.resolve("Milk", remembered))
        assertEquals("🧃" to AisleCategory.DAIRY, EmojiMemory.resolve("Milk", remembered, suggested = "🧃"))
        assertEquals("🧃" to AisleCategory.FROZEN, EmojiMemory.resolve("Milk", remembered, "🧃", AisleCategory.FROZEN))
        assertEquals("📦" to AisleCategory.OTHER, EmojiMemory.resolve("zzzz", remembered))
        save("Milk", "🐄")
        assertEquals("🐄" to AisleCategory.DAIRY, EmojiMemory.resolve(" milk ", remembered, suggested = "🧃"))
        assertEquals("🐄", EmojiMemory.resolve("MILK", remembered).first)
    }

    @Test
    fun `new items get only an emoji the user chose`() {
        assertEquals("" to AisleCategory.DAIRY, EmojiMemory.listItemStyle("Milk", remembered))
        save("Milk", "🐄")
        assertEquals("🐄" to AisleCategory.DAIRY, EmojiMemory.listItemStyle(" milk ", remembered))
        assertEquals("🐄" to AisleCategory.FROZEN, EmojiMemory.listItemStyle("Milk", remembered, AisleCategory.FROZEN))
        mappings = EmojiMemory.removing(mappings, "MILK")
        assertTrue(EmojiMemory.listItemStyle("Milk", remembered).first.isEmpty())
        assertTrue(ListItem(name = "Bread").emoji.isEmpty())
        // Blank names are never stored or removed.
        assertEquals(mappings, EmojiMemory.removing(mappings, "  "))
    }

    @Test
    fun `emoji the app added by itself are hidden`() {
        val none = emptyMap<String, String>()
        val catalogMilk = ItemCatalog.bestMatch("milk")?.emoji.orEmpty()
        assertNull(ItemEmoji.shown("", "Milk", none))
        assertNull(ItemEmoji.shown("📦", "Zzqx", none))
        assertNull(ItemEmoji.shown(catalogMilk, "Milk", none))
        // Someone's own pick shows, even when it's the catalog's emoji.
        assertEquals("🐄", ItemEmoji.shown("🐄", "Milk", none))
        assertEquals(catalogMilk, ItemEmoji.shown(catalogMilk, "Milk", mapOf("milk" to catalogMilk)))
    }

    @Test
    fun `remembered emoji keep the first row when a sync left two`() {
        mappings = listOf(CustomEmojiMapping(itemName = "milk", emoji = "🐄"), CustomEmojiMapping(itemName = "milk", emoji = "🥛"))
        assertEquals(mapOf("milk" to "🐄"), remembered)
    }

    // Recipes, scanned lists and packing lists

    @Test
    fun `only the saved emoji is used, never the recipe's`() {
        save("Red Onions", "🟣")
        assertEquals("🟣" to AisleCategory.PRODUCE, EmojiMemory.recipeItemStyle("Red Onions", "onion", "produce", remembered))
        val unsaved = EmojiMemory.recipeItemStyle("Shallots", "shallot", "produce", remembered)
        assertTrue(unsaved.first.isEmpty())
    }

    @Test
    fun `missing or unknown recipe aisles come from the catalog`() {
        // Unknown aisle: the catalog's, matched on the generic name. No emoji is picked.
        assertEquals("" to AisleCategory.PRODUCE, EmojiMemory.recipeItemStyle("2 large ripe bananas", "banana", "fruit & veg", remembered))
        // A known aisle from the recipe wins over the catalog's.
        assertEquals("" to AisleCategory.BEVERAGES, EmojiMemory.recipeItemStyle("Oat milk", "milk", "beverages", remembered))
        // Nothing known at all.
        assertEquals("" to AisleCategory.OTHER, EmojiMemory.recipeItemStyle("Zzqx", "zzqx", null, remembered))
    }

    @Test
    fun `OCR preview shows only emoji the user chose`() {
        save("milk", "🐄")
        val items = ScannedListLines.parse(listOf("- milk", "Bread", "bread", "zzqx"), remembered)
        assertEquals(listOf("Milk", "Bread", "Zzqx"), items.map { it.name })
        assertEquals(listOf("🐄", "", ""), items.map { it.emoji })
    }

    @Test
    fun `scanned lines lose bullets, numbering and headers`() {
        val lines =
            listOf(
                "1. eggs",
                "2) flour",
                "3: sugar",
                "• butter",
                "✓ jam",
                "PRODUCE",
                "a",
                "  ",
                "x".repeat(81),
                "10 apples",
                "SALT & PEPPER GRINDER SET",
            )
        assertEquals(
            listOf(
                "Eggs",
                "Flour",
                "Sugar",
                "Butter",
                "Jam",
                "10 apples",
                "SALT & PEPPER GRINDER SET",
            ),
            ScannedListLines.parse(lines, emptyMap()).map {
                it.name
            },
        )
    }

    @Test
    fun `packing list uses only the saved emoji and keeps items in other`() {
        save("passport", "🛂")
        val now = Instant.parse("2026-10-27T12:00:00Z")
        val trip = DetectedTrip(destination = "Paris", startDate = now, endDate = now)
        val (_, items) = PackingListGenerator.generate(trip, ZoneOffset.UTC, now) { EmojiMemory.customEmoji(it, remembered) }
        assertEquals("🛂", items.first { it.name == "Passport" }.emoji)
        assertTrue(items.first { it.name == "Wallet" }.emoji.isEmpty())
        assertTrue(items.all { it.category == AisleCategory.OTHER })
    }

    // Learned items

    private fun learn(
        name: String,
        items: MutableList<UserCustomItem>,
        listType: ListType = ListType.GROCERY,
    ) {
        val learned = UserCustomItem.learn(name, "🍪", AisleCategory.SNACKS, listType, items) ?: return
        items.removeAll { it.id == learned.id }
        items += learned
    }

    @Test
    fun `learning skips bank items and counts repeats`() {
        val items = mutableListOf<UserCustomItem>()
        learn("Milk", items)
        assertTrue(items.isEmpty())
        learn(" Oat Biscuits ", items)
        learn("oat biscuits", items)
        assertEquals(1, items.size)
        assertEquals("Oat Biscuits", items.single().name)
        assertEquals(2, items.single().useCount)
        // A synced count at the limit must not overflow.
        items[0] = items[0].copy(useCount = Int.MAX_VALUE)
        learn("Oat Biscuits", items)
        assertEquals(Int.MAX_VALUE, items.single().useCount)
        assertNull(UserCustomItem.learn("   ", "🍪", AisleCategory.SNACKS, ListType.GROCERY, items))
    }

    @Test
    fun `learned item lookup is exact ignoring case and scoped to list type`() {
        val items =
            listOf(
                UserCustomItem(name = "Oat Milk", listType = ListType.GROCERY, useCount = 1),
                UserCustomItem(name = "Kombucha", listType = ListType.GROCERY, useCount = 5),
                UserCustomItem(name = "Kombucha", listType = ListType.GIFT, useCount = 9),
            )
        assertEquals("Oat Milk", UserCustomItem.named("oat milk", ListType.GROCERY, items)?.name)
        assertNull(UserCustomItem.named("Oat", ListType.GROCERY, items))
        assertNull(UserCustomItem.named("Oat Milk", ListType.TODO, items))
        assertEquals(listOf("Kombucha", "Oat Milk"), UserCustomItem.forListType(items, ListType.GROCERY).map { it.name })
    }

    @Test
    fun `your items list each learned name and id once`() {
        val a = UserCustomItem(name = "Oat Biscuits", listType = ListType.GROCERY)
        val b = UserCustomItem(name = "oat biscuits", listType = ListType.GROCERY) // learned on another device
        val c = UserCustomItem(id = a.id, name = "Kombucha", listType = ListType.GROCERY) // a mirrored duplicate record
        val packing = UserCustomItem(name = "Tent Pegs", listType = ListType.PACKING)
        val yours = SuggestionBank.allItems(ListType.GROCERY, listOf(a, b, c, packing), month = 1).first { it.subcategory == "Your Items" }
        assertEquals(listOf("Oat Biscuits"), yours.items.map { it.name })
    }

    // Adding items

    private val shop = ClearList(name = "Shop", emoji = "🛒", listType = ListType.GROCERY, accentColorHex = "#34C759")

    @Test
    fun `a chip bumps the unchecked item, not the collected one`() {
        val collected = ListItem(name = "Milk", isChecked = true)
        assertNull(ListAdd.incrementTarget("milk", listOf(collected)))
        val toGet = ListItem(name = " Milk ")
        assertSame(toGet, ListAdd.incrementTarget("MILK", listOf(collected, toGet)))
        assertEquals(2.0, ListAdd.bumped(toGet).quantity)
        assertEquals(100_000.0, ListAdd.bumped(toGet.copy(quantity = 100_000.0)).quantity)
    }

    @Test
    fun `only everyday grocery lists record purchases`() {
        assertTrue(ListAdd.recordsPurchases(shop))
        assertFalse(ListAdd.recordsPurchases(shop.copy(isTemplate = true)))
        assertFalse(ListAdd.recordsPurchases(shop.copy(listType = ListType.PACKING)))
    }

    @Test
    fun `remembered quantity applies only while smart suggestions is on`() {
        val history = (0 until 3).map { PurchaseRecord.create("Milk", 2.0, "pints", Instant.EPOCH, listName = "Weekly") }
        assertEquals(
            AmountDefault(2.0, "pints"),
            ListAdd.newItem("Milk", shop, emptyList(), remembered, history, true)?.let {
                AmountDefault(it.quantity, it.unit)
            },
        )
        assertEquals(
            AmountDefault(1.0, "each"),
            ListAdd.newItem("Milk", shop, emptyList(), remembered, history, false)?.let {
                AmountDefault(it.quantity, it.unit)
            },
        )
        assertEquals(
            AmountDefault(1.0, "each"),
            ListAdd.newItem("Saffron", shop, emptyList(), remembered, history, true)?.let {
                AmountDefault(it.quantity, it.unit)
            },
        )
    }

    @Test
    fun `compact quick add adds like the add bar`() {
        save("Cake", "🎂")
        val cake = assertNotNull(ListAdd.newItem("  Cake ", shop, emptyList(), remembered, emptyList(), false))
        assertEquals("Cake", cake.name)
        assertEquals("🎂", cake.emoji)
        val milk = assertNotNull(ListAdd.newItem("Milk", shop, listOf(cake), remembered, emptyList(), false))
        assertTrue(milk.emoji.isEmpty())
        assertEquals(AisleCategory.DAIRY, milk.category)
        assertTrue(milk.sortOrder > cake.sortOrder)
        assertNull(ListAdd.newItem("   ", shop, listOf(cake, milk), remembered, emptyList(), false))
        val viewer = shop.copy(isSharedRemotely = true, shareRole = ShareRole.VIEWER)
        assertNull(ListAdd.newItem("Eggs", viewer, listOf(cake, milk), remembered, emptyList(), false))
    }

    /** F3 §1: "2 milk" in the quick add is milk, 2 of them; a to-do list keeps the number in the name. */
    @Test
    fun `compact quick add reads a typed amount`() {
        fun add(
            text: String,
            list: ClearList,
        ): ListItem? {
            val typed = ListAdd.typed(text, list)
            val amount = typed?.let { AmountDefault(it.quantity, it.unit) }
            return ListAdd.newItem(typed?.name ?: text, list, emptyList(), remembered, emptyList(), false, amount = amount)
        }
        val milk = assertNotNull(add("2 milk", shop))
        assertEquals("milk", milk.name)
        assertEquals(2.0 to "each", milk.quantity to milk.unit)
        assertEquals(AisleCategory.DAIRY, milk.category)
        val mince = assertNotNull(add("500g mince", shop))
        assertEquals("mince", mince.name)
        assertEquals(500.0 to "g", mince.quantity to mince.unit)
        val jobs = shop.copy(listType = ListType.TODO)
        val washing = assertNotNull(add("2 loads of washing", jobs))
        assertEquals("2 loads of washing", washing.name)
        assertEquals(1.0 to "each", washing.quantity to washing.unit)
    }

    @Test
    fun `an add while filtered to one person is theirs, and given amounts win`() {
        val lily = AssignablePerson("Lily", null, "#FF6B6B")
        val item =
            assertNotNull(
                ListAdd.newItem(
                    "Bins",
                    shop,
                    emptyList(),
                    remembered,
                    emptyList(),
                    true,
                    AisleCategory.HOUSEHOLD,
                    AmountDefault(3.0, "bags"),
                    lily,
                ),
            )
        assertEquals("Lily", item.assignedTo)
        assertEquals(AisleCategory.HOUSEHOLD, item.category)
        assertEquals(3.0 to "bags", item.quantity to item.unit)
    }
}

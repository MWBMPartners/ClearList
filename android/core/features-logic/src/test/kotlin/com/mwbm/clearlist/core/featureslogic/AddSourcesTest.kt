package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.common.LinkUrl
import com.mwbm.clearlist.core.model.AisleCategory
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS Round2ListDetailTests (paste detection, barcode replies),
 * Cycle3CompanionUXTests (aisle from Open Food Facts tags), Round2CompanionTests'
 * item splitting, plus the voice splitting and basket tracker figures.
 */
class AddSourcesTest {
    // Paste detection

    @Test
    fun `typing a comma list key by key never counts as a paste`() {
        val typed = "Bread, milk, cheese"
        var previous = ""
        for (character in typed) {
            val next = previous + character
            assertNull(AddBarPaste.items(previous, next), "fired at \"$next\"")
            previous = next
        }
    }

    @Test
    fun `a predictive text word is not a paste`() {
        assertNull(AddBarPaste.items("Bread, milk, c", "Bread, milk, cheese "))
    }

    @Test
    fun `one more key is never a paste, even a separator`() {
        assertNull(AddBarPaste.items("Bread, milk, eggs", "Bread, milk, eggs,"))
        assertNull(AddBarPaste.items("Milk\nEggs", "Milk\nEggs\n"))
        // Lines already there don't make a longer edit a paste.
        assertNull(AddBarPaste.items("Milk\nEggs", "Milk\nEggs and ham"))
    }

    @Test
    fun `a pasted comma list opens bulk add`() {
        assertEquals(listOf("Bread", "milk", "eggs"), AddBarPaste.items("", "Bread, milk , eggs"))
        assertEquals(listOf("Bread", "eggs", "ham"), AddBarPaste.items("Bread", "Bread, eggs, ham,"))
        // Two parts is still a single entry.
        assertNull(AddBarPaste.items("", "Salt, pepper"))
    }

    @Test
    fun `pasted lines open bulk add`() {
        assertEquals(listOf("Milk", "Eggs", "Bread, wholemeal"), AddBarPaste.items("", "Milk\n\n Eggs \r\nBread, wholemeal"))
        assertNull(AddBarPaste.items("", "Milk\n"))
        assertEquals(listOf("Milk", "Eggs"), AddBarPaste.items("", "Milk\u2028Eggs"))
        // A typed emoji is one character, not a paste.
        assertNull(AddBarPaste.items("Cake", "Cake 👨‍👩‍👧"))
    }

    // Voice and shared text

    /** iOS `ItemLinkTests.aPastedLinkIsALinkNotABulkPaste` (ItemLinkTests.swift:91-110). */
    @Test
    fun `a pasted link is a link, not a bulk paste`() {
        val pasted = "https://example.com/a,b,c,d"
        assertEquals(pasted, AddBarPaste.link("", pasted))
        // Why the link is checked first.
        assertNotNull(AddBarPaste.items("", pasted))
        assertEquals(pasted, AddBarPaste.link("  ", "  $pasted"))
        // Only into an empty bar, only the whole input, only https.
        assertNull(AddBarPaste.link("Milk", "Milk $pasted"))
        assertNull(AddBarPaste.link("", "Look at https://example.com/a"))
        assertNull(AddBarPaste.link("", "www.example.com"))
        assertNull(AddBarPaste.link("", "http://example.com/"))
        // Typing it key by key never counts as a paste.
        var typed = ""
        for (character in pasted) {
            val next = typed + character
            assertNull(AddBarPaste.link(typed, next), "fired at \"$next\"")
            typed = next
        }
        assertEquals("https://example.com/kettle", LinkUrl.pastedLink("  https://Example.com/kettle\n"))
        assertNull(LinkUrl.pastedLink("example.com/kettle"))
    }

    @Test
    fun `spoken and shared text splits on commas, semicolons, lines and joining words`() {
        assertEquals(listOf("milk", "eggs", "bread", "butter", "jam"), ItemNameSplitting.names("milk and eggs, bread; ALSO butter\njam"))
        assertEquals(listOf("Sandwich"), ItemNameSplitting.names("  Sandwich  "))
        // "and" inside a word isn't a separator; between words it always is, as on iOS.
        assertEquals(listOf("Sandwiches", "Brandy", "rock", "roll"), ItemNameSplitting.names("Sandwiches,Brandy\nrock and roll"))
        assertEquals(listOf("Gin\ttonic"), ItemNameSplitting.names("Gin\ttonic"))
        assertEquals(listOf("Andes mints"), ItemNameSplitting.names("Andes mints"))
        assertTrue(ItemNameSplitting.names(" , ;\n").isEmpty())
    }

    // Barcodes

    @Test
    fun `a barcode reply falls back from an empty English name`() {
        val json =
            """{"status":1,"product":{"product_name_en":"  ","product_name":"Semi Skimmed Milk\n",""" +
                """"categories_tags":["en:milks",7,null]}}"""
        val product = BarcodeProducts.fromResponse(json).getOrThrow()
        assertEquals("Semi Skimmed Milk", product.name)
        assertEquals(AisleCategory.DAIRY, product.category)
        val english = """{"status":1,"product":{"product_name_en":"Milk","product_name":"Lait"}}"""
        assertEquals("Milk", BarcodeProducts.fromResponse(english).getOrThrow().name)
    }

    @Test
    fun `malformed barcode replies fail instead of crashing`() {
        listOf(
            """{"status":"1","product":{"product_name":"Milk"}}""",
            """{"status":0}""",
            """{"status":1,"product":[]}""",
            """{"status":1,"product":{"product_name":42}}""",
            """[1,2,3]""",
            "not json",
        ).forEach { body ->
            val failure = BarcodeProducts.fromResponse(body).exceptionOrNull()
            assertEquals(BarcodeScanError.PRODUCT_NOT_FOUND, (failure as BarcodeLookupException).reason, body)
        }
    }

    @Test
    fun `status reads like an NSNumber`() {
        listOf("1.0", "1.9", "true").forEach { status ->
            assertTrue(BarcodeProducts.fromResponse("""{"status":$status,"product":{"product_name":"Milk"}}""").isSuccess, status)
        }
        listOf("2", "false", "null").forEach { status ->
            assertTrue(BarcodeProducts.fromResponse("""{"status":$status,"product":{"product_name":"Milk"}}""").isFailure, status)
        }
        // No aisle from Open Food Facts: the catalog's, with its emoji.
        val bread = BarcodeProducts.fromResponse("""{"status":1,"product":{"product_name":"Bread"}}""").getOrThrow()
        assertEquals(AisleCategory.BAKERY, bread.category)
        assertEquals("🍞", bread.emoji)
    }

    @Test
    fun `Open Food Facts tags give an aisle only when recognised`() {
        assertEquals(AisleCategory.DAIRY, BarcodeProducts.categoryFromOffTags(listOf("en:dairy-products", "en:cheeses")))
        assertEquals(AisleCategory.FROZEN, BarcodeProducts.categoryFromOffTags(listOf("en:frozen-foods")))
        assertNull(BarcodeProducts.categoryFromOffTags(listOf("en:tools")))
        assertNull(BarcodeProducts.categoryFromOffTags(emptyList()))
        // The first rule that matches wins, in iOS's order: fruit before juice.
        assertEquals(AisleCategory.PRODUCE, BarcodeProducts.categoryFromOffTags(listOf("en:fruit-juices")))
        assertEquals(AisleCategory.HEALTH_PHARMACY, BarcodeProducts.categoryFromOffTags(listOf("en:vitamins")))
    }

    // Tracked baskets

    private fun receipt(
        day: Long,
        vararg lines: Pair<String, Double>,
    ) = Receipt(
        storeName = "Tesco",
        receiptDate = Instant.ofEpochSecond(day * 86_400),
        total = 0.0,
        items = lines.map { (name, price) -> ReceiptItem.create(name, normalizedName = name, unitPrice = price, emoji = "🥛") },
    )

    private val basket =
        TrackedBasket(
            name = "Weekly",
            items = listOf("milk", "bread", "eggs").map { TrackedBasketItem(normalizedItemName = it, displayName = it) },
        )

    @Test
    fun `adding to a basket keys each product once`() {
        var items = BasketTracker.adding(emptyList(), "Tesco Semi Skimmed Milk 2pt", "🥛")
        items = BasketTracker.adding(items, "S/S MILK 4PT", "🥛")
        assertEquals(listOf(ProductName.canonical("Semi Skimmed Milk")), items.map { it.normalizedItemName })
        assertEquals("Tesco Semi Skimmed Milk 2pt", items.single().displayName)
        assertEquals(10, TrackedBasket.weeklyEssentials.size)
    }

    @Test
    fun `the basket card shows today's cost from the newest prices`() {
        val latest = mapOf("milk" to BasketCost.LatestPrice(1.10, "Aldi"), "bread" to BasketCost.LatestPrice(1.25, "Tesco"))
        assertEquals(2.35, BasketTracker.latestCost(basket, latest))
        assertNull(BasketTracker.latestCost(basket, emptyMap()))
    }

    @Test
    fun `receipt names are offered once and searched by substring`() {
        val names = BasketTracker.receiptItemNames(listOf(receipt(2, "milk" to 1.0, "oat milk" to 1.5), receipt(1, "milk" to 0.9)))
        assertEquals(listOf("milk", "oat milk"), names.map { it.first })
        assertEquals(listOf("milk", "oat milk"), BasketTracker.searchReceiptItems("MILK", names).map { it.first })
    }

    @Test
    fun `the basket's cost and price changes run oldest first`() {
        val receipts =
            listOf(
                receipt(0, "milk" to 1.00, "bread" to 1.00),
                receipt(10, "eggs" to 2.00),
                receipt(
                    20,
                    "milk" to 1.20,
                    "bread" to 0.90,
                    "eggs" to 2.00,
                ),
            )
        assertEquals(listOf(2.00, 2.10), BasketTracker.costOverTime(basket, receipts).map { it.cost })
        assertTrue(BasketTracker.costOverTime(basket.copy(items = emptyList()), receipts).isEmpty())
        val changes = BasketTracker.itemPriceChanges(basket, receipts)
        assertEquals(listOf("bread", "milk"), changes.map { it.name })
        assertEquals(-10.0, changes[0].change, 1e-9)
        assertEquals(20.0, changes[1].change, 1e-9)
        val (biggest, best) = BasketTracker.highlights(changes)
        assertEquals("milk", biggest?.name)
        assertEquals("bread", best?.name)
        assertEquals("+20%", BasketTracker.percentText(20.0))
        assertEquals("-10%", BasketTracker.percentText(-10.0))
        assertEquals(null to null, BasketTracker.highlights(emptyList()))
        assertTrue(BasketTracker.itemPriceChanges(basket, emptyList()).isEmpty())
        // Only rises: no best saving; only falls: no biggest rise.
        assertEquals(changes[1] to null, BasketTracker.highlights(changes.drop(1)))
        assertEquals(null to changes[0], BasketTracker.highlights(changes.take(1)))
    }

    @Test
    fun `discounts and unpriced lines don't move the basket`() {
        val milkOff = ReceiptItem.create("milk", normalizedName = "milk", unitPrice = -0.50)
        val freeEggs = ReceiptItem.create("eggs", normalizedName = "eggs", unitPrice = 0.0, totalPrice = 1.0)
        val receipts =
            listOf(
                receipt(0, "milk" to 1.00).let { it.copy(items = it.items + freeEggs) },
                receipt(20, "milk" to 1.20, "eggs" to 2.00).let { it.copy(items = it.items + milkOff) },
            )
        assertEquals(listOf(1.00, 3.20), BasketTracker.costOverTime(basket, receipts).map { it.cost })
        val changes = BasketTracker.itemPriceChanges(basket, receipts)
        assertEquals(listOf("milk"), changes.map { it.name })
        assertEquals(20.0, changes.single().change, 1e-9)
    }
}

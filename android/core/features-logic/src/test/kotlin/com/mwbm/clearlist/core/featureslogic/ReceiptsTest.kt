package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS ReceiptParsingTests, ReceiptCheckOffTests, BuyAgainMatchingTests,
 * BasketCostTests, SplitDuplicateIDTests (Cycle1ShoppingReceiptTests), the
 * basket and receipt-text tests of Cycle2ShoppingReceiptTests,
 * ProductNamingReceiptTests, ReceiptHistoryTests (keys and display), and the
 * receipt review, parsing and photo tests of Round2ShoppingTests.
 */
class ReceiptsTest {
    private fun lines(vararg texts: String) = texts.map { OcrLine(it, 0.95f) }

    private val utc = ZoneOffset.UTC
    private val now = Instant.ofEpochSecond(1_800_000_000) // 2027-01-15 08:00 UTC

    private fun parse(vararg texts: String) = ReceiptParser.parse(lines(*texts), now, utc)

    // Parsing

    @Test
    fun `pack size is not read as a quantity`() {
        val item = parse("WEETABIX 24 2.50").items.single()
        assertEquals("WEETABIX 24", item.name)
        assertEquals(1, item.quantity)
        assertEquals(2.50, item.totalPrice)
    }

    @Test
    fun `separated quantity markers are parsed`() {
        val receipt = parse("MILK x 2 3.00", "2 x BREAD 2.40", "3XL TEE 5.00")
        assertEquals(listOf("MILK", "BREAD", "3XL TEE"), receipt.items.map { it.name })
        assertEquals(listOf(2, 2, 1), receipt.items.map { it.quantity })
        assertEquals(1.50, receipt.items[0].unitPrice)
        assertEquals(1.20, receipt.items[1].unitPrice)
    }

    @Test
    fun `discount lines keep their sign`() {
        val receipt = parse("BANANAS 1.20", "MULTIBUY SAVING -0.50", "OFFER £-0.30")
        assertEquals(listOf(1.20, -0.50, -0.30), receipt.items.map { it.totalPrice })
        assertEquals("MULTIBUY SAVING", receipt.items[1].name)
        // Totals fall back to the item sum, discounts included.
        assertEquals(0.40, receipt.total)
    }

    @Test
    fun `savings line does not replace the total`() {
        val receipt = parse("TESCO", "APPLES 2.00", "TOTAL 12.34", "TOTAL SAVINGS -1.50")
        assertEquals("TESCO", receipt.storeName)
        assertEquals(12.34, receipt.total)
    }

    @Test
    fun `lines without prices yield no items`() {
        val receipt = parse("WELCOME", "THANK YOU FOR SHOPPING")
        assertTrue(receipt.items.isEmpty())
        assertNull(receipt.total)
    }

    @Test
    fun `store, payment, subtotal and tax are read from their lines`() {
        val receipt = parse("Corner Shop", "MILK 1.00", "SUBTOTAL 1.00", "VAT 0.20", "TOTAL 1.20", "VISA DEBIT")
        assertEquals("Corner Shop", receipt.storeName)
        assertEquals(1.00, receipt.subtotal)
        assertEquals(0.20, receipt.tax)
        assertEquals(1.20, receipt.total)
        assertEquals("Card (Visa)", receipt.paymentMethod)
        assertEquals(listOf("MILK"), receipt.items.map { it.name })
        // No known store and no readable header in the first three lines.
        assertEquals("Unknown Store", parse("AB", "--", "12", "MILK 1.00").storeName)
        // Otherwise the first readable line, even an item, as on iOS.
        assertEquals("MILK 1.00", parse("AB", "MILK 1.00").storeName)
    }

    @Test
    fun `low-confidence lines are flagged for review`() {
        val receipt = ReceiptParser.parse(listOf(OcrLine("MILK 1.00", 0.84f), OcrLine("EGGS 2.00", 0.9f)), now, utc)
        assertEquals(listOf(true, false), receipt.items.map { it.needsReview })
    }

    @Test
    fun `match keys cover the parsed and printed names`() {
        assertEquals(setOf("white bread", "hovis soft white bread"), ReceiptParser.matchKeys("Hovis Soft White Bread 800G", "White Bread"))
        assertEquals(setOf("greek yogurt"), ReceiptParser.matchKeys("Tesco Greek Yogurt 500g", "greek yogurt"))
        assertTrue(ReceiptParser.matchKeys("", "").isEmpty())
    }

    @Test
    fun `absurd quantities are clamped not trapped`() {
        val receipt = parse("99999999999999999999999 x MILK 2.00", "5000 x BREAD 5.00", "3000000000 x EGGS 1.00")
        val quantities = receipt.items.associate { it.name to it.quantity }
        // iOS counts in 64 bits: past 32 bits is still a number, clamped like any other.
        assertEquals(ReceiptQuantity.range.last, quantities["EGGS"])
        assertEquals(1, quantities["MILK"])
        assertEquals(ReceiptQuantity.range.last, quantities["BREAD"])
        assertTrue(receipt.items.all { it.quantity in ReceiptQuantity.range })
    }

    @Test
    fun `overlong price digits are not infinite`() {
        val digits = "9".repeat(400)
        val receipt = parse("MILK $digits.00", "BREAD 1.20", "TOTAL $digits.00")
        assertEquals(listOf("BREAD"), receipt.items.map { it.name })
        assertTrue(receipt.total?.isFinite() ?: true)
        assertTrue(receipt.items.all { it.totalPrice.isFinite() && it.unitPrice.isFinite() })
    }

    @Test
    fun `future dates become today`() {
        assertEquals(now, parse("TESCO", "01/02/2099", "MILK 1.00").receiptDate)
        assertEquals(now, AiReceipt.receiptDate("2099-01-01", now, utc))
        assertEquals(now, AiReceipt.receiptDate(null, now, utc))
        assertEquals(now, AiReceipt.receiptDate("not a date", now, utc))
        assertTrue(AiReceipt.receiptDate("2026-03-01", now, utc) < now)
        assertEquals(now, ReceiptDates.clamped(now.plusSeconds(60), now))
    }

    @Test
    fun `printed dates are read in UK order and impossible ones skipped`() {
        fun date(vararg texts: String) = parse(*texts).receiptDate.atZone(utc).toLocalDate()
        assertEquals(LocalDate.of(2026, 3, 4), date("04/03/2026 14:02"))
        assertEquals(LocalDate.of(2026, 3, 4), date("04-03-26"))
        assertEquals(LocalDate.of(1999, 3, 4), date("04/03/99"))
        assertEquals(LocalDate.of(2026, 3, 4), date("2026-03-04"))
        assertEquals(LocalDate.of(2026, 10, 12), date("12 Oct 2026"))
        assertEquals(LocalDate.of(2026, 10, 12), date("Date: 12th OCTOBER 2026"))
        assertEquals(LocalDate.of(2026, 10, 12), date("Oct 12, 2026"))
        // 31 February isn't a day: the next line's date is used.
        assertEquals(LocalDate.of(2026, 1, 9), date("31/02/2026", "09/01/2026"))
        assertEquals(now, parse("No date here").receiptDate)
    }

    // AI receipts

    @Test
    fun `AI generic names are re-keyed on device`() {
        val json =
            """
            {"storeName": "Tesco", "items": [
              {"name": "Tesco Perfectly Ripe Mango", "normalizedName": "Perfectly Ripe Mango", "totalPrice": 1.25},
              {"name": "Sainsbury's Mango Each", "normalizedName": "  ", "totalPrice": 1.10},
              {"name": "ASDA Mango", "totalPrice": 0.99},
              {"name": "Mango Chutney 340G", "normalizedName": "mango chutney", "totalPrice": 1.80}
            ]}
            """.trimIndent()
        val receipt = assertNotNull(AiReceipt.parseJson(json, now, utc))
        assertEquals(
            listOf("Tesco Perfectly Ripe Mango", "Sainsbury's Mango Each", "ASDA Mango", "Mango Chutney 340G"),
            receipt.items.map { it.name },
        )
        assertEquals(listOf("mango", "mango", "mango", "mango chutney"), receipt.items.map { it.normalizedName })
    }

    @Test
    fun `AI JSON is sanitised before review`() {
        val json =
            """
            ```json
            {"storeName": "Tesco", "date": "2099-12-31", "total": 1e300, "subtotal": 3.5,
             "items": [
               {"name": "Milk", "quantity": 1000000000000, "unitPrice": 1.2, "totalPrice": 2.4, "confidence": 7},
               {"name": "Absurd", "quantity": 1, "totalPrice": 1e300},
               {"name": "Bread", "totalPrice": 1.1}
             ]}
            ```
            """.trimIndent()
        val receipt = assertNotNull(AiReceipt.parseJson(json, now, utc))
        assertEquals(listOf("Milk", "Bread"), receipt.items.map { it.name })
        assertEquals(ReceiptQuantity.range.last, receipt.items.first().quantity)
        assertEquals(1.0, receipt.items.first().confidence)
        assertEquals(AiReceipt.DEFAULT_CONFIDENCE, receipt.items[1].confidence)
        assertEquals(1.1, receipt.items[1].unitPrice)
        assertEquals(now, receipt.receiptDate)
        assertEquals(3.5, receipt.subtotal)
        // The absurd total is dropped and recomputed from the kept lines.
        assertEquals(3.5, receipt.total)
        assertNull(AiReceipt.parseJson("Sorry, I couldn't read that", now, utc))
    }

    @Test
    fun `AI fields of the wrong type fall back as on iOS`() {
        val eggs = """{"name": "Eggs", "quantity": 2.5, "totalPrice": 3, "confidence": "high"}"""
        val json = """{"storeName": 7, "total": "9.99", "items": [$eggs]}"""
        val receipt = assertNotNull(AiReceipt.parseJson(json, now, utc))
        assertEquals("Unknown Store", receipt.storeName)
        val line = receipt.items.single()
        assertEquals(1, line.quantity)
        assertEquals(3.0, line.totalPrice)
        assertEquals(AiReceipt.DEFAULT_CONFIDENCE, line.confidence)
        // A string total isn't a number: the lines' sum is used.
        assertEquals(3.0, receipt.total)
    }

    @Test
    fun `on-device scan keeps the printed name and keys the product`() {
        val item = parse("TESCO PERFECTLY RIPE MANGO 1.25").items.single()
        assertEquals("TESCO PERFECTLY RIPE MANGO", item.name)
        assertEquals("mango", item.normalizedName)
        assertEquals("🥭", item.emoji)
        assertEquals(AisleCategory.PRODUCE, item.category)
    }

    // Photo detection

    @Test
    fun `receipt heuristic needs keywords and currency`() {
        val pounds = ReceiptPhotoDetector.currencyMarkers("GBP", "£")
        assertTrue(ReceiptPhotoDetector.looksLikeReceipt(listOf("TOTAL £12.00", "VAT 2.00", "CARD PAYMENT"), pounds))
        assertFalse(ReceiptPhotoDetector.looksLikeReceipt(listOf("TOTAL 12.00", "VAT 2.00", "CARD PAYMENT"), pounds))
        assertFalse(ReceiptPhotoDetector.looksLikeReceipt(listOf("Holiday photo £"), pounds))
    }

    @Test
    fun `the chosen currency counts as a currency marker`() {
        val euro = ReceiptPhotoDetector.currencyMarkers("EUR", "€")
        assertTrue(ReceiptPhotoDetector.looksLikeReceipt(listOf("TOTAL €12.00", "VAT 2.00", "CARD PAYMENT"), euro))
        assertTrue(ReceiptPhotoDetector.looksLikeReceipt(listOf("TOTAL 12.00 EUR", "VAT 2.00", "CARD"), euro))
        // "US$" is printed as a bare "$" on receipts.
        val dollar = ReceiptPhotoDetector.currencyMarkers("USD", "US$")
        assertTrue("$" in dollar)
        assertTrue(ReceiptPhotoDetector.looksLikeReceipt(listOf("TOTAL $12.00", "TAX 1.00", "CARD"), dollar))
        // Pounds always count; text with no currency never does.
        assertTrue(ReceiptPhotoDetector.looksLikeReceipt(listOf("TOTAL £12.00", "VAT 2.00", "CARD"), euro))
        assertFalse(ReceiptPhotoDetector.looksLikeReceipt(listOf("TOTAL 12.00", "VAT 2.00", "CARD"), euro))
        assertFalse("" in ReceiptPhotoDetector.currencyMarkers("CHF", "CHF"))
    }

    // Check-off

    private fun permanent(
        name: String,
        createdAt: Long,
        archived: Boolean = false,
        template: Boolean = false,
        type: ListType = ListType.GROCERY,
    ) = ClearList(
        name = name,
        listType = type,
        isPermanent = true,
        isArchived = archived,
        isTemplate = template,
        createdAt = Instant.ofEpochSecond(createdAt),
    )

    @Test
    fun `fallback skips archived, template and non-grocery lists`() {
        val weekly = permanent("Weekly", 4)
        val candidates =
            listOf(
                // An everyday (not permanent) list is never the fallback.
                permanent("Party", 0).copy(isPermanent = false),
                permanent("Old", 1, archived = true),
                permanent("Template", 2, template = true),
                permanent("Packing", 3, type = ListType.PACKING),
                weekly,
                permanent("Later", 5),
            )
        assertEquals(weekly.id, ReceiptCheckOff.targetList(null, candidates, "me") { true }?.id)
    }

    @Test
    fun `scan target wins and a deleted or read-only target is ignored`() {
        val weekly = permanent("Weekly", 1)
        val party = permanent("Party", 2, type = ListType.GENERAL)
        assertEquals(party.id, ReceiptCheckOff.targetList(party, listOf(weekly), "me") { true }?.id)
        assertNull(ReceiptCheckOff.targetList(party, listOf(weekly), "me") { it.id != party.id })
        val viewing = party.copy(isSharedRemotely = true, sharedAccountScope = "me", shareRole = ShareRole.VIEWER)
        assertNull(ReceiptCheckOff.targetList(viewing, listOf(weekly), "me") { true })
        // Another account's shared copy isn't this user's to tick.
        assertNull(
            ReceiptCheckOff.targetList(viewing.copy(shareRole = ShareRole.EDITOR, sharedAccountScope = "them"), emptyList(), "me") { true },
        )
    }

    @Test
    fun `matches use normalised names and skip checked items`() {
        val items =
            listOf("Semi Skimmed Milk " to false, "Bread" to true, "Greek Yogurt" to false, "Eggs" to false)
                .map { (name, checked) -> ListItem(name = name, isChecked = checked) }
        val keys =
            ReceiptParser.matchKeys("S/S MILK 2PT", "semi skimmed milk") +
                ReceiptParser.matchKeys("BREAD", "bread") +
                ReceiptParser.matchKeys("Tesco Greek Yogurt 500g", "greek yogurt")
        assertEquals(listOf("Greek Yogurt", "Semi Skimmed Milk "), ReceiptCheckOff.matches(items, keys).map { it.name }.sorted())
    }

    // Buy Again

    @Test
    fun `items already on the list are matched by normalised name`() {
        val milk = ReceiptItem.create("Tesco Whole Milk 2pt", normalizedName = "whole milk", unitPrice = 1.45)
        val bread = ReceiptItem.create("Bread", unitPrice = 1.10)
        assertEquals(listOf("Bread"), BuyAgain.newItems(listOf(milk, bread), listOf("Whole Milk ")).map { it.name })
    }

    @Test
    fun `previously added raw name counts as on the list`() {
        val yogurt = ReceiptItem.create("Tesco Greek Yogurt 500g", normalizedName = "greek yogurt", unitPrice = 1.00)
        assertTrue(BuyAgain.newItems(listOf(yogurt), listOf("Tesco Greek Yogurt 500g")).isEmpty())
    }

    @Test
    fun `duplicate receipt lines are offered once and savings never`() {
        val items =
            listOf(
                ReceiptItem.create("EGGS", normalizedName = "eggs", unitPrice = 2.00),
                ReceiptItem.create("Eggs", normalizedName = "eggs", unitPrice = 2.00),
                ReceiptItem.create("Butter", unitPrice = 1.80),
                ReceiptItem.create("Clubcard Price", unitPrice = -0.75),
                ReceiptItem.create("Carrier Bag", unitPrice = 0.0),
            )
        assertEquals(listOf("EGGS", "Butter"), BuyAgain.newItems(items, emptyList()).map { it.name })
    }

    @Test
    fun `list and Buy Again lookups find the same mango in every store`() {
        val items =
            listOf("TESCO PERFECTLY RIPE MANGO", "Sainsbury's Mango Each", "ASDA Mango", "Mango Chutney 340G")
                .map { ReceiptItem.create(it, normalizedName = ProductName.canonical(it), unitPrice = 1.0) }
        assertEquals(listOf("Mango Chutney 340G"), BuyAgain.newItems(items, listOf("Mangoes")).map { it.name })
    }

    // Basket cost

    private val day = 86_400L

    private fun at(seconds: Long) = Instant.ofEpochSecond(seconds)

    @Test
    fun `items first seen later do not inflate the series`() {
        val series =
            BasketCost.series(
                listOf(
                    BasketCost.Observation(at(0), listOf("milk" to 1.00, "bread" to 1.00)),
                    BasketCost.Observation(at(day), listOf("eggs" to 3.00)),
                    BasketCost.Observation(at(2 * day), listOf("milk" to 1.10, "eggs" to 3.20)),
                ),
                setOf("milk", "bread", "eggs", "butter"),
            )
        assertEquals(listOf(2.00, 2.10), series.map { it.cost })
        assertEquals(listOf(at(0), at(2 * day)), series.map { it.date })
    }

    @Test
    fun `no point until half the basket is priced`() {
        val series =
            BasketCost.series(
                listOf(
                    BasketCost.Observation(at(0), listOf("milk" to 1.00, "crisps" to 0.80)),
                    BasketCost.Observation(at(day), listOf("bread" to 1.20)),
                ),
                setOf("milk", "bread", "eggs", "butter"),
            )
        assertEquals(listOf(2.20), series.map { it.cost })
    }

    @Test
    fun `untracked receipts produce no points`() {
        assertTrue(BasketCost.series(listOf(BasketCost.Observation(at(0), listOf("crisps" to 0.80))), setOf("milk")).isEmpty())
    }

    @Test
    fun `latest prices take the newest receipt and its store`() {
        fun receipt(
            store: String,
            time: Long,
            vararg lines: Pair<String, Double>,
        ) = Receipt(
            storeName = store,
            receiptDate = at(time),
            total = 3.0,
            items =
                lines.map {
                    ReceiptItem.create(it.first, unitPrice = it.second)
                },
        )
        val latest =
            BasketCost.latestPrices(
                listOf(
                    receipt("Aldi", 200, "Milk" to 1.10, "Bread" to -0.20),
                    receipt("Tesco", 100, "Milk" to 1.00, "Bread" to 1.50),
                ),
            )
        assertEquals(BasketCost.LatestPrice(1.10, "Aldi"), latest["milk"])
        // A saving line isn't the item's price.
        assertEquals(BasketCost.LatestPrice(1.50, "Tesco"), latest["bread"])
        assertNull(latest["eggs"])
    }

    // Stored receipts

    @Test
    fun `receipt text uses the shared currency format`() {
        val receipt =
            Receipt(
                storeName = "Tesco",
                receiptDate = at(1_800_000_000),
                total = 12.5,
                subtotal = 10.42,
                tax = 2.08,
                items =
                    listOf(
                        ReceiptItem.create("Milk", category = AisleCategory.DAIRY, emoji = "🥛", quantity = 2, unitPrice = 1.0),
                        ReceiptItem.create("Apples", category = AisleCategory.PRODUCE, emoji = "🍎", unitPrice = 2.0),
                    ),
            )
        val text = receipt.exportText("GBP", Locale.UK, utc)

        fun money(value: Double) = CurrencyFormat.asCurrency(value, "GBP", Locale.UK)
        assertEquals(
            listOf(
                "🏪 Tesco",
                "15 Jan 2027",
                "",
                "🥛 2x Milk  ${money(2.0)}",
                "🍎 Apples  ${money(2.0)}",
                "",
                "Subtotal: ${money(10.42)}",
                "Tax: ${money(2.08)}",
                "Total: ${money(12.5)}",
            ),
            text.lines(),
        )
        assertEquals("🧾", receipt.copy(storeName = "Corner Shop").storeEmoji)
    }

    @Test
    fun `mirrored lines are shown once`() {
        val eggs = ReceiptItem.create("Eggs", unitPrice = 2.0)
        val receipt =
            Receipt(storeName = "Tesco", total = 5.0, items = listOf(eggs, eggs.copy(), ReceiptItem.create("Bread", unitPrice = 1.0)))
        assertEquals(listOf("Bread", "Eggs"), receipt.uniqueItems.map { it.name }.sorted())
        assertEquals(2, receipt.itemCount)
        assertEquals(2, receipt.exportText("GBP", Locale.UK, utc).split("Eggs").size)
        assertEquals(2, BuyAgain.newItems(receipt.uniqueItems, emptyList()).size)
    }

    @Test
    fun `total sort treats non-finite totals as zero`() {
        assertEquals(0.0, Receipt.sortAmount(Receipt(storeName = "A", total = Double.NaN)))
        assertEquals(0.0, Receipt.sortAmount(Receipt(storeName = "B", total = Double.POSITIVE_INFINITY)))
        assertEquals(4.5, Receipt.sortAmount(Receipt(storeName = "C", total = 4.5)))
    }

    @Test
    fun `purchase lines are finite and positive, and quantities stay in range`() {
        assertTrue(ReceiptItem.create("Milk", unitPrice = 1.0).isPurchaseLine)
        assertFalse(ReceiptItem.create("Saving", unitPrice = -1.0).isPurchaseLine)
        assertFalse(ReceiptItem.create("Bag", unitPrice = 0.0).isPurchaseLine)
        assertFalse(ReceiptItem(name = "Bad", unitPrice = Double.NaN, totalPrice = 1.0).isPurchaseLine)
        assertFalse(ReceiptItem(name = "Huge", unitPrice = 1.0, totalPrice = 1e300).isPurchaseLine)
        assertEquals(999, ReceiptItem(name = "Many", quantity = 5_000, unitPrice = 1.0).safeQuantity)
        assertEquals(1, ReceiptItem(name = "None", quantity = -3, unitPrice = 1.0).safeQuantity)
        assertTrue(ReceiptItem.create("Smudged", unitPrice = 1.0, confidence = 0.5).needsReview)
    }

    @Test
    fun `new lines are keyed by their canonical name`() {
        val typed = EditableReceiptItem.typed("TESCO PERFECTLY RIPE MANGO", unitPrice = 1.0, confidence = 1.0, needsReview = false)
        assertEquals(ProductName.canonical("TESCO PERFECTLY RIPE MANGO"), typed.normalizedName)
        assertEquals("1.00", typed.unitPriceText)

        val parsed =
            ParsedReceiptItem(
                name = "Tesco Greek Yogurt 500g",
                normalizedName = "",
                emoji = "🥛",
                category = AisleCategory.DAIRY,
                quantity = 1,
                unitPrice = 1.0,
                totalPrice = 1.0,
                confidence = 1.0,
                needsReview = false,
            )
        assertEquals(ProductName.canonical("Tesco Greek Yogurt 500g"), EditableReceiptItem.from(parsed).normalizedName)
        assertEquals("greek yogurt", EditableReceiptItem.from(parsed.copy(normalizedName = "greek yogurt")).normalizedName)
        assertEquals(
            ProductName.canonical("Tesco Greek Yogurt 500g"),
            ReceiptItem.create("Tesco Greek Yogurt 500g", unitPrice = 1.0).normalizedName,
        )
    }

    @Test
    fun `editing the unit price recalculates the total`() {
        val row =
            EditableReceiptItem
                .typed(
                    "Milk",
                    unitPrice = 1.0,
                    confidence = 1.0,
                    needsReview = false,
                ).copy(quantity = 3, unitPriceText = "1.25")
        val edited = row.recalculatedFromUnitPrice(Locale.UK)
        assertEquals(1.25, edited.unitPrice)
        assertEquals(3.75, edited.totalPrice)
        assertEquals(1.0, row.copy(unitPriceText = "abc").recalculatedFromUnitPrice(Locale.UK).unitPrice)
    }

    @Test
    fun `payment picker has a tag for any parsed method`() {
        val standard = ReceiptReviewEditing.standardPaymentOptions
        assertEquals(standard, ReceiptReviewEditing.paymentOptions(null))
        assertEquals(standard, ReceiptReviewEditing.paymentOptions(""))
        assertEquals(standard, ReceiptReviewEditing.paymentOptions("Cash"))
        assertEquals(standard + "Visa Debit", ReceiptReviewEditing.paymentOptions("Visa Debit"))
    }

    @Test
    fun `a write after removal is dropped not misdirected`() {
        fun row(
            name: String,
            price: Double,
        ) = EditableReceiptItem.typed(name, price, 1.0, false)
        var items = listOf(row("Milk", 1.0), row("Bread", 2.0), row("Eggs", 3.0))
        val removed = items[1]
        items = ReceiptReviewEditing.remove(items, removed.id)
        // A focused field commits after its row is gone: nothing else may change.
        assertNull(ReceiptReviewEditing.update(items, removed.id, removed.copy(name = "Late keystroke")))
        assertEquals(listOf("Milk", "Eggs"), items.map { it.name })
        items = assertNotNull(ReceiptReviewEditing.update(items, items[1].id, items[1].copy(quantity = 4)))
        assertEquals(listOf(1, 4), items.map { it.quantity })
    }

    @Test
    fun `price deltas need a finite median and a five percent move`() {
        fun row(
            name: String,
            price: Double,
        ) = EditableReceiptItem.typed(name, price, 1.0, false).copy(normalizedName = name.lowercase())
        val milk = row("Milk", 1.10)
        val bread = row("Bread", 1.02)
        val broken = row("Broken", Double.POSITIVE_INFINITY)
        val deltas = ReceiptReviewEditing.priceDeltas(listOf(milk, bread, broken), mapOf("milk" to 1.00, "bread" to 1.00, "broken" to 1.00))
        assertEquals(setOf(milk.id), deltas.keys)
        assertTrue(abs((deltas[milk.id] ?: 0.0) - 10) < 0.0001)
        assertTrue(ReceiptReviewEditing.priceDeltas(listOf(milk), mapOf("milk" to 0.0)).isEmpty())
    }

    @Test
    fun `rebuilt key only reports a change`() {
        val key = ProductName.canonical("Tesco Finest Strawberries 400g")
        assertNull(ReceiptMaintenance.rebuiltKey(key, "anything"))
        assertNull(ReceiptMaintenance.rebuiltKey("", "   "))
        assertEquals(key, ReceiptMaintenance.rebuiltKey("", "Tesco Finest Strawberries 400g"))
        assertEquals(ProductName.canonical("tesco perfectly ripe mango"), ReceiptMaintenance.rebuiltKey("tesco perfectly ripe mango", "x"))
        assertTrue(ReceiptMaintenance.needsKeyRebuild(0))
        assertFalse(ReceiptMaintenance.needsKeyRebuild(ReceiptMaintenance.PRODUCT_KEYS_VERSION))
    }

    // Share Out with mirrored rows

    @Test
    fun `duplicate item ids do not trap`() {
        val id = UUID.randomUUID()
        val items = listOf(ListItem(id = id, name = "Milk"), ListItem(id = id, name = "Milk copy"))
        val alex = AssignablePerson("Alex", null, "#FF6B6B")
        for (strategy in ShareOutStrategy.entries) {
            assertEquals(mapOf(id to alex), ListAssignments.shareOut(items, listOf(alex), strategy = strategy, aisleOrder = emptyList()))
        }
    }
}

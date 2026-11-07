package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LoyaltyCard
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The receipt review screen's state and edits (iOS `ReceiptReviewView`, ViewsReceiptReviewView.swift:27-707): how a
 * receipt just read opens, each edit of a line, the totals and their mismatch warning, verifying, the loyalty card and
 * shopper suggested, and the receipt Save Receipt stores. iOS's own review tests (Round2ReceiptReviewTests,
 * ReceiptHistoryDisplayTests' new-line keys and payment picker) are ported in [ReceiptsTest].
 */
class ReceiptReviewFormTest {
    private val london = ZoneId.of("Europe/London")
    private val now = Instant.parse("2026-10-29T10:00:00Z")
    private val read = Instant.parse("2026-10-28T12:00:00Z")

    private fun line(
        name: String,
        quantity: Int,
        price: Double,
        confidence: Double = 0.97,
    ) = ParsedReceiptItem(
        name = name,
        normalizedName = ProductName.canonical(name),
        emoji = "📦",
        category = AisleCategory.OTHER,
        quantity = quantity,
        unitPrice = price,
        totalPrice = quantity * price,
        confidence = confidence,
        needsReview = confidence < ReceiptParser.REVIEW_BELOW,
    )

    /** The receipt the iOS references review (tools/ios_gallery_review.patch): £10.75 of lines against £11.50 read. */
    private val tesco =
        ParsedReceipt(
            storeName = "Tesco",
            receiptDate = read,
            items =
                listOf(
                    line("Semi Skimmed Milk", 1, 1.45),
                    line("Sourdough Bread", 1, 1.40),
                    line("Free Range Eggs", 2, 1.85),
                    line("Bananas", 1, 0.95, confidence = 0.62),
                    line("Mature Cheddar", 1, 3.25),
                ),
            subtotal = 11.50,
            tax = 1.92,
            total = 11.50,
            paymentMethod = "Contactless",
        )

    private fun form(parsed: ParsedReceipt = tesco) = ReceiptReviewForm.of(parsed, now)

    private fun ReceiptReviewForm.line(name: String) = items.first { it.name == name }

    // Opening

    @Test
    fun `a receipt just read opens with its store, date, payment, lines and totals`() {
        val form = form()
        assertEquals("Tesco", form.storeName)
        assertEquals(read, form.receiptDate)
        assertEquals("Contactless", form.paymentMethod)
        assertEquals(ReceiptReviewEditing.standardPaymentOptions, form.paymentOptions)
        assertEquals(tesco.items.map { it.id }, form.items.map { it.id })
        assertEquals(listOf("11.50", "1.92", "11.50"), listOf(form.subtotalText, form.taxText, form.totalText))
        assertNull(form.editingItemId)
        assertEquals(1, form.reviewCount)
        assertFalse(form.isFullyVerified)
    }

    @Test
    fun `nothing read opens blank, a future date opens as now, and a method the picker lacks is added to it`() {
        val form = form(ParsedReceipt(receiptDate = now.plusSeconds(86_400), paymentMethod = "Visa Debit"))
        assertEquals(now, form.receiptDate)
        assertEquals(listOf("", "", ""), listOf(form.subtotalText, form.taxText, form.totalText))
        assertEquals(ReceiptReviewEditing.standardPaymentOptions + "Visa Debit", form.paymentOptions)
        assertEquals("", form(ParsedReceipt()).paymentMethod)
    }

    @Test
    fun `amounts open as Swift's printf writes them, half to even`() {
        // 1.005 is really 1.00499…: "%.2f" writes 1.00 on iOS, where Java's String.format writes 1.01.
        val form = form(ParsedReceipt(total = 1.005, items = listOf(line("Milk", 1, 1.005))))
        assertEquals("1.00", form.totalText)
        assertEquals("1.00", form.items.single().unitPriceText)
    }

    // Editing a line

    @Test
    fun `a row's editor opens on a tap, closes on another, and moves to another row`() {
        val form = form()
        val milk = form.items[0].id
        val bread = form.items[1].id
        assertEquals(milk, form.toggleEditing(milk).editingItemId)
        assertNull(form.toggleEditing(milk).toggleEditing(milk).editingItemId)
        assertEquals(bread, form.toggleEditing(milk).toggleEditing(bread).editingItemId)
    }

    @Test
    fun `renaming a line gives it the name's emoji, aisle and product key`() {
        val form = form()
        val renamed = form.rename(form.items[4].id, "Bananas").items[4]
        assertEquals("Bananas", renamed.name)
        assertEquals(ProductName.canonical("Bananas"), renamed.normalizedName)
        assertEquals(AisleCategory.PRODUCE, renamed.category)
        assertEquals("🍌", renamed.emoji)
        // The name decides the aisle again, over one picked before (iOS sets both on every change of the name).
        val picked = form.withCategory(form.items[4].id, AisleCategory.FROZEN)
        assertEquals(AisleCategory.FROZEN, picked.items[4].category)
        assertEquals(AisleCategory.PRODUCE, picked.rename(form.items[4].id, "Bananas").items[4].category)
    }

    @Test
    fun `quantity steps between one and 999, and the line's total follows`() {
        val form = form()
        val eggs = form.line("Free Range Eggs").id
        assertEquals(3, form.increment(eggs).line("Free Range Eggs").quantity)
        assertEquals(5.55, form.increment(eggs).line("Free Range Eggs").totalPrice, 1e-9)
        val one = form.decrement(eggs)
        assertEquals(1, one.line("Free Range Eggs").quantity)
        assertEquals(1.85, one.line("Free Range Eggs").totalPrice, 1e-9)
        assertEquals(one, one.decrement(eggs))
        val most = form.copy(items = form.items.map { if (it.id == eggs) it.copy(quantity = 999) else it })
        assertEquals(most, most.increment(eggs))
    }

    @Test
    fun `the unit price follows what reads as an amount, and the total with it`() {
        val form = form()
        val eggs = form.line("Free Range Eggs").id
        val typed = form.unitPriceTyped(eggs, "2.10", Locale.UK).line("Free Range Eggs")
        assertEquals(2.10, typed.unitPrice)
        assertEquals(4.20, typed.totalPrice, 1e-9)
        // Half typed, or not a price: the field shows it, the price stays.
        val half = form.unitPriceTyped(eggs, "2.1x", Locale.UK).line("Free Range Eggs")
        assertEquals("2.1x", half.unitPriceText)
        assertEquals(1.85, half.unitPrice)
        // A decimal comma where the locale writes one.
        assertEquals(2.25, form.unitPriceTyped(eggs, "2,25", Locale.GERMANY).line("Free Range Eggs").unitPrice)
    }

    @Test
    fun `Verified checks the line, clears its flag and closes its editor`() {
        val form = form()
        val bananas = form.line("Bananas").id
        val verified = form.toggleEditing(bananas).verify(bananas)
        assertTrue(verified.line("Bananas").isVerified)
        assertFalse(verified.line("Bananas").needsReview)
        assertNull(verified.editingItemId)
        assertEquals(0, verified.reviewCount)
        assertFalse(verified.isFullyVerified)
    }

    @Test
    fun `Mark All Verified verifies every line`() {
        val all = form().markAllVerified()
        assertTrue(all.items.all { it.isVerified && !it.needsReview })
        assertTrue(all.isFullyVerified)
        assertEquals(0, all.reviewCount)
    }

    @Test
    fun `Remove Item closes the editor first, and an edit arriving after it changes nothing`() {
        val form = form()
        val bread = form.line("Sourdough Bread").id
        val removed = form.toggleEditing(bread).remove(bread)
        assertNull(removed.editingItemId)
        assertEquals(4, removed.items.size)
        assertEquals(removed, removed.rename(bread, "Late keystroke"))
        assertEquals(removed, removed.unitPriceTyped(bread, "9.99"))
        assertEquals(removed, removed.verify(bread).copy(editingItemId = null))
    }

    @Test
    fun `Add Missing Item adds a blank line with its editor open`() {
        val added = form().addMissingItem()
        val blank = added.items.last()
        assertEquals(6, added.items.size)
        assertEquals("", blank.name)
        assertEquals(0.0, blank.unitPrice)
        assertEquals("0.00", blank.unitPriceText)
        assertEquals(1, blank.quantity)
        assertFalse(blank.needsReview)
        assertEquals("📦", blank.emoji)
        assertEquals(blank.id, added.editingItemId)
    }

    // Totals

    @Test
    fun `lines more than 2p from the total show the mismatch, and Add Difference makes it up`() {
        val form = form()
        assertEquals(ReceiptReviewForm.Mismatch(10.75, 11.50), form.mismatch(Locale.UK))
        val fixed = form.addDifference(Locale.UK)
        val misc = fixed.items.last()
        assertEquals("Miscellaneous", misc.name)
        assertEquals(0.75, misc.unitPrice, 1e-9)
        assertEquals(1, misc.quantity)
        assertNull(fixed.mismatch(Locale.UK))
        assertEquals(11.50, fixed.itemSum)
        // Lines over the total are made up with a negative line.
        assertEquals(
            -0.75,
            form
                .withTotalText("10.00")
                .addDifference(Locale.UK)
                .items
                .last()
                .unitPrice,
            1e-9,
        )
    }

    @Test
    fun `no warning within 2p, without a readable total, or without lines`() {
        val form = form()
        assertNull(form.withTotalText("10.77").mismatch(Locale.UK))
        assertNotNull(form.withTotalText("10.78").mismatch(Locale.UK))
        assertNull(form.withTotalText("").mismatch(Locale.UK))
        assertNull(form.withTotalText("eleven").mismatch(Locale.UK))
        assertNull(form.copy(items = emptyList()).mismatch(Locale.UK))
        assertEquals(form, form.withTotalText("10.77").addDifference(Locale.UK).withTotalText("11.50"))
    }

    @Test
    fun `the lines add up in exact pennies`() {
        val form = form(ParsedReceipt(items = List(10) { line("Item $it", 1, 0.1) }))
        assertEquals(1.0, form.itemSum)
    }

    // Saving

    @Test
    fun `the receipt saved is what was reviewed`() {
        val card = UUID.randomUUID()
        val form =
            form()
                .withStoreName("Tesco Extra")
                .withPaymentMethod("Card")
                .withLoyaltyCard(card)
                .verify(form().line("Bananas").id)
        val id = UUID.randomUUID()
        val receipt = form.receipt("GBP", householdMe = null, locale = Locale.UK, id = id, createdAt = now)
        assertEquals(id, receipt.id)
        assertEquals("Tesco Extra", receipt.storeName)
        assertEquals(read, receipt.receiptDate)
        assertEquals(11.50, receipt.total)
        assertEquals(11.50, receipt.subtotal)
        assertEquals(1.92, receipt.tax)
        assertEquals("GBP", receipt.currency)
        assertEquals("Card", receipt.paymentMethod)
        assertEquals(card, receipt.loyaltyCardId)
        assertEquals(now, receipt.createdAt)
        assertFalse(receipt.isFullyVerified)
        assertEquals(form.items.map { it.name }, receipt.items.map { it.name })
        val eggs = receipt.items.first { it.name == "Free Range Eggs" }
        assertEquals(listOf(2.0, 1.85, 3.70), listOf(eggs.quantity.toDouble(), eggs.unitPrice, eggs.totalPrice))
        assertEquals(ProductName.canonical("Free Range Eggs"), eggs.normalizedName)
        val bananas = receipt.items.first { it.name == "Bananas" }
        assertTrue(bananas.isVerified)
        // Low confidence stays flagged on the stored line, as iOS's ReceiptItem init flags it.
        assertTrue(bananas.needsReview)
        assertFalse(receipt.items.first { it.name == "Mature Cheddar" }.needsReview)
    }

    @Test
    fun `with no total typed the lines' sum is saved, and blank fields save nothing`() {
        val form =
            form()
                .withTotalText("")
                .withSubtotalText(" ")
                .withTaxText("n/a")
                .withPaymentMethod("")
                .markAllVerified()
        val receipt = form.receipt("EUR", householdMe = null, locale = Locale.UK)
        assertEquals(10.75, receipt.total)
        assertNull(receipt.subtotal)
        assertNull(receipt.tax)
        assertNull(receipt.paymentMethod)
        assertTrue(receipt.isFullyVerified)
        assertEquals("EUR", receipt.currency)
    }

    @Test
    fun `a line with no name counts toward the total but isn't saved, and a line keeps its key or takes its name's`() {
        val form = form().addMissingItem().withTotalText("")
        val blank = form.items.last().id
        val priced = form.unitPriceTyped(blank, "2.00", Locale.UK)
        val receipt = priced.receipt("GBP", householdMe = null, locale = Locale.UK)
        assertEquals(5, receipt.items.size)
        assertEquals(12.75, receipt.total)
        val keyless = form.copy(items = form.items.map { it.copy(normalizedName = "") })
        assertEquals(
            keyless.items.filter { it.name.isNotEmpty() }.map { ProductName.canonical(it.name) },
            keyless.receipt("GBP", null).items.map { it.normalizedName },
        )
    }

    @Test
    fun `the receipt goes to the member chosen, else the household's current user`() {
        val me = UUID.randomUUID()
        val sam = UUID.randomUUID()
        assertEquals(me, form().receipt("GBP", householdMe = me).householdMemberId)
        assertEquals(sam, form().withHouseholdMember(sam).receipt("GBP", householdMe = me).householdMemberId)
        assertNull(form().receipt("GBP", householdMe = null).householdMemberId)
    }

    @Test
    fun `the check-off keys are every line's printed and normalised names`() {
        val form =
            form(
                ParsedReceipt(
                    items =
                        listOf(
                            line("Milk", 1, 1.0).copy(normalizedName = "semi skimmed milk"),
                            line("", 1, 0.5).copy(normalizedName = ""),
                        ),
                ),
            )
        assertEquals(setOf(ProductName.canonical("Milk"), ProductName.canonical("semi skimmed milk")), form.receiptKeys)
    }

    // Store details

    @Test
    fun `a day picked keeps the time of day, and can't be later than now`() {
        val form = form()
        // 28 Oct 12:00 UTC is 12:00 in London (GMT from 25 Oct); 20 Oct is in BST, so 12:00 there is 11:00 UTC.
        assertEquals(Instant.parse("2026-10-20T11:00:00Z"), form.withDay(LocalDate.of(2026, 10, 20), london, now).receiptDate)
        assertEquals(Instant.parse("2026-10-26T12:00:00Z"), form.withDay(LocalDate.of(2026, 10, 26), london, now).receiptDate)
        val today = form.copy(receiptDate = Instant.parse("2026-10-27T18:00:00Z")).withDay(LocalDate.of(2026, 10, 29), london, now)
        assertEquals(now, today.receiptDate)
    }

    @Test
    fun `the card whose store the receipt names is suggested, and the household's current user`() {
        val tesco = LoyaltyCard(cardName = "Clubcard", storeName = "TESCO")
        val boots = LoyaltyCard(cardName = "Advantage", storeName = "Boots")
        val me = HouseholdMember(name = "You", isCurrentUser = true)
        val sam = HouseholdMember(name = "Sam")
        val suggested = form().withStoreName("Tesco Express").suggestingCardAndShopper(listOf(boots, tesco), listOf(sam, me))
        assertEquals(tesco.id, suggested.loyaltyCardId)
        assertEquals(me.id, suggested.householdMemberId)

        // The first card that matches; no match leaves None.
        val second = LoyaltyCard(cardName = "Clubcard Plus", storeName = "Tesco")
        assertEquals(tesco.id, form().suggestingCardAndShopper(listOf(tesco, second), emptyList()).loyaltyCardId)
        assertNull(form().withStoreName("Lidl").suggestingCardAndShopper(listOf(tesco, boots), emptyList()).loyaltyCardId)
        // A card with no store name never matches (Foundation's `contains("")` is false), where Kotlin's would.
        val blank = LoyaltyCard(cardName = "Mystery", storeName = "")
        assertNull(form().suggestingCardAndShopper(listOf(blank), emptyList()).loyaltyCardId)
    }

    @Test
    fun `a card already chosen is kept, and so is the shopper chosen`() {
        val tesco = LoyaltyCard(cardName = "Clubcard", storeName = "Tesco")
        val me = HouseholdMember(name = "You", isCurrentUser = true)
        val chosen = UUID.randomUUID()
        val sam = UUID.randomUUID()
        val kept = form().withLoyaltyCard(chosen).withHouseholdMember(null)
        assertEquals(kept, kept.suggestingCardAndShopper(listOf(tesco), listOf(me)))
        assertEquals(sam, form().withHouseholdMember(sam).suggestingCardAndShopper(listOf(tesco), listOf(me)).householdMemberId)
    }

    // Text

    @Test
    fun `the day reads as Apple writes it in British English, and a price alert in whole percent`() {
        assertEquals("28 Oct 2026", ReceiptReviewText.day(read, london, Locale.UK))
        assertEquals("21%", ReceiptReviewText.pricePercent((1.45 - 1.20) / 1.20 * 100, Locale.UK))
        assertEquals("12%", ReceiptReviewText.pricePercent((1.85 - 2.10) / 2.10 * 100, Locale.UK))
        // Rounded as printf rounds the binary value: half to even.
        assertEquals("20%", ReceiptReviewText.pricePercent(20.5, Locale.UK))
        assertEquals("1,250%", ReceiptReviewText.pricePercent(-1250.0, Locale.UK))
    }
}

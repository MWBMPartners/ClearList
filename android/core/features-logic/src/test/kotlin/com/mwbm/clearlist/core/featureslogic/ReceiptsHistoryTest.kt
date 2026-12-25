package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LoyaltyCard
import com.mwbm.clearlist.core.model.NovaGroup
import com.mwbm.clearlist.core.model.NutriScore
import com.mwbm.clearlist.core.model.NutritionCache
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The Receipts screen and a receipt's screen (iOS `ReceiptsHistoryView`, `ReceiptDetailView`). */
class ReceiptsHistoryTest {
    private val zone = ZoneId.of("Europe/London")
    private val calendar = AnalyticsCalendar(zone, DayOfWeek.MONDAY)

    private fun at(
        month: Int,
        day: Int,
        hour: Int = 12,
    ): Instant = LocalDateTime.of(2026, month, day, hour, 0).atZone(zone).toInstant()

    private fun line(
        name: String,
        price: Double = 1.0,
        quantity: Int = 1,
        category: AisleCategory = AisleCategory.OTHER,
        id: UUID = UUID.randomUUID(),
    ) = ReceiptItem(
        id = id,
        name = name,
        normalizedName = name.lowercase(),
        category = category,
        quantity = quantity,
        unitPrice = price,
        totalPrice =
            price * quantity,
    )

    private val tesco =
        Receipt(
            storeName = "Tesco Express",
            receiptDate = at(10, 27),
            total = 42.17,
            items = listOf(line("Semi Skimmed Milk"), line("Bread")),
        )
    private val cafe = Receipt(storeName = "Café Nero", receiptDate = at(10, 3), total = 3.20, items = listOf(line("Flat White")))
    private val broken = Receipt(storeName = "Old Row", receiptDate = at(9, 1), total = Double.NaN)
    private val all = listOf(tesco, cafe, broken)

    @Test
    fun `search finds stores and lines, ignoring case and how accents were typed`() {
        assertEquals(all, ReceiptsHistory.filtered(all, "", ReceiptSort.DATE_NEWEST))
        assertEquals(listOf(tesco), ReceiptsHistory.filtered(all, "MILK", ReceiptSort.DATE_NEWEST))
        assertEquals(listOf(tesco), ReceiptsHistory.filtered(all, "express", ReceiptSort.DATE_NEWEST))
        assertEquals(listOf(cafe), ReceiptsHistory.filtered(all, "café", ReceiptSort.DATE_NEWEST))
        assertEquals(listOf(cafe), ReceiptsHistory.filtered(all, "flat", ReceiptSort.DATE_NEWEST))
        // Word by word, anywhere on the receipt (iOS `ReceiptSearch.matches`): a space typed after one narrows nothing.
        assertEquals(listOf(tesco), ReceiptsHistory.filtered(all, "milk ", ReceiptSort.DATE_NEWEST))
        assertEquals(emptyList(), ReceiptsHistory.filtered(all, "milk flat", ReceiptSort.DATE_NEWEST))
    }

    /** The order menu; a total that isn't finite sorts as zero (ReceiptHistoryTests `totalSortTreatsNonFiniteTotalsAsZero`). */
    @Test
    fun `each sort orders the receipts its way`() {
        assertEquals(listOf(tesco, cafe, broken), ReceiptsHistory.filtered(all.shuffled(), "", ReceiptSort.DATE_NEWEST))
        assertEquals(listOf(broken, cafe, tesco), ReceiptsHistory.filtered(all.shuffled(), "", ReceiptSort.DATE_OLDEST))
        assertEquals(listOf(tesco, cafe, broken), ReceiptsHistory.filtered(all.shuffled(), "", ReceiptSort.TOTAL_HIGHEST))
        assertEquals(listOf(broken, cafe, tesco), ReceiptsHistory.filtered(all.shuffled(), "", ReceiptSort.TOTAL_LOWEST))
        assertEquals(listOf("dateNewest", "dateOldest", "totalHighest", "totalLowest"), ReceiptSort.entries.map { it.raw })
        assertEquals(listOf("calendar.badge.clock", "calendar", "arrow.up", "arrow.down"), ReceiptSort.entries.map { it.symbol })
    }

    @Test
    fun `this month counts from the first, also receipts dated after now, in pennies`() {
        val now = at(10, 28, 22)
        val future = Receipt(storeName = "Later", receiptDate = at(11, 2), total = 0.10)
        val lastDayOfSeptember = Receipt(storeName = "Late", receiptDate = at(9, 30, 23), total = 99.0)
        val month = ReceiptsHistory.monthSummary(all + future + lastDayOfSeptember, now, calendar)
        assertEquals(3, month.count)
        assertEquals(45.47, month.total, 1e-9)
        assertEquals(45.47 / 3, month.average!!, 1e-9)
        assertNull(ReceiptsHistory.monthSummary(emptyList(), now, calendar).average)
    }

    @Test
    fun `a receipt's lines show once, by aisle in the aisles' order, each aisle by name`() {
        val eggs = UUID.randomUUID()
        val receipt =
            Receipt(
                storeName = "Tesco",
                total = 9.0,
                items =
                    listOf(
                        line("Salted Butter", category = AisleCategory.DAIRY),
                        line("Free Range Eggs", category = AisleCategory.DAIRY, id = eggs),
                        line("Free Range Eggs", category = AisleCategory.DAIRY, id = eggs),
                        line("bananas", category = AisleCategory.PRODUCE),
                        line("Zucchini", category = AisleCategory.PRODUCE),
                        line("Carrier Bag", 0.0, category = AisleCategory.HOUSEHOLD),
                    ),
            )
        val sections = ReceiptDetail.sections(receipt)
        assertEquals(listOf(AisleCategory.PRODUCE, AisleCategory.DAIRY, AisleCategory.HOUSEHOLD), sections.map { it.category })
        // Swift's `<` puts capitals before small letters.
        assertEquals(listOf("Zucchini", "bananas"), sections[0].items.map { it.name })
        assertEquals(listOf("Free Range Eggs", "Salted Butter"), sections[1].items.map { it.name })
        assertEquals(5, receipt.itemCount)
    }

    @Test
    fun `the payment method picks its symbol as iOS does`() {
        assertEquals("apple.logo", ReceiptDetail.paymentSymbol("Apple Pay"))
        assertEquals("banknote", ReceiptDetail.paymentSymbol("CASH"))
        assertEquals("creditcard", ReceiptDetail.paymentSymbol("Visa Debit"))
        assertEquals("creditcard", ReceiptDetail.paymentSymbol("Mastercard"))
        assertEquals("creditcard", ReceiptDetail.paymentSymbol("Contactless card"))
        assertEquals("wave.3.right", ReceiptDetail.paymentSymbol("Contactless"))
        assertEquals("creditcard", ReceiptDetail.paymentSymbol("Voucher"))
    }

    @Test
    fun `the card and the shopper show only while they exist`() {
        val card = LoyaltyCard(cardName = "Clubcard", storeName = "Tesco")
        val member = HouseholdMember(name = "Sam")
        val receipt = tesco.copy(loyaltyCardId = card.id, householdMemberId = member.id)
        assertEquals(card, ReceiptDetail.loyaltyCard(receipt, listOf(card)))
        assertNull(ReceiptDetail.loyaltyCard(receipt, emptyList()))
        assertEquals(member, ReceiptDetail.shopper(receipt, listOf(member)))
        assertNull(ReceiptDetail.shopper(tesco, listOf(member)))
    }

    /** The UI-test seed's Superstore: its macros read "Protein 59g, Carbs 194g, Fat 184g" on iOS. */
    @Test
    fun `nutrition comes from the purchase lines' cache rows, 200 g a unit`() {
        val milk = line("semi skimmed milk 4 pints", 1.45, quantity = 3, category = AisleCategory.DAIRY)
        val bread = line("wholemeal bread 800g", 1.35, quantity = 2, category = AisleCategory.BAKERY)
        val butter = line("salted butter 250g", 2.29, category = AisleCategory.DAIRY)
        val saving = line("clubcard price saving", -1.50)
        val unknown = line("daily newspaper", 1.50)
        val receipt = Receipt(storeName = "Superstore", total = 12.0, items = listOf(milk, saving, bread, butter, unknown))
        val cache =
            listOf(
                NutritionCache(
                    normalizedItemName = milk.normalizedName,
                    caloriesPer100g = 250.0,
                    proteinPer100g = 3.6,
                    fatPer100g = 1.7,
                    carbsPer100g = 4.8,
                    nutriScore = NutriScore.B,
                    novaGroup = 1,
                ),
                NutritionCache(
                    normalizedItemName = bread.normalizedName,
                    caloriesPer100g = 250.0,
                    proteinPer100g = 9.0,
                    fatPer100g = 2.5,
                    carbsPer100g = 41.0,
                    nutriScore = NutriScore.A,
                    novaGroup = 3,
                ),
                NutritionCache(
                    normalizedItemName = butter.normalizedName,
                    caloriesPer100g = 250.0,
                    proteinPer100g = 0.6,
                    fatPer100g = 82.0,
                    carbsPer100g = 0.6,
                    nutriScore = NutriScore.E,
                    novaGroup = 2,
                ),
                NutritionCache(normalizedItemName = unknown.normalizedName, isEmptyResult = true),
                NutritionCache(normalizedItemName = saving.normalizedName, caloriesPer100g = 100.0),
            ).associateBy { it.normalizedItemName }
        assertEquals(
            setOf(milk.normalizedName, bread.normalizedName, butter.normalizedName, unknown.normalizedName),
            ReceiptDetail.nutritionKeys(receipt),
        )
        val items = ReceiptDetail.nutrition(receipt, cache)
        assertEquals(listOf(milk.name, bread.name, butter.name), items.map { it.name })
        val macros = ReceiptDetail.macros(items)
        assertEquals(58.8, macros.protein, 1e-9)
        assertEquals(194.0, macros.carbs, 1e-9)
        assertEquals(184.2, macros.fat, 1e-9)
        assertEquals(listOf(NutriScore.A to 1, NutriScore.B to 1, NutriScore.E to 1), ReceiptDetail.nutriScoreDistribution(items))
        assertEquals(listOf(NovaGroup.GROUP1 to 1, NovaGroup.GROUP2 to 1, NovaGroup.GROUP3 to 1), ReceiptDetail.novaDistribution(items))
        assertEquals(0.0, ReceiptDetail.macros(emptyList()).total)
    }
}

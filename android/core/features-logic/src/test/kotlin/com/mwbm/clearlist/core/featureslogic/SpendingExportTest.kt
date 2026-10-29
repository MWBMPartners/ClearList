package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LoyaltyCard
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Export sheet's three files and its date range (iOS `ExportSheet`, ViewsExportSheet.swift:21-22, 160-198): each
 * card's file name and contents, byte for byte, and the days the pickers cover. The CSV generators themselves are
 * ported and pinned in [ExportTest].
 */
class SpendingExportTest {
    private val zone = ZoneId.of("Europe/London")
    private val calendar = AnalyticsCalendar(zone, DayOfWeek.MONDAY)

    private fun at(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 12,
    ): Instant = LocalDateTime.of(year, month, day, hour, 0).atZone(zone).toInstant()

    private val card = LoyaltyCard(cardName = "Tesco Clubcard", storeName = "Tesco", pointsPerPound = 1.0)
    private val sam = HouseholdMember(name = "Sam")

    /** Newest first: a Tesco shop with a saving, credited to the card and Sam, and an older corner-shop one. */
    private val receipts =
        listOf(
            Receipt(
                storeName = "Tesco, Extra",
                receiptDate = at(2026, 10, 28),
                total = 4.70,
                paymentMethod = "Contactless",
                loyaltyCardId = card.id,
                householdMemberId = sam.id,
                items =
                    listOf(
                        ReceiptItem.create("Semi Skimmed Milk", category = AisleCategory.DAIRY, unitPrice = 1.45),
                        ReceiptItem.create("Free Range Eggs", category = AisleCategory.DAIRY, quantity = 2, unitPrice = 1.85),
                        ReceiptItem.create("Clubcard Price", unitPrice = -0.45),
                    ),
            ),
            Receipt(
                storeName = "Corner Shop",
                receiptDate = at(2026, 9, 3, hour = 23),
                total = 2.15,
                items = listOf(ReceiptItem.create("Apples \"Pink Lady\"", category = AisleCategory.PRODUCE, unitPrice = 2.15)),
            ),
        )

    private fun month(at: Instant) = "M" + at.atZone(zone).monthValue

    @Test
    fun `each card writes the file iOS names`() {
        assertEquals("clearlist_receipts.csv", SpendingExport.ALL_RECEIPTS.fileName)
        assertEquals("clearlist_summary.csv", SpendingExport.MONTHLY_SUMMARY.fileName)
        assertEquals("clearlist_prices.csv", SpendingExport.ITEM_PRICES.fileName)
        assertEquals("text/csv", SpendingExport.MIME_TYPE)
    }

    @Test
    fun `All Receipts is every line with its receipt's details, after Excel's byte-order mark`() {
        val csv = SpendingExport.ALL_RECEIPTS.csv(receipts, listOf(card), listOf(sam), calendar, ::month)
        assertEquals(
            "\uFEFFReceipt Date,Store,Payment Method,Shopped By,Item Name,Category,Quantity,Unit Price,Total Price,Receipt Total," +
                "Loyalty Card,Estimated Points\n" +
                "2026-10-28,\"Tesco, Extra\",Contactless,Sam,Semi Skimmed Milk,Dairy & Eggs,1,1.45,1.45,4.70,Tesco Clubcard,5\n" +
                "2026-10-28,\"Tesco, Extra\",Contactless,Sam,Free Range Eggs,Dairy & Eggs,2,1.85,3.70,4.70,Tesco Clubcard,5\n" +
                "2026-10-28,\"Tesco, Extra\",Contactless,Sam,Clubcard Price,Other,1,-0.45,-0.45,4.70,Tesco Clubcard,5\n" +
                "2026-09-03,Corner Shop,,,\"Apples \"\"Pink Lady\"\"\",Produce,1,2.15,2.15,2.15,,0\n",
            csv,
        )
        assertEquals(CsvExport.allReceipts(receipts, listOf(card), listOf(sam), zone), csv)
    }

    @Test
    fun `Monthly Summary is a row per month, oldest first, its month named by the caller`() {
        val csv = SpendingExport.MONTHLY_SUMMARY.csv(receipts, emptyList(), emptyList(), calendar, ::month)
        assertEquals(
            "\uFEFFMonth,Total Spend,Trip Count,Average Per Trip,Top Store,Top Category\n" +
                "M9,2.15,1,2.15,Corner Shop,Produce\n" +
                "M10,4.70,1,4.70,\"Tesco, Extra\",Dairy & Eggs\n",
            csv,
        )
        assertEquals(CsvExport.summary(receipts, calendar, monthLabel = ::month), csv)
    }

    @Test
    fun `Item Prices is every line's unit price, day and store`() {
        val csv = SpendingExport.ITEM_PRICES.csv(receipts, emptyList(), emptyList(), calendar, ::month)
        assertEquals(
            "\uFEFFItem Name,Date,Store,Unit Price,Quantity\n" +
                "Semi Skimmed Milk,2026-10-28,\"Tesco, Extra\",1.45,1\n" +
                "Free Range Eggs,2026-10-28,\"Tesco, Extra\",1.85,2\n" +
                "Clubcard Price,2026-10-28,\"Tesco, Extra\",-0.45,1\n" +
                "\"Apples \"\"Pink Lady\"\"\",2026-09-03,Corner Shop,2.15,1\n",
            csv,
        )
        assertEquals(CsvExport.itemPrices(receipts, zone), csv)
    }

    @Test
    fun `with no receipts in range each file is just its header`() {
        for (kind in SpendingExport.entries) {
            val csv = kind.csv(emptyList(), emptyList(), emptyList(), calendar, ::month)
            assertTrue(csv.startsWith("\uFEFF"))
            assertEquals(1, csv.count { it == '\n' }, kind.name)
        }
    }

    @Test
    fun `the range opens on a year ago to today, the 29th of February going to the 28th`() {
        assertEquals(ExportDays(LocalDate.of(2025, 10, 29), LocalDate.of(2026, 10, 29)), ExportDays.lastYear(LocalDate.of(2026, 10, 29)))
        assertEquals(LocalDate.of(2027, 2, 28), ExportDays.lastYear(LocalDate.of(2028, 2, 29)).start)
    }

    @Test
    fun `the range covers its first and last days whole, across the clocks going back`() {
        val days = ExportDays(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 25))
        val (from, to) = days.bounds(zone)
        // 1 October is in summer time (midnight is 23:00 UTC); the day after the 25th starts after the clocks went back.
        assertEquals(Instant.parse("2026-09-30T23:00:00Z"), from)
        assertEquals(Instant.parse("2026-10-26T00:00:00Z"), to)
        val late = receipts[1].copy(receiptDate = at(2026, 10, 25, hour = 23))
        val next = receipts[1].copy(receiptDate = LocalDate.of(2026, 10, 26).atStartOfDay(zone).toInstant())
        val early = receipts[1].copy(receiptDate = LocalDate.of(2026, 10, 1).atStartOfDay(zone).toInstant())
        assertEquals(listOf(late, early), Analytics.receipts(listOf(next, late, early), from, to))
    }
}

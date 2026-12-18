package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.LoyaltyCard
import com.mwbm.clearlist.core.model.NutriScore
import com.mwbm.clearlist.core.model.NutritionCache
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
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
 * Ports of iOS Cycle1ExportTests and Cycle2PipelineTests' one-pass AI export
 * check, plus the CSV columns and number formats, the lists text export and
 * the AI blob's shape.
 */
class ExportTest {
    private val zone = ZoneId.of("Europe/London")
    private val calendar = AnalyticsCalendar(zone, DayOfWeek.MONDAY)

    private fun date(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 0,
        minute: Int = 0,
    ): Instant = LocalDateTime.of(year, month, day, hour, minute).atZone(zone).toInstant()

    private fun receipt(
        on: Instant,
        vararg lines: Pair<String, Double>,
        store: String = "Tesco",
        quantity: Int = 1,
    ) = Receipt(
        storeName = store,
        receiptDate = on,
        total = lines.sumOf { it.second * quantity },
        items =
            lines.map { (name, price) ->
                ReceiptItem.create(name, normalizedName = name.lowercase(), quantity = quantity, unitPrice = price)
            },
    )

    private fun rows(csv: String) =
        csv
            .removePrefix("")
            .split("\n")
            .drop(1)
            .filter { it.isNotEmpty() }

    @Test
    fun `csv escape quotes separators, quotes and line breaks`() {
        assertEquals("Milk", CsvExport.csvEscape("Milk"))
        assertEquals("\"Milk, 2pt\"", CsvExport.csvEscape("Milk, 2pt"))
        assertEquals("\"6\"\" sub\"", CsvExport.csvEscape("6\" sub"))
        assertEquals("\"line\nbreak\"", CsvExport.csvEscape("line\nbreak"))
        assertEquals("\"carriage\rreturn\"", CsvExport.csvEscape("carriage\rreturn"))
        assertEquals("\"windows\r\nbreak\"", CsvExport.csvEscape("windows\r\nbreak"))
    }

    @Test
    fun `csv date uses the local calendar day`() {
        assertEquals("2026-06-15", CsvExport.csvDate(date(2026, 6, 15), zone))
        assertEquals("2026-06-15", CsvExport.csvDate(date(2026, 6, 15, hour = 23, minute = 59), zone))
        assertEquals("2026-12-31", CsvExport.csvDate(date(2026, 12, 31), zone))
    }

    @Test
    fun `day range covers whole first and last days`() {
        val (start, end) = CsvExport.dayRange(date(2026, 3, 1, hour = 14, minute = 30), date(2026, 3, 31, hour = 9), zone)
        assertEquals(date(2026, 3, 1), start)
        assertEquals(date(2026, 4, 1), end)
    }

    @Test
    fun `export includes receipts on the boundary days`() {
        val all =
            listOf(
                receipt(date(2026, 3, 1), "First Day" to 1.0),
                receipt(date(2026, 3, 31, hour = 20), "Last Day" to 1.0),
                receipt(date(2026, 4, 1), "Next Month" to 1.0),
                receipt(date(2026, 2, 28, hour = 23), "Last Month" to 1.0),
            )
        val inRange = CsvExport.receiptsInDays(all, date(2026, 3, 1, hour = 14, minute = 30), date(2026, 3, 31, hour = 9), zone)
        val rows = rows(CsvExport.itemPrices(inRange, zone))
        assertEquals(2, rows.size)
        assertTrue(rows.any { it.startsWith("First Day,2026-03-01,") })
        assertTrue(rows.any { it.startsWith("Last Day,2026-03-31,") })
    }

    @Test
    fun `numbers print like Swift's String(format)`() {
        assertEquals("1.00", CsvExport.printf(1.005, 2)) // really 1.00499…
        assertEquals("2.67", CsvExport.printf(2.675, 2)) // really 2.67499…
        assertEquals("0.12", CsvExport.printf(0.125, 2)) // exactly half: to even
        assertEquals("2", CsvExport.printf(2.5, 0))
        assertEquals("4", CsvExport.printf(3.5, 0))
        assertEquals("-0.00", CsvExport.printf(-0.001, 2))
        assertEquals("-1.50", CsvExport.printf(-1.5, 2))
        assertEquals("nan", CsvExport.printf(Double.NaN, 2))
        assertEquals("inf", CsvExport.printf(Double.POSITIVE_INFINITY, 2))
        assertEquals("1000000.00", CsvExport.printf(1e6, 2))
    }

    @Test
    fun `receipts csv repeats the receipt on every line`() {
        val card = LoyaltyCard(cardName = "Tesco Clubcard", storeName = "Tesco", pointsPerPound = 1.0)
        val mum = HouseholdMember(name = "Mum")
        val receipt =
            Receipt(
                storeName = "Tesco, Extra",
                receiptDate = date(2026, 5, 2, hour = 18),
                total = 12.5,
                paymentMethod = "Card (Visa)",
                loyaltyCardId = card.id,
                householdMemberId = mum.id,
                items =
                    listOf(
                        ReceiptItem.create("Milk \"Whole\"", category = AisleCategory.DAIRY, quantity = 2, unitPrice = 1.25),
                        ReceiptItem.create("Clubcard Price", unitPrice = -0.5),
                    ),
            )
        val csv = CsvExport.allReceipts(listOf(receipt), listOf(card), listOf(mum), zone)
        assertTrue(
            csv.startsWith(
                "\uFEFFReceipt Date,Store,Payment Method,Shopped By,Item Name,Category,Quantity,Unit Price,Total Price,Receipt Total,Loyalty Card,Estimated Points\n",
            ),
        )
        assertEquals(
            listOf(
                "2026-05-02,\"Tesco, Extra\",Card (Visa),Mum,\"Milk \"\"Whole\"\"\",Dairy & Eggs,2,1.25,2.50,12.50,Tesco Clubcard,12",
                "2026-05-02,\"Tesco, Extra\",Card (Visa),Mum,Clubcard Price,Other,1,-0.50,-0.50,12.50,Tesco Clubcard,12",
            ),
            rows(csv),
        )
        // No card, member or payment: empty fields and zero points.
        assertEquals(
            listOf("2026-05-02,Aldi,,,Eggs,Other,1,2.00,2.00,2.00,,0"),
            rows(CsvExport.allReceipts(listOf(receipt(date(2026, 5, 2), "Eggs" to 2.0, store = "Aldi")), emptyList(), emptyList(), zone)),
        )
    }

    @Test
    fun `summary csv has one row per month, oldest first`() {
        val all =
            listOf(
                receipt(date(2026, 2, 3), "Milk" to 12.0, store = "Tesco"),
                receipt(date(2026, 2, 10), "Milk" to 5.0, store = "Aldi"),
                receipt(date(2026, 2, 20), "Milk" to 6.0, store = "Aldi"),
                receipt(date(2026, 1, 15), "Bread" to 3.0, store = "Lidl"),
            ).map { r ->
                r.copy(
                    items =
                        r.items.map {
                            it.copy(
                                category =
                                    if (it.name ==
                                        "Bread"
                                    ) {
                                        AisleCategory.BAKERY
                                    } else {
                                        AisleCategory.DAIRY
                                    },
                            )
                        },
                )
            }.sortedByDescending { it.receiptDate }
        val csv = CsvExport.summary(all, calendar, Locale.UK)
        assertTrue(csv.startsWith("\uFEFFMonth,Total Spend,Trip Count,Average Per Trip,Top Store,Top Category\n"))
        assertEquals(listOf("Jan 2026,3.00,1,3.00,Lidl,Bakery", "Feb 2026,23.00,3,7.67,Tesco,Dairy & Eggs"), rows(csv))
        // The top store is by spend (Tesco's one big shop), not trips; a category tie goes to the first by raw value.
        val tie =
            listOf(
                receipt(date(2026, 3, 1), "Bread" to 2.0, "Milk" to 2.0).let { r ->
                    r.copy(
                        items = listOf(r.items[0].copy(category = AisleCategory.PRODUCE), r.items[1].copy(category = AisleCategory.BAKERY)),
                    )
                },
            )
        assertEquals(listOf("Mar 2026,4.00,1,4.00,Tesco,Bakery"), rows(CsvExport.summary(tie, calendar, Locale.UK)))
    }

    @Test
    fun `lists text export shows open items first then checked ones`() {
        val older =
            ClearList(name = "Weekly Shop", emoji = "🛒", listType = ListType.GROCERY, updatedAt = Instant.parse("2026-01-01T00:00:00Z"))
        val newer = ClearList(name = "Party", emoji = "🎉", updatedAt = Instant.parse("2026-02-01T00:00:00Z"))
        val items =
            listOf(
                ListItem(name = "Bread", emoji = "🍞", sortOrder = 2),
                ListItem(name = "Milk", emoji = "🥛", quantity = 2.0, unit = "L", sortOrder = 1),
                ListItem(name = "Eggs", emoji = "🥚", isChecked = true, checkedAt = Instant.parse("2026-01-02T00:00:00Z")),
                ListItem(name = "Jam", emoji = "🍓", isChecked = true, checkedAt = Instant.parse("2026-01-03T00:00:00Z")),
            )
        val text = ListsTextExport.text(listOf(older to items, newer to emptyList()), Locale.UK)
        val lines = text.lines()
        assertEquals(listOf("ClearList Export", "", "🎉 Party", "─────────", ""), lines.take(5))
        assertEquals("🛒 Weekly Shop", lines[5])
        assertEquals("─".repeat(15), lines[6])
        assertEquals("☐ 🍞 Bread", lines[8])
        assertTrue(lines[7].startsWith("☐ 🥛 Milk (") && lines[7].endsWith(")"))
        assertEquals(listOf("☑ 🍓 Jam", "☑ 🥚 Eggs"), lines.subList(9, 11))
        // A long name's underline stops at 40.
        assertEquals("─".repeat(40), ListsTextExport.text(listOf(newer.copy(name = "x".repeat(60)) to emptyList())).lines()[3])
    }

    @Test
    fun `one-pass AI sections match the per-figure analytics`() {
        val now = date(2026, 6, 17, hour = 12)
        val all =
            (0 until 60)
                .map { day ->
                    val names = listOf("milk", "bread", "eggs", "item $day", "item ${day % 25}")
                    receipt(
                        calendar.at(now).minusDays(day * 3L).toInstant(),
                        *names.map { it to (1.0 + day % 7) }.toTypedArray(),
                        store =
                            listOf("Tesco", "Aldi")[
                                day %
                                    2,
                            ],
                    )
                }.sortedByDescending { it.receiptDate }
        val cache = mapOf("milk" to NutritionCache(normalizedItemName = "milk", caloriesPer100g = 60.0, nutriScore = NutriScore.B))
        val sections = AiExport.receiptSections(all, cache, "GBP", now, calendar)

        val monthStart = date(2026, 6, 1)
        val quarter = Analytics.receipts(all, date(2026, 3, 17, hour = 12), now)
        assertEquals(Analytics.totalSpend(Analytics.receipts(all, monthStart, now)), sections.summary.thisMonthTotal)
        assertEquals(Analytics.totalSpend(Analytics.receipts(all, date(2026, 5, 1), monthStart)), sections.summary.lastMonthTotal)
        // Monday 15 June starts the week.
        assertEquals(Analytics.totalSpend(Analytics.receipts(all, date(2026, 6, 15), now)), sections.summary.thisWeekTotal)
        assertEquals(Analytics.receipts(all, monthStart, now).size, sections.summary.thisMonthTripCount)
        assertEquals(Analytics.categoryBreakdown(quarter), sections.categoryBreakdown)
        assertEquals(Analytics.storeComparison(quarter), sections.storeBreakdown)
        assertEquals(Analytics.nutritionReport(quarter, cache)?.summary, sections.nutrition)
        assertEquals(all.take(20).map { it.receiptDate }, sections.recentPurchases.map { it.date })
        assertEquals(20, sections.itemPriceHistories.size)
        for (top in Analytics.topItems(quarter, 20)) {
            val expected = Analytics.itemPriceHistory(quarter, top.name)
            assertEquals(expected.map { it.first }, sections.itemPriceHistories.getValue(top.name).map { it.date })
            assertEquals(expected.map { it.second }, sections.itemPriceHistories.getValue(top.name).map { it.price })
        }
    }

    @Test
    fun `the AI blob has iOS's field names and reference-date times`() {
        val exportedAt = Instant.parse("2001-01-02T00:00:01.5Z")
        val list =
            ClearList(
                id = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e"),
                name = "Weekly",
                emoji = "🛒",
                listType = ListType.GROCERY,
            )
        val items =
            listOf(ListItem(name = "Milk", emoji = "🥛", quantity = 2.0, unit = "L", category = AisleCategory.DAIRY, isChecked = true))
        val listsOnly = AiExport.blob(listOf(list to items), null, exportedAt)
        assertEquals(setOf("lists", "exportedAt"), listsOnly.keys)
        assertEquals(86_401.5, listsOnly.getValue("exportedAt").jsonPrimitive.double)
        val exported =
            listsOnly
                .getValue("lists")
                .jsonArray
                .single()
                .jsonObject
        assertEquals("0F8FAD5B-D9CB-469F-A165-70867728950E", exported.getValue("id").jsonPrimitive.content)
        assertEquals("grocery", exported.getValue("type").jsonPrimitive.content)
        assertEquals(1, exported.getValue("checkedItems").jsonPrimitive.int)
        val item =
            exported
                .getValue("items")
                .jsonArray
                .single()
                .jsonObject
        assertEquals(setOf("name", "emoji", "quantity", "unit", "isChecked", "category"), item.keys)
        assertEquals("dairy", item.getValue("category").jsonPrimitive.content)

        val sections =
            AiExport.receiptSections(
                listOf(receipt(exportedAt.minusSeconds(60), "Milk" to 1.0)),
                emptyMap(),
                "GBP",
                exportedAt,
                calendar,
            )
        val full = AiExport.blob(null, sections, exportedAt)
        // Any receipts in the quarter give a nutrition section (zeros without cache rows), as on iOS.
        assertEquals(setOf("spending", "nutrition", "recentPurchases", "itemPriceHistories", "exportedAt"), full.keys)
        val spending = full.getValue("spending").jsonObject
        assertEquals(
            setOf("thisMonthTotal", "lastMonthTotal", "thisWeekTotal", "tripCount", "currency", "categoryBreakdown", "storeBreakdown"),
            spending.keys,
        )
        assertEquals(
            "Other",
            (spending.getValue("categoryBreakdown") as JsonArray)
                .single()
                .jsonObject
                .getValue("category")
                .jsonPrimitive.content,
        )
        assertNull(AiExport.blob(null, sections.copy(nutrition = null), exportedAt)["nutrition"])
        val withNutrition =
            AiExport.blob(
                null,
                sections.copy(nutrition = Analytics.NutritionSummary(1.0, 2.0, 3.0, 4.0, mapOf(NutriScore.A to 2), emptyMap(), 1)),
                exportedAt,
            )
        assertEquals(
            2,
            (
                withNutrition
                    .getValue(
                        "nutrition",
                    ).jsonObject
                    .getValue("nutriScoreDistribution") as JsonObject
            ).getValue("a").jsonPrimitive.int,
        )
        assertFalse("lists" in full)
        assertNotNull(full["itemPriceHistories"]?.jsonObject?.get("milk"))
    }
}

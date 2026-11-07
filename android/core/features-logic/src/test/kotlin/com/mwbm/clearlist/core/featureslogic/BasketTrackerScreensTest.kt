package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ProductName
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Basket Tracker's screens (iOS ViewsBasketTrackerView.swift) over tools/ios_gallery_basket.patch's receipts and
 * baskets, with the figures iOS's references show (docs/ios-reference/analytics/basket-*, 29 October 2026, London).
 */
class BasketTrackerScreensTest {
    private val london = ZoneId.of("Europe/London")
    private val calendar = AnalyticsCalendar(london, DayOfWeek.MONDAY)
    private val now = Instant.parse("2026-10-29T21:20:00Z")
    private val receipts = BasketGallery.receipts

    private fun day(
        year: Int,
        month: Int,
        day: Int,
    ) = LocalDate.of(year, month, day)

    @Test
    fun `each basket's card costs its products at their newest prices, or nothing when none has one`() {
        val cards = BasketTrackerList.cards(BasketGallery.baskets, receipts)
        assertEquals(listOf("Weekly Essentials", "Party"), cards.map { it.basket.name })
        assertEquals(listOf(10, 2), cards.map { it.itemCount })
        // basket-*: "£17.79" on Weekly Essentials (Tesco's 27 Oct prices), nothing on Party.
        assertEquals(17.79, cards[0].latestCost)
        assertNull(cards[1].latestCost)
        assertEquals(emptyList(), BasketTrackerList.cards(emptyList(), receipts))
    }

    @Test
    fun `the gallery's receipts are iOS's, keyed and totalled as its patch stores them`() {
        assertEquals(listOf("Tesco", "Sainsbury's", "Tesco", "Aldi"), receipts.map { it.storeName })
        assertEquals(listOf(18.24, 13.30, 16.04, 10.24), receipts.map { it.total })
        assertTrue(receipts.all { it.paymentMethod == "Contactless" })
        val saving = receipts[0].items.last()
        assertEquals("Clubcard Price", saving.name)
        assertFalse(saving.isPurchaseLine)
        assertEquals(
            TrackedBasket.weeklyEssentials.map { ProductName.canonical(it.first) },
            BasketGallery.weeklyEssentials.items.map { it.normalizedItemName },
        )
    }

    @Test
    fun `the detail's cost over time is like for like across the period, and changes 9 percent`() {
        val figures = BasketDetail.figures(BasketGallery.weeklyEssentials, receipts, TimePeriod.THREE_MONTHS, now, calendar)
        // basket-detail-*: four points, £10.24 on 18 Aug (the seven products Aldi priced) to £11.20, "↗ 9%".
        assertEquals(
            listOf("2026-08-18", "2026-09-15", "2026-10-13", "2026-10-27"),
            figures.points.map { it.date.toString().take(10) },
        )
        assertEquals(listOf(10.24, 10.79, 11.14, 11.20), figures.points.map { it.cost })
        assertTrue(figures.hasTrend)
        assertEquals(11.20, figures.latestCost)
        assertEquals(9.375, figures.change!!, 1e-9)
        assertEquals("9%", BasketDetail.changeText(figures.change!!))
        assertEquals("9%", BasketDetail.changeText(-9.375))
    }

    @Test
    fun `each item shows its newest price and store from every receipt, or none`() {
        val items = BasketDetail.figures(BasketGallery.weeklyEssentials, receipts, TimePeriod.ONE_WEEK, now, calendar).items
        assertEquals(BasketGallery.weeklyEssentials.items, items.map { it.item })
        assertEquals(listOf(1.55, 1.40, 2.40, 2.10, 4.75, 1.60, 0.95, 0.95, 0.89, 1.20), items.map { it.latest?.price })
        assertTrue(items.all { it.latest?.store == "Tesco" })
        val party = BasketDetail.figures(BasketGallery.party, receipts, TimePeriod.THREE_MONTHS, now, calendar)
        assertEquals(listOf(null, null), party.items.map { it.latest })
    }

    @Test
    fun `the highlights name the biggest rise and the best saving between the period's halves`() {
        val figures = BasketDetail.figures(BasketGallery.weeklyEssentials, receipts, TimePeriod.THREE_MONTHS, now, calendar)
        // basket-detail-bottom-*: "📈 Biggest increase: 🥛 Milk +15%", "📉 Best saving: 🍚 Rice -16%".
        val rise = figures.biggestIncrease!!
        assertEquals("milk" to "🥛", rise.name to rise.emoji)
        assertEquals("+15%", BasketTracker.percentText(rise.change))
        val saving = figures.bestSaving!!
        assertEquals("rice" to "🍚", saving.name to saving.emoji)
        assertEquals("-16%", BasketTracker.percentText(saving.change))
        assertTrue(figures.hasHighlights)
    }

    @Test
    fun `without two points there's no trend, change or highlights`() {
        // basket-detail-trend-*: Party, "Need more receipts to show trend".
        val party = BasketDetail.figures(BasketGallery.party, receipts, TimePeriod.THREE_MONTHS, now, calendar)
        assertFalse(party.hasTrend)
        assertNull(party.latestCost)
        assertNull(party.change)
        assertFalse(party.hasHighlights)
        // A week back holds only Tesco's 27 Oct receipt: one point (all ten products, priced there), one half.
        val week = BasketDetail.figures(BasketGallery.weeklyEssentials, receipts, TimePeriod.ONE_WEEK, now, calendar)
        assertEquals(listOf(17.79), week.points.map { it.cost })
        assertFalse(week.hasTrend)
        assertNull(week.change)
        assertFalse(week.hasHighlights)
    }

    @Test
    fun `the period counts receipts in its half-open range, all of them for All`() {
        // A month back from 29 Oct starts on 29 Sep: Sainsbury's and Tesco's October receipts.
        val month = BasketDetail.figures(BasketGallery.weeklyEssentials, receipts, TimePeriod.ONE_MONTH, now, calendar)
        assertEquals(listOf("2026-10-13", "2026-10-27"), month.points.map { it.date.toString().take(10) })
        val future =
            Receipt(
                storeName = "Later",
                receiptDate = now.plusSeconds(86_400),
                total = 1.0,
                items = listOf(ReceiptItem(name = "Milk", unitPrice = 1.0)),
            )
        val all = BasketDetail.figures(BasketGallery.weeklyEssentials, listOf(future) + receipts, TimePeriod.ALL, now, calendar)
        assertEquals(5, all.points.size)
        val threeMonths =
            BasketDetail.figures(
                BasketGallery.weeklyEssentials,
                listOf(future) + receipts,
                TimePeriod.THREE_MONTHS,
                now,
                calendar,
            )
        assertEquals(4, threeMonths.points.size)
    }

    @Test
    fun `a change from nothing has no percentage, and a zero line is no price`() {
        val start = Instant.parse("2026-10-01T12:00:00Z")
        val fromNothing = BasketDetailFigures(listOf(BasketCost.Point(start, 0.0), BasketCost.Point(now, 1.0)), emptyList(), null, null)
        assertTrue(fromNothing.hasTrend)
        assertEquals(1.0, fromNothing.latestCost)
        assertNull(fromNothing.change)
        val basket = TrackedBasket(name = "Milk", items = listOf(TrackedBasketItem(normalizedItemName = "milk", displayName = "milk")))
        val free =
            Receipt(
                storeName = "A",
                receiptDate = now.minusSeconds(200),
                total = 0.0,
                items = listOf(ReceiptItem(name = "Milk", unitPrice = 0.0)),
            )
        val paid =
            Receipt(
                storeName = "B",
                receiptDate = now.minusSeconds(100),
                total = 1.0,
                items = listOf(ReceiptItem(name = "Milk", unitPrice = 1.0)),
            )
        assertEquals(
            listOf(1.0),
            BasketDetail.figures(basket, listOf(paid, free), TimePeriod.ONE_WEEK, now, calendar).points.map { it.cost },
        )
    }

    @Test
    fun `Create Basket saves only with a name and a product`() {
        val empty = CreateBasketForm()
        assertEquals("🛒", empty.emoji)
        assertFalse(empty.canSave)
        assertTrue(empty.showsQuickStart)
        assertFalse(empty.copy(name = "Lunch").canSave)
        val milk = empty.adding("Milk", "🥛")
        assertFalse(milk.canSave)
        assertTrue(milk.copy(name = "Lunch").canSave)
        // iOS reads the name as typed: spaces are a name.
        assertTrue(milk.copy(name = " ").canSave)
        assertFalse(milk.showsQuickStart)
    }

    @Test
    fun `a product is added once by its key, keeping the name it was picked by`() {
        val form = CreateBasketForm().adding("Semi Skimmed Milk", "🥛").adding("semi skimmed milk", "🍼")
        assertEquals(1, form.selectedItems.size)
        val item = form.selectedItems.single()
        assertEquals(ProductName.canonical("Semi Skimmed Milk"), item.normalizedName)
        assertEquals("Semi Skimmed Milk", item.displayName)
        assertEquals("🥛", item.emoji)
        assertEquals(emptyList(), form.removing(item.id).selectedItems)
        assertEquals(form.selectedItems, form.removing(java.util.UUID.randomUUID()).selectedItems)
    }

    @Test
    fun `the Weekly Essentials template names the basket and adds its ten products, and Quick Start goes`() {
        // basket-create-template-*: "Weekly Essentials", Items (10), Milk … Potatoes.
        val form = CreateBasketForm(emoji = "🍕").withWeeklyEssentials()
        assertEquals("Weekly Essentials", form.name)
        assertEquals("🛒", form.emoji)
        assertFalse(form.showTemplate)
        assertFalse(form.showsQuickStart)
        assertEquals(TrackedBasket.weeklyEssentials.map { it.first }, form.selectedItems.map { it.displayName })
        assertEquals(TrackedBasket.weeklyEssentials.map { it.second }, form.selectedItems.map { it.emoji })
        // Removing every chip doesn't bring Quick Start back.
        val cleared = form.selectedItems.fold(form) { f, item -> f.removing(item.id) }
        assertFalse(cleared.showsQuickStart)
    }

    @Test
    fun `the search finds up to eight receipt products containing it, and a pick clears it`() {
        val names = BasketTracker.receiptItemNames(receipts)
        assertEquals(emptyList(), CreateBasketForm().matches(names))
        // basket-create-search-*: "mi" finds 🥛 Milk alone.
        val search = CreateBasketForm(searchText = "mi")
        assertEquals(listOf("milk" to "🥛"), search.matches(names))
        assertEquals(listOf("milk"), CreateBasketForm(searchText = "MI").matches(names).map { it.first })
        val many = (1..12).map { "item $it" to "📦" }
        assertEquals(8, CreateBasketForm(searchText = "item").matches(many).size)
        val picked = search.picking("milk", "🥛")
        assertEquals("", picked.searchText)
        assertEquals(listOf("milk"), picked.selectedItems.map { it.displayName })
    }

    @Test
    fun `Save makes the basket the form describes`() {
        val at = Instant.parse("2026-10-29T12:00:00Z")
        val form = CreateBasketForm(name = "Lunch", emoji = "🥪").adding("Bread", "🍞").adding("Cheese", "🧀")
        val basket = form.basket(at)
        assertEquals("Lunch", basket.name)
        assertEquals("🥪", basket.emoji)
        assertEquals(at, basket.createdAt)
        assertEquals(
            form.selectedItems.map {
                Triple(it.normalizedName, it.displayName, it.emoji)
            },
            basket.items.map { Triple(it.normalizedItemName, it.displayName, it.emoji) },
        )
    }

    @Test
    fun `the date axis marks every other week across three months, as Swift Charts does`() {
        // basket-detail-*: 31 Aug, 14 Sep, 28 Sep, 12 Oct and 26 Oct across 18 Aug–27 Oct.
        val marks =
            ChartScale.automaticDateMarks(
                day(2026, 8, 18).toEpochDay() + 0.54,
                day(2026, 10, 27).toEpochDay() + 0.5,
                DayOfWeek.MONDAY,
            )
        assertEquals(ChartScale.DateStride(ChartScale.DateUnit.WEEK, 2), marks.stride)
        assertEquals(listOf(day(2026, 8, 31), day(2026, 9, 14), day(2026, 9, 28), day(2026, 10, 12), day(2026, 10, 26)), marks.days)
    }

    @Test
    fun `shorter and longer spans step by days, weeks, months and years`() {
        fun marks(
            from: LocalDate,
            to: LocalDate,
        ) = ChartScale.automaticDateMarks(from.toEpochDay().toDouble(), to.toEpochDay() + 0.5, DayOfWeek.MONDAY)
        // A few days: each day.
        assertEquals(ChartScale.DateStride(ChartScale.DateUnit.DAY, 1), marks(day(2026, 10, 1), day(2026, 10, 4)).stride)
        assertEquals(4, marks(day(2026, 10, 1), day(2026, 10, 4)).days.size)
        // A month: weekly, on Mondays (Sundays where weeks start on Sunday).
        val month = marks(day(2026, 10, 1), day(2026, 10, 31))
        assertEquals(ChartScale.DateStride(ChartScale.DateUnit.WEEK, 1), month.stride)
        assertEquals(listOf(5, 12, 19, 26), month.days.map { it.dayOfMonth })
        val sundays =
            ChartScale.automaticDateMarks(
                day(2026, 10, 1).toEpochDay().toDouble(),
                day(2026, 10, 31).toEpochDay().toDouble(),
                DayOfWeek.SUNDAY,
            )
        assertEquals(listOf(4, 11, 18, 25), sundays.days.map { it.dayOfMonth })
        // A year: every other month, on the 1st.
        val year = marks(day(2025, 11, 1), day(2026, 10, 29))
        assertEquals(ChartScale.DateStride(ChartScale.DateUnit.MONTH, 2), year.stride)
        assertEquals(listOf(11, 1, 3, 5, 7, 9), year.days.map { it.monthValue })
        // Decades: whole years in 1, 2, 5, 10….
        val decades = marks(day(2000, 1, 1), day(2030, 1, 1))
        assertEquals(ChartScale.DateStride(ChartScale.DateUnit.YEAR, 10), decades.stride)
        assertEquals(listOf(2000, 2010, 2020, 2030), decades.days.map { it.year })
        // One instant: nothing to mark inside it.
        assertEquals(emptyList(), ChartScale.automaticDateMarks(20_000.5, 20_000.5, DayOfWeek.MONDAY).days)
    }
}

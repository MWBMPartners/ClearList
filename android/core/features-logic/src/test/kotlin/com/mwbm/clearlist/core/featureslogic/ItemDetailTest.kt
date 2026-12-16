package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ItemUnit
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Item Details' rules, with ports of iOS Round2ListDetailTests' item-sheet tests. */
class ItemDetailTest {
    /** Port of Round2ListDetailTests `unitPickerAlwaysHasATagForTheItemsUnit`. */
    @Test
    fun `unit picker always has a tag for the item's unit`() {
        val known = ItemDetail.unitOptions("kg")
        assertEquals(ItemUnit.entries.size, known.size)
        val synced = ItemDetail.unitOptions("pints")
        assertEquals("pints", synced.first().tag)
        assertEquals(ItemUnit.entries.size + 1, synced.size)
        assertEquals(synced.size, synced.map { it.tag }.toSet().size)
        assertEquals("None", ItemDetail.unitOptions("").first().label)
    }

    @Test
    fun `the unit picker lists iOS's units in its order with its words`() {
        assertEquals(
            listOf("Each", "Kilogram", "Pound", "Gram", "Ounce", "Liter", "Milliliter", "Pack", "Bunch", "Dozen"),
            ItemDetail.unitOptions("each").map { it.label },
        )
        // Units are case-sensitive, as on iOS: "l" isn't litres.
        assertEquals("l", ItemDetail.unitOptions("l").first().tag)
    }

    /** Port of Round2ListDetailTests `purchaseIntervalNeverTrapsOnStoredNumbers`. */
    @Test
    fun `purchase interval never traps on stored numbers`() {
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 1e300, -3.0, 0.0, 0.3)) {
            assertNull(ItemDetail.purchaseIntervalDays(bad), "$bad")
        }
        assertNull(ItemDetail.purchaseIntervalDays(null))
        // The whole days: the screens' buy_every_days plural words them ("1 day", "7 days"), as iOS inflects them.
        assertEquals(1, ItemDetail.purchaseIntervalDays(1.2))
        assertEquals(7, ItemDetail.purchaseIntervalDays(6.6))
        // Swift rounds halves away from zero.
        assertEquals(3, ItemDetail.purchaseIntervalDays(2.5))
        assertEquals(36_500, ItemDetail.purchaseIntervalDays(36_500.4))
        assertNull(ItemDetail.purchaseIntervalDays(36_500.5))
    }

    @Test
    fun `the stepper moves by half a kilo, pound or litre and by one otherwise, never below nothing`() {
        assertEquals(0.5, ItemDetail.quantityStep("kg"))
        assertEquals(0.5, ItemDetail.quantityStep("lb"))
        assertEquals(0.5, ItemDetail.quantityStep("L"))
        assertEquals(1.0, ItemDetail.quantityStep("l"))
        assertEquals(1.0, ItemDetail.quantityStep("each"))
        assertEquals(1.0, ItemDetail.quantityStep("pints"))

        assertEquals(2.0, ItemDetail.increased(1.0, "each"))
        assertEquals(1.5, ItemDetail.increased(1.0, "kg"))
        assertEquals(0.0, ItemDetail.decreased(0.5, "each"))
        assertEquals(0.0, ItemDetail.decreased(0.0, "kg"))
        // To the hundredth, as iOS stores it: 0.1 + 0.2 isn't left as 0.30000000000000004.
        assertEquals(1.33, ItemDetail.increased(0.333, "each"))
        assertEquals(0.83, ItemDetail.decreased(1.333, "L"))
        assertFalse(ItemDetail.canDecrease(0.0))
        assertTrue(ItemDetail.canDecrease(0.01))
        // A huge stored quantity can't overflow the rounding.
        assertEquals(Double.MAX_VALUE, ItemDetail.increased(Double.MAX_VALUE, "each"))
    }

    @Test
    fun `the price field opens with two decimals in the locale's separator, empty for none`() {
        assertEquals("4.50", ItemDetail.priceText(4.5, Locale.UK))
        assertEquals("4,50", ItemDetail.priceText(4.5, Locale.GERMANY))
        assertEquals("", ItemDetail.priceText(null, Locale.UK))
        assertEquals("", ItemDetail.priceText(0.0, Locale.UK))
        assertEquals("", ItemDetail.priceText(Double.NaN, Locale.UK))
    }

    @Test
    fun `a price edit clears on blank, sets a parsed amount of zero or more, and ignores anything else`() {
        assertEquals(ItemDetail.PriceEdit.Clear, ItemDetail.priceEdit("  ", Locale.UK))
        assertEquals(ItemDetail.PriceEdit.Set(4.5), ItemDetail.priceEdit("4.50", Locale.UK))
        assertEquals(ItemDetail.PriceEdit.Set(4.5), ItemDetail.priceEdit("4,50", Locale.GERMANY))
        assertEquals(ItemDetail.PriceEdit.Set(4.5), ItemDetail.priceEdit("4.50", Locale.GERMANY))
        assertEquals(ItemDetail.PriceEdit.Set(0.0), ItemDetail.priceEdit("0", Locale.UK))
        assertEquals(ItemDetail.PriceEdit.Set(3.0), ItemDetail.priceEdit("3.", Locale.UK))
        assertNull(ItemDetail.priceEdit("-1", Locale.UK))
        assertNull(ItemDetail.priceEdit("4,5.0", Locale.GERMANY))
        assertNull(ItemDetail.priceEdit("£4", Locale.UK))
        assertNull(ItemDetail.priceEdit("1e400", Locale.UK))
    }

    @Test
    fun `emptied notes are none, and the name an emoji is kept under is the typed one, else the original`() {
        assertNull(ItemDetail.notes(""))
        assertEquals(" ", ItemDetail.notes(" "))
        assertEquals("Cake", ItemDetail.emojiName("  Cake ", "Bun"))
        assertEquals("Bun", ItemDetail.emojiName("  ", "Bun"))
        assertEquals("", ItemDetail.emojiName("", null))
        assertEquals("Bun", ItemDetail.restoredName(" \n", "Bun"))
        assertNull(ItemDetail.restoredName("Bread", "Bun"))
        assertNull(ItemDetail.restoredName("", null))
    }

    @Test
    fun `info dates read as Apple's abbreviated date and shortened time`() {
        val at = Instant.parse("2026-10-28T08:46:00Z")
        val london = ZoneId.of("Europe/London")
        assertEquals("28 Oct 2026 at 8:46", ItemDetail.infoDate(at, london, Locale.UK))
        // CLDR puts a narrow no-break space before AM.
        assertEquals("Oct 28, 2026 at 8:46 AM", ItemDetail.infoDate(at, london, Locale.US).replace(' ', ' '))
        assertEquals("28 Oct 2026 at 18:05", ItemDetail.infoDate(Instant.parse("2026-10-28T18:05:00Z"), london, Locale.UK))
    }

    @Test
    fun `the Due switch keeps the item's date, or starts at 6 pm today or tomorrow, and off clears it`() {
        val london = ZoneId.of("Europe/London")
        val morning = Instant.parse("2026-10-28T09:41:00Z")
        assertEquals(Instant.parse("2026-10-28T18:00:00Z"), ItemDetail.dueToggled(true, null, morning, london))
        // Once 6 pm has come, tomorrow's.
        assertEquals(
            Instant.parse("2026-10-29T18:00:00Z"),
            ItemDetail.dueToggled(true, null, Instant.parse("2026-10-28T18:00:00Z"), london),
        )
        val set = Instant.parse("2026-11-02T09:30:00Z")
        assertEquals(set, ItemDetail.dueToggled(true, set, morning, london))
        assertNull(ItemDetail.dueToggled(false, set, morning, london))
        // In summer time 6 pm is 17:00 UTC.
        assertEquals(
            Instant.parse("2026-06-01T17:00:00Z"),
            ItemDetail.dueToggled(true, null, Instant.parse("2026-06-01T08:00:00Z"), london),
        )
    }

    @Test
    fun `picking a day keeps the time of day, picking a time keeps the day, across a clock change`() {
        val london = ZoneId.of("Europe/London")
        // 6 pm on Saturday 24 October (summer time), moved to Monday 26th (winter time): still 6 pm there.
        val saturday = Instant.parse("2026-10-24T17:00:00Z")
        assertEquals(Instant.parse("2026-10-26T18:00:00Z"), ItemDetail.dueOn(saturday, java.time.LocalDate.of(2026, 10, 26), london))
        // The time picked lands on the minute.
        val due = Instant.parse("2026-10-28T18:00:30Z")
        assertEquals(Instant.parse("2026-10-28T09:05:00Z"), ItemDetail.dueAt(due, 9, 5, london))
        assertEquals(Instant.parse("2026-10-24T08:05:00Z"), ItemDetail.dueAt(saturday, 9, 5, london))
    }

    @Test
    fun `due by shows the locale's medium date and short time, on the device's clock`() {
        val london = ZoneId.of("Europe/London")
        val due = Instant.parse("2026-10-30T09:00:00Z")
        assertEquals("30 Oct 2026", ItemDetail.dueDateText(due, london, Locale.UK))
        assertEquals("Oct 30, 2026", ItemDetail.dueDateText(due, london, Locale.US))
        assertEquals("30.10.2026", ItemDetail.dueDateText(due, london, Locale.GERMANY))
        assertEquals("09:00", ItemDetail.dueTimeText(due, london, Locale.UK))
        // CLDR puts a narrow no-break space before AM.
        assertEquals("9:00 AM", ItemDetail.dueTimeText(due, london, Locale.US).replace('\u202F', ' '))
        assertEquals("09:00", ItemDetail.dueTimeText(due, london, Locale.US, use24Hour = true))
        assertEquals("9:00 am", ItemDetail.dueTimeText(due, london, Locale.UK, use24Hour = false))
        assertEquals("09:00", ItemDetail.dueTimeText(due, london, Locale.UK, use24Hour = true))
        assertEquals("21:00", ItemDetail.dueTimeText(Instant.parse("2026-10-30T21:00:00Z"), london, Locale.GERMANY, use24Hour = null))
    }

    @Test
    fun `photos are drawn with their longest side at most 1600 and compressed from 85 percent down`() {
        assertEquals(1600 to 1200, ItemPhoto.targetSize(4032, 3024))
        assertEquals(1200 to 1600, ItemPhoto.targetSize(3024, 4032))
        assertEquals(800 to 600, ItemPhoto.targetSize(800, 600))
        // A very thin panorama keeps at least one pixel.
        assertEquals(1600 to 1, ItemPhoto.targetSize(100_000, 10))
        assertEquals(listOf(85, 75, 65, 55, 45, 35, 25, 15, 10), ItemPhoto.qualities)
    }
}

package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.RecurringInterval
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS RecurrenceTests (ClearlistTests/RecurrenceTests.swift; holiday plan M8, docs/plans/designs/M8-balances.md
 * §2.7, §2.8, §6, §11.2), the pure parts: occurrence dates clamped to the month's end from the anchor, "due" on the device's
 * own date, and shares as parts of one unit, from BalanceVectors.json's `recurrence`. Runs on ART too (`LocalDate.plusMonths`,
 * BigInteger).
 */
class RecurrenceTest {
    private val file = BalanceVectorFile.shared

    /** iOS RecurrenceTests.occurrencesClampToMonthEnds. */
    @Test
    fun `occurrences clamp to month ends`() {
        for (vector in file.dates) {
            assertEquals(vector.date, RecurrenceDates.date(vector.anchor, vector.repeats, vector.index), "$vector")
        }
        assertEquals(RecurringInterval.entries.map { it.raw }, RecurrenceDates.REPEATS_VALUES)
        // Always from the anchor: the 31st comes back after a short month.
        val monthly = (0 until 14).mapNotNull { RecurrenceDates.date("2026-01-31", "monthly", it) }
        assertEquals(
            listOf(
                "2026-01-31",
                "2026-02-28",
                "2026-03-31",
                "2026-04-30",
                "2026-05-31",
                "2026-06-30",
                "2026-07-31",
                "2026-08-31",
                "2026-09-30",
                "2026-10-31",
                "2026-11-30",
                "2026-12-31",
                "2027-01-31",
                "2027-02-28",
            ),
            monthly,
        )
        assertEquals("2025-02-28", RecurrenceDates.date("2024-02-29", "monthly", 12))
        assertEquals("2028-02-29", RecurrenceDates.date("2024-02-29", "monthly", 48))
        assertEquals("2026-11-02", RecurrenceDates.date("2026-11-02", "weekly", 0))
        assertEquals("2027-01-07", RecurrenceDates.date("2026-12-31", "weekly", 1))
        assertEquals("2026-04-25", RecurrenceDates.date("2026-03-28", "biweekly", 2))
        // Unknown repeats, a negative index or an anchor that isn't a real day: no date.
        assertNull(RecurrenceDates.date("2026-01-31", "yearly", 1))
        assertNull(RecurrenceDates.date("2026-01-31", "monthly", -1))
        assertNull(RecurrenceDates.date("2026-02-30", "monthly", 1))
        assertNull(RecurrenceDates.date("31/01/2026", "monthly", 1))
        // Every date of a year of templates is a real day, in order.
        for (repeats in RecurrenceDates.REPEATS_VALUES) {
            val dates = (0 until 60).mapNotNull { RecurrenceDates.date("2026-08-31", repeats, it) }
            assertTrue(dates.size == 60 && dates == dates.sorted() && dates.toSet().size == 60, repeats)
            assertTrue(dates.all { BillDraft.validDate(it) != null })
        }
        // Android's own: past the year 9999 no date (iOS's `string(_:)` refuses it too), however far the index reaches.
        assertEquals("9999-12-30", RecurrenceDates.date("9999-11-30", "monthly", 1))
        assertNull(RecurrenceDates.date("9999-12-31", "weekly", 1))
        assertNull(RecurrenceDates.date("2026-01-31", "monthly", Int.MAX_VALUE))
        assertNull(RecurrenceDates.date("2026-01-31", "biweekly", Int.MAX_VALUE))
    }

    /** iOS RecurrenceTests.dueWhenTheLocalDateArrives. */
    @Test
    fun `due when the local date arrives`() {
        for (vector in file.due) {
            assertEquals(vector.due, RecurrenceDates.isDue(vector.nextDue, vector.today), "$vector")
        }
        assertFalse(RecurrenceDates.isDue("not a date", "2026-12-01"))
        assertFalse(RecurrenceDates.isDue("2026-12-01", ""))
        // The device's own date: 23:30 UTC on 30 November is still the 30th in London, already 1 December in Tokyo.
        val moment = Instant.parse("2026-11-30T23:30:00Z")
        assertEquals("2026-11-30", RecurrenceDates.today(moment, ZoneId.of("Europe/London")))
        assertEquals("2026-12-01", RecurrenceDates.today(moment, ZoneId.of("Asia/Tokyo")))
        assertFalse(RecurrenceDates.isDue("2026-12-01", RecurrenceDates.today(moment, ZoneId.of("Europe/London"))))
        assertTrue(RecurrenceDates.isDue("2026-12-01", RecurrenceDates.today(moment, ZoneId.of("Asia/Tokyo"))))
        // A paused template is never due.
        val template =
            RecurrenceSnapshot(
                id = file.id("d1"),
                listId = file.id("10"),
                createdBy = null,
                name = "Rent",
                currency = "GBP",
                amountMinor = 120_000,
                repeats = "monthly",
                anchorDate = "2026-01-31",
                payer = null,
                shares = emptyList(),
                nextIndex = 1,
                nextDue = "2026-02-28",
            )
        assertTrue(template.isDue("2026-02-28"))
        assertFalse(template.isDue("2026-02-27"))
        assertEquals("2026-03-31", template.date(2))
        assertFalse(template.copy(paused = true).isDue("2027-01-01"))
    }

    /** iOS RecurrenceTests.partsFromWeightsAddUpToOneUnit. */
    @Test
    fun `parts from weights add up to one unit`() {
        val unit = BillMath.PARTS_PER_UNIT
        for (vector in file.parts) {
            assertEquals(vector.parts, QuickSplit.parts(vector.weights), "${vector.weights}")
            assertEquals(unit, vector.parts.sum())
        }
        // Weights of 0 take no part; with none above 0, nothing is shared.
        assertEquals(listOf(0L, 360_360L, 360_360L), QuickSplit.parts(listOf(0, 1, 1)))
        assertEquals(listOf(0L, 0L), QuickSplit.parts(listOf(0, 0)))
        assertEquals(emptyList(), QuickSplit.parts(emptyList()))
        // Android's own: a weight below 0 takes no part either (iOS's `max(0, $0)`, UtilitiesRecurrence.swift:21).
        assertEquals(listOf(0L, 720_720L), QuickSplit.parts(listOf(-5, 1)))
        // Over 1,000 random splits (1–17 people, weights 1–1000): one unit exactly, each within one part of exact, and the
        // extra parts to the larger remainders, ties to the lower position.
        val rng = SplitMix64(0x5EA2_E5)
        for (trial in 0 until 1000) {
            val weights = (0 until 1 + rng.r(17)).map { 1 + rng.r(1000) }
            val parts = QuickSplit.parts(weights)
            val whole = weights.sum()
            assertEquals(unit, parts.sum(), "trial $trial")
            for ((index, weight) in weights.withIndex()) {
                val floor = unit * weight / whole
                assertTrue(parts[index] == floor || parts[index] == floor + 1, "trial $trial")
            }
            for (first in weights.indices) {
                for (second in weights.indices) {
                    if (first >= second) continue
                    val (r1, r2) = unit * weights[first] % whole to unit * weights[second] % whole
                    val up1 = parts[first] > unit * weights[first] / whole
                    val up2 = parts[second] > unit * weights[second] / whole
                    if (up2 && !up1) assertTrue(r2 > r1, "trial $trial")
                }
            }
        }
        // A quick expense's parts: equal, or by its shares.
        val taxi =
            QuickExpense(
                name = "Taxi",
                amountMinor = 4000,
                currency = "GBP",
                date = "2026-11-12",
                payer = BillPerson.Me,
                people = listOf(BillPerson.Me, BillPerson.Guest("Sam"), BillPerson.Guest("Alex")),
                weights = null,
            )
        assertEquals(listOf(240_240L, 240_240L, 240_240L), taxi.parts())
        val shares = taxi.copy(weights = listOf(2, 1, 1))
        assertEquals(listOf(360_360L, 180_180L, 180_180L), shares.parts())
        assertTrue(taxi.validate().isEmpty() && shares.validate().isEmpty())
        val draft = taxi.draft()
        assertTrue(
            draft.source == BillSource.EXPENSE && draft.merchant == "Taxi" && draft.billDate == "2026-11-12" && draft.currency == "GBP",
        )
        assertTrue(
            draft.lines.map { it.totalMinor } == listOf(4000L) &&
                draft.lines.map { it.quantity } == listOf(1L) &&
                draft.lines.map { it.name } == listOf("Taxi"),
        )
        assertEquals(listOf(taxi.lineId), draft.lines.map { it.id })
        var broken = taxi.copy(name = "   ", amountMinor = 0, people = emptyList(), payer = null, weights = listOf(1, 100))
        assertEquals(
            listOf(
                QuickExpense.Problem.NAME,
                QuickExpense.Problem.AMOUNT,
                QuickExpense.Problem.PEOPLE,
                QuickExpense.Problem.PAYER,
                QuickExpense.Problem.SHARES,
            ),
            broken.validate(),
        )
        broken = taxi.copy(weights = listOf(1, 1))
        assertEquals(listOf(QuickExpense.Problem.SHARES), broken.validate())
        broken = broken.copy(weights = listOf(0, 1, 1))
        assertEquals(listOf(QuickExpense.Problem.SHARES), broken.validate())
        broken = broken.copy(weights = null, amountMinor = BillMath.MAX_MINOR + 1)
        assertEquals(listOf(QuickExpense.Problem.AMOUNT), broken.validate())
    }
}

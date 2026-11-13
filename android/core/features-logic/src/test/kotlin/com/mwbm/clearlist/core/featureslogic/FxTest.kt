package com.mwbm.clearlist.core.featureslogic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS FxTests (ClearlistTests/FxTests.swift; holiday plan M8, docs/plans/designs/M8-balances.md §2.5, §11.2): the
 * rates as micro-units, conversion with integer half-away-from-zero rounding, and totals that add up to the figures shown,
 * from BalanceVectors.json's `fx` (the ECB's rates of 12 November 2026). Runs on ART too (BigInteger, kotlinx's JSON).
 */
class FxTest {
    private val file = BalanceVectorFile.shared

    /** iOS FxTests.sharedVectorsConvertExactly. */
    @Test
    fun `shared vectors convert exactly`() {
        val table = file.table
        assertEquals("2026-11-12", table.date)
        assertEquals(file.fx.rates.size + 1, table.micros.size)
        assertEquals(1_000_000L, table.micros["EUR"])
        for (vector in file.fx.conversions) {
            assertEquals(
                vector.result,
                FxMath.convert(vector.amount, vector.from, vector.to, table),
                "${vector.amount} ${vector.from} → ${vector.to}",
            )
        }
        // £10,000,000.00 → IDR needs 128 bits on the way: 10⁹ × 20,225,760,000 > Long.MAX_VALUE.
        assertFailsWith<ArithmeticException> { Math.multiplyExact(1_000_000_000L, table.micros["IDR"] ?: 0L) }
    }

    /** iOS FxTests.ratesParseToMicros. */
    @Test
    fun `rates parse to micros`() {
        assertEquals(835_950L, FxTable.micros("0.83595"))
        assertEquals(20_225_760_000L, FxTable.micros("20225.76"))
        assertEquals(1_000_000L, FxTable.micros("1"))
        assertEquals(136_600_000L, FxTable.micros("136.6"))
        assertEquals(1L, FxTable.micros("0.000001"))
        assertEquals(999_999_999_999_999L, FxTable.micros("999999999.999999"))
        assertEquals(7_500_000L, FxTable.micros("007.5"))
        for (bad in listOf(
            "",
            ".",
            ".5",
            "5.",
            "1.1234567",
            "1234567890",
            "-1",
            "+1",
            "1e3",
            "0",
            "0.0",
            "0.000000",
            " 1",
            "1 ",
            "1,5",
            "1.2.3",
            "0x1",
            "١",
            "１",
            "NaN",
            "inf",
        )) {
            assertNull(FxTable.micros(bad), bad)
        }
        // Malformed entries are dropped; EUR is always 1; a reply without a real date or any rate is refused.
        val table =
            assertNotNull(
                FxTable.parse(
                    "2026-11-12",
                    mapOf("GBP" to "0.83595", "EUR" to "2", "gbp" to "1", "USDX" to "1", "JPY" to "-176.96", "CHF" to "0"),
                ),
            )
        assertEquals(mapOf("GBP" to 835_950L, "EUR" to 1_000_000L), table.micros)
        assertNull(FxTable.parse(null, mapOf("GBP" to "0.83595")))
        assertNull(FxTable.parse("2026-02-30", mapOf("GBP" to "0.83595")))
        assertNull(FxTable.parse("12 Nov 2026", mapOf("GBP" to "0.83595")))
        assertNull(FxTable.parse("2026-11-12", null))
        assertNull(FxTable.parse("2026-11-12", emptyMap()))
        assertNull(FxTable.parse("2026-11-12", mapOf("GBP" to "x", "EUR" to "1")))
        // The `fx` reply (§4.3), whose rates are strings; numbers aren't read (they'd go through a Double).
        val reply =
            """{"source":"ECB","base":"EUR","date":"2026-11-12","rates":{"AUD":"1.6246","EUR":"1","GBP":"0.83595","USD":1.1081},""" +
                """"fetchedAt":"2026-11-12T16:03:00Z","stale":false,"expiresIn":86123}"""
        val parsed = assertNotNull(FxTable.parse(reply))
        assertEquals(FxTable("2026-11-12", mapOf("AUD" to 1_624_600L, "EUR" to 1_000_000L, "GBP" to 835_950L)), parsed)
        assertNull(FxTable.parse("""{"date":"2026-11-12"}"""))
        assertNull(FxTable.parse("[]"))
        assertNull(FxTable.parse("not json"))
    }

    /** iOS FxTests.halfwayRoundsAwayFromZero. */
    @Test
    fun `halfway rounds away from zero`() {
        val table = file.table
        // €100.00 is exactly £83.595: up to £83.60, and −€100.00 down to −£83.60.
        assertEquals(8360L, FxMath.convert(10_000, "EUR", "GBP", table))
        assertEquals(-8360L, FxMath.convert(-10_000, "EUR", "GBP", table))
        // At half a pound to the euro: 0.5 → 1, 1.5 → 2, 2.5 → 3 (not to even), and the same below zero.
        val half = assertNotNull(FxTable.parse("2026-11-12", mapOf("GBP" to "0.5", "SEK" to "0.499999")))
        for ((euros, pounds) in listOf(1L to 1L, 3L to 2L, 5L to 3L, 4L to 2L, 0L to 0L)) {
            assertEquals(pounds, FxMath.convert(euros, "EUR", "GBP", half), "$euros")
            assertEquals(-pounds, FxMath.convert(-euros, "EUR", "GBP", half), "${-euros}")
        }
        // Just below half rounds down.
        assertEquals(0L, FxMath.convert(1, "EUR", "SEK", half))
        assertEquals(0L, FxMath.convert(-1, "EUR", "SEK", half))
        // Exponents: yen have none, dinars three (KWD has no ECB rate, so a table that has one).
        assertEquals(212L, FxMath.convert(100, "GBP", "JPY", table))
        val dinar = assertNotNull(FxTable.parse("2026-11-12", mapOf("KWD" to "0.3", "JPY" to "150")))
        assertEquals(500L, FxMath.convert(1000, "KWD", "JPY", dinar))
        assertEquals(1000L, FxMath.convert(500, "JPY", "KWD", dinar))
        // Past a Long is no answer, never a wrapped one.
        assertNull(FxMath.convert(Long.MAX_VALUE, "GBP", "IDR", table))
        assertNull(FxMath.convert(Long.MIN_VALUE, "GBP", "IDR", table))
        assertEquals(Long.MAX_VALUE, FxMath.convert(Long.MAX_VALUE, "GBP", "GBP", table))
    }

    /** iOS FxTests.missingRatesLeaveAmountsUnconverted. */
    @Test
    fun `missing rates leave amounts unconverted`() {
        val table = file.table
        assertNull(FxMath.convert(12_345, "KWD", "GBP", table))
        assertNull(FxMath.convert(2340, "GBP", "AED", table))
        // The same currency needs no rate.
        assertEquals(2340L, FxMath.convert(2340, "AED", "AED", table))
        val total = FxMath.total(mapOf("EUR" to 1000L, "KWD" to 12_345L, "AED" to 500L, "GBP" to 2340L), "GBP", table)
        assertEquals(836L + 2340, total.total)
        assertEquals(listOf("AED", "KWD"), total.missing)
        assertEquals(mapOf("EUR" to 836L, "GBP" to 2340L), total.converted)
        // When the home currency has no rate nothing converts and no total shows.
        val aed = FxMath.total(mapOf("EUR" to 1000L, "GBP" to 2340L), "AED", table)
        assertEquals(FxTotal(null, listOf("AED"), emptyMap()), aed)
        assertEquals(FxTotal(0, emptyList(), emptyMap()), FxMath.total(emptyMap(), "GBP", table))
    }

    /** iOS FxTests.convertedFiguresAddUpToTheTotalShown. */
    @Test
    fun `converted figures add up to the total shown`() {
        val table = file.table
        val mixed = FxMath.total(mapOf("EUR" to 1000L, "USD" to -500L, "JPY" to 150_000L, "GBP" to 2340L), "GBP", table)
        assertEquals(mapOf("EUR" to 836L, "USD" to -377L, "JPY" to 70_859L, "GBP" to 2340L), mixed.converted)
        assertEquals(836L - 377 + 70_859 + 2340, mixed.total)
        // Rounding each currency on its own can differ from rounding the sum: three halves.
        val halves =
            FxMath.total(
                mapOf("EUR" to 1L, "CHF" to 1L, "SEK" to 1L),
                "GBP",
                FxTable("2026-11-12", mapOf("EUR" to 1_000_000L, "GBP" to 500_000L, "CHF" to 1_000_000L, "SEK" to 1_000_000L)),
            )
        assertEquals(3L, halves.total)
        assertEquals(3L, halves.converted.values.sum())
        // Over 1,000 random mixes the figures shown always add up to the total shown.
        val rng = SplitMix64(0xF0_0D)
        val codes =
            file.fx.rates.keys
                .sorted() + listOf("EUR", "KWD")
        for (trial in 0 until 1000) {
            val amounts = LinkedHashMap<String, Long>()
            repeat((1 + rng.r(6)).toInt()) {
                val code = codes[rng.r(codes.size.toLong()).toInt()]
                amounts[code] = rng.r(2_000_000_001) - 1_000_000_000
            }
            val home = codes[rng.r(codes.size - 1L).toInt()]
            val total = FxMath.total(amounts, home, table)
            assertEquals(total.converted.values.sum(), total.total, "trial $trial")
            assertEquals(amounts.keys, total.converted.keys + total.missing, "trial $trial")
            for ((code, value) in total.converted) {
                assertEquals(value, FxMath.convert(amounts.getValue(code), code, home, table), "trial $trial")
            }
        }
        // A sum past a Long shows no total rather than a wrong one.
        val huge = FxMath.total(mapOf("GBP" to Long.MAX_VALUE, "EUR" to 1_000_000_000_000L), "GBP", table)
        assertTrue(huge.total == null && huge.converted.size == 2)
        // Android's own: the sum runs in code order (iOS's in its dictionary's), so whether a running sum passes a Long never
        // depends on how the amounts were built: AUD's £0.51 first, then GBP's Long.MAX_VALUE, is past it.
        val built = linkedMapOf("GBP" to Long.MAX_VALUE, "JPY" to -150_000L, "AUD" to 100L)
        val ordered = FxMath.total(built, "GBP", table)
        assertTrue(ordered.total == null && ordered.converted == mapOf("GBP" to Long.MAX_VALUE, "JPY" to -70_859L, "AUD" to 51L))
    }
}

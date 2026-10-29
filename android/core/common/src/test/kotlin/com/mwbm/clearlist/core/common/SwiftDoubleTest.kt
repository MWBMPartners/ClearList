package com.mwbm.clearlist.core.common

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Swift's `Double(String)` answers, as the iOS app reads a typed rate (`Double(text)`, ViewsLoyaltyCardsView.swift:293). */
class SwiftDoubleTest {
    @Test
    fun `reads decimals as strtod does`() {
        assertEquals(2.5, SwiftDouble.parse("2.5"))
        assertEquals(0.5, SwiftDouble.parse(".5"))
        assertEquals(5.0, SwiftDouble.parse("5."))
        assertEquals(-3.0, SwiftDouble.parse("-3"))
        assertEquals(3.0, SwiftDouble.parse("+3"))
        assertEquals(100.0, SwiftDouble.parse("1e2"))
        assertEquals(0.015, SwiftDouble.parse("1.5E-2"))
        assertEquals(Double.POSITIVE_INFINITY, SwiftDouble.parse("1e999"))
    }

    @Test
    fun `reads hexadecimal floats with or without their exponent`() {
        assertEquals(16.0, SwiftDouble.parse("0x10"))
        assertEquals(31.0, SwiftDouble.parse("0x1f"))
        assertEquals(1.5, SwiftDouble.parse("0X1.8"))
        assertEquals(3.0, SwiftDouble.parse("0x1.8p1"))
        assertEquals(-0.5, SwiftDouble.parse("-0x.8"))
    }

    @Test
    fun `reads infinity and NaN in any case`() {
        assertEquals(Double.POSITIVE_INFINITY, SwiftDouble.parse("inf"))
        assertEquals(Double.NEGATIVE_INFINITY, SwiftDouble.parse("-Infinity"))
        assertTrue(SwiftDouble.parse("NaN")!!.isNaN())
        assertTrue(SwiftDouble.parse("nan(0x1f)")!!.isNaN())
    }

    @Test
    fun `refuses what Swift refuses where Java's toDouble reads something`() {
        for (text in listOf(
            "",
            " 2",
            "2 ",
            "\t2",
            "2f",
            "2d",
            "2F",
            "0x10q",
            "1_000",
            "1,5",
            "1e",
            "e2",
            ".",
            "-",
            "0x",
            "0xp1",
            "1.2.3",
            "infinit",
            "nan()x",
            "١",
        )) {
            assertNull(SwiftDouble.parse(text), text)
        }
    }
}

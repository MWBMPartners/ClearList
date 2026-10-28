package com.mwbm.clearlist.core.common

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ServerBoundsTest {
    private val family = "👨‍👩‍👧"

    /** Port of iOS `ServerBoundsTests.textIsCutByServerCharactersWithoutSplittingAnEmoji`. */
    @Test
    fun `text is cut by server characters without splitting an emoji`() {
        assertEquals("Milk", ServerBounds.text("Milk", 1000))
        assertEquals(1000, ServerBounds.text("a".repeat(1500), 1000).length)
        // A family emoji is one grapheme but five scalars, which is what Postgres
        // char_length counts: it must not straddle the limit.
        assertEquals("a".repeat(998), ServerBounds.text("a".repeat(998) + family, 1000))
        val families = ServerBounds.text(family.repeat(300), 1000)
        assertEquals(1000, families.codePointCount(0, families.length))
    }

    @Test
    fun `scalars, not UTF-16 units, are counted`() {
        // 🍎 is one scalar but two UTF-16 units: 1000 of them fit exactly.
        val apples = "🍎".repeat(1000)
        assertEquals(apples, ServerBounds.text(apples, 1000))
        val cut = ServerBounds.text("🍎".repeat(1001), 1000)
        assertEquals(1000, cut.codePointCount(0, cut.length))
        // An accented letter written as e + combining acute is one grapheme of two scalars.
        assertEquals("a".repeat(999), ServerBounds.text("a".repeat(999) + "é", 1000))
    }

    /**
     * Clusters every Unicode version since 9 agrees on, so the JDK's BreakIterator and Android's (ICU) cut alike
     * (`:compat:device` runs this on ART): flags, a tag-sequence flag, skin tones, ZWJ sequences, Hangul jamo and
     * CRLF. Newer rules do differ: Unicode 15.1 keeps Indic conjuncts such as "क्ष" whole, which ICU on recent
     * Android does and the JDK 21 tests run on doesn't.
     */
    @Test
    fun `stable grapheme clusters are never split on any platform`() {
        val cases =
            listOf(
                "🇬🇧" to 2,
                "🏴\uDB40\uDC67\uDB40\uDC62\uDB40\uDC73\uDB40\uDC63\uDB40\uDC74\uDB40\uDC7F" to 7,
                "👍🏽" to 2,
                "🏳️‍🌈" to 4,
                "🧑🏽‍🚀" to 4,
                "\u1100\u1161\u11A8" to 3,
                "\r\n" to 2,
                "a\u0308\u0301" to 3,
            )
        for ((cluster, scalars) in cases) {
            val name = cluster.codePoints().toArray().joinToString(" ") { it.toString(16) }
            assertEquals(cluster.repeat(2), ServerBounds.text(cluster.repeat(3), scalars * 3 - 1), name)
            assertEquals("", ServerBounds.text(cluster, scalars - 1), name)
            assertEquals("x", ServerBounds.text("x$cluster", scalars), name)
        }
    }

    /** The clamps behind iOS `ServerBoundsClampTests` (the item-level versions are ported with SyncedItemFields in M3). */
    @Test
    fun `quantities and amounts are finite and within the server's columns`() {
        listOf(
            Double.NaN to 1.0,
            Double.POSITIVE_INFINITY to 1.0,
            Double.NEGATIVE_INFINITY to 1.0,
            -3.0 to 0.0,
            250_000.0 to 100_000.0,
            2.5 to 2.5,
            0.0 to 0.0,
        ).forEach { (incoming, expected) -> assertEquals(expected, ServerBounds.quantity(incoming), "quantity $incoming") }
        assertNull(ServerBounds.amount(Double.NaN))
        assertNull(ServerBounds.amount(Double.POSITIVE_INFINITY))
        assertNull(ServerBounds.amount(null))
        assertEquals(0.0, ServerBounds.amount(-4.0))
        assertEquals(3.49, ServerBounds.amount(3.49))
        assertEquals(ServerBounds.MAX_AMOUNT, ServerBounds.amount(1e12))
    }

    /** Port of iOS `EpochSecondsCrashTests.nonFiniteAndHugeDatesConvertWithoutTrapping`. */
    @Test
    fun `non-finite and huge dates convert without trapping`() {
        assertNull(ServerBounds.epochSeconds(Double.NaN))
        assertNull(ServerBounds.epochSeconds(Double.POSITIVE_INFINITY))
        assertNull(ServerBounds.epochSeconds(Double.NEGATIVE_INFINITY))
        assertEquals(ServerBounds.LATEST_EPOCH_SECOND, ServerBounds.epochSeconds(1e300))
        assertEquals(0L, ServerBounds.epochSeconds(-1e300))
        // Swift's Date.distantPast (year 1) and distantFuture (year 4001), as seconds since 1970.
        assertEquals(0L, ServerBounds.epochSeconds(-62_135_596_800.0))
        assertEquals(64_092_211_200L, ServerBounds.epochSeconds(64_092_211_200.0))
        assertEquals(1_790_000_000L, ServerBounds.epochSeconds(1_790_000_000.9))
        assertEquals(Instant.ofEpochSecond(ServerBounds.LATEST_EPOCH_SECOND), ServerBounds.instant(Long.MAX_VALUE))
        assertEquals(Instant.ofEpochSecond(0), ServerBounds.instant(Long.MIN_VALUE))
        assertEquals("9999-12-31T23:59:59Z", SupabaseTimestamp.format(ServerBounds.instant(Long.MAX_VALUE)))
    }
}

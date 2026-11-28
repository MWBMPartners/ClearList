package com.mwbm.clearlist.core.common

import com.mwbm.clearlist.core.model.Place
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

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

    private val sagrada =
        Place(
            name = "Sagrada Família",
            address = "Carrer de Mallorca, 401, Barcelona, Spain",
            latitude = 41.403629,
            longitude = 2.174356,
            appleMapsId = "I6FD7B6A1B8C2D3E4",
            timeZoneId = "Europe/Madrid",
        )

    private fun bounded(change: (Place) -> Place): Place? = ServerBounds.place(change(sagrada))

    /**
     * Port of iOS `PlaceTests.placeBoundsKeepValidPlacesAndDropOthers` (ClearlistTests/PlaceTests.swift:41-103): the
     * coordinate vectors (identical on both platforms, bit for bit), the field-by-field rules, and idempotence. Pins the
     * code-point and grapheme answers for ART too (`:compat:device`).
     */
    @Test
    fun `place bounds keep valid places and drop others`() {
        // Coordinates: 6 decimals, half away from zero, -0 → 0.
        assertEquals(51.507351, ServerBounds.coordinate(51.50735095))
        assertEquals(-0.127758, ServerBounds.coordinate(-0.12775829))
        assertEquals(0.0, ServerBounds.coordinate(-0.0000004))
        assertTrue(1.0 / ServerBounds.coordinate(-0.0000004) > 0, "-0 becomes +0")
        assertEquals(90.0, ServerBounds.coordinate(89.99999995))
        assertEquals(-180.0, ServerBounds.coordinate(-180.0))

        // Out of range or not a number: no place at all.
        assertNull(bounded { it.copy(latitude = 90.0000001) })
        assertNull(bounded { it.copy(latitude = -91.0) })
        assertNull(bounded { it.copy(longitude = 181.0) })
        assertNull(bounded { it.copy(latitude = Double.NaN) })
        assertNull(bounded { it.copy(longitude = Double.POSITIVE_INFINITY) })
        assertNull(bounded { it.copy(name = " \n ") })
        assertNull(ServerBounds.place(null))
        assertEquals(90.0, bounded { it.copy(latitude = 89.99999995) }?.latitude)

        // The name is trimmed, cut to 200 scalars at a character and trimmed again.
        assertEquals("Sagrada Família", bounded { it.copy(name = "  Sagrada Família \n") }?.name)
        val long = "a".repeat(199) + " é" + "b".repeat(50)
        assertEquals("a".repeat(199), bounded { it.copy(name = long) }?.name)
        val accents = bounded { it.copy(name = "é".repeat(250)) }!!.name
        assertEquals(200, accents.codePointCount(0, accents.length))

        // The address goes on one line; nothing left means none.
        assertEquals(
            "Carrer de Mallorca, 401, 08013 Barcelona, Spain",
            bounded { it.copy(address = " Carrer de Mallorca, 401 \r\n\r\n 08013 Barcelona\nSpain ") }?.address,
        )
        val blank = bounded { it.copy(address = " \n \r ") }
        assertTrue(blank != null && blank.address == null)
        assertEquals(500, bounded { it.copy(address = "x".repeat(600)) }?.address?.length)

        // The Maps ID and the zone are dropped when invalid, never cut; the place stays.
        assertNull(bounded { it.copy(appleMapsId = "I6FD 7B6A") }!!.appleMapsId)
        assertNull(bounded { it.copy(appleMapsId = "I".repeat(201)) }!!.appleMapsId)
        assertEquals(200, bounded { it.copy(appleMapsId = "I".repeat(200)) }?.appleMapsId?.length)
        assertNull(bounded { it.copy(appleMapsId = "Iñ") }!!.appleMapsId)
        assertNull(bounded { it.copy(appleMapsId = "") }!!.appleMapsId)
        for (zone in listOf("Europe/London", "America/Argentina/Buenos_Aires", "Etc/GMT+10", "UTC", "America/Port-au-Prince")) {
            assertEquals(zone, bounded { it.copy(timeZoneId = zone) }?.timeZoneId)
        }
        for (zone in listOf(
            "Europe/London/X/Y",
            "../etc",
            "1Europe",
            "Europe//London",
            "Europe/",
            "/London",
            "Europe/Lon don",
            "A".repeat(65),
            "",
        )) {
            assertNull(bounded { it.copy(timeZoneId = zone) }!!.timeZoneId, zone)
        }

        // Idempotent.
        val cases =
            listOf(
                sagrada,
                Place(name = long, address = " a \n b ", latitude = 51.50735095, longitude = -0.12775829),
                Place(
                    name = "x",
                    address = "y ".repeat(300),
                    latitude = -0.0000004,
                    longitude = 179.9999999,
                    appleMapsId = "I~!",
                    timeZoneId = "Etc/GMT-14",
                ),
            )
        for (place in cases) {
            val once = ServerBounds.place(place)
            assertTrue(once != null)
            assertEquals(once, ServerBounds.place(once))
        }
    }

    /** "yyyy-MM-dd" by hand, the same on the JDK and ART (iOS `WeatherText.noon`, `EventRange.dayString`). */
    @Test
    fun `local days read and write only real dates in ASCII digits`() {
        assertEquals(LocalDate.of(2026, 11, 21), LocalDay.parse("2026-11-21"))
        assertEquals(LocalDate.of(2028, 2, 29), LocalDay.parse("2028-02-29"))
        for (bad in listOf("2026-13-01", "2026-02-30", "21-11-2026", "2026-1-01", "2026-11-2a", "２０２６-11-21", "", "2026/11/21")) {
            assertNull(LocalDay.parse(bad), bad)
        }
        assertEquals("2026-03-09", LocalDay.format(LocalDate.of(2026, 3, 9)))
        assertEquals("0999-01-01", LocalDay.format(LocalDate.of(999, 1, 1)))
    }

    /** Bills' bounds (holiday plan M7 §1.7; iOS `ServerBounds.billText`/`billAmount`/`billQuantity`, ServicesSharedListItemMerge.swift:106-134). */
    @Test
    fun `bill text is trimmed and cut, and amounts and quantities are clamped`() {
        assertEquals(200, ServerBounds.BILL_MERCHANT_LENGTH)
        assertEquals(200, ServerBounds.BILL_LINE_NAME_LENGTH)
        assertEquals(60, ServerBounds.BILL_GUEST_NAME_LENGTH)
        assertEquals(1_000_000_000L, ServerBounds.BILL_MAX_MINOR)
        assertEquals(999L, ServerBounds.BILL_MAX_QUANTITY)
        assertEquals(300, ServerBounds.BILL_MAX_LINES)
        assertEquals(50, ServerBounds.BILL_MAX_PEOPLE)
        assertEquals("Dishoom", ServerBounds.billText("  Dishoom \n", ServerBounds.BILL_MERCHANT_LENGTH))
        assertNull(ServerBounds.billText(" \u00A0 ", ServerBounds.BILL_MERCHANT_LENGTH))
        assertNull(ServerBounds.billText(null, ServerBounds.BILL_MERCHANT_LENGTH))
        // Cut in scalars at a grapheme boundary, then trimmed again.
        assertEquals("é".repeat(60), ServerBounds.billText("é".repeat(80), ServerBounds.BILL_GUEST_NAME_LENGTH))
        assertEquals("ab", ServerBounds.billText("ab cd", 3))
        assertEquals(0L, ServerBounds.billAmount(-5))
        assertEquals(ServerBounds.BILL_MAX_MINOR, ServerBounds.billAmount(Long.MAX_VALUE))
        assertEquals(1L, ServerBounds.billQuantity(0))
        assertEquals(999L, ServerBounds.billQuantity(5000))
        assertEquals(3L, ServerBounds.billQuantity(3))
    }
}

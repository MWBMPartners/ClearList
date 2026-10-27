package com.mwbm.clearlist.core.common

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of iOS `TimestampParsingTests`. */
class TimestampParsingTest {
    @Test
    fun `parses postgres microsecond offset form`() {
        assertNotNull(SupabaseTimestamp.parse("2026-06-11T10:36:00.123456+00:00"))
    }

    @Test
    fun `parses seconds-only offset form`() {
        assertNotNull(SupabaseTimestamp.parse("2026-06-11T10:36:00+00:00"))
    }

    @Test
    fun `parses zulu forms`() {
        assertNotNull(SupabaseTimestamp.parse("2026-06-11T10:36:00Z"))
        assertNotNull(SupabaseTimestamp.parse("2026-06-11T10:36:00.123Z"))
    }

    @Test
    fun `parses non-UTC offset`() {
        val utc = SupabaseTimestamp.parse("2026-06-11T10:00:00+00:00")
        val plus1 = SupabaseTimestamp.parse("2026-06-11T11:00:00+01:00")
        assertNotNull(utc)
        assertEquals(utc, plus1)
    }

    @Test
    fun `rejects garbage and nil`() {
        assertNull(SupabaseTimestamp.parse(null))
        assertNull(SupabaseTimestamp.parse(""))
        assertNull(SupabaseTimestamp.parse("not a date"))
        assertNull(SupabaseTimestamp.parse("2026-13-45T99:99:99Z"))
    }

    @Test
    fun `emitted strings are query safe and round trip`() {
        val now = Instant.ofEpochSecond(1_781_174_160)
        val emitted = SupabaseTimestamp.format(now)
        assertFalse(emitted.contains("+"))
        assertTrue(emitted.endsWith("Z"))
        assertEquals(now, SupabaseTimestamp.parse(emitted))
        // Fractions are dropped: the client only ever sends whole seconds.
        assertEquals("2026-06-11T10:36:00Z", SupabaseTimestamp.format(Instant.parse("2026-06-11T10:36:00.987654Z")))
    }

    @Test
    fun `microsecond ordering is preserved across parses`() {
        val earlier = SupabaseTimestamp.parse("2026-06-11T10:36:00.100000+00:00")!!
        val later = SupabaseTimestamp.parse("2026-06-11T10:36:00.900000+00:00")!!
        assertTrue(earlier < later)
    }
}

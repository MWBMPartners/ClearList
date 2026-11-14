package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS TripZoneTests (ClearlistTests/TripZoneTests.swift), under the same names: the trip-wide zone note, its spoken
 * form and the Item Details footer (holiday plan M9b §3.4), and the device zone fallback (§3.3). They run on ART too.
 */
class TripZoneTest {
    private val london = ZoneId.of("Europe/London")
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val kolkata = ZoneId.of("Asia/Kolkata")
    private val newYork = ZoneId.of("America/New_York")
    private val en = Locale.forLanguageTag("en-GB")

    private fun date(iso: String): Instant = Instant.parse(iso)

    private val june = listOf("2026-06-01", "2026-06-02", "2026-06-03")
    private val viewed get() = date("2026-11-12T10:00:00Z")

    @Test
    fun `gmt text`() {
        assertEquals("GMT", TripZoneText.gmt(0))
        assertEquals("GMT+9", TripZoneText.gmt(32_400))
        assertEquals("GMT+5:30", TripZoneText.gmt(19_800))
        assertEquals("GMT-3", TripZoneText.gmt(-10_800))
        assertEquals("GMT+12:45", TripZoneText.gmt(45_900))
        assertEquals("GMT-9:30", TripZoneText.gmt(-34_200))
        assertEquals("GMT+1", TripZoneText.gmt(3_600))
        assertEquals("GMT+5:45", TripZoneText.gmt(20_700))
        assertEquals("GMT", TripZoneText.gmt(30), "Seconds are ignored")
    }

    @Test
    fun `city from zone ID`() {
        assertEquals("Kolkata", TripZoneText.city("Asia/Kolkata"))
        assertEquals("Buenos Aires", TripZoneText.city("America/Argentina/Buenos_Aires"))
        assertEquals("New York", TripZoneText.city("America/New_York"))
        assertNull(TripZoneText.city("UTC"))
        assertNull(TripZoneText.city("GMT"))
        assertNull(TripZoneText.city("Etc/GMT-3"))
        assertNull(TripZoneText.city("Etc/UTC"))
        assertEquals("GMT+3", TripZoneText.label(ZoneId.of("Etc/GMT-3"), viewed), "No city: the GMT text alone")
        assertEquals("Tokyo time (GMT+9)", TripZoneText.label(tokyo, viewed))
    }

    @Test
    fun `note only when offsets differ`() {
        assertNull(TripZoneText.note(london, london, june, viewed))
        assertNull(TripZoneText.spokenNote(london, london, june, viewed))
        assertNull(TripZoneText.planFooter(london, london, viewed, june, viewed, en))
        // Same offset on the day, different zones: nothing to say.
        assertNull(TripZoneText.note(ZoneId.of("Europe/Dublin"), london, june, viewed))
    }

    @Test
    fun `note reads at the stops dates`() {
        // A London device and a Tokyo stop in June, viewed on 2026-11-12 (London is on GMT): 8 h, not 9.
        assertEquals("Tokyo time (GMT+9) · 8 h ahead of you", TripZoneText.note(tokyo, london, june, viewed))
        // During the trip the reference is now: today is one of the days.
        val during = date("2026-06-02T06:00:00Z")
        assertEquals(during, TripZoneText.referenceInstant(june, tokyo, during))
        // Before the trip: noon of the first day; after: noon of the last.
        val early = date("2026-01-10T10:00:00Z")
        assertEquals(TripTime.noon("2026-06-01", tokyo), TripZoneText.referenceInstant(june, tokyo, early))
        assertEquals(TripTime.noon("2026-06-03", tokyo), TripZoneText.referenceInstant(june, tokyo, viewed))
        assertEquals(viewed, TripZoneText.referenceInstant(emptyList(), tokyo, viewed), "A stop without days reads now")
        // A New York stop in June: 5 h behind a London device (4 h of GMT-4 against GMT+1).
        assertEquals("New York time (GMT-4) · 5 h behind you", TripZoneText.note(newYork, london, june, viewed))
        // No days: now (November): Tokyo is 9 h ahead of London.
        assertEquals("Tokyo time (GMT+9) · 9 h ahead of you", TripZoneText.note(tokyo, london, emptyList(), viewed))
    }

    @Test
    fun `half hour zone`() {
        assertEquals("Kolkata time (GMT+5:30) · 4 h 30 min ahead of you", TripZoneText.note(kolkata, london, june, viewed))
    }

    @Test
    fun `behind you`() {
        assertEquals("London time (GMT+1) · 8 h behind you", TripZoneText.note(london, tokyo, june, viewed))
        assertEquals("Times are London time, 8 hours behind you", TripZoneText.spokenNote(london, tokyo, june, viewed))
    }

    @Test
    fun `spoken note says the city or the offset`() {
        assertEquals("Times are Tokyo time, 8 hours ahead of you", TripZoneText.spokenNote(tokyo, london, june, viewed))
        assertEquals("Times are Kolkata time, 4 hours, 30 minutes ahead of you", TripZoneText.spokenNote(kolkata, london, june, viewed))
        val fixed = ZoneId.of("Etc/GMT-3")
        assertEquals("Times are GMT+3, 2 hours ahead of you", TripZoneText.spokenNote(fixed, london, june, viewed))
        assertEquals("GMT+3 · 2 h ahead of you", TripZoneText.note(fixed, london, june, viewed))
    }

    @Test
    fun `zoneless note needs a timed plan`() {
        assertTrue(TripZoneText.showsZonelessNote(hasZone = false, timedPlanCount = 1))
        assertFalse(TripZoneText.showsZonelessNote(hasZone = false, timedPlanCount = 0))
        assertFalse(TripZoneText.showsZonelessNote(hasZone = true, timedPlanCount = 3))
        assertEquals("Times follow this phone's time zone.", TripZoneText.ZONELESS_TEXT)
        assertEquals("Add a Place", TripZoneText.ADD_PLACE_TEXT)
    }

    @Test
    fun `plan footer adds your start time`() {
        val start = date("2026-06-02T01:00:00Z") // 10:00 in Tokyo, 02:00 in London (BST)
        assertEquals("Times are Tokyo time (GMT+9).", TripZoneText.planFooter(tokyo, london, null, june, viewed, en))
        assertEquals(
            "Times are Tokyo time (GMT+9). Starts at 02:00 your time.",
            TripZoneText.planFooter(tokyo, london, start, june, viewed, en),
        )
    }

    @Test
    fun `device zone follows the system`() {
        val node = ClearList(name = "Trip", emoji = "🧭")
        assertEquals(ZoneId.systemDefault(), TripTree.zone(node, listOf(node)), "A trip with no place reads in the system zone")
        val saved = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
            assertEquals("Asia/Tokyo", TripTree.zone(node, listOf(node)).id, "A change of the system zone is read at once")
            TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
            assertEquals("America/New_York", TripTree.zone(node, listOf(node)).id)
        } finally {
            TimeZone.setDefault(saved)
        }
    }
}

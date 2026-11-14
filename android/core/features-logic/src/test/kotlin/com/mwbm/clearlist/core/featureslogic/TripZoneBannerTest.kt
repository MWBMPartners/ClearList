package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of the pure parts of iOS TripZoneScreenTests (ClearlistTests/TripZoneScreenTests.swift, M9b T7a), under the same names: what the
 * zone note's place shows (the note, the zone-less note, nothing) and when a node has a zone. The screens' side is `TripZoneScreenTest`
 * in `:feature:trip`.
 */
class TripZoneBannerTest {
    private val london = ZoneId.of("Europe/London")
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val june = listOf("2026-06-01", "2026-06-02", "2026-06-03")
    private val viewed = Instant.parse("2026-11-12T10:00:00Z")

    private fun banner(
        stop: ZoneId,
        hasZone: Boolean = true,
        timed: Int = 1,
        device: ZoneId = london,
        canEdit: Boolean = true,
        days: List<String> = june,
    ) = TripZoneText.banner(stop, hasZone, timed, device, days, viewed, canEdit)

    @Test
    fun `zone note shows on a trip in another zone`() {
        assertEquals(
            TripZoneBanner.Note("Tokyo time (GMT+9) · 8 h ahead of you", "Times are Tokyo time, 8 hours ahead of you"),
            banner(tokyo),
        )
        assertEquals(
            TripZoneBanner.Note("London time (GMT+1) · 8 h behind you", "Times are London time, 8 hours behind you"),
            banner(london, device = tokyo),
        )
    }

    @Test
    fun `zone note shows on a stop without days`() {
        assertEquals(
            TripZoneBanner.Note("Tokyo time (GMT+9) · 9 h ahead of you", "Times are Tokyo time, 9 hours ahead of you"),
            banner(tokyo, days = emptyList()),
        )
    }

    @Test
    fun `zone note is absent when the offsets match`() {
        assertNull(banner(london))
        assertNull(banner(ZoneId.of("Europe/Dublin")))
    }

    @Test
    fun `zone note does not need a timed plan`() {
        // The zone-less note is the one that waits for a timed plan; a stop with a place says its zone regardless.
        assertNotNull(banner(tokyo, timed = 0))
    }

    @Test
    fun `zoneless note shows for a trip with no place and a timed plan`() {
        assertEquals(TripZoneBanner.Zoneless(true), banner(london, hasZone = false, timed = 1))
        assertEquals(
            TripZoneBanner.Zoneless(false),
            banner(london, hasZone = false, timed = 4, canEdit = false),
            "a viewer reads the note without the button",
        )
    }

    @Test
    fun `zoneless note is absent without a timed plan or with a zone`() {
        assertNull(banner(london, hasZone = false, timed = 0))
        assertNull(banner(tokyo, hasZone = false, timed = 0), "no zone says nothing about the zone, even when the offsets would differ")
        assertNotEquals(TripZoneBanner.Zoneless(true), banner(tokyo, hasZone = true, timed = 3))
        assertFalse(TripZoneText.showsZonelessNote(hasZone = true, timedPlanCount = 3))
        assertTrue(TripZoneText.showsZonelessNote(hasZone = false, timedPlanCount = 1))
    }

    @Test
    fun `a node has a zone from its own place or its ancestors`() {
        val root = ClearList(id = UUID.randomUUID(), name = "Trip", emoji = "🧭", layout = TripLayout.ITINERARY)
        val stop =
            ClearList(id = UUID.randomUUID(), name = "Stop", layout = TripLayout.ITINERARY, parentListId = root.id, rootListId = root.id)
        val sub =
            ClearList(id = UUID.randomUUID(), name = "Sub", layout = TripLayout.ITINERARY, parentListId = stop.id, rootListId = root.id)
        assertFalse(TripTree.hasZone(sub, listOf(root, stop, sub)), "no place anywhere: the phone's zone")
        val tokyoRoot = root.copy(place = Place("Tokyo", null, 35.6762, 139.6503, null, "Asia/Tokyo"))
        val lists = listOf(tokyoRoot, stop, sub)
        assertTrue(TripTree.hasZone(sub, lists) && TripTree.hasZone(tokyoRoot, lists), "inherited from the root")
        val noZone = root.copy(place = Place("Somewhere", null, 1.0, 2.0, null, null))
        assertFalse(TripTree.hasZone(stop, listOf(noZone, stop, sub)), "a place without a zone is no zone")
    }
}

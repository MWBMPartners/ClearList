package com.mwbm.clearlist.feature.trip

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.TripCalendar
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.feature.analytics.ExportFiles
import com.mwbm.clearlist.feature.analytics.ExportedFile
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * Ports of iOS TripCalendarExportTests (ClearlistTests/TripCalendarExportTests.swift, M9b T7b, same names): the snapshot read from a
 * trip's tree (zones, days, live and crossed-out plans), the scope rules over it, the empty export writing no file, and the file's name
 * and bytes. The `.ics` text itself is `TripCalendarTest`'s (`:core:features-logic`).
 */
@RunWith(AndroidJUnit4::class)
class TripCalendarShareTest {
    private val london = Place("London", null, 51.5072, -0.1276, null, "Europe/London")
    private val rome = Place("Rome", null, 41.893, 12.483, null, "Europe/Rome")
    private val romeZone = ZoneId.of("Europe/Rome")
    private val deviceZone = ZoneId.of("Europe/London")
    private val now = Instant.parse("2026-11-12T10:00:00Z")

    private class Fixture(
        val root: ClearList,
        val stop: ClearList,
        val lists: List<ClearList>,
        var items: Map<UUID, List<ListItem>>,
    )

    /** A London trip with one Rome stop on 1-3 June 2026. */
    private fun fixture(rootName: String = "Italy trip"): Fixture {
        val root = ClearList(name = rootName, emoji = "🧭", layout = TripLayout.ITINERARY, place = london)
        val stop =
            ClearList(
                name = "Rome",
                emoji = "🧭",
                layout = TripLayout.ITINERARY,
                parentListId = root.id,
                rootListId = root.id,
                sortOrderInParent = 0,
                eventDate = TripTime.noon("2026-06-01", romeZone),
                eventEndDate = TripTime.noon("2026-06-03", romeZone),
                eventPlace = "Rome",
                place = rome,
            )
        return Fixture(root, stop, listOf(root, stop), mapOf(root.id to emptyList(), stop.id to emptyList()))
    }

    private fun Fixture.plan(
        name: String,
        day: String?,
        hour: Int? = null,
        crossedOut: Boolean = false,
        checked: Boolean = false,
        order: Int = 0,
        id: UUID = UUID.randomUUID(),
    ): ListItem {
        val noon = day?.let { TripTime.noon(it, romeZone) }
        val item =
            ListItem(
                id = id,
                name = name,
                sortOrder = order,
                dayDate = day,
                startAt = if (noon != null && hour != null) noon.plusSeconds((hour - 12) * 3600L) else null,
                durationMinutes = if (noon != null && hour != null) 60 else null,
                crossedOutAt = if (crossedOut) now else null,
                isChecked = checked,
            )
        items = items + (stop.id to items.getValue(stop.id) + item)
        return item
    }

    private fun Fixture.snapshot() = TripCalendarShare.snapshot(root, lists, items, deviceZone, now)

    private fun Fixture.ics(scope: TripCalendar.Scope): String? = TripCalendar.ics(snapshot(), scope)

    private fun summaries(text: String) = text.split("\r\n").filter { it.startsWith("SUMMARY:") }.map { it.removePrefix("SUMMARY:") }

    /** The export folder, in memory. */
    private class Folder(
        var failing: Boolean = false,
    ) : ExportFiles {
        val written = LinkedHashMap<String, ByteArray>()
        val types = ArrayList<String>()

        override suspend fun write(
            name: String,
            bytes: ByteArray,
            mimeType: String,
        ): ExportedFile {
            if (failing) throw IOException("the folder can't be made")
            written[name] = bytes
            types += mimeType
            return ExportedFile(Uri.parse("content://test.exports/exports/${Uri.encode(name)}"), mimeType, name)
        }
    }

    // The snapshot

    @Test
    fun snapshotCarriesTheTreesNodesWithTheirZonesAndDays() {
        val f = fixture()
        val snapshot = f.snapshot()
        assertEquals("Italy trip", snapshot.title)
        assertEquals(now, snapshot.exportedAt)
        val byName = snapshot.nodes.associateBy { it.name }
        assertEquals(2, snapshot.nodes.size)
        assertNull(byName.getValue("Italy trip").parent)
        assertEquals("Europe/London", byName.getValue("Italy trip").zoneId)
        assertEquals(f.root.id, byName.getValue("Rome").parent)
        assertEquals("Europe/Rome", byName.getValue("Rome").zoneId)
        assertEquals("2026-06-01", byName.getValue("Rome").firstDay)
        assertEquals("2026-06-03", byName.getValue("Rome").lastDay)
        assertEquals("Rome", byName.getValue("Rome").place?.name)
    }

    @Test
    fun aTripWithNoPlaceExportsInThePhonesZone() {
        val f = fixture()
        val bare = f.root.copy(place = null)
        val snapshot = TripCalendarShare.snapshot(bare, listOf(bare, f.stop), f.items, ZoneId.of("Asia/Tokyo"), now)
        assertEquals("the device's zone, not the clock's UTC", "Asia/Tokyo", snapshot.nodes.first { it.name == "Italy trip" }.zoneId)
    }

    @Test
    fun snapshotLeavesOutCrossedOutMarkedAndATickWins() {
        val f = fixture()
        f.plan("Colosseum", "2026-06-02", hour = 10)
        f.plan("Gelato", "2026-06-02", crossedOut = true)
        f.plan("Ticked", "2026-06-02", crossedOut = true, checked = true)
        val byName = f.snapshot().plans.associateBy { it.name }
        assertTrue(byName.getValue("Gelato").crossedOut)
        assertFalse("a tick wins over a leftover cross-out", byName.getValue("Ticked").crossedOut)
        assertEquals(f.stop.id, byName.getValue("Colosseum").node)
        assertNotNull(byName.getValue("Colosseum").startAt)
    }

    @Test
    fun aPlanReadTwiceIsExportedOnce() {
        val f = fixture()
        val item = f.plan("Colosseum", "2026-06-02", hour = 10)
        // The same id twice in a stop's plans (a repeated row): read as the trip screens read them, it is one plan.
        f.items = f.items + (f.stop.id to f.items.getValue(f.stop.id) + item.copy())
        assertEquals(2, f.items.getValue(f.stop.id).size)
        assertEquals(1, f.snapshot().plans.count { it.id == item.id })
        val text = checkNotNull(f.ics(TripCalendar.Scope.Trip))
        assertEquals(listOf("Rome", "Colosseum"), summaries(text))
        assertEquals("one event for the UID", 2, text.split("UID:${item.id}\r\n").size)
    }

    // Scope

    @Test
    fun tripScopeExportsTheStopAndEveryDatedPlanNotCrossedOut() {
        val f = fixture()
        f.plan("Colosseum", "2026-06-02", hour = 10)
        f.plan("Pantheon", "2026-06-03")
        f.plan("Gelato", "2026-06-02", crossedOut = true)
        f.plan("Ticked", "2026-06-01", checked = true)
        f.plan("An idea", null)
        val text = checkNotNull(f.ics(TripCalendar.Scope.Trip))
        assertEquals("stops first, then plans by day", listOf("Rome", "Ticked", "Colosseum", "Pantheon"), summaries(text))
        assertTrue("a timed plan reads in its stop's zone", text.contains("DTSTART;TZID=Europe/Rome:20260602T100000"))
        assertTrue(text.contains("X-WR-CALNAME:Italy trip\r\n"))
    }

    @Test
    fun dayScopeExportsOnlyThatStopsPlansOnThatDay() {
        val f = fixture()
        f.plan("Colosseum", "2026-06-02", hour = 10)
        f.plan("Pantheon", "2026-06-03")
        f.plan("Gelato", "2026-06-02", crossedOut = true)
        f.plan("An idea", null)
        val text = checkNotNull(f.ics(TripCalendar.Scope.Day(f.stop.id, "2026-06-02")))
        assertEquals("no stop banner, no other day, nothing crossed out", listOf("Colosseum"), summaries(text))
        assertTrue(text.contains("X-WR-CALNAME:Italy trip · Day 2\r\n"))
        assertNull("a day without plans has nothing to export", f.ics(TripCalendar.Scope.Day(f.stop.id, "2026-06-01")))
    }

    @Test
    fun dayScopeKeepsToTheStopWhenTwoStopsShareADay() {
        val f = fixture()
        val naples =
            f.stop.copy(
                id = UUID.randomUUID(),
                name = "Naples",
                sortOrderInParent = 1,
                eventDate = TripTime.noon("2026-06-02", romeZone),
                eventEndDate = TripTime.noon("2026-06-03", romeZone),
            )
        f.plan("Colosseum", "2026-06-02", hour = 10)
        val pizza = ListItem(name = "Pizza", dayDate = "2026-06-02")
        val lists = listOf(f.root, f.stop, naples)
        val items = f.items + (naples.id to listOf(pizza))
        val snapshot = TripCalendarShare.snapshot(f.root, lists, items, deviceZone, now)
        assertEquals(2, TripCalendar.dayNumber("2026-06-02", snapshot.nodes))
        assertEquals(
            listOf("Colosseum"),
            summaries(checkNotNull(TripCalendar.ics(snapshot, TripCalendar.Scope.Day(f.stop.id, "2026-06-02")))),
        )
        assertEquals(listOf("Pizza"), summaries(checkNotNull(TripCalendar.ics(snapshot, TripCalendar.Scope.Day(naples.id, "2026-06-02")))))
        assertEquals(
            listOf("Rome", "Naples", "Pizza", "Colosseum"),
            summaries(checkNotNull(TripCalendar.ics(snapshot, TripCalendar.Scope.Trip))),
        )
    }

    @Test
    fun aTripWithOnlyIdeasStillExportsItsStopButADayWithoutPlansDoesNot() {
        val f = fixture()
        f.plan("An idea", null)
        assertEquals(listOf("Rome"), summaries(checkNotNull(f.ics(TripCalendar.Scope.Trip))))
        assertNull(f.ics(TripCalendar.Scope.Day(f.stop.id, "2026-06-02")))
    }

    // File name and writing

    @Test
    fun fileNameIsTheTripsOrTheTripsDay() {
        val f = fixture("a/b:c*?")
        val snapshot = f.snapshot()
        assertEquals("a-b-c--.ics", TripCalendarShare.fileName(snapshot, TripCalendar.Scope.Trip))
        assertEquals("a-b-c-- - Day 2.ics", TripCalendarShare.fileName(snapshot, TripCalendar.Scope.Day(f.stop.id, "2026-06-02")))
        assertEquals("Italy trip.ics", TripCalendarShare.fileName(fixture().snapshot(), TripCalendar.Scope.Trip))
    }

    @Test
    fun exportWritesUTF8WithoutAByteOrderMark() =
        runTest {
            val f = fixture("Café trip")
            f.plan("Colosseum", "2026-06-02", hour = 10)
            val folder = Folder()
            val outcome = TripCalendarShare.export(f.snapshot(), TripCalendar.Scope.Trip, folder)
            val file = (outcome as TripCalendarShare.Outcome.File).file
            assertEquals("Café trip.ics", file.name)
            assertEquals("text/calendar", file.mimeType)
            assertEquals(listOf("text/calendar"), folder.types)
            val bytes = folder.written.getValue("Café trip.ics")
            assertFalse(
                "no byte-order mark",
                bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte(),
            )
            val text = String(bytes, Charsets.UTF_8)
            assertEquals(f.ics(TripCalendar.Scope.Trip), text)
            assertArrayEquals(checkNotNull(f.ics(TripCalendar.Scope.Trip)).toByteArray(Charsets.UTF_8), bytes)
            assertTrue(text.startsWith("BEGIN:VCALENDAR\r\n") && text.endsWith("END:VCALENDAR\r\n"))
            assertTrue(text.contains("X-WR-CALNAME:Café trip"))
        }

    @Test
    fun aReExportOverwritesTheSameFile() =
        runTest {
            val f = fixture()
            f.plan("Colosseum", "2026-06-02", hour = 10)
            val folder = Folder()
            val first = TripCalendarShare.export(f.snapshot(), TripCalendar.Scope.Trip, folder)
            f.plan("Pantheon", "2026-06-03")
            val second =
                TripCalendarShare.export(
                    TripCalendarShare.snapshot(f.root, f.lists, f.items, deviceZone, now.plusSeconds(600)),
                    TripCalendar.Scope.Trip,
                    folder,
                )
            assertEquals(
                "the same name",
                (first as TripCalendarShare.Outcome.File).file.name,
                (second as TripCalendarShare.Outcome.File).file.name,
            )
            assertEquals(listOf("Italy trip.ics"), folder.written.keys.toList())
            val text = String(folder.written.getValue("Italy trip.ics"), Charsets.UTF_8)
            assertEquals(listOf("Rome", "Colosseum", "Pantheon"), summaries(text))
            assertTrue(text.contains("SEQUENCE:"))
        }

    @Test
    fun aDayFileIsNamedWithItsDayNumber() =
        runTest {
            val f = fixture()
            f.plan("Colosseum", "2026-06-02", hour = 10)
            val outcome = TripCalendarShare.export(f.snapshot(), TripCalendar.Scope.Day(f.stop.id, "2026-06-02"), Folder())
            assertEquals("Italy trip - Day 2.ics", (outcome as TripCalendarShare.Outcome.File).file.name)
        }

    @Test
    fun nothingToExportWritesNoFile() =
        runTest {
            val f = fixture()
            f.plan("An idea", null)
            val folder = Folder()
            val outcome = TripCalendarShare.export(f.snapshot(), TripCalendar.Scope.Day(f.stop.id, "2026-06-02"), folder)
            assertEquals(TripCalendarShare.Outcome.Nothing, outcome)
            assertTrue("no file, not even an empty one", folder.written.isEmpty())
        }

    @Test
    fun aFileThatCannotBeWrittenIsAFailureNotAnEmptyShare() =
        runTest {
            val f = fixture()
            f.plan("Colosseum", "2026-06-02", hour = 10)
            assertEquals(
                TripCalendarShare.Outcome.Failed,
                TripCalendarShare.export(f.snapshot(), TripCalendar.Scope.Trip, Folder(failing = true)),
            )
        }
}

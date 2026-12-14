package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Export to Calendar against the Swift it comes from (holiday plan M9b §2.1, §2.7; iOS ViewsTripRootView.swift, ViewsTripDayView.swift,
 * ServicesTripCalendarExport.swift): the menu item and the Day button (words, identifiers, where they sit, who sees them), the two
 * alerts' words, and the file's folder and type.
 */
class TripCalendarSourcesTest {
    private val strings: Map<String, String> by lazy { AndroidStrings.read() }

    private val ios: File get() = IosSources.clearlist

    private fun swift(file: String): String = File(ios, file).readText()

    private fun kotlin(file: String): String = File("src/main/kotlin/com/mwbm/clearlist/feature/trip/$file").readText()

    @Test
    fun `the export words are iOS's`() {
        val root = swift("ViewsTripRootView.swift")
        val day = swift("ViewsTripDayView.swift")
        val export = swift("ServicesTripCalendarExport.swift")
        // The menu entries open the share sheet, which acts at once, so no "…" (house style §18); the Day screen's own button is an
        // icon with the same words as its label.
        assertTrue(root.contains("Label(\"Export to Calendar\", systemImage: \"calendar.badge.plus\")"))
        assertTrue(day.contains("Label(\"Export Day to Calendar\", systemImage: \"calendar.badge.plus\")"))
        assertTrue(day.contains("BarIcon(\"Export Day to Calendar\", systemImage: \"calendar.badge.plus\")"))
        assertTrue(day.contains(".accessibilityLabel(\"Export Day to Calendar\")"))
        assertTrue(export.contains(".alert(\"Nothing to Export\", isPresented: \$nothingToExport)"))
        assertTrue(export.contains("Text(\"Give plans a day first: plans in Ideas aren't exported.\")"))
        assertTrue(export.contains(".alert(\"Couldn't Export\", isPresented: \$failed)"))
        assertTrue(export.contains("Text(\"The calendar file couldn't be written.\")"))
        assertTrue(export.contains("Button(\"OK\", role: .cancel) {}"))
        assertEquals("Export to Calendar", strings["trip_export_calendar"])
        assertEquals("Export Day to Calendar", strings["day_export_calendar"])
        assertFalse("The menu entry and the button are one string", strings.containsKey("day_export_calendar_menu"))
        assertEquals("Nothing to Export", strings["trip_export_nothing_title"])
        assertEquals("Give plans a day first: plans in Ideas aren't exported.", strings["trip_export_nothing_message"])
        assertEquals("Couldn't Export", strings["trip_export_failed_title"])
        assertEquals("The calendar file couldn't be written.", strings["trip_export_failed_message"])
        assertEquals("OK", strings["trip_ok"])
    }

    @Test
    fun `the export identifiers are iOS's and testTags here`() {
        assertTrue(swift("ViewsTripRootView.swift").contains(".accessibilityIdentifier(\"trip-export-calendar\")"))
        assertTrue(swift("ViewsTripDayView.swift").contains(".accessibilityIdentifier(\"day-export-calendar\")"))
        assertTrue(kotlin("TripScreen.kt").contains("tag = \"trip-export-calendar\""))
        assertTrue(kotlin("TripScreen.kt").contains("tag = \"day-export-calendar\""))
        // With Optimise Day, the Day screen's entry sits in its More menu (`day-more`), on both.
        assertTrue(swift("ViewsTripDayView.swift").contains(".accessibilityIdentifier(\"day-more\")"))
        assertTrue(kotlin("TripScreen.kt").contains("Modifier.testTag(\"day-more\")"))
        // iOS can't give an alert an identifier; Android's prompts carry these.
        assertTrue(kotlin("TripCalendarExporter.kt").contains("\"ics-nothing\""))
        assertTrue(kotlin("TripCalendarExporter.kt").contains("\"ics-failed\""))
    }

    @Test
    fun `the menu item follows Activity for every role and the Day button comes before Previous and is hidden read-only`() {
        val root = swift("ViewsTripRootView.swift")
        assertTrue(root.indexOf("\"Activity\", systemImage") < root.indexOf("\"Export to Calendar\", systemImage"))
        assertTrue(root.indexOf("\"Export to Calendar\", systemImage") < root.indexOf("Label(\"Turn Back into a List\""))
        val screen = kotlin("TripScreen.kt")
        assertTrue(screen.indexOf("MenuEntry(activity,") < screen.indexOf("MenuEntry(exportCalendar,"))
        assertTrue(screen.indexOf("MenuEntry(exportCalendar,") < screen.indexOf("MenuEntry(turnBack,"))
        // Not inside `if (access.canEdit)`: the line itself stands alone, as iOS's sits outside `canEdit`.
        val line = screen.lines().first { it.contains("MenuEntry(exportCalendar,") }
        assertFalse(line.contains("canEdit"))
        val iosDay = swift("ViewsTripDayView.swift")
        assertTrue(iosDay.indexOf("day-export-calendar") < iosDay.indexOf("day-previous"))
        assertTrue(iosDay.contains("if !readOnly {"))
        assertTrue(screen.indexOf("day-export-calendar") < screen.indexOf("\"day-previous\""))
        // After Map and Optimise Day (M9a), as iOS's `buttons` order them; the Day screen's bar sits in a Box (the sheets and the toast).
        assertTrue(iosDay.indexOf("day-optimise\")") < iosDay.indexOf("day-export-calendar"))
        assertTrue(screen.indexOf("\"day-optimise\"") < screen.indexOf("day-export-calendar"))
        // The More menu, Export in it, shows when the day can be optimised; otherwise it would hold one item, so Export is a
        // button of its own. Both are hidden when read-only, as iOS's `if !readOnly, canOptimise { … Menu {` and `} else if !readOnly {`.
        val iosMenu = iosDay.substring(iosDay.indexOf("if !readOnly, canOptimise {"))
        assertTrue(iosMenu.indexOf("Menu {") in 0 until iosMenu.indexOf("day-export-calendar"))
        assertTrue(iosMenu.indexOf("day-export-calendar") < iosMenu.indexOf(".accessibilityIdentifier(\"day-more\")"))
        val iosButton = iosMenu.substring(iosMenu.indexOf("} else if !readOnly {"))
        assertTrue(iosButton.indexOf("BarIcon(\"Export Day to Calendar\"") in 0 until iosButton.indexOf("day-export-calendar"))
        assertFalse("No menu around the lone button", iosButton.substringBefore("day-export-calendar").contains("Menu {"))
        val menu = screen.substring(screen.indexOf("if (!state.readOnly) {\n                    val optimiseTitle"))
        assertTrue(menu.indexOf("tag = \"day-export-calendar\"") in 0 until menu.indexOf("testTag(\"day-more\")"))
        assertTrue(menu.indexOf("if (showsOptimiseButton(state, stop, current, now)) {") in 0 until menu.indexOf("testTag(\"day-more\")"))
        assertTrue(menu.indexOf("testTag(\"day-more\")") < menu.indexOf("Modifier.testTag(\"day-export-calendar\")"))
    }

    @Test
    fun `the calendar file is text slash calendar in the exports folder`() {
        val provider = File("../analytics/src/main/kotlin/com/mwbm/clearlist/feature/analytics/ExportFiles.kt").readText()
        assertTrue(provider.contains("\"ics\" -> CALENDAR"))
        assertTrue(provider.contains("const val CALENDAR: String = \"text/calendar\""))
        assertEquals(
            "text/calendar",
            Regex("const val MIME_TYPE: String = \"([^\"]+)\"").find(kotlin("TripCalendarShare.kt"))!!.groupValues[1],
        )
        // iOS writes the same bytes: UTF-8, atomically, under Calendar/.
        val export = swift("ServicesTripCalendarExport.swift")
        assertTrue(export.contains("appendingPathComponent(\"Calendar\", isDirectory: true)"))
        assertTrue(export.contains("try Data(ics.utf8).write(to: url, options: .atomic)"))
        assertTrue(kotlin("TripCalendarShare.kt").contains("ics.toByteArray(Charsets.UTF_8)"))
    }
}

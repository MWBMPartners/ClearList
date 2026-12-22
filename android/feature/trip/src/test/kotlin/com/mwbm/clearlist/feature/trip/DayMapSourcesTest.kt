package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The Day map's words, identifiers and rules against the Swift they come from (holiday plan M9a §3.5, §5.2): the sheet
 * (ViewsDayMapSheet.swift, scoped to `DayMapSheet` and `DayMapBadge`), the rules (UtilitiesDayMap.swift) and the toolbar button
 * (ViewsTripDayView.swift). A change on iOS fails here until Android follows.
 */
class DayMapSourcesTest {
    private val resources: Element by lazy {
        DocumentBuilderFactory
            .newInstance()
            .newDocumentBuilder()
            .parse(File("src/main/res/values/strings.xml"))
            .documentElement
    }

    private fun strings(tag: String): Map<String, List<String>> {
        val nodes = resources.getElementsByTagName(tag)
        return (0 until nodes.length).associate { index ->
            val node = nodes.item(index) as Element
            val items = node.getElementsByTagName("item")
            node.getAttribute("name") to
                if (tag == "plurals") {
                    (0 until items.length).map { (items.item(it) as Element).textContent.replace("\\'", "'") }
                } else {
                    listOf(node.textContent.replace("\\'", "'"))
                }
        }
    }

    private val words: Map<String, String> by lazy { strings("string").mapValues { it.value.single() } }

    private val plurals: Map<String, List<String>> by lazy { strings("plurals") }

    private val ios: File get() = IosSources.clearlist

    private fun swift(file: String): String = File(ios, file).readText()

    private val sheetFile = "ViewsDayMapSheet.swift"

    /** The sheet and the badge, without the DEBUG-only stub and the extensions above them. */
    private val sheet: String by lazy {
        val text = swift(sheetFile)
        text.substring(text.indexOf("struct DayMapSheet: View"))
    }

    private val rules: String by lazy { swift("UtilitiesDayMap.swift") }

    private val kotlin: String by lazy {
        File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
    }

    private val logic: String by lazy {
        File("../../core/features-logic/src/main/kotlin/com/mwbm/clearlist/core/featureslogic/DayMap.kt").readText()
    }

    @Test
    fun `the sheet's words are iOS's`() {
        assertTrue("BarButton(\"Done\", systemImage: \"checkmark\")" in sheet)
        assertEquals("Done", words["day_map_done"])
        assertTrue("Label(\"Directions\"" in sheet)
        assertEquals("Directions", words["day_map_open"])
        assertTrue("?? \"No time\"" in sheet)
        assertEquals("No time", words["day_map_no_time"])
        assertTrue("\"\\(time) · \\(place)\"" in sheet)
        assertTrue("\"\$time · \$place\"" in kotlin)
    }

    @Test
    fun `the rules' words are iOS's`() {
        assertTrue("return \"Next plan\"" in rules)
        assertEquals("Next plan", words["day_map_next_plan"])
        assertTrue("return \"Plan \\(pin.number) of \\(pins.count)\"" in rules)
        assertEquals("Plan %1\$d of %2\$d", words["day_map_plan_of"])
        assertTrue("\"Plan \\(number), \\(text)\"" in rules)
        assertEquals("Plan %1\$d, %2\$s", words["day_map_pin_label"])
        assertTrue("\"1 plan without a place isn't on the map.\"" in rules)
        assertTrue("\"\\(count) plans without a place aren't on the map.\"" in rules)
        assertEquals(
            listOf("%1\$d plan without a place isn't on the map.", "%1\$d plans without a place aren't on the map."),
            plurals["day_map_unplaced"],
        )
        assertTrue("static let emptyTitle = \"No Places on This Day\"" in rules)
        assertEquals("No Places on This Day", words["day_map_empty_title"])
        assertTrue("static let emptyMessage = \"Add a place to a plan to see it on the map.\"" in rules)
        assertEquals("Add a place to a plan to see it on the map.", words["day_map_empty_message"])
    }

    @Test
    fun `the Android-only words are the design's`() {
        assertEquals("OpenFreeMap © OpenMapTiles © OpenStreetMap contributors", words["day_map_attribution"])
        assertEquals("The map couldn't load. Your plans are listed below.", words["day_map_fallback"])
        assertEquals(listOf("Map of %1\$d plan", "Map of %1\$d plans"), plurals["day_map_description"])
    }

    @Test
    fun `the identifiers are iOS's, each a testTag here, and the Android-only ones are named`() {
        for (id in listOf(
            "day-map-sheet",
            "day-map-done",
            "day-map-view",
            "day-map-card",
            "day-map-open",
            "day-map-unplaced",
            "day-map-empty",
        )) {
            assertTrue("$id isn't in $sheetFile", ".accessibilityIdentifier(\"$id\")" in sheet)
            // The map is shared with Where to stay, so its tag is DayMapSurface's default (DayMapSheetTest finds it on screen).
            assertTrue("$id isn't a testTag", "testTag(\"$id\")" in kotlin || "tag: String = \"$id\"" in kotlin)
        }
        for (prefix in listOf("day-map-pin-", "day-map-row-")) {
            assertTrue("$prefix isn't in $sheetFile", ".accessibilityIdentifier(\"$prefix\\(pin.id)\")" in sheet)
            assertTrue("$prefix isn't a testTag", "\"$prefix\${pin.id}\"" in kotlin)
        }
        // The toolbar button's identifier and label.
        val day = swift("ViewsTripDayView.swift")
        assertTrue("BarIcon(\"Map\", systemImage: \"map\")" in day)
        assertTrue(".accessibilityLabel(\"Map\")" in day)
        assertTrue(".accessibilityIdentifier(\"day-map\")" in day)
        assertTrue("testTag(\"day-map\")" in File("src/main/kotlin/com/mwbm/clearlist/feature/trip/TripScreen.kt").readText())
        assertEquals("Map", words["day_map"])
        // The google context-menu item is iOS's alone.
        assertTrue("day-map-google" in sheet)
        assertTrue("day-map-google" !in kotlin.replace("`day-map-google` isn't used", ""))
        for (id in listOf("day-map-attribution", "day-map-fallback")) assertTrue("$id isn't a testTag", "testTag(\"$id\")" in kotlin)
    }

    @Test
    fun `the symbols and sizes are iOS's`() {
        // Directions has one symbol everywhere (the house style's).
        assertTrue("Label(\"Directions\", systemImage: \"arrow.triangle.turn.up.right.diamond\")" in sheet)
        assertTrue("Symbol(\"arrow.triangle.turn.up.right.diamond\", 15f, tokens.colors.onAccentFill)" in kotlin)
        assertFalse("turn.up.right.diamond.fill" in sheet || "turn.up.right.diamond.fill" in kotlin)
        assertTrue("Image(systemName: \"checkmark\")" in sheet)
        assertTrue("Symbol(\"checkmark\"" in kotlin)
        // The badge: 28, 36 selected; 55% when done; a 2 pt ring, 3 pt selected.
        assertTrue(".frame(width: selected ? 36 : 28, height: selected ? 36 : 28)" in sheet)
        assertTrue("private val BADGE = 28.dp" in kotlin && "private val SELECTED_BADGE = 36.dp" in kotlin)
        assertTrue(".opacity(done ? 0.55 : 1)" in sheet)
        assertTrue("private const val DONE_ALPHA = 0.55f" in kotlin)
        assertTrue("lineWidth: selected ? 3 : 2" in sheet)
        assertTrue("if (selected) 3.dp else 2.dp" in kotlin)
        // The map's share of the sheet, and the card stacking at accessibility sizes.
        assertTrue("min(360, geo.size.height * (typeSize.isAccessibilitySize ? 0.35 : 0.45))" in sheet)
        assertTrue("MAX_MAP_HEIGHT: Float = 360f" in logic)
        assertTrue("MAP_SHARE: Float = 0.45f" in logic && "MAP_SHARE_ACCESSIBLE: Float = 0.35f" in logic)
        assertTrue("AnyLayout(VStackLayout(alignment: .leading, spacing: 12))" in sheet)
        assertTrue("latitudinalMeters: 1200, longitudinalMeters: 1200" in sheet)
    }

    @Test
    fun `the rules are iOS's`() {
        // Pins: input order, placed and not crossed out, numbered from 1; each leg's mode is the previous pin's.
        assertTrue("for plan in plans where !plan.crossedOut {" in rules)
        assertTrue("guard let point = plan.point else { continue }" in rules)
        assertTrue("mode = TravelMode.effective(plan.travelModeToNext, fallback: defaultMode)" in rules)
        assertTrue("if (plan.crossedOut) continue" in logic && "TravelMode.effective(plan.travelModeToNext, defaultMode)" in logic)
        // The next stop.
        assertTrue("pins.lastIndex(where: { (\$0.start ?? Int.max) <= now })" in rules)
        assertTrue("(it.start ?: Long.MAX_VALUE) <= now" in logic)
        assertTrue("pins[after...].first { !\$0.checked } ?? pins.first { !\$0.checked } ?? pins.first" in rules)
        assertTrue("pins.drop(after).firstOrNull { !it.checked } ?: pins.firstOrNull { !it.checked } ?: pins.firstOrNull()" in logic)
        // The counts and the button.
        assertTrue("plans.filter { !\$0.crossedOut && \$0.point == nil }.count" in rules)
        assertTrue("plans.count { !it.crossedOut && it.point == null }" in logic)
        assertTrue("plans.contains { !\$0.crossedOut && \$0.point != nil }" in rules)
        assertTrue("plans.any { !it.crossedOut && it.point != null }" in logic)
        // The links.
        assertTrue("https://maps.apple.com/?daddr=\\(coordinates(to))&dirflg=\\(flag)" in rules)
        assertTrue("https://www.google.com/maps/dir/?api=1&destination=\\(coordinates(to))&travelmode=\\(word)" in rules)
        assertTrue("\"https://www.google.com/maps/dir/?api=1&destination=\${coordinates(to)}&travelmode=" in logic)
        // The sheet starts on the next stop and keeps a choice while its pin exists.
        assertTrue("selection.flatMap { id in pins.contains { \$0.id == id } ? id : nil } ?? next" in sheet)
        assertTrue("selection?.takeIf { id -> pins.any { it.id == id } } ?: next" in kotlin)
        // The sheet is the Day screen's own plans, in DayOrder, with the default mode.
        assertTrue("TripPlanEdits.plans(of: stop, on: day)" in sheet && "TravelDefaults.mode" in sheet)
        assertTrue("TripPlanEdits.plans(state.items(stop.id), day)" in kotlin && "state.defaultTravelMode" in kotlin)
        // The button shows on the same rule, behind the flag.
        val day = swift("ViewsTripDayView.swift")
        assertTrue("TripFeatures.dayMap" in day && "DayMap.isAvailable" in day)
        assertTrue("TripFeatures.DAY_MAP && DayMap.isAvailable" in kotlin)
    }

    @Test
    fun `the attribution and zoom constants are the design's`() {
        // Android's only: OpenFreeMap asks for the attribution to stay visible, bottom start, 10 sp on surface at 85%.
        assertTrue("appText(10f, colors.textSecondary)" in kotlin)
        assertTrue("ATTRIBUTION_ALPHA = 0.85f" in kotlin)
        assertTrue("Alignment.BottomStart" in kotlin)
        assertTrue("isLogoEnabled = false" in kotlin && "isAttributionEnabled = false" in kotlin)
    }
}

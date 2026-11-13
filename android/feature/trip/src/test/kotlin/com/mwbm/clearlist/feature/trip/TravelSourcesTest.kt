package com.mwbm.clearlist.feature.trip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The travel gap row's words and identifiers against the Swift they come from (holiday plan M6: ViewsTravelGap.swift,
 * UtilitiesTravel.swift, ViewsSettingsView.swift), each pin scoped to the struct or enum body that holds it, so a change on iOS
 * fails here until Android follows: each string, each accessibility identifier, the words and links `TravelText` and
 * `TravelDirections` build, the Settings picker and its footer sentence.
 */
class TravelSourcesTest {
    private fun strings(path: String): Map<String, String> {
        val nodes =
            DocumentBuilderFactory
                .newInstance()
                .newDocumentBuilder()
                .parse(File(path))
                .getElementsByTagName("string")
        return (0 until nodes.length).associate { index ->
            val node = nodes.item(index) as Element
            node.getAttribute("name") to node.textContent.replace("\\'", "'")
        }
    }

    private val tripStrings by lazy { strings("src/main/res/values/strings.xml") }
    private val settingsStrings by lazy { strings("../settings/src/main/res/values/strings.xml") }

    private val ios: File by lazy {
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .map { File(it, "ios/Clearlist") }
            .first { it.isDirectory }
    }

    private fun swift(file: String): String = File(ios, file).readText()

    /** The text of the declaration that starts with [header], to the next top-level declaration. */
    private fun body(
        file: String,
        header: String,
    ): String {
        val text = swift(file)
        val start = text.indexOf(header)
        assertTrue("$header isn't in $file", start >= 0)
        val end =
            Regex(
                "\n(?:nonisolated )?(?:struct|enum|extension|final class|class|@MainActor)\\b",
            ).find(text, start + header.length)?.range?.first
        return text.substring(start, end ?: text.length)
    }

    private val gap by lazy { body("ViewsTravelGap.swift", "struct TravelGapSlot") }
    private val words by lazy { body("UtilitiesTravel.swift", "enum TravelText") }
    private val directions by lazy { body("UtilitiesTravel.swift", "enum TravelDirections") }
    private val kotlinTrip by lazy {
        File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
    }
    private val kotlinLogic by lazy {
        File("../../core/features-logic/src/main/kotlin/com/mwbm/clearlist/core/featureslogic/TravelLogic.kt").readText()
    }

    @Test
    fun `the travel strings are iOS's words`() {
        val table =
            listOf(
                Triple("travel_directions", gap, "?? \"Directions\")"),
                Triple("travel_hint", gap, ".accessibilityHint(\"Change how you travel, or open directions\")"),
                Triple("travel_apple_maps", gap, "Label(\"Directions in Apple Maps\", systemImage: \"map\")"),
                Triple(
                    "travel_google_maps",
                    gap,
                    "Label(\"Directions in Google Maps\", systemImage: \"arrow.triangle.turn.up.right.diamond\")",
                ),
                Triple("travel_walk", words, "case .walk: return \"Walk\""),
                Triple("travel_drive", words, "case .drive: return \"Drive\""),
                Triple("travel_transit", words, "case .transit: return \"Transit\""),
            )
        val expected =
            mapOf(
                "travel_directions" to "Directions",
                "travel_hint" to "Change how you travel, or open directions",
                "travel_apple_maps" to "Directions in Apple Maps",
                "travel_google_maps" to "Directions in Google Maps",
                "travel_walk" to "Walk",
                "travel_drive" to "Drive",
                "travel_transit" to "Transit",
            )
        for ((name, source, snippet) in table) {
            assertTrue("$name: `$snippet` isn't in the Swift", snippet in source)
            assertEquals(name, expected.getValue(name), tripStrings[name])
        }
    }

    @Test
    fun `the Settings picker and its footer are iOS's`() {
        val settings = swift("ViewsSettingsView.swift")
        assertTrue("Picker(\"Default Travel Mode\", selection: \$defaultTravelMode)" in settings)
        assertTrue(".accessibilityIdentifier(\"settings-travel-mode\")" in settings)
        assertEquals("Default Travel Mode", settingsStrings["settings_default_travel_mode"])
        for ((name, word) in listOf(
            "settings_travel_walk" to "Walk",
            "settings_travel_drive" to "Drive",
            "settings_travel_transit" to "Transit",
        )) {
            assertEquals(name, word, settingsStrings[name])
        }
        val sentence = "The travel time between two plans with places is for the default travel mode unless you change it for that gap."
        assertTrue(sentence in settings)
        // The footer's third paragraph; M9a's Leave Reminders paragraph follows it.
        assertTrue(
            settingsStrings
                .getValue("settings_lists_footer")
                .contains("\\n\\n$sentence\\n\\nDuring a trip, Leave Reminders"),
        )
        assertTrue(
            "\"settings-travel-mode\"" in File("../settings/src/main/kotlin/com/mwbm/clearlist/feature/settings/Controls.kt").readText(),
        )
    }

    @Test
    fun `every gap identifier is iOS's and a testTag here`() {
        for (
        (swiftId, tag) in
        listOf(
            "gap-\\(fromID)" to "gap-\$fromId",
            "gap-mode-\\(fromID)-\\(option.rawValue)" to "gap-mode-\$fromId-\${option.raw}",
            "gap-apple-\\(fromID)" to "gap-apple-\$fromId",
            "gap-google-\\(fromID)" to "gap-google-\$fromId",
        )
        ) {
            assertTrue("$swiftId isn't an identifier in the Swift", ".accessibilityIdentifier(\"$swiftId\")" in gap)
            assertTrue("$tag isn't a tag here", "\"$tag\"" in kotlinTrip)
        }
        assertTrue("private var fromID: String { from.id.uuidString.lowercased() }" in gap)
        assertTrue("from.id.toString().lowercase()" in kotlinTrip)
    }

    @Test
    fun `the words and links TravelText and TravelDirections build are iOS's`() {
        for (
        snippet in
        listOf(
            "case .walk: return \"figure.walk\"",
            "case .drive: return \"car.fill\"",
            "case .transit: return \"tram.fill\"",
            "\"\\(TripText.duration(minutes: minutes)) late\"",
            "\"Leave by \\(clock)\"",
            "case .walk: return \"walking\"",
            "case .drive: return \"driving\"",
            "case .transit: return \"by public transport\"",
        )
        ) {
            assertTrue("`$snippet` isn't in the Swift", snippet in words)
        }
        for (snippet in listOf(
            "\"figure.walk\"",
            "\"car.fill\"",
            "\"tram.fill\"",
            "\" late\"",
            "\"Leave by \$clock\"",
            "\"walking\"",
            "\"driving\"",
            "\"by public transport\"",
        )) {
            assertTrue("`$snippet` isn't in TravelLogic.kt", snippet.replace("\" late\"", "late") in kotlinLogic)
        }
        // The spoken sentence (ViewsTravelGap.swift's `spoken`).
        for (
        snippet in
        listOf(
            "\"Directions \\(TravelText.spokenMode(mode)) to \\(to.name)\"",
            "\"\\(TravelText.spoken(minutes: minutes)) \\(TravelText.spokenMode(mode)) to \\(to.name)\"",
            "\"; \\(TravelText.spoken(minutes: late)) late\"",
            "\"; leave by \\(clock)\"",
            "\"; last known\"",
            "Text(\"· \" + TravelText.leaveBy(leaveClock))",
        )
        ) {
            assertTrue("`$snippet` isn't in the Swift", snippet in gap)
        }
        for (snippet in listOf(
            "\"Directions \${spokenMode(mode)} to \$toName\"",
            "; \${spoken(verdict.minutes)} late",
            "; leave by \$leaveByClock",
            "; last known",
        )) {
            assertTrue("`$snippet` isn't in TravelLogic.kt", snippet in kotlinLogic)
        }
        assertTrue("\"· \" + TravelText.leaveBy(it)" in kotlinTrip)
        assertTrue("https://maps.apple.com/?saddr=\\(coordinates(from))&daddr=\\(coordinates(to))&dirflg=\\(flag)" in directions)
        assertTrue(
            "https://www.google.com/maps/dir/?api=1&origin=\\(coordinates(from))&destination=\\(coordinates(to))&travelmode=\\(word)" in
                directions,
        )
        assertTrue("https://maps.apple.com/?saddr=\${coordinates(from)}&daddr=\${coordinates(to)}&dirflg=\$flag" in kotlinLogic)
        assertTrue(
            "https://www.google.com/maps/dir/?api=1&origin=\${coordinates(from)}&destination=\${coordinates(to)}&travelmode=\$word" in
                kotlinLogic,
        )
    }
}

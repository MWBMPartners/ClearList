package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.core.designsystem.component.appText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Time zones on the trip screens against the Swift they come from (holiday plan M9b §3.3-3.7; iOS ViewsTripZoneNote.swift,
 * UtilitiesTripZone.swift, UtilitiesWeather.swift, ServicesWeatherService.swift, ViewsPlanDetailsSection.swift, ViewsWeatherStrip.swift,
 * ViewsStopAgendaView.swift): each string, each identifier, the retention constants, and that no screen reads the phone's zone from the
 * clock (the UTC bug). A change on iOS fails here until Android follows.
 */
class TripZoneSourcesTest {
    private val strings: Map<String, String> by lazy {
        val nodes =
            DocumentBuilderFactory
                .newInstance()
                .newDocumentBuilder()
                .parse(File("src/main/res/values/strings.xml"))
                .getElementsByTagName("string")
        (0 until nodes.length).associate { index ->
            val node = nodes.item(index) as Element
            node.getAttribute("name") to node.textContent.replace("\\'", "'")
        }
    }

    private val ios: File by lazy {
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .map { File(it, "ios/Clearlist") }
            .first { it.isDirectory }
    }

    private val android: File by lazy {
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .map { File(it, "feature") }
            .first { it.isDirectory }
    }

    private fun swift(file: String): String = File(ios, file).readText()

    private fun kotlin(path: String): String = File(android, path).readText()

    private val trip = "trip/src/main/kotlin/com/mwbm/clearlist/feature/trip"

    @Test
    fun `the zone-less note and its button are iOS's words`() {
        val zone = swift("UtilitiesTripZone.swift")
        assertTrue(zone.contains("static let zonelessText = \"Times follow this phone's time zone.\""))
        assertTrue(zone.contains("static let addPlaceText = \"Add a Place\""))
        assertEquals("Times follow this phone's time zone.", strings["trip_zone_none"])
        assertEquals("Add a Place", strings["trip_zone_add_place"])
        val note = swift("ViewsTripZoneNote.swift")
        assertTrue(note.contains("Text(verbatim: TripZoneText.zonelessText)"))
        assertTrue(note.contains("Text(verbatim: TripZoneText.addPlaceText)"))
    }

    @Test
    fun `the note's sentences are iOS's`() {
        val zone = swift("UtilitiesTripZone.swift")
        for (
        piece in
        listOf(
            "\\(label(stopZone, at: at)) · \\(TripText.duration(minutes: abs(d) / 60)) \\(d > 0 ? \"ahead of\" : \"behind\") you",
            "Times are \\(name), \\(TravelText.spoken(minutes: abs(d) / 60, locale: locale)) \\(d > 0 ? \"ahead of\" : \"behind\") you",
            "var footer = \"Times are \\(label(stopZone, at: at)).\"",
            "footer += \" Starts at \\(TripText.time(start, zone: deviceZone, locale: locale)) your time.\"",
        )
        ) {
            assertTrue(piece, zone.contains(piece))
        }
        val logic =
            File(
                android.parentFile,
                "core/features-logic/src/main/kotlin/com/mwbm/clearlist/core/featureslogic/TripZoneText.kt",
            ).readText()
        assertTrue(
            logic.contains(
                "\"\${label(stopZone, at)} · \${TripText.duration(Math.abs(d) / 60)} \${if (d > 0) \"ahead of\" else \"behind\"} you\"",
            ),
        )
        assertTrue(
            logic.contains("\"Times are \$name, \${TravelText.spoken(Math.abs(d) / 60)} \${if (d > 0) \"ahead of\" else \"behind\"} you\""),
        )
        assertTrue(logic.contains("var footer = \"Times are \${label(stopZone, at)}.\""))
        assertTrue(logic.contains("footer += \" Starts at \${TripText.time(start, deviceZone, locale)} your time.\""))
    }

    @Test
    fun `every zone identifier is iOS's and a testTag here`() {
        val iosNote = swift("ViewsTripZoneNote.swift")
        val tags = listOf("trip-zone-note", "trip-zone-none", "trip-zone-add-place")
        val androidNote = kotlin("$trip/TripZoneNote.kt")
        for (tag in tags) {
            assertTrue("iOS names $tag", iosNote.contains(".accessibilityIdentifier(\"$tag\")"))
            assertTrue("Android tags $tag", androidNote.contains("\"$tag\""))
        }
        assertTrue(swift("ViewsPlanDetailsSection.swift").contains(".accessibilityIdentifier(\"plan-zone-footer\")"))
        assertTrue(
            kotlin(
                "itemdetail/src/main/kotlin/com/mwbm/clearlist/feature/itemdetail/PlanDetailsSection.kt",
            ).contains("\"plan-zone-footer\""),
        )
        for (
        (swiftFile, kotlinFile) in
        listOf(
            "ViewsWeatherStrip.swift" to "listdetail/src/main/kotlin/com/mwbm/clearlist/feature/listdetail/WeatherStrip.kt",
            "ViewsStopAgendaView.swift" to "$trip/StopAgendaScreen.kt",
        )
        ) {
            assertTrue(swiftFile, swift(swiftFile).contains(".accessibilityIdentifier(\"weather-updated\")"))
            assertTrue(kotlinFile, kotlin(kotlinFile).contains("\"weather-updated\""))
        }
        // Apple's attribution sits above "Updated" on both agendas (M9b T11): wherever its weather shows.
        val iosAgenda = swift("ViewsStopAgendaView.swift")
        val agenda = kotlin("$trip/StopAgendaScreen.kt")
        assertTrue(iosAgenda.indexOf("WeatherAttributionRow(attribution: attribution)") in 0 until iosAgenda.indexOf("\"weather-updated\""))
        assertTrue(agenda.indexOf("WeatherAttributionRow(attribution,") in 0 until agenda.indexOf("\"weather-updated\""))
    }

    @Test
    fun `the zone note sits where iOS puts it`() {
        // Under the day strip, before the agenda; the Day screen's first row, before Now and next.
        val iosAgenda = swift("ViewsStopAgendaView.swift")
        assertTrue(
            iosAgenda.indexOf("TripZoneNoteView(banner: banner)") in
                iosAgenda.indexOf("DayStrip(days: days") + 1 until iosAgenda.indexOf("agenda(weather)"),
        )
        val agenda = kotlin("$trip/StopAgendaScreen.kt")
        assertTrue(agenda.indexOf("TripZoneNote(banner") in agenda.indexOf("DayStrip(") + 1 until agenda.indexOf("LazyColumn("))
        val iosDay = swift("ViewsTripDayView.swift")
        assertTrue(iosDay.indexOf("TripZoneNoteView(banner: banner") < iosDay.indexOf("NowNextBanner(plans:"))
        val day = kotlin("$trip/TripDayScreen.kt")
        assertTrue(day.indexOf("TripZoneNote(banner") < day.indexOf("NowNextBanner("))
        // The zone-less note's button edits the stop, as iOS's does.
        assertTrue(iosAgenda.contains("TripZoneNoteView(banner: banner) { actions.editStop(node) }"))
        assertTrue(agenda.contains("TripZoneNote(banner, { nodeActions.editStop(node) }"))
        assertTrue(iosDay.contains("editPlace: { editingStop = true }"))
    }

    @Test
    fun `the weather's retention and Updated label are iOS's`() {
        val service = swift("ServicesWeatherService.swift")
        assertTrue(service.contains("static let showFor: TimeInterval = 48 * 3600"))
        assertTrue(service.contains("static let typicalFor: TimeInterval = 30 * 86_400"))
        val store = File(android.parentFile, "core/data/src/main/kotlin/com/mwbm/clearlist/core/data/WeatherStore.kt").readText()
        assertTrue(store.contains("val SHOW_FOR: Duration = Duration.ofHours(48)"))
        assertTrue(store.contains("val TYPICAL_FOR: Duration = Duration.ofDays(30)"))
        val words = swift("UtilitiesWeather.swift")
        assertTrue(words.contains("\"Updated \" + updatedWhen("))
        assertTrue(words.contains("\", updated \" + updatedWhen("))
        val logic =
            File(
                android.parentFile,
                "core/features-logic/src/main/kotlin/com/mwbm/clearlist/core/featureslogic/Weather.kt",
            ).readText()
        assertTrue(logic.contains("\"Updated \" + updatedWhen("))
        assertTrue(logic.contains("\", updated \" + updatedWhen("))
        assertTrue(swift("ViewsWeatherStrip.swift").contains("WeatherText.updatedSpoken("))
        assertTrue(
            kotlin(
                "listdetail/src/main/kotlin/com/mwbm/clearlist/feature/listdetail/WeatherStrip.kt",
            ).contains("WeatherText.updatedSpoken("),
        )
    }

    /**
     * iOS made the booking row's name and the agenda's "Updated" line scale with Dynamic Type (1bb154a9, 4aa069f5: `.font(.app(size:))`
     * is a fixed size, `.appFont(size:)` scales). Android's `AppFont.app(size)` is in sp, so every size follows the font scale: this pins
     * that the type is sp and that none of these screens draws text at a fixed size.
     */
    @Test
    fun `the booking row's name and the Updated lines are scaled text`() {
        val font =
            File(
                android.parentFile,
                "core/designsystem/src/main/kotlin/com/mwbm/clearlist/core/designsystem/type/AppFont.kt",
            ).readText()
        assertTrue(font.contains("fontSize = size.sp"))
        assertFalse(font.contains("size.dp"))
        val files =
            listOf(
                "$trip/BookingReviewScreen.kt",
                "$trip/BookingRowText.kt",
                "$trip/StopAgendaScreen.kt",
                "$trip/TripZoneNote.kt",
                "listdetail/src/main/kotlin/com/mwbm/clearlist/feature/listdetail/WeatherStrip.kt",
                "itemdetail/src/main/kotlin/com/mwbm/clearlist/feature/itemdetail/PlanDetailsSection.kt",
            )
        for (file in files) {
            val code = kotlin(file)
            assertFalse(
                "$file sets a fixed text size",
                Regex("""fontSize\s*=\s*[\d.]+\.dp|\.toSp\(\)|TextUnit\.Unspecified""").containsMatchIn(code),
            )
        }
        // The two lines the iOS fixes are about, drawn from the scaled helpers.
        assertTrue(kotlin("$trip/BookingReviewScreen.kt").contains("style = appText(17f, colors.text)"))
        assertTrue(
            kotlin(
                "listdetail/src/main/kotlin/com/mwbm/clearlist/feature/listdetail/WeatherStrip.kt",
            ).contains("AppFont.app(UPDATED_SIZE)"),
        )
        assertTrue(kotlin("$trip/StopAgendaScreen.kt").contains("WeatherText.updated(updated, state.now, state.deviceZone)"))
        // iOS: the fixed size is gone from both.
        assertFalse(swift("ViewsBookingReviewView.swift").contains("Text(verbatim: draft.name).font(.app(size: 17))"))
        assertTrue(swift("ViewsBookingReviewView.swift").contains("Text(verbatim: draft.name).appFont(size: 17)"))
    }

    @Test
    fun `no trip screen reads the phone's zone from the clock`() {
        val model = kotlin("$trip/TripViewModel.kt")
        assertFalse("the UTC bug: the injected clock's zone is UTC", model.contains("clock.zone"))
        assertTrue(model.contains("private val zone: ZoneId get() = deviceZone.current()"))
        for (file in listOf("BookingImportViewModel.kt")) assertFalse(file, kotlin("$trip/$file").contains("clock.zone"))
        assertFalse(kotlin("$trip/BookingImportViewModel.kt").contains("ZoneId.systemDefault()"))
        // The screens read the state's zone, which follows the system.
        for (file in listOf("StopAgendaScreen.kt", "TripDayScreen.kt", "TripZoneNote.kt", "PlanCard.kt")) {
            assertFalse(file, kotlin("$trip/$file").contains("ZoneId.systemDefault()"))
        }
        // iOS: the same rule, written in its own words.
        for (name in listOf(
            "ViewsTripDayView.swift",
            "ViewsPlanCard.swift",
            "ViewsStopAgendaView.swift",
            "ViewsPlanDetailsSection.swift",
        )) {
            assertFalse(name, swift(name).contains("deviceZone: .current"))
        }
    }

    /**
     * The same bug outside trips (M9b T10b): the app's `Clock` is UTC, so no production source reads a zone from a clock. The list screen
     * and both shopping modes read `DeviceZone` instead (the list screen's weather request also follows `DeviceZoneChanges`).
     */
    @Test
    fun `no production source reads a zone from the injected clock`() {
        val root = checkNotNull(android.parentFile)
        val readers =
            root
                .walkTopDown()
                .onEnter { it.name != "build" && it.name != ".gradle" }
                .filter { it.isFile && it.extension == "kt" && "/src/main/" in it.path }
                .filter { file ->
                    file.readLines().any { line ->
                        val code = line.trim()
                        !code.startsWith("*") && !code.startsWith("//") && Regex("""\bclock\.(zone|getZone\(\))""").containsMatchIn(code)
                    }
                }.map { it.relativeTo(root).path }
                .toList()
        assertEquals("these read the UTC clock's zone", emptyList<String>(), readers)
        val list = kotlin("listdetail/src/main/kotlin/com/mwbm/clearlist/feature/listdetail/ListDetailViewModel.kt")
        assertTrue(list.contains("private val deviceZone: DeviceZone"))
        assertTrue(list.contains("zoneChanges.changes().onStart { emit(Unit) }"))
        for (file in listOf("ShoppingModeViewModel.kt", "CombinedShoppingViewModel.kt")) {
            val model = kotlin("shopping/src/main/kotlin/com/mwbm/clearlist/feature/shopping/$file")
            assertTrue(file, model.contains("zone = deviceZone.current()"))
        }
    }
}

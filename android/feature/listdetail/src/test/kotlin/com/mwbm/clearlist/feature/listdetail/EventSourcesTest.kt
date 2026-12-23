package com.mwbm.clearlist.feature.listdetail

import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The event's words against the Swift they come from (ViewsListEventSheet.swift, ViewsListDetailView.swift), so a
 * change on iOS fails here until Android follows. Strings are read from res/values/strings.xml and found, as Swift
 * writes them, in the source.
 */
class EventSourcesTest {
    private val strings: Map<String, String> by lazy { AndroidStrings.read() }

    private fun swift(file: String): String = IosSources.swift(file)

    private val sheet = "ViewsListEventSheet.swift"
    private val screen = "ViewsListDetailView.swift"
    private val search = "ViewsPlaceSearchView.swift"
    private val weather = "ViewsWeatherStrip.swift"
    private val pageSearch = "ViewsComponentsPageSearch.swift"

    /** Each string: its name, the Swift file, the Swift text there, and the Android text. */
    private val table =
        listOf(
            listOf("menu_add_event", screen, "? \"Add Event Details…\" : \"Event Details…\"", "Add Event Details…"),
            listOf("menu_event", screen, "? \"Add Event Details…\" : \"Event Details…\"", "Event Details…"),
            // What follows TalkBack's own "Double-tap to" (M14a).
            listOf("event_card_hint", sheet, ".accessibilityHint(\"Shows the event details\")", "show the event details"),
            listOf("event_title", sheet, ".navigationTitle(\"Event\")", "Event"),
            listOf("event_when", sheet, "Section(\"When\")", "When"),
            listOf("event_date_and_time", sheet, "Toggle(\"Date & Time\", isOn: \$hasDate)", "Date & Time"),
            listOf("event_starts", sheet, "DatePicker(\"Starts\", selection: \$date)", "Starts"),
            listOf("event_where", sheet, "Section(\"Where\")", "Where"),
            listOf("event_place", sheet, "TextField(\"Place or address\", text: \$place)", "Place or address"),
            listOf("event_open_in_maps", sheet, "Label(\"Open in Maps\", systemImage: \"map\")", "Open in Maps"),
            listOf("event_whos_coming", sheet, "Text(\"Who's Coming\")", "Who's Coming"),
            listOf("event_your_reply", sheet, "Picker(\"Your Reply\"", "Your Reply"),
            listOf("event_no_reply_choice", sheet, "Text(\"No Reply\").tag(RSVPStatus?.none)", "No Reply"),
            listOf("event_no_reply", sheet, "Text(\"No Reply\").foregroundStyle(Theme.current.textSecondary)", "No Reply"),
            listOf("event_going", sheet, "case .going: return \"Going\"", "Going"),
            listOf("event_maybe", sheet, "case .maybe: return \"Maybe\"", "Maybe"),
            listOf("event_not_going", sheet, "case .notGoing: return \"Can't Go\"", "Can't Go"),
            listOf(
                "event_reply_failed",
                sheet,
                "Text(\"Couldn't save your reply. Check your connection.\")",
                "Couldn't save your reply. Check your connection.",
            ),
            listOf("event_remove", sheet, "Button(\"Remove Event Details\", role: .destructive)", "Remove Event Details"),
            // M4 (3029dfd2): the end, and the structured place.
            listOf("event_end_date", sheet, "Toggle(\"End Date\", isOn: \$hasEnd)", "End Date"),
            listOf("event_ends", sheet, "DatePicker(\"Ends\", selection: \$endDate, in: EventRangeInput.endRange(start: date))", "Ends"),
            listOf("event_find_on_map", sheet, "Label(\"Find on Map\", systemImage: \"magnifyingglass\")", "Find on Map"),
            listOf("event_remove_place", sheet, "Button(\"Remove Place\", role: .destructive)", "Remove Place"),
            listOf("event_place_hint", sheet, ".accessibilityHint(\"Changes the place\")", "change the place"),
            listOf("place_search_title", search, ".navigationTitle(\"Find a Place\")", "Find a Place"),
            listOf(
                "place_search_prompt",
                search,
                ".pageSearch(text: \$search.query, prompt: \"Search for a place\"",
                "Search for a place",
            ),
            listOf(
                "place_search_unavailable",
                search,
                "Text(\"Place search isn't available right now.\")",
                "Place search isn't available right now.",
            ),
            listOf("place_search_empty", search, "Text(\"No places found\")", "No places found"),
            listOf(
                "place_search_failed",
                search,
                "Text(\"Couldn't find that place. Try another.\")",
                "Couldn't find that place. Try another.",
            ),
            // iOS appends ", updated 14:05" to this label when the forecast is no longer fresh (M9b T7a); Android joins it the same way.
            listOf("weather_strip_label", weather, ".accessibilityLabel(\"Weather for \\(placeName)\"", "Weather for %1\$s"),
            listOf("weather_typical", weather, "Text(\"Typical\")", "Typical"),
            listOf("weather_day_hint", weather, ".accessibilityHint(\"Shows the day's weather\")", "show the day's weather"),
            listOf("weather_other_sources", weather, "Text(\"Other data sources\")", "Other data sources"),
            listOf(
                "weather_attribution_label",
                weather,
                ".accessibilityLabel(\"\\(attribution.serviceName). Other data sources\")",
                "%1\$s. Other data sources",
            ),
            listOf("weather_rain_percent", weather, "Text(\"\\(day.precipChance)%\")", "%1\$d%%"),
            listOf("weather_rain_chance", weather, "Text(\"\\(day.precipChance)% chance of rain\")", "%1\$s chance of rain"),
            listOf("weather_hourly", weather, "Section(\"Hourly\")", "Hourly"),
            listOf(
                "weather_hourly_unavailable",
                weather,
                "Text(\"Hourly forecast isn't available for this day yet.\")",
                "Hourly forecast isn't available for this day yet.",
            ),
            // One sample reads "last year"; the rest inflect (WeatherSheetText.typicalDetail).
            listOf(
                "weather_typical_detail_one_year",
                weather,
                "return \"Typical for this time of year, from the same dates last year.\"",
                "Typical for this time of year, from the same dates last year.",
            ),
        )

    @Test
    fun `the event's words are iOS's`() {
        for ((name, file, swiftText, text) in table) {
            assertTrue("$name: not in $file: $swiftText", swiftText in swift(file))
            assertEquals(name, text, strings[name])
        }
    }

    @Test
    fun `the typical day's detail inflects its years as iOS does`() {
        val source = swift(weather)
        assertTrue("if samples == 1 {" in source)
        assertTrue("from the same dates in the last ^[\\(samples) year](inflect: true)." in source)
        val file = File("src/main/res/values/strings.xml").readText()
        assertTrue("<plurals name=\"weather_typical_detail\">" in file)
        assertTrue("in the last %1\$d year.</item>" in file && "in the last %1\$d years.</item>" in file)
    }

    @Test
    fun `the card's place and the sheet's place keep iOS's bounds and trims`() {
        val source = swift(sheet)
        // Done trims spaces and line breaks and cuts to the display-name bound; Open in Maps shows past spaces alone.
        assertTrue("ServerBounds.text(trimmed, limit: ServerBounds.displayNameLength)" in source)
        assertTrue("guard !text.trimmingCharacters(in: .whitespaces).isEmpty else { return nil }" in source)
        assertTrue("let trimmed = place.trimmingCharacters(in: .whitespacesAndNewlines)" in source)
    }

    /** `EventForm.changes` is iOS's `save()` (ViewsListEventSheet.swift:469-483), line for line. */
    @Test
    fun `Done saves what the iOS save() saves`() {
        val source = swift(sheet).substringAfter("private func save()").substringBefore("private func reply")
        for (line in listOf(
            "guard canEdit, ListViewSafety.isAvailable(list, in: modelContext) else { return }",
            "let newDate = hasDate ? date : nil",
            "let newEnd = newDate.flatMap { start in hasEnd ? max(endDate, start) : nil }",
            "let newPlace = ServerBounds.place(pickedPlace)",
            "let newText = newPlace?.name ?? (trimmed.isEmpty ? nil : ServerBounds.text(trimmed, limit: ServerBounds.displayNameLength))",
            "guard newDate != list.eventDate || newEnd != list.eventEndDate || newText != list.eventPlace",
            "|| newPlace != list.place else { return }",
            "list.eventDate = newDate",
            "list.eventEndDate = newEnd",
            "list.eventPlace = newText",
            "list.place = newPlace",
            "list.markAsUpdated()",
        )) {
            assertTrue(line, line in source)
        }
        // The sheet opens on the effective end and place, a week (a trip) or three hours for a new end, and keeps the
        // pick when it comes back from Find a Place.
        val opened = swift(sheet).substringAfter(".onAppear {").substringBefore(".task { await loadReplies() }")
        for (line in listOf(
            "guard !loadedFields else { return }",
            "hasEnd = list.effectiveEventEnd != nil",
            "endDate = list.effectiveEventEnd ?? EventRange.defaultEnd(start: date, tripLike: EventRange.isTripLike(list))",
            "pickedPlace = list.effectivePlace",
        )) {
            assertTrue(line, line in opened)
        }
        val body = swift(sheet).substringAfter("Section(\"When\")").substringBefore("whereSection")
        assertTrue("endDate = EventRangeInput.clampedEnd(endDate, start: start)" in body)
        assertTrue("if on && endDate <= date {" in body)
        assertTrue("endDate = EventRange.defaultEnd(start: date, tripLike: EventRange.isTripLike(list))" in body)
        assertTrue("if canEdit && (list.eventDate != nil || list.eventPlace != nil || list.place != nil) {" in swift(sheet))
        assertTrue("start...start.addingTimeInterval(TimeInterval(ServerBounds.maxEventSpanSeconds))" in swift(sheet))
    }

    private fun kotlinSources(): String =
        File("src/main/kotlin")
            .walkTopDown()
            .filter { it.extension == "kt" }
            .joinToString("\n") { it.readText() }

    /** Every M4 accessibility identifier iOS sets is a testTag here (and the weather chips' and hours' are built the same way). */
    @Test
    fun `the M4 identifiers are iOS's`() {
        val ios = swift(sheet) + swift(search) + swift(weather) + swift(pageSearch)
        val android = kotlinSources()
        val tags =
            listOf(
                "event-end-toggle",
                "event-ends",
                "event-place",
                "event-place-remove",
                "event-place-field",
                "event-place-search",
                "page-search",
                "place-search-error",
                "place-search-empty",
                "place-search-progress",
                "weather-strip",
                "weather-attribution",
                "weather-day-sheet",
                "weather-hours-unavailable",
            )
        for (tag in tags) {
            assertTrue("iOS: $tag", "accessibilityIdentifier(\"$tag\")" in ios)
            assertTrue("Android: $tag", "\"$tag\"" in android)
        }
        assertTrue("accessibilityIdentifier(\"place-result-\\(suggestion.id)\")" in ios)
        assertTrue("\"place-result-\${suggestion.id}\"" in android)
        assertTrue("accessibilityIdentifier(\"weather-day-\\(day.date)\")" in ios)
        assertTrue("\"weather-day-\${day.date}\"" in android)
        assertTrue("accessibilityIdentifier(\"weather-hour-\\(WeatherText.hourID(hour.time, in: zone))\")" in ios)
        assertTrue("\"weather-hour-\${WeatherText.hourId(hour.time, zone)}\"" in android)
    }

    /** The strip's metrics (ViewsWeatherStrip.swift:95-150, :154-186, :210-316), as Android draws them. */
    @Test
    fun `the strip keeps iOS's metrics`() {
        val ios = swift(weather)
        for (line in listOf(
            "@ScaledMetric(relativeTo: .caption) private var dayFont: CGFloat = 12",
            "@ScaledMetric(relativeTo: .title3) private var symbolFont: CGFloat = 22",
            "@ScaledMetric(relativeTo: .footnote) private var tempFont: CGFloat = 13",
            "@ScaledMetric(relativeTo: .caption2) private var rainFont: CGFloat = 11",
            "@ScaledMetric(relativeTo: .caption2) private var dropFont: CGFloat = 9",
            "@ScaledMetric(relativeTo: .caption) private var badgeFont: CGFloat = 12",
            "@ScaledMetric(relativeTo: .body) private var minWidth: CGFloat = 64",
            "@ScaledMetric(relativeTo: .caption2) private var markHeight: CGFloat = 14",
            "@ScaledMetric(relativeTo: .largeTitle) private var symbolFont: CGFloat = 44",
            "VStack(spacing: 4) {",
            "HStack(alignment: .top, spacing: 8) {",
            ".frame(height: symbolFont * 1.3)",
            ".padding(.horizontal, 6)",
            ".padding(.vertical, 2)",
            ".padding(8)",
            "RoundedRectangle(cornerRadius: 12, style: .continuous)",
            "accentColor.opacity(0.10)",
            ".easeOut(duration: 0.25)",
            "VStack(alignment: .leading, spacing: 6) {",
            ".padding(.top, 8)",
            "return Image(decorative: cgImage, scale: 3)",
            "static let timeZoneData = \"Time-zone data © OpenStreetMap contributors (ODbL)\"",
        )) {
            assertTrue(line, line in ios)
        }
        val chip = File("src/main/kotlin/com/mwbm/clearlist/feature/listdetail/WeatherStrip.kt").readText()
        for (text in listOf(
            "64.sp",
            "(22 * 1.3f).sp",
            "12f, FontWeight.SemiBold",
            "13f, FontWeight.SemiBold",
            "Symbol(WeatherConditions.RAIN_SYMBOL, 9f",
            "AppFont.app(11f)",
            "AppFont.app(12f, FontWeight.Medium)",
            "RoundedCornerShape(12.dp)",
            "alpha = 0.10f",
            "STRIP_FADE_MILLIS = 250",
            "14.sp",
            "Symbol(symbol, 44f",
        )) {
            assertTrue(text, text in chip)
        }
    }
}

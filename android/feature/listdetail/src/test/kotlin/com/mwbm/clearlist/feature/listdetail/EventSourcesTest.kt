package com.mwbm.clearlist.feature.listdetail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The event's words against the Swift they come from (ViewsListEventSheet.swift, ViewsListDetailView.swift), so a
 * change on iOS fails here until Android follows. Strings are read from res/values/strings.xml and found, as Swift
 * writes them, in the source.
 */
class EventSourcesTest {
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

    private fun swift(file: String): String {
        val start = File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
        var dir: File? = start
        while (dir != null) {
            val candidate = File(dir, "ios/Clearlist/$file")
            if (candidate.exists()) return candidate.readText()
            dir = dir.parentFile
        }
        error("ios/Clearlist/$file not found above $start")
    }

    private val sheet = "ViewsListEventSheet.swift"
    private val screen = "ViewsListDetailView.swift"

    /** Each string: its name, the Swift file, the Swift text there, and the Android text. */
    private val table =
        listOf(
            listOf("menu_add_event", screen, "? \"Add Event Details\" : \"Event Details\"", "Add Event Details"),
            listOf("menu_event", screen, "? \"Add Event Details\" : \"Event Details\"", "Event Details"),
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
            listOf("event_your_reply", sheet, "Picker(\"Your reply\"", "Your reply"),
            listOf("event_no_reply_choice", sheet, "Text(\"No Reply\").tag(RSVPStatus?.none)", "No Reply"),
            listOf("event_no_reply", sheet, "Text(\"No reply\").foregroundStyle(.tertiary)", "No reply"),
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
        )

    @Test
    fun `the event's words are iOS's`() {
        for ((name, file, swiftText, text) in table) {
            assertTrue("$name: not in $file: $swiftText", swiftText in swift(file))
            assertEquals(name, text, strings[name])
        }
    }

    @Test
    fun `the card's place and the sheet's place keep iOS's bounds and trims`() {
        val source = swift(sheet)
        // Done trims spaces and line breaks and cuts to the display-name bound; Open in Maps shows past spaces alone.
        assertTrue("ServerBounds.text(trimmed, limit: ServerBounds.displayNameLength)" in source)
        assertTrue("!place.trimmingCharacters(in: .whitespaces).isEmpty" in source)
        assertTrue("let trimmed = place.trimmingCharacters(in: .whitespacesAndNewlines)" in source)
    }
}

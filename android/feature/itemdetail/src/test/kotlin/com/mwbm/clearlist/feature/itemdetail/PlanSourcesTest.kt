package com.mwbm.clearlist.feature.itemdetail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** The Plan section's words, identifiers and rules against the Swift they come from (ViewsPlanDetailsSection.swift, ViewsItemDetailSheet.swift). */
class PlanSourcesTest {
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
        var dir: File? = File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
        while (dir != null) {
            File(dir, "ios/Clearlist/$file").takeIf { it.exists() }?.let { return it.readText() }
            dir = dir.parentFile
        }
        error("ios/Clearlist/$file not found")
    }

    private val plan = "ViewsPlanDetailsSection.swift"

    @Test
    fun `the plan strings are iOS's words`() {
        val table =
            listOf(
                listOf("plan_section", "Text(\"Plan\")", "Plan"),
                listOf("plan_day", "Text(\"Day\")", "Day"),
                listOf("stop_ideas", "Text(\"Ideas\").tag(String?.none)", "Ideas"),
                listOf("plan_time", "Toggle(\"Time\", isOn:", "Time"),
                listOf("plan_starts", "DatePicker(\"Starts\", selection:", "Starts"),
                listOf("plan_length", "Text(\"Length\")", "Length"),
                listOf("plan_length_none", "case none = \"No End\", end = \"Ends At\", duration = \"Duration\"", "No End"),
                listOf("plan_length_end", "case none = \"No End\", end = \"Ends At\", duration = \"Duration\"", "Ends At"),
                listOf("plan_length_duration", "case none = \"No End\", end = \"Ends At\", duration = \"Duration\"", "Duration"),
                listOf("plan_ends", "DatePicker(\"Ends\", selection:", "Ends"),
                listOf("plan_booking_ref", "Text(\"Booking reference\")", "Booking reference"),
                listOf("plan_booking_placeholder", "TextField(\"Optional\", text:", "Optional"),
                listOf("plan_cost", "Text(\"Cost\")", "Cost"),
                listOf("plan_cost_placeholder", "TextField(\"0.00\", text: \$costText)", "0.00"),
                listOf("plan_currency", "Text(\"Currency\")", "Currency"),
                listOf("plan_remove_place", "Button(\"Remove Place\", role: .destructive)", "Remove Place"),
                listOf("plan_find_on_map", "?? \"Find on Map\"", "Find on Map"),
                listOf("plan_find_query_on_map", "\"Find “\\(\$0)” on Map\"", "Find “%1\$s” on Map"),
                listOf("event_place_hint", ".accessibilityHint(\"Changes the place\")", "change the place"),
            )
        val source = swift(plan)
        for ((name, snippet, text) in table) {
            assertTrue("$name: `$snippet` isn't in $plan", snippet in source)
            assertEquals(name, text, strings[name])
        }
    }

    @Test
    fun `the plan identifiers, ranges and the section swap are iOS's`() {
        val source = swift(plan)
        for (
        tag in
        listOf(
            "plan-day",
            "plan-time-toggle",
            "plan-starts",
            "plan-length",
            "plan-ends",
            "plan-duration",
            "plan-place",
            "plan-place-search",
            "plan-place-remove",
            "plan-booking-ref",
            "plan-cost",
            "plan-currency",
        )
        ) {
            assertTrue("$tag isn't an identifier in $plan", ".accessibilityIdentifier(\"$tag\")" in source)
            assertTrue(
                "$tag isn't tagged on Android",
                "\"$tag\"" in File("src/main/kotlin/com/mwbm/clearlist/feature/itemdetail/PlanDetailsSection.kt").readText(),
            )
        }
        // 09:00 when Time is switched on, durations in 15-minute steps to a day, a note's pin, and the section replacing Details.
        assertTrue("minute: 540" in source && "in: 15...1440, step: 15" in source && "hasPrefix(\"📍 \")" in source)
        val detail = swift("ViewsItemDetailSheet.swift")
        assertTrue("if item.isPlan {" in detail && "PlanDetailsSection(item: item)" in detail)
        val editing = File("src/main/kotlin/com/mwbm/clearlist/feature/itemdetail/PlanEditing.kt").readText()
        assertTrue("540" in editing && "1440" in editing && "📍 " in editing)
    }
}

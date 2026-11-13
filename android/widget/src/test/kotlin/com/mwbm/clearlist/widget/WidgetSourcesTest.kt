package com.mwbm.clearlist.widget

import com.mwbm.clearlist.core.featureslogic.WidgetItemSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The widget's words and sample against the Swift they come from (ios/ClearlistWidget/, ios/Clearlist/UtilitiesAppGroup.swift),
 * so a change on iOS fails here until Android follows. "It's time!" is ClearList PR #3's and isn't on `main` yet.
 */
class WidgetSourcesTest {
    private val strings: Map<String, String> by lazy {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/values/strings.xml"))
        val nodes = document.getElementsByTagName("string")
        (0 until nodes.length).associate { index ->
            val node = nodes.item(index) as Element
            node.getAttribute("name") to node.textContent.replace("\\'", "'").replace("\\n", "\n")
        }
    }

    private fun swift(file: String): String {
        var dir: File? = File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
        while (dir != null) {
            val candidate = File(dir, "ios/$file")
            if (candidate.exists()) return candidate.readText()
            dir = dir.parentFile
        }
        error("ios/$file not found")
    }

    /** [text] as a Swift string literal writes it. */
    private fun literal(text: String) = "\"" + text.replace("\n", "\\n") + "\""

    @Test
    fun `the widget's words are iOS's`() {
        val widget = swift("ClearlistWidget/ClearlistWidget.swift")
        val views = swift("ClearlistWidget/ClearlistWidgetViews.swift")
        val intent = swift("ClearlistWidget/SelectListIntent.swift")
        mapOf(
            "widget_description" to widget,
            "widget_select_list" to intent,
            "widget_select_list_description" to intent,
            "widget_list" to intent,
            "widget_empty" to views,
            "widget_budget" to views,
        ).forEach { (name, source) ->
            val text = checkNotNull(strings[name]) { name }
            assertTrue("$name: ${literal(text)}", source.contains(literal(text)))
        }
    }

    @Test
    fun `the widget's sample is iOS's`() {
        val source = swift("Clearlist/UtilitiesAppGroup.swift")
        val item =
            Regex(
                """WidgetItemSnapshot\(id: "(\w+)",\s*name: "([^"]+)",\s*emoji: "([^"]+)",\s*quantity: ([\d.]+),\s*unit: "(\w+)",\s*""" +
                    """isChecked: (true|false),\s*category: "(\w+)"\)""",
            )
        val items =
            item.findAll(source).map {
                val (id, name, emoji, quantity, unit, checked, category) = it.destructured
                WidgetItemSnapshot(id, name, emoji, quantity.toDouble(), unit, checked.toBoolean(), category)
            }
        assertEquals(WidgetListSnapshot.SAMPLE.items, items.toList())
        assertTrue(source.contains("""id: "preview", name: "Groceries", emoji: "🛒","""))
        assertTrue(source.contains("""accentColorHex: "#34C759", isPinned: true,"""))
    }

    @Test
    fun `the Now and Next widget's words are iOS's`() {
        val widget = swift("ClearlistWidget/TripNowNextWidget.swift")
        val phases = swift("Clearlist/UtilitiesAppGroup.swift")
        mapOf(
            "now_next_widget_name" to widget,
            "now_next_widget_description" to widget,
            "now_next_empty" to widget,
            "now_next_empty_caption" to widget,
        ).forEach { (name, source) ->
            val text = checkNotNull(strings[name]) { name }
            assertTrue("$name: ${literal(text)}", source.contains(literal(text)))
        }
        // The two words before a countdown are followed by a space in the code, as in iOS's `"Leave in "`.
        listOf("now_next_leave_in", "now_next_starts_in").forEach { name ->
            val text = checkNotNull(strings[name]) { name } + " "
            assertTrue("$name: ${literal(text)}", phases.contains(": ${literal(text)}"))
        }
        // "Then · %1$s · %2$s" is `"Then · \(next.planName) · \(next.startText)"`.
        val then = checkNotNull(strings["now_next_then"]).replace("%1\$s", "\\(next.planName)").replace("%2\$s", "\\(next.startText)")
        assertTrue(then, widget.contains(literal(then)))
        assertTrue(widget.contains(".supportedFamilies([.systemSmall, .systemMedium, .accessoryRectangular])"))
        assertTrue(widget.contains("""kind = "TripNowNextWidget""""))
    }
}

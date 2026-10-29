package com.mwbm.clearlist.feature.shopping

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Shopping's words and timings against the Swift views they come from (ViewsShoppingModeView.swift,
 * ViewsCombineShoppingSheet.swift), so a change on iOS fails here until Android follows. Strings are read from
 * res/values/strings.xml and found, as Swift writes them, in the source.
 */
class ShoppingSourcesTest {
    private val document by lazy {
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(
            File("src/main/res/values/strings.xml"),
        )
    }

    private fun text(raw: String) = raw.removeSurrounding("\"").replace("\\'", "'")

    private val strings: Map<String, String> by lazy {
        val nodes = document.getElementsByTagName("string")
        (0 until nodes.length).associate { index ->
            val node = nodes.item(index) as Element
            node.getAttribute("name") to text(node.textContent)
        }
    }

    /** Each plural's forms, by quantity. */
    private val plurals: Map<String, Map<String, String>> by lazy {
        val nodes = document.getElementsByTagName("plurals")
        (0 until nodes.length).associate { index ->
            val node = nodes.item(index) as Element
            val items = node.getElementsByTagName("item")
            node.getAttribute("name") to
                (0 until items.length).associate { i ->
                    val item = items.item(i) as Element
                    item.getAttribute("quantity") to text(item.textContent)
                }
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

    private val shopping = "ViewsShoppingModeView.swift"
    private val sheet = "ViewsCombineShoppingSheet.swift"

    /** Each string: its name, the Swift file, the Swift text there, and the Android text (interpolation as `%1$d`). */
    private val table =
        listOf(
            listOf("start_shopping_title", sheet, ".navigationTitle(\"Start Shopping\")", "Start Shopping"),
            listOf("start_shopping_cancel", sheet, "Button(\"Cancel\") { dismiss() }", "Cancel"),
            listOf("start_shopping_current_list", sheet, "Text(\"Current List\")", "Current List"),
            listOf("start_shopping_selected", sheet, "? \"Selected\" : \"Not selected\"", "Selected"),
            listOf("start_shopping_not_selected", sheet, "? \"Selected\" : \"Not selected\"", "Not selected"),
            listOf("shopping_mode_count", shopping, "Text(\"\\(checkedCount) of \\(totalCount) items\")", "%1\$d of %2\$d items"),
            listOf("shopping_mode_tell_everyone", shopping, "\"Tell everyone you're shopping\"", "Tell everyone you're shopping"),
            listOf("shopping_mode_everyone_knows", shopping, "\"Everyone knows you're shopping\"", "Everyone knows you're shopping"),
            listOf("shopping_mode_close", shopping, ".accessibilityLabel(\"Close Shopping Mode\")", "Close Shopping Mode"),
            listOf("shopping_mode_progress", shopping, ".accessibilityLabel(\"Shopping progress\")", "Shopping progress"),
            listOf(
                "shopping_mode_progress_value",
                shopping,
                ".accessibilityValue(\"\\(checkedCount) of \\(totalCount) items collected\")",
                "%1\$d of %2\$d items collected",
            ),
            listOf("shopping_mode_usual_path", shopping, "Text(\"Sorted by your usual path\")", "Sorted by your usual path"),
            listOf("shopping_mode_hide_collected", shopping, "\"Hide Collected\"", "Hide Collected"),
            listOf("shopping_mode_show_collected", shopping, "\"Show Collected (\\(collected.count))\"", "Show Collected (%1\$d)"),
            listOf("shopping_mode_basket", shopping, "Label(\"Basket\", systemImage: \"cart.fill\")", "Basket"),
            listOf("shopping_mode_of_budget", shopping, "Text(\"of \\(budget.asCurrencyWhole)\")", "of %1\$s"),
            listOf("shopping_mode_done", shopping, "Label(\"Done Shopping\", systemImage: \"checkmark.circle.fill\")", "Done Shopping"),
            listOf("shopping_summary_emoji", shopping, "Text(\"✅\")", "✅"),
            listOf("shopping_summary_count", shopping, "Text(\"\\(collectedCount) of \\(totalCount)\")", "%1\$d of %2\$d"),
            listOf("shopping_summary_items_collected", shopping, "Text(\"items collected\")", "items collected"),
            listOf(
                "shopping_summary_clears",
                shopping,
                "Text(\"Finishing clears collected items from this list. The trip is saved in Archive.\")",
                "Finishing clears collected items from this list. The trip is saved in Archive.",
            ),
            listOf(
                "shopping_summary_scan_receipt",
                shopping,
                "Label(\"Scan Receipt\", systemImage: \"doc.text.viewfinder\")",
                "Scan Receipt",
            ),
            listOf("shopping_summary_finish", shopping, "Text(\"Finish\")", "Finish"),
            listOf("shopping_summary_keep_shopping", shopping, "Button(\"Keep Shopping\", action: onKeepShopping)", "Keep Shopping"),
        )

    @Test
    fun `shopping strings are the iOS strings`() {
        for ((name, file, swiftText, android) in table) {
            assertTrue("$name: $swiftText not in $file", swift(file).contains(swiftText))
            assertEquals(name, android, strings[name])
        }
        // Every string in the file is checked.
        assertEquals(strings.keys, table.map { it[0] }.toSet())
    }

    @Test
    fun `the counted strings say item for one and items otherwise, as iOS does`() {
        val counted = "\\(list.uncheckedCount) \\(list.uncheckedCount == 1 ? \"item\" : \"items\")"
        assertTrue(swift(sheet).contains("Text(\"$counted\")"))
        assertEquals(mapOf("one" to "%d item", "other" to "%d items"), plurals["start_shopping_list_items"])
        val solo = "Start Shopping (\\(primaryList.uncheckedCount) \\(primaryList.uncheckedCount == 1 ? \"item\" : \"items\"))"
        assertTrue(swift(sheet).contains("Text(\"$solo\")"))
        assertEquals(mapOf("one" to "Start Shopping (%d item)", "other" to "Start Shopping (%d items)"), plurals["start_shopping_solo"])
    }

    @Test
    fun `identifiers and timings match the iOS source`() {
        assertTrue(swift(shopping).contains(".accessibilityIdentifier(\"tell-everyone\")"))
        assertTrue(swift(sheet).contains(".accessibilityIdentifier(\"start-shopping-solo\")"))
        // A collected row stays on screen, washed green, for half a second.
        assertTrue(swift(shopping).contains("DispatchQueue.main.asyncAfter(deadline: .now() + 0.5)"))
        assertEquals(500L, ShoppingModeViewModel.FLASH_MILLIS)
        // Keep Screen On is read from iOS's own key, on by default.
        assertTrue(swift(shopping).contains("@AppStorage(\"clearlist.keepScreenOn\") private var keepScreenOn = true"))
    }
}

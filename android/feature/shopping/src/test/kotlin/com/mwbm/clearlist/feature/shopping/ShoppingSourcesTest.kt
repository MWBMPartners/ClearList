package com.mwbm.clearlist.feature.shopping

import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Shopping's words and timings against the Swift views they come from (ViewsShoppingModeView.swift,
 * ViewsCombineShoppingSheet.swift, ViewsCombinedShoppingModeView.swift, ModelsCombinedSession.swift), so a change on
 * iOS fails here until Android follows. Strings are read from
 * res/values/strings.xml and found, as Swift writes them, in the source.
 */
class ShoppingSourcesTest {
    private val document by lazy {
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(
            File("src/main/res/values/strings.xml"),
        )
    }

    private fun text(raw: String) = raw.removeSurrounding("\"").replace("\\'", "'")

    private val strings: Map<String, String> by lazy { AndroidStrings.read { text(it) } }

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

    private fun swift(file: String): String = IosSources.swift(file)

    private val shopping = "ViewsShoppingModeView.swift"
    private val sheet = "ViewsCombineShoppingSheet.swift"
    private val combined = "ViewsCombinedShoppingModeView.swift"
    private val session = "ModelsCombinedSession.swift"

    /** Each string: its name, the Swift file, the Swift text there, and the Android text (interpolation as `%1$d`). */
    private val table =
        listOf(
            listOf("start_shopping_title", sheet, ".navigationTitle(\"Start Shopping\")", "Start Shopping"),
            listOf("start_shopping_cancel", sheet, "BarButton(\"Cancel\", systemImage: \"xmark\") { dismiss() }", "Cancel"),
            listOf("start_shopping_current_list", sheet, "Text(\"Current List\")", "Current List"),
            listOf("start_shopping_selected", sheet, "? \"Selected\" : \"Not selected\"", "Selected"),
            listOf("start_shopping_not_selected", sheet, "? \"Selected\" : \"Not selected\"", "Not selected"),
            listOf(
                "start_shopping_always_included",
                sheet,
                ".accessibilityHint(locked ? \"Always included\" : \"\")",
                "Selected, always included",
            ),
            listOf("start_shopping_combine_with", sheet, "Text(\"Combine With\")", "Combine With"),
            listOf(
                "start_shopping_combine_footer",
                sheet,
                "Text(\"Items with the same name will be merged and quantities added together.\")",
                "Items with the same name will be merged and quantities added together.",
            ),
            listOf("start_shopping_summary", sheet, "Section(\"Summary\")", "Summary"),
            listOf("start_shopping_summary_lists", sheet, "Text(\"Lists\")", "Lists"),
            listOf("start_shopping_just", sheet, "Text(\"Just \\(primaryList.name)\")", "Just %1\$s"),
            listOf("combined_shopping_lists_combined", session, "\"\\(sourceLists.count) lists combined\"", "%1\$d lists combined"),
            // The combined summary says its count as solo's does, with the same ✅ and Finish.
            listOf("shopping_summary_emoji", combined, "Text(\"✅\")", "✅"),
            listOf(
                "shopping_summary_count",
                combined,
                "ShoppingSummaryCount(collectedCount: session.checkedCount, totalCount: session.totalCount)",
                "%1\$d of %2\$d",
            ),
            listOf("shopping_summary_finish", combined, "ShoppingSummaryFinishButton(accentColor: accentColor)", "Finish"),
            listOf(
                "combined_summary_clears",
                combined,
                "Text(\"Finishing clears collected items from permanent lists. This shop is saved in Archive.\")",
                "Finishing clears collected items from permanent lists. This shop is saved in Archive.",
            ),
            listOf("shopping_mode_tell_everyone", shopping, "\"Tell everyone you're shopping\"", "Tell everyone you're shopping"),
            listOf("shopping_mode_everyone_knows", shopping, "\"Everyone knows you're shopping\"", "Everyone knows you're shopping"),
            listOf("shopping_mode_close", shopping, ".accessibilityLabel(\"Close Shopping Mode\")", "Close Shopping Mode"),
            listOf("shopping_mode_progress", shopping, ".accessibilityLabel(\"Shopping progress\")", "Shopping progress"),
            listOf("shopping_mode_usual_path", shopping, "Text(\"Sorted by your usual path\")", "Sorted by your usual path"),
            listOf("shopping_mode_hide_collected", shopping, "\"Hide Collected\"", "Hide Collected"),
            listOf("shopping_mode_show_collected", shopping, "\"Show Collected (\\(collected.count))\"", "Show Collected (%1\$d)"),
            listOf("shopping_mode_expanded", shopping, ".accessibilityValue(showCollected ? \"Expanded\" : \"Collapsed\")", "Expanded"),
            listOf("shopping_mode_collapsed", shopping, ".accessibilityValue(showCollected ? \"Expanded\" : \"Collapsed\")", "Collapsed"),
            listOf("shopping_mode_basket", shopping, "Label(\"Basket\", systemImage: \"cart.fill\")", "Basket"),
            listOf("shopping_mode_of_budget", shopping, "Text(\"of \\(budget.asCurrencyWhole)\")", "of %1\$s"),
            listOf("shopping_mode_done", shopping, "Label(\"Done Shopping\", systemImage: \"checkmark.circle.fill\")", "Done Shopping"),
            listOf("shopping_summary_emoji", shopping, "Text(\"✅\")", "✅"),
            listOf("shopping_summary_count", shopping, "Text(\"\\(collectedCount) of \\(totalCount)\")", "%1\$d of %2\$d"),
            listOf("shopping_summary_item_collected", shopping, "Text(totalCount == 1 ? \"item collected\" :", "item collected"),
            listOf("shopping_summary_items_collected", shopping, ": \"items collected\")", "items collected"),
            listOf(
                "shopping_summary_clears",
                shopping,
                "Text(\"Finishing clears collected items from this list. This shop is saved in Archive.\")",
                "Finishing clears collected items from this list. This shop is saved in Archive.",
            ),
            listOf(
                "shopping_summary_scan_receipt",
                shopping,
                "Label(\"Scan Receipt…\", systemImage: \"doc.text.viewfinder\")",
                "Scan Receipt…",
            ),
            listOf("shopping_summary_finish", shopping, "Text(\"Finish\")", "Finish"),
            listOf("shopping_summary_keep_shopping", shopping, "Button(\"Keep Shopping\", action: onKeepShopping)", "Keep Shopping"),
            // "Save Store Location?" after Finish (M12i).
            listOf(
                "shopping_save_store_title",
                shopping,
                ".alert(\"Save Store Location?\", isPresented: \$showSaveStorePrompt)",
                "Save Store Location?",
            ),
            listOf(
                "shopping_save_store_message",
                shopping,
                "Text(\"Remember this location so we can remind you next time you're nearby.\")",
                "Remember this location so we can remind you next time you're nearby.",
            ),
            listOf("shopping_save_store_name", shopping, "TextField(\"Store name\", text: \$saveStoreName)", "Store name"),
            listOf("shopping_save_store_save", shopping, "Button(\"Save\") {", "Save"),
            listOf("shopping_save_store_not_now", shopping, "Button(\"Not Now\", role: .cancel) {", "Not Now"),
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
        val counted = "^[\\(list.uncheckedCount) item](inflect: true)"
        assertTrue(swift(sheet).contains("Text(\"$counted\")"))
        assertEquals(mapOf("one" to "%1\$d item", "other" to "%1\$d items"), plurals["start_shopping_list_items"])
        val solo = "Start Shopping (^[\\(primaryList.uncheckedCount) item](inflect: true))"
        assertTrue(swift(sheet).contains("Text(\"$solo\")"))
        assertEquals(
            mapOf("one" to "Start Shopping (%1\$d item)", "other" to "Start Shopping (%1\$d items)"),
            plurals["start_shopping_solo"],
        )
        val combinedStart = "Start Combined (^[\\(totalUnchecked) item](inflect: true))"
        assertTrue(swift(sheet).contains("Text(\"$combinedStart\")"))
        assertEquals(
            mapOf("one" to "Start Combined (%1\$d item)", "other" to "Start Combined (%1\$d items)"),
            plurals["start_shopping_combined"],
        )
    }

    /**
     * Shopping Mode's and the combined summary's counts agree with the total, as iOS's automatic grammar agreement
     * (`^[\(n) item](inflect: true)`) does: "1 of 1 item", "2 of 3 items", "From 2 lists".
     */
    @Test
    fun `shopping mode's counts say item for a total of one and items otherwise, as iOS does`() {
        val forms =
            listOf(
                listOf(
                    "shopping_mode_count",
                    shopping,
                    "Text(\"\\(checkedCount) of ^[\\(totalCount) item](inflect: true)\")",
                    "%1\$d of %2\$d item",
                    "%1\$d of %2\$d items",
                ),
                listOf(
                    "shopping_mode_progress_value",
                    shopping,
                    ".accessibilityValue(Text(\"\\(checkedCount) of ^[\\(totalCount) item](inflect: true) collected\"))",
                    "%1\$d of %2\$d item collected",
                    "%1\$d of %2\$d items collected",
                ),
                listOf(
                    "combined_summary_from",
                    combined,
                    "Text(\"From ^[\\(session.sourceLists.count) list](inflect: true)\")",
                    "From %1\$d list",
                    "From %1\$d lists",
                ),
            )
        for ((name, file, swiftText, one, other) in forms) {
            assertTrue("$name: $swiftText not in $file", swift(file).contains(swiftText))
            assertEquals(name, mapOf("one" to one, "other" to other), plurals[name])
        }
    }

    /**
     * Start Shopping's Cancel is iOS's `BarButton` (the Duo commits): across the top it is the word alone, as Android's
     * is; only a bar standing down the side (the iPhone Duo's outer display, which Android has no twin of) adds its icon.
     */
    @Test
    fun `iOS's bar button is the word across the top, as Android draws Cancel`() {
        val bars = swift("ViewsComponentsVerticalBars.swift").substringAfter("struct BarButton: View {")
        assertTrue(bars.contains("if verticalBarEdge == nil {\n            Button(title, action: action)\n        } else {"))
    }

    @Test
    fun `combined shopping's summary takes Finish and Keep Shopping from the solo summary's words`() {
        // Finish is the solo summary's own button, shared.
        assertTrue(swift(shopping).substringAfter("struct ShoppingSummaryFinishButton: View {").contains("Text(\"Finish\")"))
        assertTrue(swift(combined).contains("ShoppingSummaryFinishButton(accentColor: accentColor)"))
        assertTrue(swift(combined).contains("Button(\"Keep Shopping\")"))
        assertEquals("Finish", strings["shopping_summary_finish"])
        assertEquals("Keep Shopping", strings["shopping_summary_keep_shopping"])
    }

    /** F3 §2: Start Shopping skips its sheet when no other list can be combined, on iOS as here. */
    @Test
    fun `Start Shopping opens shopping mode at once with nothing to combine`() {
        assertTrue(swift(sheet).contains("static func hasCombinable(with primary: ClearList, in context: ModelContext) -> Bool"))
        assertTrue(swift("ViewsListDetailView.swift").contains("if CombineShoppingSheet.hasCombinable(with: list, in: modelContext) {"))
        val start = File("src/main/kotlin/com/mwbm/clearlist/feature/shopping/StartShopping.kt").readText()
        assertTrue(start.contains("if (state.combinable.isEmpty() && state.canStartSolo) shopping = SOLO else sheetShown = true"))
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
        // Combined shopping: the same half second and the same setting.
        assertTrue(swift(combined).contains("DispatchQueue.main.asyncAfter(deadline: .now() + 0.5)"))
        assertEquals(500L, CombinedShoppingViewModel.FLASH_MILLIS)
        assertTrue(swift(combined).contains("@AppStorage(\"clearlist.keepScreenOn\") private var keepScreenOn = true"))
        // Its rows' subtitle (the lists) is a caption, and it subscribes to shared lists without setting "shopping".
        assertTrue(swift(combined).contains("subtitleFont: .app(.caption)"))
        assertTrue(swift(combined).contains("SharedListSyncEngine.shared.subscribe(to: $0)"))
        assertFalse(swift(combined).contains("setShopping"))
    }
}

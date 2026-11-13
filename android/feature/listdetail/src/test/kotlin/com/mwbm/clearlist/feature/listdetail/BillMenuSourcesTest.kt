package com.mwbm.clearlist.feature.listdetail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The list screen's bill words and identifiers against the Swift they come from (ViewsListDetailView.swift, ViewsBillsListView.swift,
 * UtilitiesBillText.swift; holiday plan M7 docs/plans/designs/M7-bills.md §5.2, §5.8, §8.3), so a change on iOS fails here until
 * Android follows.
 */
class BillMenuSourcesTest {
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

    /** Each string: its name, the Swift file, the Swift text there, and the Android text. */
    private val table =
        listOf(
            listOf("menu_scan_bill", "ViewsListDetailView.swift", "Label(\"Scan Bill\"", "Scan Bill"),
            listOf("menu_bills", "ViewsListDetailView.swift", "Label(\"Bills (", "Bills (%1\$d)"),
            listOf("bill_pick_banner_at", "UtilitiesBillText.swift", "\"Pick what you had at", "Pick what you had at %1\$s"),
            listOf("bill_pick_banner", "UtilitiesBillText.swift", "\"Pick what you had\"", "Pick what you had"),
            // The banner is BillPickBanner, which the trip screens show too (seams review S1).
            listOf("bill_pick", "ViewsBillsListView.swift", "Button(\"Pick\", action: onPick)", "Pick"),
            listOf("bill_pick_dismiss", "ViewsBillsListView.swift", "accessibilityLabel(\"Dismiss\")", "Dismiss"),
        )

    @Test
    fun `every bill string is iOS's text, found in the Swift it comes from`() {
        val problems =
            table.mapNotNull { (name, file, snippet, value) ->
                when {
                    strings[name] != value -> "$name is ${strings[name]}, not $value"
                    snippet !in swift(file) -> "$file doesn't have $snippet"
                    else -> null
                }
            }
        assertEquals(problems.joinToString("\n"), emptyList<String>(), problems)
    }

    @Test
    fun `the more menu and the banner carry iOS's identifiers`() {
        val screen = swift("ViewsListDetailView.swift") + swift("ViewsBillsListView.swift")
        for (id in listOf("list-scan-bill", "list-bills", "bill-pick-banner")) {
            assertTrue(
                "$id in iOS",
                "accessibilityIdentifier(\"$id\")" in screen,
            )
        }
        val kotlin =
            File("src/main/kotlin/com/mwbm/clearlist/feature/listdetail")
                .walkTopDown()
                .filter {
                    it.extension == "kt"
                }.joinToString("\n") { it.readText() }
        for (id in listOf("list-scan-bill", "list-bills", "bill-pick-banner")) assertTrue("$id in Android", "\"$id\"" in kotlin)
    }

    @Test
    fun `the pick banner keeps the newest 300 dismissals and the notification opens for twenty seconds`() {
        val screen = swift("ViewsBillsListView.swift")
        assertTrue("static let limit = 300" in screen)
        assertTrue("for _ in 0..<40" in swift("ViewsListDetailView.swift"))
        assertTrue("milliseconds(500)" in swift("ViewsListDetailView.swift"))
        val model = File("src/main/kotlin/com/mwbm/clearlist/feature/listdetail/ListDetailViewModel.kt").readText()
        assertTrue("REQUESTED_BILL_POLLS = 40" in model && "REQUESTED_BILL_POLL_MILLIS = 500L" in model)
    }
}

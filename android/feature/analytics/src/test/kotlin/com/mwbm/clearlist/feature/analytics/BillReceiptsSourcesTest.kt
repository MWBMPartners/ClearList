package com.mwbm.clearlist.feature.analytics

import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Receipts' bill words and identifiers against ViewsReceiptsHistoryView.swift (holiday plan M7
 * docs/plans/designs/M7-bills.md §5.2, §5.8, §8.3), so a change on iOS fails here until Android follows.
 */
class BillReceiptsSourcesTest {
    private val strings: Map<String, String> by lazy { AndroidStrings.read() }

    private fun swift(file: String): String = IosSources.swift(file)

    /** Each string: its name, the Swift file, the Swift text there, and the Android text. */
    private val table =
        listOf(
            listOf("receipts_split_bill", "ViewsReceiptsHistoryView.swift", "BarIcon(\"Split a Bill\"", "Split a Bill"),
            listOf("receipts_bills", "ViewsReceiptsHistoryView.swift", "PageRow(title: \"Bills\")", "Bills"),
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
    fun `the toolbar button and the bills row carry iOS's identifiers`() {
        val screen = swift("ViewsReceiptsHistoryView.swift")
        for (id in listOf("receipts-split-bill", "receipts-bills")) assertTrue("$id in iOS", "accessibilityIdentifier(\"$id\")" in screen)
        val support = File("src/main/kotlin/com/mwbm/clearlist/feature/analytics/AnalyticsSupport.kt").readText()
        assertTrue("SPLIT_BILL = \"receipts-split-bill\"" in support && "BILLS = \"receipts-bills\"" in support)
    }
}

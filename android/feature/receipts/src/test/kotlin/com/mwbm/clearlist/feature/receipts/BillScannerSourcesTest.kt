package com.mwbm.clearlist.feature.receipts

import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The scanner's bill words and identifiers against ViewsReceiptScannerView.swift (holiday plan M7
 * docs/plans/designs/M7-bills.md §5.3, §5.8, §8.3), so a change on iOS fails here until Android follows.
 */
class BillScannerSourcesTest {
    private val strings: Map<String, String> by lazy { AndroidStrings.read() }

    private fun swift(file: String): String = IosSources.swift(file)

    /** Each string: its name, the Swift file, the Swift text there, and the Android text. */
    private val table =
        listOf(
            listOf("scanner_bill_title", "ViewsReceiptScannerView.swift", "\"Scan Bill\"", "Scan Bill"),
            listOf("scanner_add_bill", "ViewsReceiptScannerView.swift", "\"Add Bill\"", "Add Bill"),
            listOf(
                "scanner_add_bill_message",
                "ViewsReceiptScannerView.swift",
                "Photograph the bill",
                "Photograph the bill, or upload a photo or screenshot of it.",
            ),
            listOf("scanner_scan_paper_bill", "ViewsReceiptScannerView.swift", "\"Scan Paper Bill\"", "Scan Paper Bill"),
            listOf("scanner_enter_bill_manually", "ViewsReceiptScannerView.swift", "\"Enter Bill Manually\"", "Enter Bill Manually"),
            listOf("scanner_reading_bill", "ViewsReceiptScannerView.swift", "Reading your bill…", "Reading your bill…"),
            listOf(
                "scanner_finding_lines",
                "ViewsReceiptScannerView.swift",
                "Finding lines, service and tip",
                "Finding lines, service and tip",
            ),
            listOf("scanner_reading_bill_ocr", "ViewsReceiptScannerView.swift", "Reading bill…", "Reading bill…"),
            listOf(
                "scanner_extracting_lines",
                "ViewsReceiptScannerView.swift",
                "Extracting lines and prices",
                "Extracting lines and prices",
            ),
            listOf("scanner_no_lines", "ViewsReceiptScannerView.swift", "No Lines Found", "No Lines Found"),
            listOf(
                "scanner_no_lines_message",
                "ViewsReceiptScannerView.swift",
                "We couldn't read any lines",
                "We couldn't read any lines on this bill. Try a sharper photo, or enter it by hand.",
            ),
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
    fun `the manual entries carry iOS's identifiers`() {
        val screen = swift("ViewsReceiptScannerView.swift")
        assertTrue("accessibilityIdentifier(purpose == .bill ? \"scanner-bill-manual\" : \"scanner-items-manual\")" in screen)
        val kotlin = File("src/main/kotlin/com/mwbm/clearlist/feature/receipts/ReceiptScannerScreen.kt").readText()
        assertTrue("\"scanner-bill-manual\"" in kotlin && "\"scanner-items-manual\"" in kotlin)
    }
}

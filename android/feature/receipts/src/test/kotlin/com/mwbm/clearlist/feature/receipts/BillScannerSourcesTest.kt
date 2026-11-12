package com.mwbm.clearlist.feature.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The scanner's bill words and identifiers against ViewsReceiptScannerView.swift (holiday plan M7
 * docs/plans/designs/M7-bills.md §5.3, §5.8, §8.3), so a change on iOS fails here until Android follows.
 */
class BillScannerSourcesTest {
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
            listOf("scanner_bill_title", "ViewsReceiptScannerView.swift", "\"Scan Bill\"", "Scan Bill"),
            listOf("scanner_add_bill", "ViewsReceiptScannerView.swift", "\"Add Bill\"", "Add Bill"),
            listOf(
                "scanner_add_bill_message",
                "ViewsReceiptScannerView.swift",
                "Photograph the bill",
                "Photograph the bill, or upload a photo or screenshot of it.",
            ),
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

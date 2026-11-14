package com.mwbm.clearlist.feature.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The grocery split offer's words, identifiers and sequence against the Swift they come from (ViewsGrocerySplitSheet.swift,
 * ViewsReceiptReviewView.swift; holiday plan M9.9, docs/plans/designs/M9d-grocery-splits-optout-price.md §1.2, §1.7.1), so a change on iOS fails
 * here until Android follows. Android's testTags are iOS's accessibility identifiers.
 */
class GrocerySplitOfferSourcesTest {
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
            val candidate = File(dir, "ios/Clearlist/$file")
            if (candidate.exists()) return candidate.readText()
            dir = dir.parentFile
        }
        error("ios/Clearlist/$file not found")
    }

    private val presentation get() =
        swift(
            "ViewsGrocerySplitSheet.swift",
        ).substringAfter("private struct GrocerySplitPresentation").substringBefore("extension View")

    @Test
    fun `the alerts' words are iOS's`() {
        val table =
            listOf(
                "receipt_split_title" to ".alert(\"Split this shop?\"",
                "receipt_split_message" to
                    "Text(\"Items go to whoever they're assigned to, or whoever added them. You can check before saving.\")",
                "receipt_split" to "Button(\"Split Receipt\", action: split)",
                "receipt_split_not_now" to "Button(\"Not Now\", role: .cancel, action: declined)",
                "receipt_already_split" to ".alert(\"This receipt is already split.\"",
                "receipt_open_split" to "Button(\"Open Split\", action: openSplit)",
                "receipt_already_split_ok" to "Button(\"OK\", role: .cancel, action: declined)",
            )
        val android =
            mapOf(
                "receipt_split_title" to "Split this shop?",
                "receipt_split_message" to "Items go to whoever they're assigned to, or whoever added them. You can check before saving.",
                "receipt_split" to "Split Receipt",
                "receipt_split_not_now" to "Not Now",
                "receipt_already_split" to "This receipt is already split.",
                "receipt_open_split" to "Open Split",
                "receipt_already_split_ok" to "OK",
            )
        for ((name, snippet) in table) {
            assertTrue("$name: $snippet isn't in the presentation", presentation.contains(snippet))
            assertEquals(name, android[name], strings[name])
        }
    }

    @Test
    fun `the identifiers are iOS's accessibility identifiers`() {
        assertTrue(presentation.contains(".accessibilityIdentifier(\"receipt-split\")"))
        assertTrue(presentation.contains(".accessibilityIdentifier(\"receipt-split-skip\")"))
        assertTrue(presentation.contains(".accessibilityIdentifier(\"receipt-open-split\")"))
        assertEquals("receipt-split", SplitTags.SPLIT)
        assertEquals("receipt-split-skip", SplitTags.SKIP)
        assertEquals("receipt-open-split", SplitTags.OPEN)
    }

    @Test
    fun `Not Now and OK close the review and so does the sheet`() {
        val review = swift("ViewsReceiptReviewView.swift")
        assertTrue(review.contains("declined: { dismiss() }"))
        assertTrue(review.contains("sheetClosed: { dismiss() }"))
        assertTrue(presentation.contains("Button(\"Not Now\", role: .cancel, action: declined)"))
    }

    @Test
    fun `the sequence is save, check-off if anything matches, then the offer, then the sheet`() {
        val review = swift("ViewsReceiptReviewView.swift")
        // The check-off alert's two buttons, and a save with nothing to check off, all go on to the offer.
        assertTrue(review.contains("Button(\"Skip\", role: .cancel) { continueAfterCheckOff() }"))
        assertTrue(review.contains("checkOffGroceryItems()\n                continueAfterCheckOff()"))
        assertTrue(review.contains("continueAfterCheckOff(afterAlert: false)"))
        // The offer is decided on the list check-off targets, from the receipt as saved (its lines in the order they were saved).
        // (The iOS review passes the store explicitly, `bills: .shared`, instead of a nonisolated default argument.)
        val offer = Regex("""GrocerySplitFlow\.offer\(receipt: receipt, target: checkOffList(, bills: \.shared)?\)""")
        assertTrue(offer.containsMatchIn(review))
        assertTrue(review.contains("savedReceipt = GrocerySplitFlow.snapshot(of: receipt, items: savedItems)"))
        // None closes the review; an offer asks; an existing split says so.
        val route = review.substringAfter("private func continueAfterCheckOff").substringBefore("private func beginSplit")
        assertTrue(
            route.indexOf("case .none:") < route.indexOf("case .offer:") &&
                route.indexOf("case .offer:") < route.indexOf("case .alreadySplit"),
        )
        assertTrue(route.contains("if case .none = offer { dismiss(); return }"))
        // Split Receipt opens the sheet on the check-off list; Open Split opens the bill there.
        assertTrue(review.contains("GrocerySplitRequest(target: target, kind: .split(receipt))"))
        assertTrue(review.contains("kind: .open(GrocerySplitFlow.ref(of: bill, in: target))"))
    }

    @Test
    fun `the review is not asked to wait for the alert, since the state-driven dialogs follow one another`() {
        // iOS sleeps 450 ms between the check-off alert and the offer because SwiftUI can't open an alert over one that is closing.
        val route =
            swift(
                "ViewsReceiptReviewView.swift",
            ).substringAfter("private func continueAfterCheckOff").substringBefore("private func beginSplit")
        assertTrue(route.contains("Task.sleep(for: .milliseconds(450))"))
    }
}

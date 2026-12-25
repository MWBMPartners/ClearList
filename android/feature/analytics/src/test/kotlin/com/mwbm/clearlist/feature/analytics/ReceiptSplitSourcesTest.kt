package com.mwbm.clearlist.feature.analytics

import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Receipt details' Split This Receipt, `Split With` and "already split" against the Swift they come from (ViewsReceiptDetailView.swift,
 * ViewsGrocerySplitSheet.swift; holiday plan M9.9, docs/plans/designs/M9d-grocery-splits-optout-price.md §1.2, §1.7.1), so a change on iOS fails here
 * until Android follows. Android's testTags are iOS's accessibility identifiers.
 */
class ReceiptSplitSourcesTest {
    private val strings: Map<String, String> by lazy { AndroidStrings.read() }

    private fun swift(file: String): String = IosSources.swift(file)

    private val detail get() = swift("ViewsReceiptDetailView.swift")
    private val sheet get() = swift("ViewsGrocerySplitSheet.swift")

    @Test
    fun `the words are iOS's`() {
        assertTrue(detail.contains("PageAction(\"Split This Receipt…\", symbol: \"person.2\""))
        assertEquals("Split This Receipt…", strings["receipt_detail_split"])
        assertTrue(sheet.contains(".navigationTitle(\"Split With\")"))
        assertEquals("Split With", strings["receipt_split_with"])
        assertTrue(sheet.contains(".alert(\"Receipt Already Split\""))
        assertEquals("Receipt Already Split", strings["receipt_already_split"])
        assertTrue(sheet.contains("Text(\"This receipt has a split on this list. Open it to see who had what.\")"))
        assertEquals("This receipt has a split on this list. Open it to see who had what.", strings["receipt_already_split_message"])
        assertTrue(sheet.contains("Button(\"Open Split\", action: openSplit)"))
        assertEquals("Open Split", strings["receipt_open_split"])
        assertTrue(sheet.contains("Button(\"OK\", role: .cancel, action: declined)"))
        assertEquals("OK", strings["receipt_already_split_ok"])
    }

    @Test
    fun `the identifiers are iOS's accessibility identifiers`() {
        assertTrue(detail.contains(".accessibilityIdentifier(\"receipt-detail-split\")"))
        assertEquals("receipt-detail-split", AnalyticsTags.DETAIL_SPLIT)
        assertTrue(sheet.contains(".accessibilityIdentifier(\"receipt-split-list-\\(list.name)\")"))
        assertEquals("receipt-split-list-Flat", AnalyticsTags.splitList("Flat"))
        assertTrue(sheet.contains(".accessibilityIdentifier(\"receipt-open-split\")"))
        assertEquals("receipt-open-split", AnalyticsTags.OPEN_SPLIT)
    }

    @Test
    fun `the button sits between Buy Again and Delete, where a list can take the split`() {
        val actions = detail.substringAfter("PageAction(\"Buy Again…\"")
        assertTrue(actions.indexOf("if !splitLists.isEmpty {") in 0 until actions.indexOf("PageAction(\"Delete Receipt\""))
        // (The iOS review passes the store explicitly, `bills: .shared`, instead of a nonisolated default argument.)
        val eligible = Regex("""splitLists = GrocerySplitFlow\.eligibleLists\(storedLists, receipt: splitReceipt(, bills: \.shared)?\)""")
        assertTrue(eligible.containsMatchIn(detail))
        // The lists are state, never worked out while drawing (iOS 2005e66a: drawing them hung the Pro Max): asked when the screen
        // appears, when the server's extras answer changes, and again on tapping the button.
        assertTrue(detail.contains("@State private var splitLists: [ClearList] = []"))
        assertTrue(detail.substringAfter(".task {").substringBefore("}").contains("updateSplitLists()"))
        assertTrue(detail.contains(".onChange(of: SharedBills.shared.extrasAvailable) { updateSplitLists() }"))
        val start = detail.substringAfter("private func startSplit()").substringBefore("private func openExistingSplit")
        assertTrue(start.indexOf("updateSplitLists()") in 0 until start.indexOf("let lists = splitLists"))
        // Android keeps them in the view model's state the same way, asked again when the receipt or the extras answer (or the
        // account's lists, through `availability`) change.
        val model = File("src/main/kotlin/com/mwbm/clearlist/feature/analytics/ReceiptsViewModels.kt").readText()
        assertTrue(model.contains("combine(receipt, splits.availability) { current, _ -> current }"))
        assertTrue(model.contains("splitLists = split.first,"))
    }

    @Test
    fun `one list goes straight to the split and several ask Split With, after the list's bills are pulled`() {
        val start = detail.substringAfter("private func startSplit()").substringBefore("private func openExistingSplit")
        assertTrue(start.contains("if lists.count == 1") && start.contains("showSplitWith = true"))
        assertTrue(start.contains("await SharedBills.shared.refresh(listIDs: [list.id])"))
        // None does nothing, an offer opens the sheet at once (no "Split This Shop?"), an existing split says so.
        assertTrue(
            start.indexOf("case .none:") < start.indexOf("case .offer:") &&
                start.indexOf("case .offer:") < start.indexOf("case .alreadySplit"),
        )
        assertTrue(start.contains("splitRequest = GrocerySplitRequest(target: list, kind: .split(snapshot))"))
        assertTrue(detail.contains("kind: .open(GrocerySplitFlow.ref(of: bill, in: list))"))
    }

    @Test
    fun `Split With lists the lists as emoji and name`() {
        val withSheet = sheet.substringAfter("struct GrocerySplitWithSheet")
        assertTrue(withSheet.indexOf("Text(list.emoji)") < withSheet.indexOf("Text(list.name)"))
        assertTrue(withSheet.contains("BarButton(\"Cancel\", systemImage: \"xmark\")"))
    }

    @Test
    fun `the receipt is read as a split reads it, sorted by name`() {
        val flow = sheet.substringAfter("static func snapshot(of receipt: Receipt) -> GrocerySplit.Receipt")
        assertTrue(flow.contains("(\$0.name, \$0.id.uuidString.lowercased()) < (\$1.name, \$1.id.uuidString.lowercased())"))
    }
}

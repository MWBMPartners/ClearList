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
            // M8 §9.2: the list's More menu.
            listOf("menu_add_expense", "ViewsListDetailView.swift", "Label(\"Add Expense\", systemImage: \"plus.circle\")", "Add Expense"),
            listOf(
                "menu_balances",
                "ViewsListDetailView.swift",
                "Label(\"Balances\", systemImage: \"arrow.left.arrow.right\")",
                "Balances",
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

    /**
     * M8 §9.2 (ViewsListDetailView.swift:1204-1231, :1325-1337): Add Expense follows Scan Bill, Balances follows Bills (n); the
     * section is there for a payment alone (`hasSettlements`), and an expense needs the server's balances on a shared list.
     */
    @Test
    fun `the balances entries carry iOS's identifiers symbols order and conditions`() {
        val screen = swift("ViewsListDetailView.swift")
        for (id in listOf("list-add-expense", "list-balances")) assertTrue("$id in iOS", "accessibilityIdentifier(\"$id\")" in screen)
        val kotlin =
            File("src/main/kotlin/com/mwbm/clearlist/feature/listdetail")
                .walkTopDown()
                .filter { it.extension == "kt" }
                .joinToString("\n") { it.readText() }
        for (id in listOf("list-add-expense", "list-balances")) assertTrue("$id in Android", "\"$id\"" in kotlin)
        val scan = screen.indexOf("accessibilityIdentifier(\"list-scan-bill\")")
        val expense = screen.indexOf("accessibilityIdentifier(\"list-add-expense\")")
        val bills = screen.indexOf("accessibilityIdentifier(\"list-bills\")")
        val balances = screen.indexOf("accessibilityIdentifier(\"list-balances\")")
        assertTrue("iOS orders the section scan, expense, bills, balances", scan in 0 until expense && expense < bills && bills < balances)
        assertTrue("if (billScanShown || billCount > 0 || hasSettlements) && !list.isTemplate" in screen)
        assertTrue("if billCount > 0 || hasSettlements {" in screen)
        assertTrue("list.isSharedRemotely ? SharedBills.shared.balancesAvailable == true : true" in screen)
        assertTrue("guard billScanShown else { return false }" in screen)
        // The screen's sheets and the alert's route (BalanceSheets, §9.10).
        assertTrue("routeListIDs: list.isSharedRemotely ? [list.id] : []" in screen)
    }
}

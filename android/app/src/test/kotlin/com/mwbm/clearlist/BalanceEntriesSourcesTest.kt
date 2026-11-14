package com.mwbm.clearlist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The shell hands the list and trip screens M8's sheets and a tapped payment alert's route (holiday plan M8,
 * docs/plans/designs/M8-balances.md §9.2, §9.10; iOS `BalanceSheets` on the list and the trip node screens). The trip screen's
 * slots are nullable, so a shell that stopped passing them would quietly drop More ▸ Balances and Add Expense from every trip
 * (the M8 milestone review): pinned here.
 */
class BalanceEntriesSourcesTest {
    private val shell = File("src/main/kotlin/com/mwbm/clearlist/shell/ClearlistShell.kt").readText()

    @Test
    fun `the trip screens get balances over the whole trip, add expense and the alert route`() {
        assertTrue("balancesSheet = { root, shared, focus, onDismiss ->" in shell)
        assertTrue("TripBalancesSheet(root, shared, onDismiss, focus)" in shell)
        assertTrue("settlementRoute = { ids, onOpen -> SettlementAlertEffect(ids, true, onOpen) }" in shell)
    }

    @Test
    fun `a list's screen gets balances, add expense and the alert route`() {
        assertTrue("BalancesSheet(BalanceScope.list(id, shared), onDismiss, focus)" in shell)
        assertTrue("settlementRoute = { id, onOpen -> SettlementAlertEffect(listOf(id), true, onOpen) }" in shell)
        // Add Expense on both the list's screen and the trip's node screens.
        val expense =
            Regex("""expenseSheet = \{ id, shared, onDismiss ->\s+QuickExpenseSheet\(QuickExpenseRequest\(id, shared\), onDismiss\)""")
        assertEquals(2, expense.findAll(shell).count())
    }
}

package com.mwbm.clearlist.core.featureslogic

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

/** The words and rules fresh look 2 (trips, bills, settings) added, in step with iOS's `FreshLook2TripsSettingsTests`. */
class FreshLook2TripsSettingsTest {
    @Test
    fun `balances say bills when there is no receipt behind them`() {
        assertEquals("Calculated from the receipts; check before paying.", BalanceText.complianceText(emptyList()))
        assertEquals(
            "Calculated from the receipts; check before paying.",
            BalanceText.complianceText(listOf(BillSource.SCAN, BillSource.EXPENSE)),
        )
        assertEquals(
            "Calculated from the bills; check before paying.",
            BalanceText.complianceText(listOf(BillSource.EXPENSE, BillSource.RECURRING)),
        )
    }

    @Test
    fun `a field that blocks Save says why, naming the bound`() {
        assertEquals("Add a name.", ExpenseForm.NAME_HINT)
        assertEquals("Enter an amount above 0 and up to £10,000,000.00.", ExpenseForm.amountHint("GBP", Locale.UK))
    }
}

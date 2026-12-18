package com.mwbm.clearlist.core.featureslogic

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The words and rules fresh look 2 (trips, bills, settings) added, in step with iOS's `FreshLook2TripsSettingsTests`. */
class FreshLook2TripsSettingsTest {
    @Test
    fun `balances say bills when there is no receipt`() {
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
    fun `the field hints name the bound`() {
        assertEquals("Add a name.", ExpenseForm.NAME_HINT)
        assertEquals("Enter an amount above 0 and up to £10,000,000.00.", ExpenseForm.amountHint("GBP", Locale.UK))
    }

    @Test
    fun `trip and bill counts inflect`() {
        assertEquals("No plans yet", TripText.planCount(0))
        assertEquals("1 plan", TripText.planCount(1))
        assertEquals("12 plans", TripText.planCount(12))
        assertEquals("1 stop", TripText.stopCount(1))
        assertEquals("2 stops", TripText.stopCount(2))
        assertEquals("1 day", TripText.dayCount(1))
        assertEquals("4 days", TripText.dayCount(4))
        assertEquals("1 share", ExpenseForm.sharesText(1))
        assertEquals("3 shares", ExpenseForm.sharesText(3))
        assertEquals("1 vote", VoteText.value(VoteTally(count = 1, mine = false)))
        assertEquals("3 votes", VoteText.value(VoteTally(count = 3, mine = false)))
        assertEquals("3 votes, including yours", VoteText.value(VoteTally(count = 3, mine = true)))
        assertEquals("Add 1 Plan", BookingText.addLabel(plans = 1, proposals = 0))
        assertEquals("Add 3 Plans", BookingText.addLabel(plans = 3, proposals = 2))
        assertTrue(TripText.planCount(2).endsWith("plans"))
    }
}

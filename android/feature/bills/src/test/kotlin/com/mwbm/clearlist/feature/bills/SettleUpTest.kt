package com.mwbm.clearlist.feature.bills

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.PaymentHandles
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.InPlacePrompts
import com.mwbm.clearlist.core.designsystem.component.LocalPromptWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.BalanceContext
import com.mwbm.clearlist.core.featureslogic.BalanceRow
import com.mwbm.clearlist.core.featureslogic.BillSettlementStatus
import com.mwbm.clearlist.core.featureslogic.FxTable
import com.mwbm.clearlist.core.featureslogic.PartyKey
import com.mwbm.clearlist.core.featureslogic.SettlementPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

/**
 * The Settle Up sheet (holiday plan M8, docs/plans/designs/M8-balances.md §9.4, §9.9; iOS ViewsSettleUpSheet.swift, T8 review finding 7):
 * "Mark as Paid" or "Mark as Sent" with who will be asked, the amount's limit, Settle Everything in the home currency, and Pay
 * With only for the payee's links or to say they have none.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class SettleUpTest {
    @get:Rule
    val compose = createComposeRule()

    private val list = UUID.randomUUID()
    private val recorded = mutableListOf<SettlementPlan>()
    private val rates = FxTable.parse("""{"base":"EUR","date":"2026-11-12","rates":{"EUR":"1","GBP":"0.83595"}}""")
    private val sam = PaymentHandles(monzo = "sam-smith", paypal = "samsmith", revolut = "samsmith1")

    private fun owing(rows: List<BalanceRow>? = null): BalanceContext =
        checkNotNull(
            balancesState(
                bills = listOf(BalanceFixtures.taxiPaidBySam(list)),
                list = list,
                table = rates,
            ).context,
        ).let { context -> if (rows == null) context else context.copy(rows = rows) }

    private fun show(
        context: BalanceContext,
        row: BalanceRow,
        links: Map<String, PaymentHandles>? = null,
        linksAvailable: Boolean? = true,
        balances: Boolean? = true,
    ) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(
                    LocalSheetWindow provides inPlaceSheetWindow(62.dp),
                    LocalPromptWindow provides InPlacePrompts,
                ) {
                    Box(Modifier.fillMaxSize()) {
                        SettleUpContent(context, row, links, linksAvailable, balances, record = { recorded += it }, onDismiss = {})
                    }
                }
            }
        }
    }

    private val iOweSam get() = BalanceRow("GBP", PartyKey.member(Ids.ME), PartyKey.member(Ids.SAM), 1000)

    @Test
    fun `a payment to a member waits and says who will be asked`() {
        show(owing(), iOweSam)
        compose.onNodeWithTag("settle-mark-paid").assertIsEnabled()
        compose.onNodeWithText("Mark as Sent").assertExists()
        compose.onNodeWithTag("settle-confirm-note").assertExists()
        compose.onNodeWithText("Sam will be asked to confirm it.").assertExists()
        compose.onNodeWithTag("settle-title").assertExists()
        compose.onNodeWithText("You owe Sam").assertExists()
        compose.onNodeWithTag("settle-mark-paid").performClick()
        compose.waitForIdle()
        assertEquals(1, recorded.size)
        assertEquals(BillSettlementStatus.PENDING, recorded[0].status)
        assertEquals(1000L, recorded[0].rows.single().amountMinor)
    }

    @Test
    fun `money coming to me is marked paid at once`() {
        val sheet = owing()
        val owed = BalanceRow("GBP", PartyKey.member(Ids.SAM), PartyKey.member(Ids.ME), 1000)
        show(sheet.copy(rows = listOf(owed)), owed)
        compose.onNodeWithText("Mark as Paid").assertExists()
        compose.onNodeWithTag("settle-confirm-note").assertDoesNotExist()
        compose.onNodeWithText("Sam owes you").assertExists()
        // Receiving money offers no pay buttons: I'm not the one paying.
        compose.onNodeWithTag("settle-pay-monzo").assertDoesNotExist()
        compose.onNodeWithTag("settle-no-links").assertDoesNotExist()
    }

    @Test
    fun `an amount above what is owed is refused in words and mark as paid stays off`() {
        show(owing(), iOweSam)
        compose.onNodeWithTag("settle-amount").performTextClearance()
        compose.onNodeWithTag("settle-amount").performTextInput("11.00")
        compose.onNodeWithText("Enter an amount up to £10.00.").assertExists()
        compose.onNodeWithTag("settle-mark-paid").assertIsNotEnabled()
        compose.onNodeWithTag("settle-amount").performTextClearance()
        compose.onNodeWithTag("settle-amount").performTextInput("4.00")
        compose.onNodeWithTag("settle-mark-paid").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(
            400L,
            recorded
                .single()
                .rows
                .single()
                .amountMinor,
        )
    }

    @Test
    fun `settle everything in the home currency shows each part and the total`() {
        val gbp = BalanceRow("GBP", PartyKey.member(Ids.ME), PartyKey.member(Ids.SAM), 2340)
        val eur = BalanceRow("EUR", PartyKey.member(Ids.SAM), PartyKey.member(Ids.ME), 1000)
        show(owing(listOf(gbp, eur)), gbp)
        compose.onNodeWithTag("settle-convert").performClick()
        compose.onNodeWithTag("settle-part-GBP").assertExists()
        compose.onNodeWithTag("settle-part-EUR").assertExists()
        compose.onNodeWithTag("settle-total").assertExists()
        compose.onNodeWithText("Total £15.04").assertExists()
        compose.onNodeWithTag("settle-amount").assertDoesNotExist()
        compose.onNodeWithTag("settle-mark-paid").performClick()
        compose.waitForIdle()
        val plan = recorded.single()
        assertEquals(2, plan.rows.size)
        assertEquals(1504L, plan.paid?.minor)
        assertTrue(plan.groupId != null)
    }

    // Pay With (T8 review finding 7)

    @Test
    fun `pay with offers the payee's links and says where each opens`() {
        show(owing(), iOweSam, links = mapOf(Ids.SAM to sam))
        compose.onNodeWithText("Pay With").assertExists()
        for (provider in listOf("monzo", "paypal", "revolut")) compose.onNodeWithTag("settle-pay-$provider").assertExists()
        val label =
            compose
                .onNodeWithTag("settle-pay-monzo")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
        assertEquals(listOf("Pay with Monzo, opens monzo.me"), label)
        compose.onNodeWithTag("settle-copy-amount").assertExists()
        compose.onNodeWithTag("settle-pay-monzo").performClick()
        compose.onNodeWithText("Open monzo.me?").assertExists()
        compose.onNodeWithText("You're paying Sam £10.00 with Monzo. ClearList doesn't see or handle the payment.").assertExists()
    }

    @Test
    fun `monzo is offered only in pounds`() {
        val eur = BalanceRow("EUR", PartyKey.member(Ids.ME), PartyKey.member(Ids.SAM), 1000)
        show(owing(listOf(eur)), eur, links = mapOf(Ids.SAM to sam))
        compose.onNodeWithTag("settle-pay-monzo").assertDoesNotExist()
        compose.onNodeWithTag("settle-pay-paypal").assertExists()
    }

    @Test
    fun `revolut says the amount isn't carried`() {
        show(owing(), iOweSam, links = mapOf(Ids.SAM to PaymentHandles(revolut = "samsmith1")))
        compose.onNodeWithTag("settle-pay-revolut").performClick()
        compose
            .onNodeWithText(
                "You're paying Sam £10.00 with Revolut. Enter the amount there: Revolut links don't include it. ClearList doesn't see or handle the payment.",
            ).assertExists()
    }

    @Test
    fun `a payee without links is said to have none`() {
        show(owing(), iOweSam, links = mapOf(Ids.SAM to PaymentHandles()))
        compose.onNodeWithText("Pay With").assertExists()
        compose.onNodeWithTag("settle-no-links").assertExists()
        compose.onNodeWithText("Sam hasn't added a payment link.").assertExists()
    }

    @Test
    fun `no pay with header while links load or when the server has none`() {
        show(owing(), iOweSam, links = null)
        compose.onNodeWithText("Pay With").assertDoesNotExist()
        compose.onNodeWithTag("settle-no-links").assertDoesNotExist()
    }

    @Test
    fun `no pay with header when the server has no payment links`() {
        show(owing(), iOweSam, links = mapOf(Ids.SAM to PaymentHandles()), linksAvailable = false)
        compose.onNodeWithText("Pay With").assertDoesNotExist()
    }

    @Test
    fun `a server without payments says so and offers no button`() {
        show(owing(), iOweSam, links = mapOf(Ids.SAM to sam), balances = false)
        compose.onNodeWithTag("settle-unavailable").assertExists()
        compose.onNodeWithText("Payments on shared lists aren't available yet.").assertExists()
        compose.onNodeWithTag("settle-mark-paid").assertDoesNotExist()
        compose.onNodeWithText("Pay With").assertDoesNotExist()
    }

    @Test
    fun `the footer says calculated from the bills, for expenses, and that clearlist handles no payments`() {
        show(owing(), iOweSam)
        // The fixture is a quick expense, which has no receipt (a scan's footer says "receipts").
        compose.onNodeWithText("Calculated from the bills; check before paying.").assertExists()
        compose.onNodeWithTag("settle-disclaimer").assertExists()
    }
}

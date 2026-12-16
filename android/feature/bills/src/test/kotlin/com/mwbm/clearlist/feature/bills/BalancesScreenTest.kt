package com.mwbm.clearlist.feature.bills

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.PaymentToast
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.InPlacePrompts
import com.mwbm.clearlist.core.designsystem.component.LocalPromptWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.BalanceRow
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSettlementStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

/**
 * What the Balances page gives TalkBack and a UI test (holiday plan M8, docs/plans/designs/M8-balances.md §9.3, §9.9, §9.10; T8
 * review finding 3): a Settle Up row is one element with its words, a hint and a named action, and a row that can't act has
 * neither; a waiting row's element carries the named actions it shows; history rows offer Remove Payment only when allowed; the
 * alerts, the toast and the footer carry iOS's identifiers.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class BalancesScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val list = UUID.randomUUID()
    private val asked = mutableListOf<String>()

    private val actions =
        BalancesActions(
            onSettle = { asked += "settle ${it.from}>${it.to}" },
            onAddExpense = { asked += "expense" },
            onShowBills = { asked += "bills" },
            confirm = { asked += "confirm ${it.text}" },
            askDecline = { asked += "askDecline ${it.declineLabel}" },
            decline = { asked += "decline" },
            askCancel = { asked += "askCancel" },
            cancel = { asked += "cancel" },
            dismissDeclined = { asked += "dismissDeclined" },
            askRemove = { asked += "askRemove ${it.size}" },
            remove = { asked += "remove ${it.size}" },
            undo = { asked += "undo" },
            promptLater = { asked += "later" },
            dismissDecline = { asked += "dismissDecline" },
            dismissCancel = { asked += "dismissCancel" },
            dismissRemove = { asked += "dismissRemove" },
            dismissError = { asked += "dismissError" },
        )

    private fun show(state: BalancesState) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(
                    LocalSheetWindow provides inPlaceSheetWindow(62.dp),
                    LocalPromptWindow provides InPlacePrompts,
                ) { Box(Modifier.fillMaxSize()) { BillSheet(onDismiss = {}) { BalancesPage(state, actions) { asked += "done" } } } }
            }
        }
    }

    private fun config(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().config

    private fun actionLabels(tag: String): List<String> = config(tag).getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }

    /** "Taxi" £30.00 paid by Sam, three ways with Alex and me: I owe Sam £10.00, Alex owes Sam £10.00. */
    private fun owing(canRecord: (BalanceRow) -> Boolean = { true }) =
        balancesState(
            bills = listOf(BalanceFixtures.taxiPaidBySam(list)),
            list = list,
            canRecord = canRecord,
        )

    // Settle Up rows

    @Test
    fun `a settle up row is plain text beside one button that names the debt`() {
        show(owing())
        val node = config("balances-transfer-You-Sam-GBP")
        assertEquals(listOf("You owe Sam £10.00"), node.getOrNull(SemanticsProperties.ContentDescription))
        // One debt is plain text plus one button: the row has no action of its own, and the button says whose debt it settles.
        assertNull(node.getOrNull(SemanticsActions.CustomActions))
        assertNull(node.getOrNull(SemanticsActions.OnClick))
        compose.onNodeWithTag("balances-settle-You-Sam-GBP").assertExists()
        assertEquals(
            listOf("Settle Up, You owe Sam £10.00"),
            config("balances-settle-You-Sam-GBP").getOrNull(SemanticsProperties.ContentDescription),
        )
        compose.onNodeWithTag("balances-transfer-You-Sam-GBP").performClick()
        assertEquals(listOf("settle m:${Ids.ME}>m:${Ids.SAM}"), asked)
    }

    /** T8 review finding 3: an empty-named action would still be offered to VoiceOver and TalkBack. */
    @Test
    fun `a row that can't be recorded has no action and no hint at all`() {
        show(owing(canRecord = { false }))
        val node = config("balances-transfer-You-Sam-GBP")
        assertNull(node.getOrNull(SemanticsActions.CustomActions))
        assertNull(node.getOrNull(SemanticsActions.OnClick))
        assertEquals(listOf("You owe Sam £10.00"), node.getOrNull(SemanticsProperties.ContentDescription))
        compose.onNodeWithTag("balances-settle-You-Sam-GBP").assertDoesNotExist()
    }

    @Test
    fun `the summary rows are headers and the footer carries its notes`() {
        show(owing())
        assertTrue(config("balances-summary").contains(SemanticsProperties.Heading))
        assertEquals(listOf("You owe £10.00"), config("balances-summary").getOrNull(SemanticsProperties.ContentDescription))
        compose.onNodeWithTag("balances-compliance").assertExists()
        compose.onNodeWithTag("balances-offline").assertDoesNotExist()
    }

    // Waiting to Be Confirmed

    private fun waiting(
        vararg rows: BillSettlementSnapshot,
        declined: List<BillSettlementSnapshot> = emptyList(),
    ) = balancesState(live = rows.toList(), declined = declined, list = list)

    @Test
    fun `a payment I confirm shows two buttons and names both actions on its row`() {
        show(waiting(payment(Ids.ALEX, Ids.ME, 2340, list, at = 10)))
        assertEquals(
            listOf("Alex says they paid you £23.40, 6 Nov 2026"),
            config("balances-pending-0").getOrNull(SemanticsProperties.ContentDescription),
        )
        assertEquals(listOf("Confirm", "I haven't received it"), actionLabels("balances-pending-0"))
        compose.onNodeWithTag("balances-pending-confirm-0").performClick()
        compose.onNodeWithTag("balances-pending-decline-0").performClick()
        assertEquals(listOf("confirm Alex says they paid you £23.40", "askDecline I haven't received it"), asked)
    }

    @Test
    fun `a converted settle up says not yet`() {
        val group = UUID.randomUUID()
        show(
            waiting(
                payment(Ids.ME, Ids.ALEX, 2340, list, group = group, by = Ids.ALEX, paid = 2799L to "GBP"),
                payment(Ids.ALEX, Ids.ME, 1000, list, currency = "EUR", group = group, by = Ids.ALEX, paid = 2799L to "GBP"),
            ),
        )
        assertEquals(listOf("Confirm", "Not Yet"), actionLabels("balances-pending-0"))
        compose.onNodeWithTag("balances-pending-decline-0").performClick()
        assertEquals(listOf("askDecline Not Yet"), asked)
    }

    @Test
    fun `a payment I recorded can only be cancelled and says it is waiting`() {
        show(waiting(payment(Ids.ME, Ids.SAM, 2340, list)))
        assertEquals(listOf("Cancel Payment"), actionLabels("balances-pending-0"))
        val label = config("balances-pending-0").getOrNull(SemanticsProperties.ContentDescription).orEmpty().single()
        assertTrue("A waiting payment never reads as paid: $label", label.startsWith("£23.40 sent, waiting for Sam to confirm"))
        compose.onNodeWithTag("balances-pending-cancel-0").performClick()
        assertEquals(listOf("askCancel"), asked)
    }

    @Test
    fun `someone else's waiting payment has no action at all`() {
        show(waiting(payment(Ids.VERA, Ids.PAULA, 2340, list, by = Ids.VERA)))
        assertNull(config("balances-pending-0").getOrNull(SemanticsActions.CustomActions))
        compose.onNodeWithTag("balances-pending-confirm-0").assertDoesNotExist()
        compose.onNodeWithTag("balances-pending-cancel-0").assertDoesNotExist()
    }

    @Test
    fun `a declined payment can be dismissed`() {
        show(waiting(declined = listOf(payment(Ids.ME, Ids.SAM, 2340, list))))
        assertEquals(listOf("Dismiss"), actionLabels("balances-pending-0"))
        compose.onNodeWithTag("balances-declined-dismiss-0").performClick()
        assertEquals(listOf("dismissDeclined"), asked)
    }

    // History

    @Test
    fun `remove payment is offered only when it is allowed`() {
        val confirmed = payment(Ids.SAM, Ids.ME, 2340, list, status = BillSettlementStatus.CONFIRMED)
        show(balancesState(live = listOf(confirmed), list = list, canRemove = { true }))
        assertEquals(
            listOf("Sam paid you £23.40, 6 Nov 2026"),
            config("balances-payment-0").getOrNull(SemanticsProperties.ContentDescription),
        )
        assertTrue("Remove Payment" in actionLabels("balances-payment-0"))
    }

    @Test
    fun `a payment I can't remove has no remove action`() {
        val confirmed = payment(Ids.SAM, Ids.ME, 2340, list, status = BillSettlementStatus.CONFIRMED)
        show(balancesState(live = listOf(confirmed), list = list, canRemove = { false }))
        assertFalse("Remove Payment" in actionLabels("balances-payment-0"))
    }

    // Alerts, toast, empty

    @Test
    fun `the prompt names the payment and offers confirm decline and later`() {
        val row = waiting(payment(Ids.ALEX, Ids.ME, 2340, list)).pending[0].payment
        show(balancesState(list = list).copy(prompt = row, loaded = true))
        compose.onNodeWithTag("prompt-confirm").performClick()
        compose.onNodeWithTag("prompt-decline").performClick()
        compose.onNodeWithTag("prompt-later").performClick()
        assertEquals(listOf("confirm Alex says they paid you £23.40", "askDecline I haven't received it", "later"), asked)
    }

    @Test
    fun `the converted prompt's decline says not yet`() {
        val group = UUID.randomUUID()
        val row =
            waiting(
                payment(Ids.ME, Ids.ALEX, 2340, list, group = group, by = Ids.ALEX, paid = 2799L to "GBP"),
                payment(Ids.ALEX, Ids.ME, 1000, list, currency = "EUR", group = group, by = Ids.ALEX, paid = 2799L to "GBP"),
            ).pending[0].payment
        show(balancesState(list = list).copy(prompt = row))
        compose.onNodeWithTag("prompt-decline").assertExists()
        compose.onNodeWithTag("prompt-confirm").assertExists()
        assertEquals("Not Yet", row.declineLabel)
    }

    @Test
    fun `the toast offers undo only when it can be undone`() {
        val rows = listOf(payment(Ids.SAM, Ids.ME, 100, list, status = BillSettlementStatus.CONFIRMED))
        show(balancesState(live = rows, list = list).copy(toast = PaymentToast("Payment removed.", rows)))
        compose.onNodeWithTag("balances-toast").assertExists()
        compose.onNodeWithTag("balances-undo").performClick()
        assertEquals(listOf("undo"), asked)
    }

    @Test
    fun `no undo is offered when it can't be brought back`() {
        val rows = listOf(payment(Ids.SAM, Ids.ME, 100, list, status = BillSettlementStatus.CONFIRMED))
        show(balancesState(live = rows, list = list).copy(toast = PaymentToast("Payment removed.", null)))
        compose.onNodeWithTag("balances-toast").assertExists()
        compose.onNodeWithTag("balances-undo").assertDoesNotExist()
    }

    @Test
    fun `an empty scope offers add expense`() {
        show(balancesState(list = list))
        compose.onNodeWithTag("balances-empty").assertExists()
        compose.onNodeWithTag("balances-empty-add").performClick()
        compose.onNodeWithTag("balances-add-expense").performClick()
        compose.onNodeWithTag("balances-done").performClick()
        assertEquals(listOf("expense", "expense", "done"), asked)
    }

    @Test
    fun `a viewer has no add expense`() {
        show(balancesState(list = list, canAddExpense = false))
        compose.onNodeWithTag("balances-add-expense").assertDoesNotExist()
        compose.onNodeWithTag("balances-empty-add").assertDoesNotExist()
        compose.onNodeWithTag("balances-empty").assertExists()
    }

    @Test
    fun `the cancel decline and remove alerts name who they concern`() {
        val row = waiting(payment(Ids.ME, Ids.SAM, 2340, list)).pending[0].payment
        show(balancesState(list = list).copy(cancelling = row))
        compose.onNodeWithText("Cancel This Payment?").assertExists()
        compose.onNodeWithText("Sam won't be asked to confirm it.").assertExists()
        compose.onNodeWithText("Keep").performClick()
        compose.onNodeWithText("Cancel Payment").performClick()
        assertEquals(listOf("dismissCancel", "cancel"), asked)
    }

    @Test
    fun `the remove alert says which payment and brings balances back`() {
        val one = listOf(payment(Ids.SAM, Ids.ME, 1, list))
        show(balancesState(list = list).copy(removing = one))
        compose.onNodeWithText("Remove This Payment?").assertExists()
        compose.onNodeWithText("Balances go back to what they were before.").assertExists()
        compose.onNodeWithText("Remove").performClick()
        assertEquals(listOf("remove 1"), asked)
    }

    @Test
    fun `a refusal is explained under its own title`() {
        show(balancesState(list = list).copy(error = "This payment couldn't be recorded."))
        compose.onNodeWithText("Couldn't Record This Payment").assertExists()
        compose.onNodeWithText("This payment couldn't be recorded.").assertExists()
    }
}

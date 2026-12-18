package com.mwbm.clearlist.feature.bills

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.InPlacePrompts
import com.mwbm.clearlist.core.designsystem.component.LocalPromptWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.ExpenseForm
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * Add Expense's keyboard (F3 §8, docs/plans/designs/F3-fewer-taps-everywhere.md; iOS `QuickExpenseSheet.focus`): a new
 * expense opens in "What was it for?", Next moves to the amount, and editing a saved one focuses nothing.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class QuickExpenseFocusTest {
    @get:Rule
    val compose = createComposeRule()

    private val form =
        ExpenseForm("", "", "GBP", "2026-11-12", people = listOf(ExpenseForm.Person(BillPerson.Me, "You")), locale = Locale.UK)

    private fun show(state: QuickExpenseState) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(
                    LocalSheetWindow provides inPlaceSheetWindow(62.dp),
                    LocalPromptWindow provides InPlacePrompts,
                ) {
                    BillSheet(onDismiss = {}) { QuickExpensePage(state, QuickExpenseActions(), onCancel = {}) }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `a new expense starts in its name, and Next moves to the amount`() {
        show(QuickExpenseState(form))
        compose.onNodeWithTag(BalanceTags.EXPENSE_NAME).assertIsFocused()
        compose.onNodeWithTag(BalanceTags.EXPENSE_NAME).performImeAction()
        compose.onNodeWithTag(BalanceTags.EXPENSE_AMOUNT).assertIsFocused()
    }

    @Test
    fun `editing a saved expense focuses nothing`() {
        show(QuickExpenseState(form.copy(name = "Taxi", amountText = "30.00"), isEditing = true))
        compose.onNodeWithTag(BalanceTags.EXPENSE_NAME).assertIsNotFocused()
        compose.onNodeWithTag(BalanceTags.EXPENSE_AMOUNT).assertIsNotFocused()
    }
}

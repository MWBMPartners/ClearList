package com.mwbm.clearlist.feature.bills

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.InPlacePrompts
import com.mwbm.clearlist.core.designsystem.component.LocalPromptWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.BalanceRow
import com.mwbm.clearlist.core.featureslogic.BillWords
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale
import java.util.UUID

/**
 * Ports of iOS BalancesUITests (ClearlistUITests/BalancesUITests.swift; holiday plan M8, docs/plans/designs/M8-balances.md §11.2),
 * signed out: a personal list never waits for anyone, so a payment counts at once. The screens run on their view models over a
 * real in-memory Room store, as the iOS tests run the app: Add Expense "Taxi" £30.00 with Sam and Alex, Balances says Sam owes
 * you £10.00, Settle Up records it and the row becomes a payment.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class BalancesUITest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var room: BillRoom
    private val list = UUID.randomUUID()

    /** How often Settle Up asked to record, and a gate its record waits at (the double tap's test). */
    private var recordCalls = 0
    private var recordGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        Locale.setDefault(Locale.UK)
        room = BillRoom()
    }

    @After
    fun tearDown() {
        room.close()
        Dispatchers.resetMain()
    }

    /** Add Expense, then (once it saved) Balances over the same list, as More ▸ Add Expense and More ▸ Balances lead. */
    private fun launch() {
        val env = FakeBalancesEnvironment(room.store)
        val bills = FakeBillEnvironment(room.store)
        val expense = QuickExpenseViewModel(QuickExpenseRequest(list, false), env, bills)
        expense.start(BillWords("You", "Former member", "Guest", "Member"), Locale.UK)
        val balances = BalancesViewModel(BalanceScope.list(list, false), null, env, bills)
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(
                    LocalSheetWindow provides inPlaceSheetWindow(62.dp),
                    LocalPromptWindow provides InPlacePrompts,
                ) {
                    Box(Modifier.fillMaxSize()) {
                        var onBalances by remember { mutableStateOf(false) }
                        val saved by expense.state.collectAsStateWithLifecycle()
                        LaunchedEffect(saved.saved) { if (saved.saved) onBalances = true }
                        if (onBalances) BalancesHost(balances, env) else ExpenseHost(expense)
                    }
                }
            }
        }
    }

    @Composable
    private fun ExpenseHost(vm: QuickExpenseViewModel) {
        val state by vm.state.collectAsStateWithLifecycle()
        BillSheet(onDismiss = {}) {
            QuickExpensePage(state, QuickExpenseActions(vm::edit, vm::addGuest, vm::save, vm::dismissError), onCancel = {})
        }
    }

    @Composable
    private fun BalancesHost(
        vm: BalancesViewModel,
        env: FakeBalancesEnvironment,
    ) {
        val state by vm.state.collectAsStateWithLifecycle()
        var settling by remember { mutableStateOf<BalanceRow?>(null) }
        BillSheet(onDismiss = {}) { BalancesPage(state, BalancesActions(onSettle = { settling = it })) }
        val context = state.context
        settling?.let { row ->
            if (context != null) {
                SettleUpContent(context, row, null, true, true, record = { plan ->
                    recordCalls++
                    recordGate?.await()
                    env.store(false).record(plan, list)
                }, onDismiss = {
                    settling =
                        null
                })
            }
        }
    }

    private fun label(tag: String): String =
        compose
            .onNodeWithTag(
                tag,
            ).fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.ContentDescription)
            .orEmpty()
            .joinToString(", ")

    private fun waitFor(tag: String) = compose.waitUntil(10_000) { compose.onAllNodesWithTagExists(tag) }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTagExists(tag: String) =
        onAllNodes(
            androidx.compose.ui.test
                .hasTestTag(tag),
        ).fetchSemanticsNodes().isNotEmpty()

    /** New list ▸ More ▸ Add Expense: "Taxi" £30.00 with Sam and Alex. */
    private fun addTaxi() {
        launch()
        waitFor("expense-name")
        compose.onNodeWithTag("expense-name").performTextInput("Taxi")
        compose.onNodeWithTag("expense-amount").performTextInput("30.00")
        for (guest in listOf("Sam", "Alex")) {
            compose.onNodeWithTag("expense-add-guest").performClick()
            compose.onNodeWithText("Name").performTextInput(guest)
            compose.onNodeWithText("Add").performClick()
        }
        compose.onNodeWithTag("expense-save").assertIsEnabled().performClick()
        waitFor("balances-summary")
    }

    @Test
    fun testQuickExpenseShowsWhoOwesWhomAndSettles() {
        addTaxi()
        assertTrue(label("balances-summary"), "You're owed £20.00" in label("balances-summary"))
        assertEquals("Sam owes you £10.00", label("balances-transfer-Sam-You-GBP"))
        compose.onNodeWithTag("balances-compliance").assertExists()
        compose.onNodeWithTag("balances-settle-Sam-You-GBP").performClick()
        compose.onNodeWithTag("settle-mark-paid").assertExists()
        compose.onNodeWithText("Mark as Paid").assertExists() // Receiving money counts at once
        compose.onNodeWithText("Sam owes you").assertExists()
        compose.onNodeWithTag("settle-mark-paid").performClick()
        compose.waitUntil(10_000) { !compose.onAllNodesWithTagExists("balances-transfer-Sam-You-GBP") }
        waitFor("balances-payment-0")
        assertTrue(label("balances-payment-0"), label("balances-payment-0").startsWith("Sam paid you £10.00"))
        compose.onNodeWithTag("balances-transfer-Alex-You-GBP").assertExists() // Alex still owes
        compose.onNodeWithTag("balances-pending").assertDoesNotExist() // Nothing waits on a personal list
    }

    @Test
    fun testAPartPaymentLeavesTheRestOwed() {
        addTaxi()
        compose.onNodeWithTag("balances-settle-Sam-You-GBP").performClick()
        compose.onNodeWithTag("settle-amount").performTextClearance()
        compose.onNodeWithTag("settle-amount").performTextInput("4.00")
        compose.onNodeWithTag("settle-mark-paid").performClick()
        compose.waitUntil(10_000) { label("balances-transfer-Sam-You-GBP") == "Sam owes you £6.00" }
        assertTrue(label("balances-payment-0").startsWith("Sam paid you £4.00"))
    }

    /**
     * The M8 milestone review (Android only: iOS records synchronously, then dismisses): two taps on Mark as Paid before the
     * sheet closes record one payment, not two.
     */
    @Test
    fun testADoubleTapRecordsOnePayment() {
        addTaxi()
        compose.onNodeWithTag("balances-settle-Sam-You-GBP").performClick()
        compose.onNodeWithTag("settle-amount").performTextClearance()
        compose.onNodeWithTag("settle-amount").performTextInput("4.00")
        // The first tap's payment is held on its way to the store, so the sheet is still open for the second.
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        recordGate = gate
        compose.onNodeWithTag("settle-mark-paid").performClick()
        compose.onNodeWithTag("settle-mark-paid").performClick()
        compose.waitForIdle()
        assertEquals("Asked to record once", 1, recordCalls)
        gate.complete(Unit)
        compose.waitUntil(10_000) { label("balances-transfer-Sam-You-GBP") == "Sam owes you £6.00" }
        assertEquals(1, kotlinx.coroutines.runBlocking { room.store.settlements(list) }.size)
        compose.onNodeWithTag("balances-payment-1").assertDoesNotExist()
    }

    @Test
    fun testAnAmountAboveWhatIsOwedIsRefused() {
        addTaxi()
        compose.onNodeWithTag("balances-settle-Sam-You-GBP").performClick()
        compose.onNodeWithTag("settle-amount").performTextClearance()
        compose.onNodeWithTag("settle-amount").performTextInput("11.00")
        compose.onNodeWithText("Enter an amount up to £10.00.").assertExists()
        compose.onNodeWithTag("settle-mark-paid").assertIsNotEnabled()
    }

    /** The Bills screen's More menu holds Add Expense and Balances, and Recurring Bills only on a shared list. */
    @Test
    fun testBillsMoreMenuOffersExpenseAndBalances() {
        val state =
            BillsListState(rows = emptyList(), canCreate = true, loaded = true, myUserId = null)
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalSheetWindow provides inPlaceSheetWindow(62.dp), LocalPromptWindow provides InPlacePrompts) {
                    Box(Modifier.fillMaxSize()) {
                        BillSheet(onDismiss = {}) {
                            BillsPage(
                                state,
                                "Bills",
                                {},
                                {},
                                {},
                                {},
                                {},
                                {},
                                more = BillsMore(true, false, {}, {}, {}),
                                initialMoreOpen = true,
                            )
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("bills-more").assertExists()
        compose.onNodeWithTag("bills-add-expense").assertExists()
        compose.onNodeWithTag("bills-balances").assertExists()
        compose.onNodeWithTag("bills-recurring").assertDoesNotExist()
    }
}

/** The Balances screen at the largest text size: the summary and the first row stay on screen (iOS testBalancesAtLargestTextSize). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi", fontScale = 2.0f)
class BalancesLargestTextUITest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun testBalancesAtLargestTextSize() {
        val list = UUID.randomUUID()
        val state = balancesState(bills = listOf(BalanceFixtures.taxiPaidBySam(list)), list = list)
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalSheetWindow provides inPlaceSheetWindow(62.dp), LocalPromptWindow provides InPlacePrompts) {
                    Box(Modifier.fillMaxSize()) { BillSheet(onDismiss = {}) { BalancesPage(state, BalancesActions()) } }
                }
            }
        }
        compose.onNodeWithTag("balances-summary").assertIsDisplayed()
        compose.onNodeWithTag("balances-transfer-You-Sam-GBP").assertIsDisplayed()
    }
}

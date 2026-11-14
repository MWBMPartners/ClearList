package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.feature.listdetail.ListBills
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * A trip's Add Expense and Balances (holiday plan M8, docs/plans/designs/M8-balances.md §9.2, §9.10; iOS ViewsTripRootView.swift:
 * 419-456): Add Expense follows Scan Bill, Balances follows Bills (n), both open over the trip's root, Balances is always the whole
 * trip, and a tapped payment alert's route opens it on that payment.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class TripBalancesScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val harness = TripHarness()
    private val calls = mutableListOf<String>()
    private val focus = UUID.randomUUID()

    private fun show(
        bills: ListBills,
        slots: Boolean = true,
        routeFires: Boolean = false,
        menu: Boolean = true,
    ) {
        // The alert's route is a shared trip's.
        if (routeFires) harness.lists = harness.lists.map { it.copy(isSharedRemotely = true, shareRole = ShareRole.OWNER) }
        val state = TripBillsState(mapOf(harness.root.id to bills))
        compose.setContent {
            TripFrame {
                TripScreen(
                    harness.state,
                    TripActions(),
                    onBack = {},
                    billsUi = TripBillsUi(state),
                    initialMenuOpen = menu,
                    billSlots =
                        if (!slots) {
                            TripBillSlots()
                        } else {
                            TripBillSlots(
                                balances = { root, _, balancesFocus, onDismiss ->
                                    calls += "balances $root focus=$balancesFocus"
                                    Column {
                                        BasicText("Balances", Modifier.testTag("balances-sheet"))
                                        BasicText("Done", Modifier.testTag("balances-done").clickable(onClick = onDismiss))
                                    }
                                },
                                expense = { listId, _, onDismiss ->
                                    calls += "expense $listId"
                                    BasicText("Add Expense", Modifier.testTag("expense-sheet").clickable(onClick = onDismiss))
                                },
                                route = { _, onOpen -> if (routeFires) LaunchedEffect(Unit) { onOpen(focus) } },
                            )
                        },
                )
            }
        }
    }

    @Test
    fun testTheTripsMenuOffersAddExpenseAndBalances() {
        show(ListBills(count = 2, offersScan = true, offersExpense = true))
        compose.onNodeWithTag("trip-add-expense").assertIsDisplayed()
        compose.onNodeWithTag("trip-balances").assertIsDisplayed()
        compose.onNodeWithTag("trip-add-expense").performClick()
        compose.waitForIdle()
        assertEquals(listOf("expense ${harness.root.id}"), calls)
        compose.onNodeWithTag("expense-sheet").assertIsDisplayed()
    }

    @Test
    fun testBalancesIsTheWholeTripFromItsRoot() {
        show(ListBills(count = 2, offersScan = true))
        compose.onNodeWithTag("trip-balances").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("balances-sheet").assertIsDisplayed()
        assertEquals(listOf("balances ${harness.root.id} focus=null"), calls)
        compose.onAllNodesWithTag("trip-add-expense").assertCountEquals(0)
    }

    @Test
    fun testPaymentsAloneMakeBalancesWorthOpening() {
        show(ListBills(count = 0, offersScan = false, hasSettlements = true))
        compose.onNodeWithTag("trip-balances").assertIsDisplayed()
        compose.onAllNodesWithTag("list-bills").assertCountEquals(0)
    }

    @Test
    fun testNothingWithoutTheScreensOrWithoutBillsOrPayments() {
        show(ListBills(count = 2, offersScan = true, offersExpense = true), slots = false)
        compose.onAllNodesWithTag("trip-add-expense").assertCountEquals(0)
        compose.onAllNodesWithTag("trip-balances").assertCountEquals(0)
    }

    @Test
    fun testNoBalancesWithNoBillAndNoPayment() {
        show(ListBills(count = 0, offersScan = true))
        compose.onAllNodesWithTag("trip-balances").assertCountEquals(0)
    }

    @Test
    fun testATappedPaymentAlertOpensBalancesOnThatPayment() {
        show(ListBills(count = 0), routeFires = true, menu = false)
        compose.waitForIdle()
        compose.onNodeWithTag("balances-sheet").assertExists()
        assertEquals(listOf("balances ${harness.root.id} focus=$focus"), calls)
    }
}

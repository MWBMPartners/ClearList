package com.mwbm.clearlist.feature.bills

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.SettlementAlertRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * A tapped payment alert's route on the list and trip screens (holiday plan M8, docs/plans/designs/M8-balances.md §9.10; iOS
 * `BalanceSheets`, ViewsBalancesView.swift:659-715, and SharedBillsBalancesTests.theAlertRouteWaitsForThePaymentThenFocusesItsGroup):
 * [BalancesGateViewModel.route], which [SettlementAlertEffect] runs, waits for the payment while the list's payments load, opens it
 * focused on its group and forgets the key; it forgets the key after 20 s; a screen that goes meanwhile keeps the key for the next
 * one. (The M8 milestone review: the pure wait was tested, this wiring of it wasn't.)
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class BalanceEntriesTest {
    private lateinit var room: BillRoom
    private val list = UUID.randomUUID()

    @After
    fun tearDown() {
        if (::room.isInitialized) room.close()
        Dispatchers.resetMain()
    }

    private fun TestScope.gate(): Pair<BalancesGateViewModel, FakeBalancesEnvironment> {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        room = BillRoom(StandardTestDispatcher(testScheduler))
        val env = FakeBalancesEnvironment(room.store, Ids.ME)
        return BalancesGateViewModel(env) to env
    }

    /** iOS SharedBillsBalancesTests.theAlertRouteWaitsForThePaymentThenFocusesItsGroup, through the screens' gate. */
    @Test
    fun `the alert route waits for the payment then focuses its group`() =
        runTest {
            val (gate, env) = gate()
            runCurrent()
            assertNull("No alert, no wait", gate.route(listOf(list)))
            val group = UUID.randomUUID()
            val row = payment(Ids.SAM, Ids.ME, 1000, list, group = group, paid = 1504L to "GBP")
            env.openSettlement.value = row.id.toString()
            runCurrent()
            val outcome = async { gate.route(listOf(list)) }
            // Three looks find nothing while the list's payments load.
            advanceTimeBy(1_600)
            runCurrent()
            assertFalse(outcome.isCompleted)
            assertEquals("Kept while it waits", row.id.toString(), env.openSettlement.value)
            env.settlements.value = listOf(row)
            advanceUntilIdle()
            assertEquals(SettlementAlertRoute.Wait.Found(group), outcome.await())
            assertEquals("Forgotten once it's opened", "", env.openSettlement.value)
        }

    @Test
    fun `a payment that never loads is forgotten after twenty seconds`() =
        runTest {
            val (gate, env) = gate()
            env.openSettlement.value = UUID.randomUUID().toString()
            runCurrent()
            val outcome = async { gate.route(listOf(list)) }
            advanceTimeBy(19_000)
            runCurrent()
            assertFalse("Forty looks, half a second apart", outcome.isCompleted)
            advanceUntilIdle()
            assertEquals(SettlementAlertRoute.Wait.GaveUp, outcome.await())
            assertEquals("", env.openSettlement.value)
        }

    @Test
    fun `a screen that goes while it waits keeps the key for the next one`() =
        runTest {
            val (gate, env) = gate()
            val stored = UUID.randomUUID().toString()
            env.openSettlement.value = stored
            runCurrent()
            val waiting = launch { gate.route(listOf(list)) }
            advanceTimeBy(1_200)
            runCurrent()
            waiting.cancel()
            advanceUntilIdle()
            assertEquals(stored, env.openSettlement.value)
            // The next screen finds it, once its payments are there.
            val row = payment(Ids.SAM, Ids.ME, 700, list, id = UUID.fromString(stored))
            env.settlements.value = listOf(row)
            assertEquals(SettlementAlertRoute.Wait.Found(row.id), gate.route(listOf(list)))
            assertEquals("", env.openSettlement.value)
        }
}

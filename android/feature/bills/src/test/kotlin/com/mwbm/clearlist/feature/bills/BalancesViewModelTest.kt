package com.mwbm.clearlist.feature.bills

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.SettlementPromptRequest
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSettlementStatus
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.FxTable
import com.mwbm.clearlist.core.featureslogic.QuickExpense
import com.mwbm.clearlist.core.featureslogic.SettlementPlan
import com.mwbm.clearlist.core.network.ListShareMember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.UUID

/**
 * The Balances screen's view model (holiday plan M8, docs/plans/designs/M8-balances.md §3.5, §9.3, §9.10; iOS `BalancesView` and
 * BalancesUITests' flows as view-model tests): the summary and Settle Up rows, Waiting to Be Confirmed with its one answer per
 * payment, the toast and its Undo, the recipient's prompt (once per payment per session, not while a sheet or alert is up, a tapped
 * alert's payment even if asked) and the refusal alert.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class BalancesViewModelTest {
    private lateinit var room: BillRoom
    private val list = UUID.randomUUID()

    @After
    fun tearDown() {
        if (::room.isInitialized) room.close()
        Dispatchers.resetMain()
        Locale.setDefault(Locale.getDefault())
    }

    private class Screen(
        val vm: BalancesViewModel,
        val env: FakeBalancesEnvironment,
        val bills: FakeBillEnvironment,
        val scope: TestScope,
    ) {
        val state get() = vm.state.value

        fun settle() = scope.runCurrent()
    }

    private val members =
        listOf(
            ListShareMember("1", "l", Ids.ME, "owner", "Me"),
            ListShareMember("2", "l", Ids.SAM, "editor", "Sam"),
            ListShareMember("3", "l", Ids.ALEX, "editor", "Alex"),
            ListShareMember("4", "l", Ids.OLIVE, "editor", "Olive"),
            ListShareMember("5", "l", Ids.VERA, "editor", "Vera"),
            ListShareMember("6", "l", Ids.PAULA, "editor", "Paula"),
        )

    /** A shared screen as [Ids.ME] sees it (payments are the environment's), or a personal one over Room. */
    private suspend fun TestScope.screen(
        shared: Boolean = true,
        focus: UUID? = null,
        busy: Boolean = false,
        block: FakeBalancesEnvironment.() -> Unit = {},
    ): Screen {
        Locale.setDefault(Locale.UK)
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        room = BillRoom(StandardTestDispatcher(testScheduler))
        val env = FakeBalancesEnvironment(room.store, if (shared) Ids.ME else null)
        env.block()
        val bills = FakeBillEnvironment(room.store, members = if (shared) members else emptyList(), myUserId = if (shared) Ids.ME else null)
        val vm = BalancesViewModel(BalanceScope.list(list, shared), focus, env, bills)
        if (busy) vm.setSheetUp(true)
        runCurrent()
        return Screen(vm, env, bills, this)
    }

    private fun taxiPaidBySam(): BillSnapshot = BalanceFixtures.taxiPaidBySam(list)

    @Test
    fun `the summary and the settle up rows come from the bills and payments`() =
        runTest {
            val s = screen { sharedBills.value = listOf(taxiPaidBySam()) }
            assertEquals(listOf("You owe £10.00"), s.state.summary)
            val rows = s.state.settleRows
            assertEquals(listOf("You owe Sam £10.00", "Alex owes Sam £10.00"), rows.map { it.text })
            assertEquals("balances-transfer-You-Sam-GBP", rows[0].transferTag)
            assertEquals("balances-settle-You-Sam-GBP", rows[0].settleTag)
            assertTrue("I'm a party to the first", rows[0].canSettle)
            assertTrue(s.state.canAddExpense && !s.state.empty && !s.state.unavailable)
        }

    @Test
    fun `a row I can't record has no settle button`() =
        runTest {
            val s =
                screen {
                    sharedBills.value = listOf(taxiPaidBySam())
                    recordable = { _, _ -> false }
                }
            assertTrue(s.state.settleRows.none { it.canSettle })
        }

    @Test
    fun `a waiting payment is under waiting to be confirmed and never in the history or the balances`() =
        runTest {
            val waiting = payment(Ids.ME, Ids.SAM, 1000, list, at = 10)
            val confirmed = payment(Ids.ME, Ids.SAM, 500, list, at = 5, status = BillSettlementStatus.CONFIRMED)
            val s =
                screen {
                    sharedBills.value = listOf(taxiPaidBySam())
                    settlements.value = listOf(waiting, confirmed)
                }
            assertEquals(listOf("£10.00 sent, waiting for Sam to confirm"), s.state.pending.map { it.payment.text })
            assertEquals("Only what counts is history", listOf(confirmed.id), s.state.history.map { it.settlement.id })
            // I owe £10.00 less the £5.00 that counts; the £10.00 waiting is on its way and shown on the row.
            assertEquals(
                "You owe Sam £5.00",
                s.state.settleRows
                    .first()
                    .text,
            )
            assertEquals(
                "£10.00 waiting to be confirmed",
                s.state.settleRows
                    .first()
                    .waiting,
            )
            assertFalse(
                "Nothing left to settle while it's on its way",
                s.state.settleRows
                    .first()
                    .canSettle,
            )
        }

    @Test
    fun `confirm answers a whole group with one call and says so`() =
        runTest {
            val group = UUID.randomUUID()
            val first = payment(Ids.ALEX, Ids.ME, 2340, list, group = group, by = Ids.ALEX, paid = 2799L to "GBP")
            val second = payment(Ids.ME, Ids.ALEX, 1000, list, currency = "EUR", group = group, by = Ids.ALEX, paid = 2799L to "GBP")
            val s =
                screen {
                    settlements.value = listOf(first, second)
                    answerable += listOf(first.id, second.id)
                    promptMemory.markAsked(first)
                }
            assertEquals("A group is one row", 1, s.state.pending.size)
            val row = s.state.pending[0].payment
            s.vm.confirm(row)
            s.settle()
            assertEquals(1, s.env.answers.confirmed.size)
            assertEquals(
                group,
                s.env.answers.confirmed[0]
                    .groupId,
            )
            assertEquals("Payment confirmed.", s.state.toast?.message)
            assertNull(s.state.toast?.undo)
        }

    @Test
    fun `decline asks first and then tells them once`() =
        runTest {
            val one = payment(Ids.ALEX, Ids.ME, 2340, list)
            val s =
                screen {
                    settlements.value = listOf(one)
                    answerable += one.id
                    promptMemory.markAsked(one)
                }
            val row = s.state.pending[0].payment
            s.vm.askDecline(row)
            s.settle()
            assertEquals(row, s.state.declining)
            assertEquals("Tell Alex you haven't received it?", s.state.declining?.declineTitle)
            assertTrue(
                "Asking answers nothing",
                s.env.answers.declined
                    .isEmpty(),
            )
            s.vm.dismissDecline()
            s.settle()
            assertNull(s.state.declining)
            s.vm.askDecline(row)
            s.vm.decline(row)
            s.settle()
            assertEquals(
                listOf(one.id),
                s.env.answers.declined
                    .map { it.id },
            )
            assertNull(s.state.declining)
        }

    @Test
    fun `cancel asks first then takes every row back and undo brings them again`() =
        runTest {
            val s = screen(shared = false)
            val plan =
                SettlementPlan(
                    listOf(
                        SettlementPlan.Row(BillSettlementSnapshot.Party.Me, BillSettlementSnapshot.Party.Guest("Sam"), 2340, "GBP"),
                        SettlementPlan.Row(BillSettlementSnapshot.Party.Guest("Sam"), BillSettlementSnapshot.Party.Me, 1000, "EUR"),
                    ),
                    UUID.randomUUID(),
                    SettlementPlan.Paid(2799, "GBP", "2026-11-12"),
                )
            room.store.record(plan, list)
            s.vm.askRemove(room.store.settlements(list))
            s.settle()
            assertEquals("A converted payment is two rows, removed together", 2, s.state.removing?.size)
            s.vm.remove(checkNotNull(s.state.removing))
            s.settle()
            assertEquals("Payment removed.", s.state.toast?.message)
            assertEquals(
                2,
                s.state.toast
                    ?.undo
                    ?.size,
            )
            assertTrue("Every row went", room.store.settlements(list).isEmpty())
            s.vm.undo(checkNotNull(s.state.toast))
            s.settle()
            assertEquals("Undo brings the whole payment back", 2, room.store.settlements(list).size)
            assertNull(s.state.toast)
        }

    @Test
    fun `the toast goes after five seconds`() =
        runTest {
            val one = payment(Ids.ALEX, Ids.ME, 100, list)
            val s =
                screen {
                    settlements.value = listOf(one)
                    answerable += one.id
                    promptMemory.markAsked(one)
                }
            s.vm.confirm(s.state.pending[0].payment)
            s.settle()
            assertNotNull(s.state.toast)
            advanceTimeBy(4_900)
            assertNotNull(s.state.toast)
            advanceTimeBy(200)
            assertNull(s.state.toast)
        }

    @Test
    fun `a refusal from the store shows as an alert`() =
        runTest {
            val mine = payment(Ids.SAM, Ids.PAULA, 100, list, by = Ids.VERA)
            val s = screen { settlements.value = listOf(mine) }
            val row = s.state.pending[0].payment
            assertFalse(row.canConfirm)
            s.vm.confirm(row)
            s.settle()
            assertEquals("You can't change this payment.", s.state.error)
            s.vm.dismissError()
            s.settle()
            assertNull(s.state.error)
        }

    // The recipient's prompt (§9.10)

    @Test
    fun `the prompt opens for a payment waiting for me, once per payment per session`() =
        runTest {
            val one = payment(Ids.ALEX, Ids.ME, 2340, list)
            val s =
                screen {
                    settlements.value = listOf(one)
                    answerable += one.id
                }
            assertEquals("Alex says they paid you £23.40", s.state.prompt?.text)
            s.vm.promptLater()
            s.settle()
            assertNull(s.state.prompt)
            // A change of what's waiting asks about nobody twice.
            s.env.settlements.value = listOf(one, payment(Ids.SAM, Ids.PAULA, 100, list))
            s.settle()
            assertNull("Later: it stays under Waiting to Be Confirmed", s.state.prompt)
            assertEquals(2, s.state.pending.size)
        }

    @Test
    fun `the prompt waits while a sheet is up and opens when it closes`() =
        runTest {
            val one = payment(Ids.ALEX, Ids.ME, 2340, list)
            val s =
                screen(busy = true) {
                    settlements.value = listOf(one)
                    answerable += one.id
                }
            assertNull("A sheet is up: nothing asked, nothing marked asked", s.state.prompt)
            assertTrue(
                s.env.promptMemory.asked
                    .isEmpty(),
            )
            s.vm.setSheetUp(false)
            s.settle()
            assertEquals("Alex says they paid you £23.40", s.state.prompt?.text)
            assertEquals(setOf(one.id), s.env.promptMemory.asked)
        }

    @Test
    fun `the prompt waits while another alert is up`() =
        runTest {
            val one = payment(Ids.ALEX, Ids.ME, 2340, list)
            val other = payment(Ids.ME, Ids.SAM, 100, list)
            val s =
                screen {
                    settlements.value = listOf(other)
                }
            s.vm.askRemove(listOf(other))
            s.settle()
            s.env.answerable += one.id
            s.env.settlements.value = listOf(other, one)
            s.settle()
            assertNull("The remove alert is up", s.state.prompt)
            s.vm.dismissRemove()
            s.settle()
            assertEquals("Alex says they paid you £23.40", s.state.prompt?.text)
        }

    @Test
    fun `a refused record opens its payment's prompt and clears the request`() =
        runTest {
            val one = payment(Ids.SAM, Ids.ME, 2340, list)
            val s =
                screen {
                    settlements.value = listOf(one)
                    answerable += one.id
                    promptMemory.markAsked(one)
                }
            assertNull(s.state.prompt)
            s.env.confirmRequest.value = SettlementPromptRequest(list, one.id)
            s.settle()
            assertEquals("Sam says they paid you £23.40", s.state.prompt?.text)
            assertNull("The request is cleared once shown", s.env.confirmRequest.value)
        }

    @Test
    fun `a tapped alerts payment opens its prompt even if it was asked about before`() =
        runTest {
            val group = UUID.randomUUID()
            val one = payment(Ids.ALEX, Ids.ME, 100, list, group = group)
            val two = payment(Ids.ALEX, Ids.ME, 200, list, group = group)
            val s =
                screen(focus = group) {
                    settlements.value = listOf(one, two)
                    answerable += listOf(one.id, two.id)
                    promptMemory.markAsked(one)
                }
            assertEquals("Alex says they paid you £3.00", s.state.prompt?.text)
            assertEquals(
                "Scrolled to its row",
                s.state.pending[0]
                    .payment.id,
                s.state.focusRow,
            )
            s.vm.focusShown()
            s.settle()
            assertNull(s.state.focusRow)
        }

    @Test
    fun `a payment not mine to answer opens no prompt even from an alert`() =
        runTest {
            val one = payment(Ids.ALEX, Ids.PAULA, 100, list)
            val s = screen(focus = one.id) { settlements.value = listOf(one) }
            assertNull(s.state.prompt)
            assertEquals(
                one.id,
                s.state.pending[0]
                    .payment.id,
            )
        }

    @Test
    fun `a personal scope never waits for anyone`() =
        runTest {
            val s = screen(shared = false)
            room.store.createExpense(
                QuickExpense(
                    "Taxi",
                    3000,
                    "GBP",
                    "2026-11-12",
                    BillPerson.Me,
                    listOf(BillPerson.Me, BillPerson.Guest("Sam"), BillPerson.Guest("Alex")),
                    null,
                ),
                list,
            )
            s.settle()
            assertEquals(listOf("You're owed £20.00"), s.state.summary)
            assertEquals(listOf("Alex owes you £10.00", "Sam owes you £10.00"), s.state.settleRows.map { it.text })
            val plan =
                SettlementPlan(
                    listOf(SettlementPlan.Row(BillSettlementSnapshot.Party.Guest("Sam"), BillSettlementSnapshot.Party.Me, 1000, "GBP")),
                    null,
                    null,
                )
            assertEquals(BillSettlementStatus.CONFIRMED, plan.status)
            room.store.record(plan, list)
            s.settle()
            assertNull(s.state.prompt)
            assertTrue("Nothing to answer on a personal list", s.state.pending.isEmpty())
        }

    /**
     * The M8 milestone review: Settle Up's view model is given its own environment (the app's isn't a singleton, so Hilt makes one
     * per view model), so a personal payment it records, or one taken back elsewhere, reaches this screen through the store's own
     * flow, not a signal of this screen's environment.
     */
    @Test
    fun `a payment recorded on another screen moves a personal scope's balances`() =
        runTest {
            val s = screen(shared = false)
            room.store.createExpense(
                QuickExpense(
                    "Taxi",
                    3000,
                    "GBP",
                    "2026-11-12",
                    BillPerson.Me,
                    listOf(BillPerson.Me, BillPerson.Guest("Sam"), BillPerson.Guest("Alex")),
                    null,
                ),
                list,
            )
            s.settle()
            assertEquals(listOf("Alex owes you £10.00", "Sam owes you £10.00"), s.state.settleRows.map { it.text })
            val settleUp = SettleUpViewModel(FakeBalancesEnvironment(room.store))
            val plan =
                SettlementPlan(
                    listOf(SettlementPlan.Row(BillSettlementSnapshot.Party.Guest("Sam"), BillSettlementSnapshot.Party.Me, 1000, "GBP")),
                    null,
                    null,
                )
            settleUp.record(plan, list, shared = false)
            s.settle()
            assertEquals(listOf("You're owed £10.00"), s.state.summary)
            assertEquals(listOf("Alex owes you £10.00"), s.state.settleRows.map { it.text })
            assertEquals(1, s.state.history.size)
            // Taken back elsewhere (straight through the store), it's owed again here.
            room.store.remove(room.store.settlements(list))
            s.settle()
            assertEquals(listOf("Alex owes you £10.00", "Sam owes you £10.00"), s.state.settleRows.map { it.text })
            assertTrue(s.state.history.isEmpty())
        }

    @Test
    fun `an empty scope and a server without bills say so`() =
        runTest {
            val s = screen()
            assertTrue(s.state.empty)
            s.env.billsAvailableFlow.value = false
            s.settle()
            assertTrue(s.state.unavailable)
        }

    @Test
    fun `the footer says what it rests on`() =
        runTest {
            val s =
                screen {
                    sharedBills.value = listOf(taxiPaidBySam().copy(currency = "EUR"))
                    rates.value = FxTable.parse("""{"base":"EUR","date":"2026-11-12","rates":{"EUR":"1","GBP":"0.83595"}}""")
                }
            assertEquals("Rates from the European Central Bank, 12 Nov 2026", s.state.footer.rates)
            assertTrue("A pull hasn't succeeded this session", s.state.footer.offline)
            s.env.pulled.value = setOf(list)
            s.settle()
            assertFalse(s.state.footer.offline)
            assertTrue("A foreign amount asks for today's rates", s.env.ratesRefreshed > 0)
        }

    @Test
    fun `a declined payment shows to its recorder and can be dismissed`() =
        runTest {
            val declined = payment(Ids.ME, Ids.SAM, 2340, list)
            val s = screen { declinedRows.value = listOf(declined) }
            assertEquals(
                "Sam hasn't received your £23.40 yet",
                s.state.pending[0]
                    .payment.text,
            )
            s.vm.dismissDeclined(s.state.pending[0].payment)
            s.settle()
            assertTrue(s.state.pending.isEmpty())
        }
}

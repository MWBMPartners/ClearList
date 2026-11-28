package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.SharedBillsTest.BillDevice
import com.mwbm.clearlist.core.featureslogic.BalanceMath
import com.mwbm.clearlist.core.featureslogic.BalanceNames
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSettlementStatus
import com.mwbm.clearlist.core.featureslogic.PartyKey
import com.mwbm.clearlist.core.featureslogic.PaymentRow
import com.mwbm.clearlist.core.featureslogic.PaymentRows
import com.mwbm.clearlist.core.featureslogic.SettlementAlertRoute
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS BalanceScreensTests' buttons and prompt (ClearlistTests/BalanceScreensTests.swift; holiday plan M8, §3.5, §9.3,
 * §9.10): Confirm and "I haven't received it" answer a whole payment with one call and only for the one who confirms it, the
 * alert route's wait, what the recipient's prompt opens, and that it asks once per payment per session. The rows' words are
 * `:core:features-logic`'s `BalanceScreensTest`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BalanceActionsTest {
    private val me = "aaaaaaaa-0000-0000-0000-000000000001"
    private val sam = "aaaaaaaa-0000-0000-0000-000000000002"
    private val alex = "aaaaaaaa-0000-0000-0000-000000000003"
    private val vera = "aaaaaaaa-0000-0000-0000-000000000005"
    private val paula = "aaaaaaaa-0000-0000-0000-000000000006"
    private val day = Instant.ofEpochSecond(1_794_000_000)

    private fun settlement(
        from: String,
        to: String,
        amount: Long,
        currency: String = "GBP",
        by: String? = null,
        group: UUID? = null,
        paid: Pair<Long, String>? = null,
        at: Long = 0,
        id: UUID = UUID.randomUUID(),
        list: UUID = UUID.randomUUID(),
    ) = BillSettlementSnapshot(
        id = id,
        listId = list,
        billId = null,
        from = BillSettlementSnapshot.Party.Member(from),
        to = BillSettlementSnapshot.Party.Member(to),
        amountMinor = amount,
        currency = currency,
        settledAt = day.plusSeconds(at),
        createdBy = by ?: from,
        createdAt = day.plusSeconds(at),
        groupId = group,
        paidMinor = paid?.first,
        paidCurrency = paid?.second,
        fxDate = paid?.let { "2026-11-12" },
        status = BillSettlementStatus.PENDING,
    )

    private fun rows(live: List<BillSettlementSnapshot>): List<PaymentRow> {
        val names = BalanceNames(PartyKey.member(me), mapOf(sam to "Sam", alex to "Alex", vera to "Vera", paula to "Paula"))
        return PaymentRows.rows(live, emptyList(), me, names, BalanceMath.ledger(emptyList(), live), Locale.UK)
    }

    private class Answers : PaymentAnswering {
        val confirmed = mutableListOf<BillSettlementSnapshot>()
        val declined = mutableListOf<BillSettlementSnapshot>()

        override suspend fun confirm(settlement: BillSettlementSnapshot) {
            confirmed += settlement
        }

        override suspend fun decline(settlement: BillSettlementSnapshot) {
            declined += settlement
        }
    }

    private suspend fun TestScope.withStore(block: suspend (SharedBills) -> Unit) {
        val device = BillDevice(this)
        try {
            device.server.hasBalances = true
            device.start()
            block(device.bills)
        } finally {
            device.remove()
        }
    }

    /**
     * iOS BalanceScreensTests.theAlertRouteWaitsForThePaymentThenFocusesItsGroup (T8 review: the route had no test): it keeps looking
     * while the list's payments load, opens Balances on the payment (a group's id for a group), forgets the key after 40 looks, and
     * keeps it when the screen goes.
     */
    @Test
    fun `the alert route waits for the payment then focuses its group`() =
        runTest {
            val group = UUID.randomUUID()
            val single = UUID.randomUUID()
            val rows =
                listOf(
                    settlement(alex, me, 100, group = group),
                    settlement(alex, me, 200, group = group),
                    settlement(sam, me, 300, id = single),
                )
            var looks = 0
            var pauses = 0
            val found =
                SettlementAlertRoute.wait(rows[1].id.toString(), known = {
                    looks += 1
                    if (looks < 3) emptyList() else rows // loaded on the third look
                }, pause = {
                    pauses += 1
                    true
                })
            assertTrue(
                found == SettlementAlertRoute.Wait.Found(group) && looks == 3 && pauses == 2,
                "A group's row opens the whole payment",
            )
            val alone = SettlementAlertRoute.wait(single.toString().uppercase(), known = { rows }, pause = { true })
            assertEquals(SettlementAlertRoute.Wait.Found(single), alone)
            looks = 0
            val never =
                SettlementAlertRoute.wait(UUID.randomUUID().toString(), known = {
                    looks += 1
                    rows
                }, pause = { true })
            assertTrue(never == SettlementAlertRoute.Wait.GaveUp && looks == 40, "20 s of looks, then the key is forgotten")
            val gone = SettlementAlertRoute.wait(UUID.randomUUID().toString(), known = { rows }, pause = { false })
            assertEquals(SettlementAlertRoute.Wait.Cancelled, gone, "The screen went: the key stays for the next one")
        }

    /**
     * iOS BalanceScreensTests.thePromptOpensTheRequestThenTheAlertsPaymentThenTheFirstUnasked: a refused record's payment first
     * (waiting for it to load), then the tapped alert's when it's mine to answer, even if asked before, then the first one this
     * session hasn't asked about.
     */
    @Test
    fun `the prompt opens the request then the alerts payment then the first unasked`() {
        val list = UUID.randomUUID()
        val other = UUID.randomUUID()
        val group = UUID.randomUUID()
        val waiting = settlement(alex, me, 100, group = group, list = list)
        val older = settlement(sam, me, 300, at = -60, list = list)
        val mine = settlement(me, sam, 50, list = list)
        val live = listOf(waiting, older, mine)
        val canAnswer: (BillSettlementSnapshot) -> Boolean = { BillSettlementSnapshot.userId(it.to) == me }
        val toConfirm = listOf(older, waiting)

        fun choose(
            request: SettlementPromptRequest? = null,
            focus: UUID? = null,
            considered: Boolean = false,
            asked: Set<UUID> = emptySet(),
        ) = PaymentPromptChoice.choose(request, listOf(list), focus, considered, live, canAnswer, toConfirm, asked)

        val request = SettlementPromptRequest(list, waiting.id)
        assertEquals(
            PaymentPromptChoice.Request(waiting, request),
            choose(request = request, focus = older.id),
            "A refused record's payment comes first",
        )
        val early = SettlementPromptRequest(list, UUID.randomUUID())
        assertEquals(
            PaymentPromptChoice.WaitingForRequest,
            choose(request = early, focus = older.id),
            "...once it has loaded; nothing else meanwhile",
        )
        val elsewhere = SettlementPromptRequest(other, UUID.randomUUID())
        assertEquals(PaymentPromptChoice.Next(older), choose(request = elsewhere), "Another scope's request isn't this screen's")
        assertEquals(
            PaymentPromptChoice.Focus(waiting),
            choose(focus = group, asked = setOf(group, older.id)),
            "The alert's payment, by its group, even if asked",
        )
        assertEquals(PaymentPromptChoice.Next(older), choose(focus = mine.id), "Not mine to answer: the usual prompt")
        assertEquals(PaymentPromptChoice.Next(older), choose(focus = group, considered = true), "The alert's prompt is considered once")
        assertEquals(PaymentPromptChoice.Next(waiting), choose(asked = setOf(older.id)))
        assertEquals(PaymentPromptChoice.None, choose(asked = setOf(older.id, group)))
    }

    /** iOS BalanceScreensTests.thePromptAsksOncePerPaymentPerSession. */
    @Test
    fun `the prompt asks once per payment per session`() {
        val memory = PaymentPromptMemory()
        val group = UUID.randomUUID()
        val first = settlement(alex, me, 100, group = group)
        val second = settlement(alex, me, 200, group = group)
        val other = settlement(sam, me, 300)
        assertEquals(first.id, memory.next(listOf(first, other))?.id)
        memory.markAsked(second)
        assertEquals(other.id, memory.next(listOf(first, other))?.id, "The group was asked about through its other row")
        memory.markAsked(other)
        assertNull(memory.next(listOf(first, other)))
    }

    /** iOS BalanceScreensTests.confirmAndDeclineAnswerTheWholeGroupWithOneCall. */
    @Test
    fun `confirm and decline answer the whole group with one call`() =
        runTest {
            withStore { store ->
                val group = UUID.randomUUID()
                val live =
                    listOf(
                        settlement(me, alex, 2340, by = alex, group = group, paid = 2799L to "GBP"),
                        settlement(alex, me, 1000, currency = "EUR", by = alex, group = group, paid = 2799L to "GBP"),
                    )
                val row = rows(live)[0]
                val answers = Answers()
                val actions = BalanceActions(store, answers)
                val toast = actions.confirm(row)
                assertTrue(toast.message == "Payment confirmed." && toast.undo == null)
                assertTrue(answers.confirmed.size == 1 && answers.confirmed[0].groupId == group, "One answer covers the group")
                actions.decline(row)
                assertTrue(answers.declined.size == 1 && answers.confirmed.size == 1)
            }
        }

    /** iOS BalanceScreensTests.onlyTheOneWhoConfirmsItCanAnswer. */
    @Test
    fun `only the one who confirms it can answer`() =
        runTest {
            withStore { store ->
                val answers = Answers()
                val actions = BalanceActions(store, answers)
                val mine = rows(listOf(settlement(me, sam, 100)))[0]
                val others = rows(listOf(settlement(vera, paula, 100)))[0]
                assertFailsWith<BillStoreError.PaymentForbidden> { actions.confirm(mine) }
                assertFailsWith<BillStoreError.PaymentForbidden> { actions.decline(others) }
                assertTrue(answers.confirmed.isEmpty() && answers.declined.isEmpty())
                val personal = BalanceActions(store, null)
                val waiting = rows(listOf(settlement(alex, me, 100)))[0]
                assertFailsWith<BillStoreError.PaymentForbidden> { personal.confirm(waiting) }
            }
        }
}

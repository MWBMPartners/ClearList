package com.mwbm.clearlist.core.featureslogic

import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS BalanceScreensTests (ClearlistTests/BalanceScreensTests.swift; holiday plan M8, docs/plans/designs/M8-balances.md
 * §3.5, §9.3, §9.5, §9.10), the pure halves: what "Waiting to Be Confirmed" says and offers by who you are, that a payment's rows
 * are one row and one answer, that a waiting payment is never shown as paid, where a tapped alert goes, and the Add Expense form.
 * The buttons and the prompt's choice are `:core:data`'s `BalanceActionsTest`.
 */
class BalanceScreensTest {
    private val me = "aaaaaaaa-0000-0000-0000-000000000001"
    private val sam = "aaaaaaaa-0000-0000-0000-000000000002"
    private val alex = "aaaaaaaa-0000-0000-0000-000000000003"
    private val olive = "aaaaaaaa-0000-0000-0000-000000000004"
    private val vera = "aaaaaaaa-0000-0000-0000-000000000005"
    private val paula = "aaaaaaaa-0000-0000-0000-000000000006"
    private val en = Locale.UK
    private val day = Instant.ofEpochSecond(1_794_000_000)

    private val names: BalanceNames
        get() =
            BalanceNames(
                PartyKey.member(me),
                mapOf(sam to "Sam", alex to "Alex", olive to "Olive", vera to "Vera", paula to "Paula"),
                setOf(me, sam, alex, olive, vera, paula),
            )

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
        status: BillSettlementStatus = BillSettlementStatus.PENDING,
    ) = BillSettlementSnapshot(
        id = id,
        listId = UUID.randomUUID(),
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
        status = status,
    )

    private fun rows(
        live: List<BillSettlementSnapshot>,
        declined: List<BillSettlementSnapshot> = emptyList(),
        user: String = me,
    ): List<PaymentRow> {
        val ledger = BalanceMath.ledger(emptyList(), live)
        val who =
            BalanceNames(
                PartyKey.member(user),
                mapOf(me to "You", sam to "Sam", alex to "Alex", olive to "Olive", vera to "Vera", paula to "Paula"),
            )
        return PaymentRows.rows(live, declined, user, if (user == me) names else who, ledger, en)
    }

    // Waiting to Be Confirmed

    @Test
    fun `a payment told to me asks me to confirm it`() {
        val row = rows(listOf(settlement(alex, me, 2340)))[0]
        assertEquals("Alex says they paid you £23.40", row.text)
        assertTrue(row.role == PaymentRow.Role.TO_CONFIRM && row.canConfirm && row.canDecline && !row.canCancel && !row.canDismiss)
        assertEquals("I haven't received it", row.declineLabel)
        assertEquals("Tell Alex you haven't received it?", row.declineTitle)
        assertEquals("I Haven't Received It", row.declineButton)
        assertEquals("Confirm it once the money has arrived.", row.promptMessage)
    }

    @Test
    fun `a payment someone else recorded for me names both`() {
        val row = rows(listOf(settlement(vera, me, 2340, by = olive)))[0]
        assertEquals("Olive says Vera paid you £23.40", row.text)
        assertTrue(row.canConfirm)
    }

    @Test
    fun `a converted settle up asks the other person to confirm the total`() {
        val group = UUID.randomUUID()
        val live =
            listOf(
                settlement(me, alex, 2340, by = alex, group = group, paid = 2799L to "GBP"),
                settlement(alex, me, 1000, currency = "EUR", by = alex, group = group, paid = 2799L to "GBP"),
            )
        val all = rows(live)
        assertEquals(1, all.size, "A group is one row")
        val row = all[0]
        assertEquals("Alex says you're settled up: £27.99 in total", row.text)
        assertTrue(row.rows.size == 2 && row.converted && row.canConfirm)
        assertEquals("Not Yet", row.declineLabel)
        assertEquals("Tell Alex you're not settled up?", row.declineTitle)
        assertEquals("Not Settled", row.declineButton)
        assertEquals("Confirm it if that's right.", row.promptMessage)
    }

    @Test
    fun `a payment I recorded waits and can only be cancelled`() {
        val mine = rows(listOf(settlement(me, sam, 2340)))[0]
        assertEquals("£23.40 sent, waiting for Sam to confirm", mine.text)
        assertTrue(mine.role == PaymentRow.Role.WAITING && mine.canCancel && !mine.canConfirm && !mine.canDecline)
        assertEquals("Sam", mine.confirmerName)
        val forOthers = rows(listOf(settlement(vera, paula, 2340, by = me)))[0]
        assertTrue(forOthers.text == "Vera paid Paula £23.40, waiting for Paula to confirm" && forOthers.canCancel)
        val group = UUID.randomUUID()
        val converted =
            rows(
                listOf(
                    settlement(me, sam, 2340, by = me, group = group, paid = 2799L to "GBP"),
                    settlement(sam, me, 1000, currency = "EUR", by = me, group = group, paid = 2799L to "GBP"),
                ),
            )[0]
        assertTrue(converted.text == "Settled up as £27.99, waiting for Sam to confirm" && converted.canCancel)
    }

    @Test
    fun `another person's waiting payment has no actions`() {
        val row = rows(listOf(settlement(vera, paula, 2340, by = vera)))[0]
        assertEquals("Vera paid Paula £23.40, waiting to be confirmed", row.text)
        assertTrue(row.role == PaymentRow.Role.OTHERS && !row.canConfirm && !row.canDecline && !row.canCancel && !row.canDismiss)
    }

    @Test
    fun `a group is one row with its chunks added up`() {
        val group = UUID.randomUUID()
        val live =
            listOf(
                settlement(alex, me, 1_000_000_000, group = group),
                settlement(alex, me, 1_000_000_000, group = group),
                settlement(alex, me, 500_000_000, group = group),
                settlement(sam, me, 700),
            )
        val all = rows(live)
        assertEquals(2, all.size)
        val chunks = all.firstOrNull { it.rows.size == 3 }
        assertEquals("Alex says they paid you £25,000,000.00", chunks?.text)
        assertEquals(2_500_000_000, chunks?.rows?.sumOf { it.amountMinor })
    }

    @Test
    fun `declined payments show to their payer with dismiss`() {
        val declined = settlement(me, sam, 2340)
        val row = rows(emptyList(), listOf(declined))[0]
        assertEquals("Sam hasn't received your £23.40 yet", row.text)
        assertTrue(row.role == PaymentRow.Role.DECLINED && row.canDismiss && !row.canConfirm && !row.canCancel)
        val group = UUID.randomUUID()
        val converted =
            rows(
                emptyList(),
                listOf(
                    settlement(me, sam, 2340, by = me, group = group, paid = 2799L to "GBP"),
                    settlement(sam, me, 1000, currency = "EUR", by = me, group = group, paid = 2799L to "GBP"),
                ),
            )
        assertTrue(converted.size == 1 && converted[0].text == "Sam hasn't agreed to your settle-up of £27.99 yet")
    }

    @Test
    fun `waiting rows are ordered mine to answer then mine waiting then declined then others`() {
        val others = settlement(vera, paula, 100, at = 400)
        val waiting = settlement(me, sam, 200, at = 300)
        val toAnswer = settlement(alex, me, 300, at = 100)
        val newer = settlement(olive, me, 400, at = 200)
        val declined = settlement(me, sam, 500, at = 500)
        val order = rows(listOf(others, waiting, toAnswer, newer), listOf(declined)).map { it.role }
        assertEquals(
            listOf(
                PaymentRow.Role.TO_CONFIRM,
                PaymentRow.Role.TO_CONFIRM,
                PaymentRow.Role.WAITING,
                PaymentRow.Role.DECLINED,
                PaymentRow.Role.OTHERS,
            ),
            order,
        )
        assertEquals(listOf(newer.id, toAnswer.id), rows(listOf(toAnswer, newer)).map { it.id }, "Newest first within a role")
    }

    @Test
    fun `a confirmed payment is never under waiting to be confirmed`() {
        val confirmed = settlement(alex, me, 2340, status = BillSettlementStatus.CONFIRMED)
        assertTrue(rows(listOf(confirmed)).isEmpty())
        // A pending payment to a guest counts at once, so nobody is asked either.
        val toGuest = settlement(me, sam, 100).copy(to = BillSettlementSnapshot.Party.Guest("Sam"))
        assertTrue(rows(listOf(toGuest)).isEmpty())
        assertEquals(1, rows(listOf(settlement(alex, me, 2340), confirmed)).size)
    }

    @Test
    fun `a waiting payment is not in the history or the balances`() {
        val pending = settlement(me, sam, 2340, at = 10)
        val confirmed = settlement(me, sam, 500, at = 5, status = BillSettlementStatus.CONFIRMED)
        assertEquals(listOf(confirmed.id), BalanceHistory.rows(listOf(pending, confirmed)).map { it.id }, "Only what counts is history")
        val waitingOnly = BalanceMath.ledger(emptyList(), listOf(pending))
        assertTrue(waitingOnly.nets.isEmpty() && waitingOnly.pending.map { it.amount } == listOf(2340L))
        val both = BalanceMath.ledger(emptyList(), listOf(pending, confirmed))
        assertTrue(
            both.nets["GBP"]?.get(PartyKey.member(me)) == 500L && both.nets["GBP"]?.get(PartyKey.member(sam)) == -500L,
            "Only the confirmed one nets",
        )
    }

    @Test
    fun `a settle up row keeps whats left while a payment waits`() {
        val ledger = BalanceMath.ledger(emptyList(), listOf(settlement(me, sam, 1000, status = BillSettlementStatus.PENDING)))
        val row = BalanceRow("GBP", Transfer(PartyKey.member(me), PartyKey.member(sam), 2340))
        assertEquals(1340, BalanceRowState.remaining(row, ledger))
        val all = BalanceRow("GBP", Transfer(PartyKey.member(me), PartyKey.member(sam), 1000))
        assertEquals(0, BalanceRowState.remaining(all, ledger), "Nothing to settle again while it's on its way")
        // The debt shrank after the payment was sent (a claim came off): still nothing, never a negative amount (T12 review).
        val less = BalanceRow("GBP", Transfer(PartyKey.member(me), PartyKey.member(sam), 600))
        assertEquals(0, BalanceRowState.remaining(less, ledger))
        assertEquals("£10.00 waiting to be confirmed", BalanceText.rowPending(1000, "GBP", en))
        assertTrue(BalanceRowState.pairHasPending(PartyKey.member(me), PartyKey.member(sam), ledger))
        assertFalse(BalanceRowState.pairHasPending(PartyKey.member(me), PartyKey.member(alex), ledger))
    }

    // A tapped alert

    @Test
    fun `the alert route finds the row or its group`() {
        val group = UUID.randomUUID()
        val single = UUID.randomUUID()
        val live =
            listOf(
                settlement(alex, me, 100, group = group),
                settlement(alex, me, 200, group = group),
                settlement(sam, me, 300, id = single),
            )
        assertEquals(single, SettlementAlertRoute.match(single.toString(), live)?.id)
        assertEquals(group, SettlementAlertRoute.match(group.toString(), live)?.groupId, "A group's id names the payment")
        assertEquals(live[1].id, SettlementAlertRoute.match(live[1].id.toString(), live)?.id)
        assertNull(SettlementAlertRoute.match(UUID.randomUUID().toString(), live), "Not loaded yet: keep waiting")
        assertTrue(SettlementAlertRoute.match("", live) == null && SettlementAlertRoute.match("nonsense", live) == null)
    }

    // Add Expense

    @Test
    fun `an edited expense keeps its shares`() {
        assertEquals(listOf(10L, 7L), ExpenseForm.weightsRecovering(QuickSplit.parts(listOf(10, 7))))
        assertEquals(listOf(2L, 1L, 1L), ExpenseForm.weightsRecovering(QuickSplit.parts(listOf(2, 1, 1))))
        assertEquals(listOf(99L, 98L, 1L), ExpenseForm.weightsRecovering(QuickSplit.parts(listOf(99, 98, 1))))
        assertEquals(listOf(2L, 1L), ExpenseForm.weightsRecovering(QuickSplit.parts(listOf(4, 2))), "The same split, its smallest shares")
        assertNull(ExpenseForm.weightsRecovering(listOf(360_360L, 360_359L)), "Not an editor's shares")
        // Read back from the bill the expense was saved as.
        val place = listOf(UUID.randomUUID(), UUID.randomUUID())
        val line = UUID.randomUUID()
        val parts = QuickSplit.parts(listOf(10, 7))
        val bill =
            BillSnapshot(
                id = UUID.randomUUID(),
                source = BillSource.EXPENSE,
                payerParticipantId = place[0],
                merchant = "Dinner",
                billDate = "2026-11-12",
                lines = listOf(BillSnapshot.Line(line, "Dinner", 1, null, 1700, 0)),
                participants =
                    listOf(
                        BillSnapshot.Participant(place[0], BillSnapshot.Participant.Kind.Me, null, 0),
                        BillSnapshot.Participant(place[1], BillSnapshot.Participant.Kind.Guest, "Sam", 1),
                    ),
                claims = place.zip(parts).map { (p, n) -> BillMath.Claim(line, p, n) },
            )
        val form = ExpenseForm.editing(bill, BillNames(), emptyList(), "2026-11-12", en)
        assertTrue(form.byShares && form.included.map { it.shares } == listOf(10L, 7L))
        assertEquals(listOf(10L, 7L), form.expense()?.weights, "Saved again as it was")
    }

    private fun taxiForm(): ExpenseForm {
        var form = ExpenseForm("Taxi", "30.00", "GBP", "2026-11-12", people = listOf(ExpenseForm.Person(BillPerson.Me, "You")), locale = en)
        form = form.addingGuest("Sam").first
        form = form.addingGuest("Alex").first
        return form
    }

    @Test
    fun `the taxi form saves an expense split three ways`() {
        val form = taxiForm()
        assertTrue(form.problems().isEmpty())
        val expense = assertNotNull(form.expense())
        assertTrue(expense.amountMinor == 3000L && expense.payer == BillPerson.Me)
        assertTrue(
            expense.people == listOf(BillPerson.Me, BillPerson.Guest("Sam"), BillPerson.Guest("Alex")) && expense.weights == null,
        )
        assertEquals(setOf(1000L), form.amounts(UUID.randomUUID()).values.toSet(), "£30.00 three ways is exact")
        assertEquals("Everyone in the split owes you their share.", form.footer { "x" })
    }

    @Test
    fun `shares become weights and their amounts`() {
        var form = taxiForm().copy(amountText = "100.00", byShares = true)
        form = form.copy(people = form.people.mapIndexed { i, p -> if (i == 0) p.copy(shares = 2) else p })
        val expense = assertNotNull(form.expense())
        assertEquals(listOf(2L, 1L, 1L), expense.weights)
        val amounts = form.amounts(UUID.randomUUID())
        assertTrue(
            amounts[BillPerson.Me] == 5000L && amounts[BillPerson.Guest("Sam")] == 2500L && amounts[BillPerson.Guest("Alex")] == 2500L,
        )
        assertTrue(ExpenseForm.sharesText(1) == "1 share" && ExpenseForm.sharesText(3) == "3 shares")
    }

    @Test
    fun `a form saves only with a name an amount and someone in the split`() {
        var form = taxiForm().copy(name = "  ")
        assertEquals(listOf(QuickExpense.Problem.NAME), form.problems())
        form = taxiForm().copy(amountText = "abc")
        assertTrue(QuickExpense.Problem.AMOUNT in form.problems())
        form = taxiForm().copy(amountText = "0")
        assertEquals(listOf(QuickExpense.Problem.AMOUNT), form.problems())
        form = taxiForm()
        form = form.copy(people = form.people.map { it.copy(included = false) })
        assertTrue(QuickExpense.Problem.PEOPLE in form.problems())
        assertEquals("Choose who it's split between.", form.footer { "x" })
        assertTrue(form.amounts(UUID.randomUUID()).isEmpty())
    }

    @Test
    fun `a payer outside the split is still the expenses payer`() {
        var form = taxiForm().copy(payer = BillPerson.Guest("Sam"))
        form = form.copy(people = form.people.mapIndexed { i, p -> if (i == 1) p.copy(included = false) else p })
        val expense = assertNotNull(form.expense())
        assertTrue(expense.payer == BillPerson.Guest("Sam") && BillPerson.Guest("Sam") !in expense.people)
        assertEquals("Everyone in the split owes Sam their share.", form.footer { "Sam" })
        assertNull(form.amounts(UUID.randomUUID())[BillPerson.Guest("Sam")])
    }

    @Test
    fun `a guest added twice is one guest`() {
        val form = taxiForm()
        val (again, added) = form.addingGuest("sam")
        assertTrue(!added && again.people.size == 3)
        assertFalse(form.addingGuest("   ").second)
    }
}

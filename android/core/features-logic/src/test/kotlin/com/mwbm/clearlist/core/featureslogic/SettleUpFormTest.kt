package com.mwbm.clearlist.core.featureslogic

import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the Settle Up sheet records (holiday plan M8, docs/plans/designs/M8-balances.md §2.6, §9.4; iOS `SettleUpSheet`'s computed
 * properties): the amount is prefilled with what's left and refused above it or below 1, a payment to another member waits for them
 * ("Mark as Sent"), a converted plan is offered between me and one other person, and a payment the server would refuse as too large
 * isn't made.
 */
class SettleUpFormTest {
    private val me = "aaaaaaaa-0000-0000-0000-000000000001"
    private val sam = "aaaaaaaa-0000-0000-0000-000000000002"
    private val alex = "aaaaaaaa-0000-0000-0000-000000000003"
    private val en = Locale.UK
    private val rates = FxTable.parse("""{"base":"EUR","date":"2026-11-12","rates":{"EUR":"1","GBP":"0.83595"}}""")

    private fun party(id: String) = PartyKey.member(id) to BalanceParty(PartyKey.member(id), BalanceParty.Kind.Member(id))

    private fun context(
        rows: List<BalanceRow>,
        pending: List<PendingPayment> = emptyList(),
        shared: Boolean = true,
        table: FxTable? = rates,
        parties: Map<String, BalanceParty> = mapOf(party(me), party(sam), party(alex)),
    ): BalanceContext {
        val names = BalanceNames(if (shared) PartyKey.member(me) else PartyKey.ME, mapOf(sam to "Sam", alex to "Alex"))
        return BalanceContext(
            recordListId = UUID.randomUUID(),
            listIds = emptyList(),
            isShared = shared,
            me = if (shared) me else null,
            names = names,
            ledger = BalanceLedger(parties = parties, pending = pending),
            rows = rows,
            home = "GBP",
            table = table,
        )
    }

    private val iOwe = BalanceRow("GBP", PartyKey.member(me), PartyKey.member(sam), 2340)

    private fun form(
        context: BalanceContext,
        row: BalanceRow = iOwe,
        text: String = "23.40",
        convert: Boolean = false,
    ) = SettleUpForm(context, row, text, convert, en)

    @Test
    fun `the amount must be from one up to what is left`() {
        val ctx = context(listOf(iOwe))
        assertTrue(form(ctx).amountInRange)
        assertTrue(form(ctx, text = "0.01").amountInRange)
        assertFalse(form(ctx, text = "23.41").amountInRange, "Above what's owed")
        assertFalse(form(ctx, text = "0").amountInRange, "Below 1")
        assertFalse(form(ctx, text = "abc").amountInRange, "Not an amount")
        assertNull(form(ctx, text = "23.41").plan(), "No plan for what can't be recorded")
    }

    @Test
    fun `a payment already waiting is taken off what is left`() {
        val pending = listOf(PendingPayment("GBP", PartyKey.member(me), PartyKey.member(sam), 1000, listOf(UUID.randomUUID())))
        val ctx = context(listOf(iOwe), pending)
        assertEquals(1340, form(ctx).remaining)
        assertTrue(form(ctx, text = "13.40").amountInRange)
        assertFalse(form(ctx, text = "13.41").amountInRange)
    }

    @Test
    fun `a payment to another member waits for them and says who will be asked`() {
        val ctx = context(listOf(iOwe))
        val form = form(ctx, text = "4.00")
        val plan = assertNotNull(form.plan())
        assertEquals(BillSettlementStatus.PENDING, plan.status)
        assertTrue(form.waits)
        assertEquals(400L, plan.rows.single().amountMinor)
        assertEquals("Sam", form.confirmerName)
    }

    @Test
    fun `money coming to me counts at once and so does everything on a personal list`() {
        val owed = BalanceRow("GBP", PartyKey.member(sam), PartyKey.member(me), 1000)
        assertFalse(form(context(listOf(owed)), owed, "10.00").waits)
        val personal = context(listOf(iOwe), shared = false)
        assertFalse(form(personal).waits)
        assertEquals(BillSettlementStatus.CONFIRMED, form(personal).plan()?.status)
    }

    @Test
    fun `a payment to a guest counts at once`() {
        val guest = PartyKey.guest("Jo")
        val row = BalanceRow("GBP", PartyKey.member(me), guest, 500)
        val ctx = context(listOf(row), parties = mapOf(party(me), guest to BalanceParty(guest, BalanceParty.Kind.Guest, "Jo")))
        assertFalse(form(ctx, row, "5.00").waits)
        assertNotNull(form(ctx, row, "5.00").plan())
    }

    @Test
    fun `a converted plan is offered across currencies and records every row once`() {
        val gbp = BalanceRow("GBP", PartyKey.member(me), PartyKey.member(sam), 2340)
        val eur = BalanceRow("EUR", PartyKey.member(sam), PartyKey.member(me), 1000)
        val ctx = context(listOf(gbp, eur))
        val plain = form(ctx, gbp)
        val offered = assertNotNull(plain.convertedPlan)
        assertEquals(2, offered.rows.size)
        assertNull(plain.converting, "Not on until it's switched on")
        val on = form(ctx, gbp, convert = true)
        val plan = assertNotNull(on.plan())
        assertEquals(2, plan.rows.size)
        assertNotNull(plan.groupId)
        assertEquals(offered.paid, plan.paid?.minor)
        assertEquals("GBP", on.payAmount?.second)
        assertEquals(BillSettlementStatus.PENDING, plan.status)
    }

    @Test
    fun `a converted plan is withheld while a payment between the pair waits and with one currency`() {
        val gbp = BalanceRow("GBP", PartyKey.member(me), PartyKey.member(sam), 2340)
        val eur = BalanceRow("EUR", PartyKey.member(sam), PartyKey.member(me), 1000)
        val pending = listOf(PendingPayment("GBP", PartyKey.member(me), PartyKey.member(sam), 100, listOf(UUID.randomUUID())))
        assertNull(form(context(listOf(gbp, eur), pending), gbp).convertedPlan)
        assertNull(form(context(listOf(gbp)), gbp).convertedPlan)
        assertNull(form(context(listOf(gbp, eur), table = null), gbp).convertedPlan, "No rates, no conversion")
    }

    @Test
    fun `an amount typed past a billion is clamped to one row and a party that cannot be settled with has no plan`() {
        val big = BalanceRow("GBP", PartyKey.member(me), PartyKey.member(sam), 2_500_000_000)
        val clamped = form(context(listOf(big)), big, "25000000.00")
        // MinorUnits.parse clamps what's typed to the server's bound (10^9 minor units), so a typed amount is one row.
        assertEquals(1_000_000_000L, clamped.parsed)
        assertEquals(1, assertNotNull(clamped.plan()).rows.size)
        assertNull(clamped.plan()?.groupId)
        // The whole of it is chunked by the plan itself (rows of at most 10^9, one group).
        val whole = assertNotNull(SettleUp.plan(big, 2_500_000_000, clamped.context.ledger.parties, PartyKey.member(me)))
        assertEquals(listOf(1_000_000_000L, 1_000_000_000L, 500_000_000L), whole.rows.map { it.amountMinor })
        assertNotNull(whole.groupId, "The chunks share a group")
        // A former member can't be settled with: nothing to record, said as "too large to record" (iOS tooLarge).
        val former = BalanceRow("GBP", PartyKey.member(me), PartyKey.FORMER, 500)
        val refused = form(context(listOf(former)), former, "5.00")
        assertTrue(refused.amountInRange)
        assertNull(refused.plan())
        assertTrue(refused.tooLarge)
    }

    @Test
    fun `the payer and payee follow the converted plan`() {
        val gbp = BalanceRow("GBP", PartyKey.member(me), PartyKey.member(sam), 1000)
        val eur = BalanceRow("EUR", PartyKey.member(sam), PartyKey.member(me), 5000)
        val ctx = context(listOf(gbp, eur))
        val on = form(ctx, gbp, convert = true)
        // Sam owes me more once converted: the header follows the plan.
        assertEquals(PartyKey.member(sam), on.payerKey)
        assertEquals(PartyKey.member(me), on.payeeKey)
        assertEquals("Sam", ctx.names.name(on.payerKey, ctx.ledger))
    }
}

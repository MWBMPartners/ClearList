package com.mwbm.clearlist.feature.bills

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillNames
import com.mwbm.clearlist.core.featureslogic.BillRowContext
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.NoneState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

/**
 * What the bill screens say, worded by strings.xml (holiday plan M7 §5.5, §5.7, §8.3): ports of iOS `BillPresentationTests`
 * (line titles, TalkBack's value, progress and totals, who owes whom, the summary text, the bills list's position) under the
 * same names. The rules behind them are `:core:features-logic`'s `BillPresentationTest`.
 */
@RunWith(AndroidJUnit4::class)
class BillSentencesTest {
    private val sentences = BillSentences(ApplicationProvider.getApplicationContext<Context>().resources, GB)
    private val sam = UUID.randomUUID()
    private val me = UUID.randomUUID()
    private val jo = UUID.randomUUID()
    private val pasta = UUID.randomUUID()
    private val wine = UUID.randomUUID()
    private val cake = UUID.randomUUID()
    private val names get() = BillNames(mapOf("SAM-ID" to "Sam"), null)

    private fun bill(mode: BillMode = BillMode.ONE_PAID): BillSnapshot =
        BillSnapshot(
            id = UUID.randomUUID(),
            merchant = "Dishoom",
            billDate = "2026-11-07",
            currency = "GBP",
            mode = mode,
            source = BillSource.SCAN,
            payerParticipantId = sam,
            createdAt = Instant.ofEpochSecond(1_800_000_000),
            participants =
                listOf(
                    BillSnapshot.Participant(sam, BillSnapshot.Participant.Kind.Member("sam-id"), "Samuel", 0),
                    BillSnapshot.Participant(me, BillSnapshot.Participant.Kind.Me, null, 1),
                    BillSnapshot.Participant(jo, BillSnapshot.Participant.Kind.Guest, "Jo", 2),
                ),
            lines =
                listOf(
                    BillSnapshot.Line(pasta, "Pasta", 1, null, 3000, 0),
                    BillSnapshot.Line(wine, "Wine", 2, 1000, 2000, 1),
                    BillSnapshot.Line(cake, "Cake", 1, null, 1000, 2),
                ),
            claims = listOf(BillMath.Claim(pasta, sam, UNIT), BillMath.Claim(wine, me, UNIT)),
        )

    @Test
    fun `line titles show quantity and unit price`() {
        val bill = bill()
        assertEquals("Pasta", sentences.lineTitle(bill.lines[0], "GBP"))
        assertEquals("2 × Wine · £10.00", sentences.lineTitle(bill.lines[1], "GBP"))
        var peroni = BillSnapshot.Line(UUID.randomUUID(), "Peroni", 3, null, 1650, 0)
        assertEquals("total ÷ quantity when exact", "3 × Peroni · £5.50", sentences.lineTitle(peroni, "GBP"))
        peroni = peroni.copy(totalMinor = 1651)
        assertEquals("no price of one when it doesn't divide", "3 × Peroni", sentences.lineTitle(peroni, "GBP"))
    }

    @Test
    fun `talkback value names who has what`() {
        val bill = bill()
        val context = BillRowContext(bill, names, GB)
        assertEquals("You have 1 of 2, 1 unclaimed", sentences.lineValue(context, bill.lines[1], me))
        assertEquals("Jo has 0 of 2, 1 unclaimed", sentences.lineValue(context, bill.lines[1], jo))
        assertEquals("Sam has 1 of 1", sentences.lineValue(context, bill.lines[0], sam))
        assertEquals("You have 0 of 1", sentences.lineValue(context, bill.lines[0], null))
        assertEquals("½ unclaimed", sentences.unclaimed(UNIT / 2))
    }

    @Test
    fun `progress and totals read as money`() {
        val bill = bill()
        val result = checkNotNull(bill.result)
        assertEquals(6000L, result.total)
        assertEquals("£40.00 of £60.00 claimed", sentences.progress(result, "GBP"))
        assertEquals("Your total £20.00", sentences.totalTitle(2000, "GBP", null))
        assertEquals("Jo's total £20.00", sentences.totalTitle(2000, "GBP", "Jo"))
        assertEquals("Put in £24.50", sentences.cashLine(2420, "GBP"))
        assertNull("already cash friendly", sentences.cashLine(2450, "GBP"))
        assertNotNull("a currency with a step of one major unit", sentences.cashLine(2420, "KWD"))
    }

    @Test
    fun `owe lines follow the payer`() {
        val bill = bill()
        val result = checkNotNull(bill.result)
        assertEquals("You owe Sam £10.00", sentences.oweLine(bill, result, me, names))
        assertNull("owing nothing says nothing", sentences.oweLine(bill, result, jo, names))
        assertEquals(
            "Sam isn't the device's user, so the payer's card is about Sam",
            "Everyone else owes Sam £10.00",
            sentences.oweLine(bill, result, sam, names),
        )
        val mineToo = BillNames(mapOf("SAM-ID" to "Sam"), "sam-id")
        assertEquals("Everyone else owes you £10.00", sentences.oweLine(bill, result, sam, mineToo))
        val another = bill.copy(claims = bill.claims + BillMath.Claim(cake, jo, UNIT))
        assertEquals("Jo owes Sam £10.00", sentences.oweLine(another, checkNotNull(another.result), jo, names))
        val table = bill(BillMode.PAY_AT_TABLE)
        assertNull(sentences.oweLine(table, checkNotNull(table.result), me, names))
    }

    @Test
    fun `the summary text matches the design`() {
        val bill = bill()
        val text = sentences.summary(bill, checkNotNull(bill.result), names)
        assertEquals(
            """
            Dishoom · 7 Nov 2026
            Total £60.00 · paid by Sam

            Sam £30.00
            You £10.00
            Jo £0.00
            Unclaimed £20.00

            Calculated from the receipt; check before paying.
            """.trimIndent(),
            text,
        )
        var table = bill(BillMode.PAY_AT_TABLE).copy(merchant = null, billDate = null)
        table =
            table.copy(
                claims =
                    listOf(BillMath.Claim(pasta, me, UNIT), BillMath.Claim(wine, me, 2 * UNIT), BillMath.Claim(cake, jo, UNIT)),
                lines = table.lines.mapIndexed { i, l -> if (i == 0) l.copy(totalMinor = 420) else l },
            )
        val tableText = sentences.summary(table, checkNotNull(table.result), names)
        assertTrue("no merchant, no date, no payer in pay-at-table: $tableText", tableText.startsWith("Bill\nTotal £34.20\n"))
        assertTrue(tableText, "You £24.20 (put in £24.50)" in tableText)
        assertTrue("the row is left out when nothing is unclaimed", "Unclaimed" !in tableText)
    }

    @Test
    fun `the caution under a bill follows where its lines came from`() {
        assertEquals(R.string.bill_compliance, billComplianceRes(BillSource.SCAN))
        assertEquals(R.string.bill_compliance_manual, billComplianceRes(BillSource.MANUAL))
        assertNull(billComplianceRes(BillSource.EXPENSE))
        assertNull(billComplianceRes(BillSource.RECURRING))
        val typed = bill().copy(source = BillSource.MANUAL)
        val typedText = sentences.summary(typed, checkNotNull(typed.result), names)
        assertTrue(typedText, typedText.endsWith("Calculated from the lines you entered; check before paying."))
        val expense = bill().copy(source = BillSource.EXPENSE)
        val expenseText = sentences.summary(expense, checkNotNull(expense.result), names)
        assertTrue("A quick expense has no receipt to quote: $expenseText", "Calculated" !in expenseText)
        assertTrue(expenseText, expenseText.endsWith("Unclaimed £20.00"))
    }

    @Test
    fun `the bills list shows where you stand`() {
        val bill = bill()
        val result = bill.result
        assertEquals("You owe Sam £10.00", sentences.position(bill, result, me, names))
        assertEquals("You're owed £10.00", sentences.position(bill, result, sam, names))
        assertEquals("£20.00 unclaimed", sentences.position(bill, result, jo, names))
        val settled =
            bill.copy(
                claims = listOf(BillMath.Claim(pasta, sam, UNIT), BillMath.Claim(wine, sam, 2 * UNIT), BillMath.Claim(cake, sam, UNIT)),
            )
        assertEquals("You're even", sentences.position(settled, settled.result, sam, names))
        assertEquals("7 Nov 2026", sentences.dateText("2026-11-07"))
        assertNull(sentences.dateText(null))
    }

    @Test
    fun `the words a name can be come from strings xml`() {
        assertEquals("You", sentences.words.you)
        assertEquals("Former member", sentences.words.former)
        assertEquals("Guest", sentences.words.guest)
        assertEquals("Member", sentences.words.member)
    }

    // M9.10: "I didn't have any" (iOS BillPresentationTests.swift:196-325, the wording halves; the rules are BillPresentationTest's)

    private fun BillSnapshot.marking(
        line: UUID,
        vararg people: UUID,
    ): BillSnapshot = copy(hadNone = hadNone + people.map { BillMath.LinePerson(line, it) })

    @Test
    fun `had none shows on the row and in TalkBack`() {
        val bill = bill().marking(cake, jo, me).marking(wine, me)
        val context = BillRowContext(bill, names, GB)
        assertEquals("Didn't have any: You, Jo", sentences.hadNoneCaption(checkNotNull(context.hadNoneCaption(cake))))
        val cakeLine = bill.lines[2]
        assertEquals("You didn't have any, 1 unclaimed", sentences.lineValue(context, cakeLine, me))
        assertEquals("Jo didn't have any, 1 unclaimed", sentences.lineValue(context, cakeLine, jo))
        assertEquals("not marked: as before", "Sam has 0 of 1, 1 unclaimed", sentences.lineValue(context, cakeLine, sam))
        assertEquals("a claim voids the mark", "You have 1 of 2, 1 unclaimed", sentences.lineValue(context, bill.lines[1], me))
        val none = NoneState(isOn = false, showsCapsule = true, name = null)
        assertEquals("I Didn't Have Any", sentences.noneLabel(none))
        assertEquals("Jo Didn't Have Any", sentences.noneLabel(none.copy(name = "Jo")))
        assertEquals("Undo Didn't Have Any", sentences.noneLabel(none.copy(isOn = true, name = "Jo")))
        assertEquals("Undo Didn't Have Any", sentences.noneLabel(none.copy(isOn = true)))
    }

    @Test
    fun `nobody had this when everyone says so`() {
        val some = BillRowContext(bill().marking(cake, sam, me), names, GB)
        assertEquals("Didn't have any: You, Sam", sentences.hadNoneCaption(checkNotNull(some.hadNoneCaption(cake))))
        val all = BillRowContext(bill().marking(cake, sam, me, jo), names, GB)
        assertEquals("Nobody had this", sentences.hadNoneCaption(checkNotNull(all.hadNoneCaption(cake))))
        assertTrue(checkNotNull(all.hadNoneCaption(cake)).nobodyHadThis)
    }

    @Test
    fun `the split the rest message says who is left out and what stays`() {
        fun message(bill: BillSnapshot) = sentences.splitRestMessage(bill, bill.result)
        var bill = bill() // £10.00 of wine and £10.00 of cake unclaimed
        assertEquals("The unclaimed £20.00 is shared equally by everyone on the bill.", message(bill))
        bill = bill.marking(pasta, me) // the pasta is fully claimed: this mark leaves nobody out of anything
        assertEquals(
            "a mark on a taken line says nothing",
            "The unclaimed £20.00 is shared equally by everyone on the bill.",
            message(bill),
        )
        bill = bill.marking(cake, me)
        assertEquals("The unclaimed £20.00 is shared equally, leaving out anyone who didn't have a line.", message(bill))
        bill = bill.marking(cake, sam, jo)
        assertEquals(
            "the cake nobody had stays, the wine is shared",
            "The unclaimed £10.00 is shared equally, leaving out anyone who didn't have a line. " +
                "£10.00 that nobody had stays unclaimed.",
            message(bill),
        )
        val stale = bill().marking(wine, me) // you hold a share of the wine: the mark is void
        assertEquals(
            "only counted marks change the words",
            "The unclaimed £20.00 is shared equally by everyone on the bill.",
            message(stale),
        )
    }
}

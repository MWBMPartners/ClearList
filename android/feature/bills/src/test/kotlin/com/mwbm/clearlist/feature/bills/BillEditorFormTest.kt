package com.mwbm.clearlist.feature.bills

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.BillScanner
import com.mwbm.clearlist.core.data.BillStoreError
import com.mwbm.clearlist.core.featureslogic.BillDates
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillNames
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSplit
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.feature.bills.BillEditorForm.Person
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID

/**
 * The editor's form, its edit plan and its save (holiday plan M7, docs/plans/designs/M7-bills.md §5.4, §7.2): ports of iOS
 * `BillEditorFormTests` (ClearlistTests/BillEditorFormTests.swift) under the same names, as sentences, over a real in-memory
 * Room store.
 */
@RunWith(AndroidJUnit4::class)
class BillEditorFormTest {
    private val room = BillRoom()
    private val store get() = room.store

    @After
    fun tearDown() = room.close()

    private fun opened(bill: BillSnapshot): BillEditorForm = BillEditorForm.of(bill, BillNames(), locale = GB)

    private suspend fun current(bill: BillSnapshot): BillSnapshot = checkNotNull(store.bill(bill.id))

    private fun BillEditorForm.withLine(
        index: Int,
        change: (BillEditorForm.Line) -> BillEditorForm.Line,
    ): BillEditorForm = copy(lines = lines.mapIndexed { i, line -> if (i == index) change(line) else line })

    private inline fun <reified T : Throwable> refuses(block: () -> Unit): T {
        try {
            block()
        } catch (error: Throwable) {
            if (error is T) return error
            throw error
        }
        fail("expected ${T::class.simpleName}")
        throw IllegalStateException()
    }

    // B1: only the user's own changes

    @Test
    fun `an edit applies only the users own changes`() =
        runTest {
            val bill = room.makeBill()
            var form = opened(bill)
            // Meanwhile another manager adds a line and changes the tip.
            store.addLine(BillDraft.Line(name = "Tiramisu", quantity = 1, totalMinor = 700), bill.id)
            store.update(current(bill).copy(tip = BillMath.Extra(500, BillSplit.EQUAL)))
            form = form.copy(merchant = "Dishoom Shoreditch")

            val plan = form.plan(current(bill), GB)
            assertEquals(
                "one header change, nothing else",
                listOf(BillEditPlan.Step.Header(listOf(BillHeaderChange.Merchant("Dishoom Shoreditch")))),
                plan.steps,
            )
            val outcome = form.save(store, bill.id, GB)
            assertTrue(outcome.skipped.isEmpty())
            val saved = current(bill)
            assertEquals("Dishoom Shoreditch", saved.merchant)
            assertTrue("their line stays", "Tiramisu" in saved.lines.map { it.name })
            assertEquals("their tip stays", BillMath.Extra(500, BillSplit.EQUAL), saved.tip)
            assertEquals(3, saved.lines.size)
        }

    @Test
    fun `lines are edited field by field`() =
        runTest {
            val bill = room.makeBill()
            val pasta = bill.lines[0]
            val form = opened(bill).withLine(0) { it.copy(name = "Linguine") }
            // Someone else changes Pasta's price; the user renames it.
            store.updateLine(pasta.copy(totalMinor = 1400), bill.id)
            val plan = form.plan(current(bill), GB)
            assertEquals(listOf(BillEditPlan.Step.UpdateLine(pasta.id, BillLineChange(name = "Linguine"))), plan.steps)
            form.save(store, bill.id, GB)
            val saved = checkNotNull(current(bill).line(pasta.id))
            assertTrue("their price stays, my name lands", saved.name == "Linguine" && saved.totalMinor == 1400L)
        }

    @Test
    fun `an edit to a line someone deleted is skipped with an explanation`() =
        runTest {
            val bill = room.makeBill()
            val form = opened(bill).withLine(0) { it.copy(totalText = "13.00") }.copy(merchant = "Dishoom Soho")
            store.removeLine(bill.lines[0].id, bill.id)
            val outcome = form.save(store, bill.id, GB)
            assertEquals(listOf("“Pasta” was removed by someone else, so your change to it was skipped."), outcome.skipped)
            val saved = current(bill)
            assertEquals("not brought back", listOf("Wine"), saved.lines.map { it.name })
            assertEquals("Dishoom Soho", saved.merchant)
        }

    @Test
    fun `a line the user removed goes and one someone else added stays`() =
        runTest {
            val bill = room.makeBill()
            var form = opened(bill)
            store.addLine(BillDraft.Line(name = "Tiramisu", quantity = 1, totalMinor = 700), bill.id)
            form =
                form.copy(
                    lines =
                        form.lines.filter { it.name != "Wine" } + BillEditorForm.Line(name = "Naan", quantity = 1, totalText = "3.00"),
                )
            form.save(store, bill.id, GB)
            assertEquals(setOf("Pasta", "Tiramisu", "Naan"), current(bill).lines.map { it.name }.toSet())
        }

    @Test
    fun `people are added and removed only by the users changes`() =
        runTest {
            val bill = room.makeBill()
            var form = opened(bill)
            val theirs =
                store.addParticipant(
                    com.mwbm.clearlist.core.featureslogic.BillPerson
                        .Guest("Ola"),
                    bill.id,
                )
            form = form.addingGuest("Kim").first
            form = form.copy(people = form.people.map { if (it.name == "Sam") it.copy(included = false) else it })
            val outcome = form.save(store, bill.id, GB)
            assertTrue(outcome.skipped.isEmpty())
            val names = current(bill).participants.mapNotNull { it.name }.sorted()
            assertEquals("Sam off, Kim on, Ola untouched", listOf("Kim", "Ola"), names)
            assertNotNull(current(bill).participant(theirs))
        }

    @Test
    fun `edit line sends only the fields changed there`() =
        runTest {
            val bill = room.makeBill()
            val wine = bill.lines[1]
            store.updateLine(wine.copy(name = "House Red"), bill.id)
            val edited = wine.copy(totalMinor = 3200, unitPriceMinor = null)
            BillLineChange.save(wine, edited, bill.id, store)
            val saved = checkNotNull(current(bill).line(wine.id))
            assertTrue("their rename stays, my price lands", saved.name == "House Red" && saved.totalMinor == 3200L)
            store.removeLine(wine.id, bill.id)
            try {
                BillLineChange.save(wine, edited, bill.id, store)
                fail("expected the line to be reported removed")
            } catch (error: BillEditError.LineRemoved) {
                assertEquals("Wine", error.name)
            }
        }

    // S3: checked whole, in order, and resumable

    @Test
    fun `the whole edit is checked before anything is applied`() =
        runTest {
            val bill = room.makeBill()
            val wine = bill.lines[1]
            val me = checkNotNull(store.myParticipantId(bill))
            store.setClaim(2 * UNIT, wine.id, me, bill.id)

            // A quantity below the claims.
            var form = opened(bill).copy(merchant = "Changed").withLine(1) { it.copy(quantity = 1) }
            try {
                form.save(store, bill.id, GB)
                fail("expected unclaim first")
            } catch (error: BillStoreError.UnclaimFirst) {
                assertEquals("Wine", error.line)
            }
            assertEquals("nothing was applied first", "Dishoom", current(bill).merchant)

            // Past the 10⁹ bound.
            form = opened(bill).copy(merchant = "Changed").withLine(0) { it.copy(totalText = "10000000.00") }
            refuses<BillStoreError.TooLarge> { runBlockingSave(form, bill) }
            assertEquals("Dishoom", current(bill).merchant)

            // Past 300 lines.
            form = opened(bill).copy(merchant = "Changed")
            form =
                form.copy(lines = form.lines + (0 until 300).map { BillEditorForm.Line(name = "L$it", quantity = 1, totalText = "1.00") })
            refuses<BillStoreError.TooManyLines> { runBlockingSave(form, bill) }
            assertEquals(2, current(bill).lines.size)

            // Past 50 people.
            form = opened(bill)
            for (index in 0 until 50) form = form.addingGuest("G$index").first
            refuses<BillStoreError.TooManyPeople> { runBlockingSave(form, bill) }
            assertEquals(2, current(bill).participants.size)

            // A discount over the lines.
            form = opened(bill).copy(discountText = "100.00")
            refuses<BillEditError.DiscountTooBig> { runBlockingSave(form, bill) }
            assertEquals(0L, current(bill).discount.amountMinor)
        }

    private fun runBlockingSave(
        form: BillEditorForm,
        bill: BillSnapshot,
    ) = kotlinx.coroutines.runBlocking { form.save(store, bill.id, GB) }

    @Test
    fun `steps run in an order where every state is valid`() =
        runTest {
            val bill = room.makeBill()
            val pasta = bill.lines[0].id
            val wine = bill.lines[1].id
            store.update(bill.copy(discount = BillMath.Extra(3800, BillSplit.PRO_RATA)))

            // Discount and Pasta go down, Wine goes up: the discount first (it depends on the lines), then the decrease, then the increase.
            var form = opened(current(bill))
            form =
                form.copy(discountText = "10.00").withLine(0) { it.copy(totalText = "9.00") }.withLine(1) { it.copy(totalText = "35.00") }
            val sam = form.people.first { it.name == "Sam" }
            form = form.copy(people = form.people.map { if (it === sam) it.copy(included = false) else it })
            form = form.addingGuest("Kim").first
            val steps = form.plan(current(bill), GB).steps
            assertEquals(
                listOf(
                    BillEditPlan.Step.RemovePerson(checkNotNull(sam.participantId)),
                    BillEditPlan.Step.AddPerson(Person.Key.Guest("Kim")),
                    BillEditPlan.Step.Header(listOf(BillHeaderChange.ExtraAmount(BillExtraKind.DISCOUNT, 1000))),
                    BillEditPlan.Step.UpdateLine(pasta, BillLineChange(totalMinor = 900)),
                    BillEditPlan.Step.UpdateLine(wine, BillLineChange(totalMinor = 3500, unitPrice = BillLineChange.UnitPrice(null))),
                ),
                steps,
            )

            // A discount that rises waits for the lines that rise.
            val rising = opened(current(bill)).copy(discountText = "45.00").withLine(1) { it.copy(totalText = "40.00") }
            assertEquals(
                listOf(
                    BillEditPlan.Step.UpdateLine(wine, BillLineChange(totalMinor = 4000, unitPrice = BillLineChange.UnitPrice(null))),
                    BillEditPlan.Step.Header(listOf(BillHeaderChange.ExtraAmount(BillExtraKind.DISCOUNT, 4500))),
                ),
                rising.plan(current(bill), GB).steps,
            )
        }

    /**
     * The plan's "lowered totals first" (UtilitiesBillEditPlan.swift, the `updates.sort`): near the 10⁹ bound a raised line that
     * comes first in the form must wait for the lowered one after it. Without the sort the edit is refused as too large.
     */
    @Test
    fun `a raised line before a lowered one near the bound saves`() =
        runTest {
            val bill =
                store.create(
                    BillDraft(
                        currency = "GBP",
                        lines =
                            listOf(
                                BillDraft.Line(name = "Banquet", quantity = 1, totalMinor = 500_000_000),
                                BillDraft.Line(name = "Wine", quantity = 1, totalMinor = 499_000_000),
                            ),
                    ),
                    null,
                    listOf(com.mwbm.clearlist.core.featureslogic.BillPerson.Me),
                    null,
                    com.mwbm.clearlist.core.featureslogic.BillMode.PAY_AT_TABLE,
                )
            // Banquet goes up by 100 000.00, Wine down by 100 000.00: 999 000 000 before and after, but 1 099 000 000 in between.
            val form =
                opened(current(bill)).withLine(0) { it.copy(totalText = "6000000.00") }.withLine(1) { it.copy(totalText = "3990000.00") }
            val steps = form.plan(current(bill), GB).steps
            assertEquals(
                "the lowered line is updated first",
                listOf(bill.lines[1].id, bill.lines[0].id),
                steps.filterIsInstance<BillEditPlan.Step.UpdateLine>().map { it.line },
            )
            form.save(store, bill.id, GB)
            assertEquals(listOf(600_000_000L, 399_000_000L), current(bill).lines.map { it.totalMinor })
        }

    @Test
    fun `saving again after a failure carries on without duplicates`() =
        runTest {
            val bill = room.makeBill()
            val flaky = FlakyBillStore(store)
            var form = opened(bill).addingGuest("Kim").first.copy(merchant = "Dishoom Soho")
            form = form.withLine(0) { it.copy(totalText = "13.00") }
            form = form.copy(lines = form.lines + BillEditorForm.Line(name = "Naan", quantity = 1, totalText = "3.00"))
            flaky.failOnce += "updateLine"
            try {
                form.save(flaky, bill.id, GB) { form = it }
                fail("expected the flaky store to fail")
            } catch (_: FlakyBillStore.Failure) {
            }
            val half = current(bill)
            assertTrue(half.participants.count { it.name == "Kim" } == 1 && half.merchant == "Dishoom Soho")
            assertNotNull("the new place's id is written back into the form", form.people.first { it.name == "Kim" }.participantId)

            val retry = form.plan(half, GB)
            assertEquals("only what is left: ${retry.steps}", 2, retry.steps.size)
            form.save(flaky, bill.id, GB) { form = it }
            val done = current(bill)
            assertEquals("Kim isn't added twice", 1, done.participants.count { it.name == "Kim" })
            assertEquals(1, done.lines.count { it.name == "Naan" })
            assertEquals(1300L, done.lines.first { it.name == "Pasta" }.totalMinor)
            // A third Save has nothing left to do.
            assertTrue(form.plan(done, GB).isEmpty)
        }

    // S7: two guests with one name

    @Test
    fun `two guests with one name stay two people in the editor`() =
        runTest {
            val bill = room.makeBill()
            val second =
                store.addParticipant(
                    com.mwbm.clearlist.core.featureslogic.BillPerson
                        .Guest("Sam"),
                    bill.id,
                )
            val saved = current(bill)
            var form = opened(saved)
            assertEquals(
                "keys",
                form.people.size,
                form.people
                    .map { it.key }
                    .toSet()
                    .size,
            )
            assertEquals(2, form.people.count { it.isGuest })
            // Take the second Sam off: the first stays, and the right place is removed.
            form = form.copy(people = form.people.map { if (it.participantId == second) it.copy(included = false) else it })
            form.save(store, bill.id, GB)
            val after = current(bill)
            assertTrue(after.participant(second) == null && after.participants.count { it.name == "Sam" } == 1)
            // The payer resolves to the right Sam.
            var paying = opened(current(bill))
            val first = paying.people.first { it.isGuest }
            paying = paying.copy(payer = first.key)
            paying.save(store, bill.id, GB)
            assertEquals(first.participantId, current(bill).payerParticipantId)
        }

    // N7

    @Test
    fun `amounts past the bound show the bound and more than 300 lines cant be saved`() {
        var form = BillEditorForm.of(BillDraft(currency = "GBP"), listOf(Person(Person.Key.Me, "You")), GB)
        form = form.copy(lines = listOf(BillEditorForm.Line(name = "A", quantity = 1, totalText = "10000000.01")), tipText = "10000000")
        form = form.clampingOversizedAmounts(GB)
        assertEquals("shows what is used", "10000000.00", form.lines[0].totalText)
        assertEquals("exactly the bound is left as typed", "10000000", form.tipText)
        assertEquals(1_000_000_000L, form.minor(form.lines[0].totalText, GB))

        form = form.copy(lines = (0 until 301).map { BillEditorForm.Line(name = "L$it", quantity = 1, totalText = "1.00") })
        assertTrue(form.hasTooManyLines && !form.canSave(GB))
        form = form.copy(lines = form.lines.dropLast(1))
        // M8 §2.9 (iOS BillEditorFormTests.swift:366-373): the tip left at the bound and £300.00 of lines pass the gross cap
        // (Σ lines + service + tip + tax ≤ 1,000,000,000), so that bill can't be saved; with the gross total at the bound, or
        // no tip, 300 lines can.
        assertTrue(!form.hasTooManyLines && BillMath.Problem.TooLarge in form.problems(GB) && !form.canSave(GB))
        form = form.copy(tipText = "9999700")
        assertTrue("the gross total is exactly the bound", form.billTotal(GB) == 1_000_000_000L && form.canSave(GB))
        form = form.copy(tipText = "0")
        assertTrue(!form.hasTooManyLines && form.canSave(GB))
    }

    @Test
    fun `the date picker starts in 1970`() {
        assertEquals("1970-01-01", BillDates.string(BillDates.EARLIEST))
        assertNull(BillDates.string(BillDates.EARLIEST.minusDays(2)))
        assertEquals(LocalDate.of(2026, 11, 7), BillDates.date("2026-11-07"))
    }

    // Port of BillPresentationTests

    @Test
    fun `amounts are edited as plain text`() {
        assertEquals("12.50", BillAmountText.plain(1250, "GBP", GB))
        assertEquals("12,50", BillAmountText.plain(1250, "EUR", java.util.Locale.GERMANY))
        assertEquals("1500", BillAmountText.plain(1500, "JPY", GB))
        assertEquals("", BillAmountText.plain(0, "GBP", GB, blankZero = true))
        assertEquals("0.05", BillAmountText.plain(5, "GBP", GB))
        assertEquals("1.234", BillAmountText.plain(1234, "KWD", GB))
    }

    @Test
    fun `the editor form round trips a draft`() {
        val line = BillDraft.Line(name = "Wine", quantity = 2, unitPriceMinor = 1500, totalMinor = 3000)
        val draft =
            BillDraft(
                currency = "GBP",
                merchant = "Dishoom",
                billDate = "2026-11-07",
                lines = listOf(line),
                service = BillMath.Extra(420, BillSplit.EQUAL),
                tip = BillMath.Extra(100, BillSplit.PRO_RATA),
                taxIncludedMinor = 1640,
                receiptTotalMinor = 3520,
            )
        val form = BillEditorForm.of(draft, listOf(Person(Person.Key.Me, "You")), GB)
        assertEquals("30.00", form.lines[0].totalText)
        assertEquals("4.20", form.serviceText)
        assertEquals("", form.taxText)
        val back = form.draft(GB)
        assertEquals(
            draft.copy(lines = listOf(line.copy(id = form.lines[0].id)), currencyFromReceipt = false),
            back.copy(lines = back.lines),
        )
        // A price of one that no longer adds up is dropped.
        val changed = form.withLine(0) { it.copy(totalText = "31.00") }.draft(GB)
        assertNull(changed.lines[0].unitPriceMinor)
    }

    @Test
    fun `the editor form totals and warnings`() {
        var form = BillEditorForm.of(BillDraft(currency = "GBP", receiptTotalMinor = 5000), listOf(Person(Person.Key.Me, "You")), GB)
        form =
            form.copy(
                lines =
                    listOf(
                        BillEditorForm.Line(name = "A", quantity = 1, totalText = "10.00"),
                        BillEditorForm.Line(name = "", quantity = 1, totalText = "99.00"),
                    ),
            )
        assertEquals("unnamed lines don't count", 1000L, form.linesTotal(GB))
        assertEquals(1000L, form.billTotal(GB))
        assertTrue(form.problems(GB).any { it is BillMath.Problem.TotalMismatch })
        form = form.copy(tipText = "abc")
        assertFalse("an amount that isn't one blocks Save", form.canSave(GB))
        form = form.copy(tipText = "1.00", discountText = "50.00")
        assertTrue(BillMath.Problem.DiscountExceedsItems in form.problems(GB))
    }

    @Test
    fun `the editor form keeps people and the payer`() {
        var form =
            BillEditorForm.of(
                BillDraft(currency = "GBP"),
                listOf(Person(Person.Key.Me, "You"), Person(Person.Key.Member("sam-id"), "Sam")),
                GB,
            )
        assertEquals(Person.Key.Me, form.effectivePayer)
        form = form.copy(payer = Person.Key.Member("sam-id"))
        assertEquals(Person.Key.Member("sam-id"), form.effectivePayer)
        // The payer falls back to You when toggled off.
        form = form.copy(people = form.people.map { if (it.name == "Sam") it.copy(included = false) else it })
        assertEquals(Person.Key.Me, form.effectivePayer)
        // A guest by an existing guest's name (any case) is the same person.
        form = form.addingGuest("  Kim ").first
        val (again, added) = form.addingGuest("kim")
        assertFalse(added)
        assertEquals(1, again.people.count { it.isGuest })
        // Guest names are bounded at 60 and an empty one isn't added.
        assertEquals(
            60,
            form
                .addingGuest("x".repeat(80))
                .first.people
                .last()
                .name.length,
        )
        assertFalse(form.addingGuest("   ").second)
        assertEquals(
            listOf(
                com.mwbm.clearlist.core.featureslogic.BillPerson.Me,
                com.mwbm.clearlist.core.featureslogic.BillPerson
                    .Guest("Kim"),
            ),
            form.billPeople,
        )
    }

    @Test
    fun `the editor form opens a saved bill`() =
        runTest {
            val bill = room.makeBill()
            store.setClaim(UNIT, bill.lines[0].id, bill.participants[1].id, bill.id)
            val form = opened(current(bill))
            assertEquals(listOf("You", "Sam"), form.people.map { it.name })
            assertTrue(form.people[1].hasClaims && !form.people[0].hasClaims)
            assertTrue(form.people[1].isSavedGuest)
            assertEquals(Person.Key.Me, form.payer)
            assertNotNull(form.baseline)
            assertEquals(LocalDate.of(2026, 11, 7), form.date)
            // Nothing changed: nothing to save.
            assertTrue(form.plan(current(bill), GB).isEmpty)
        }

    @Test
    fun `a demoted manager claims for themselves again`() =
        runTest {
            val bill = room.makeBill()
            val me = checkNotNull(store.myParticipantId(bill))
            val sam = bill.participants.first { it.isGuest }.id
            assertEquals(sam, BillClaimTarget.resolve(sam, true, bill, me))
            assertEquals(me, BillClaimTarget.resolve(sam, false, bill, me))
            assertEquals(me, BillClaimTarget.resolve(UUID.randomUUID(), true, bill, me))
            assertEquals(me, BillClaimTarget.resolve(null, true, bill, me))
        }

    /**
     * When the AI read of a bill fails and OCR reads it instead, the scan screen shows the bill reader's refusal as the server
     * wrote it (it is already written for people), not as "Supabase error 422: …"; an account being deleted still reads as
     * its own sentence (iOS `BillScanService.fallbackMessage(for:)`).
     */
    @Test
    fun `the scan fallback is the plain server message`() {
        val plain = BillScanner.fallbackMessage(SupabaseError.Http(422, "This bill is too large to split."))
        assertEquals("This bill is too large to split.", plain)
        assertFalse(plain.startsWith("Supabase error"))
        val locked = BillScanner.fallbackMessage(SupabaseError.Http(403, SupabaseError.ACCOUNT_UNAVAILABLE))
        assertEquals(SupabaseError.ACCOUNT_UNAVAILABLE_MESSAGE, locked)
    }
}

package com.mwbm.clearlist.feature.bills

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.BillStore
import com.mwbm.clearlist.core.data.BillSyncError
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillWords
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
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
import java.util.UUID

/**
 * The review of the M7 screens (docs M7 review B1, S1, S4-S5, N1, N4, N8, N10, N11 and the surviving mutants M8 and M10): each
 * test is what iOS does, so it fails on the code the review found.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class BillReviewFixesTest {
    private lateinit var room: BillRoom

    @After
    fun tearDown() {
        if (::room.isInitialized) room.close()
        Dispatchers.resetMain()
    }

    private fun TestScope.setUp(): FakeBillEnvironment {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        room = BillRoom(StandardTestDispatcher(testScheduler))
        return FakeBillEnvironment(room.store, myUserId = "me-id")
    }

    private fun tea() = BillDraft(currency = "GBP", lines = listOf(BillDraft.Line(name = "Tea", quantity = 1, totalMinor = 250)))

    private fun TestScope.newEditor(
        env: FakeBillEnvironment,
        list: UUID = UUID.randomUUID(),
    ): BillEditorViewModel {
        val vm = BillEditorViewModel(BillEditorRequest.New(tea(), BillScope(list, false)), env)
        vm.start(BillWords.ENGLISH)
        runCurrent()
        return vm
    }

    // B1: Save Bill pressed twice

    @Test
    fun `two quick taps on Save Bill make one bill`() =
        runTest {
            val env = setUp()
            val list = UUID.randomUUID()
            val vm = newEditor(env, list)
            vm.save()
            vm.save()
            runCurrent()
            val bills = room.store.bills(list)
            assertEquals("bills=${bills.size} lines=${bills.map { b -> b.lines.map { it.id } }}", 1, bills.size)
            assertEquals("the one bill keeps its line", 1, bills[0].lines.size)
        }

    @Test
    fun `a tap on Save Bill after the bill was saved makes no second bill`() =
        runTest {
            val env = setUp()
            val list = UUID.randomUUID()
            val vm = newEditor(env, list)
            assertTrue(vm.state.value.canSave)
            vm.save()
            runCurrent()
            assertNotNull(vm.state.value.saved)
            assertFalse("Save is off once the bill is saved, while the sheet slides away", vm.state.value.canSave)
            vm.save()
            runCurrent()
            assertEquals(1, room.store.bills(list).size)
        }

    @Test
    fun `Save Bill is off while a save runs`() =
        runTest {
            setUp()
            val bill = room.makeBill()
            val gated = GatedStore(room.store)
            val vm =
                BillEditorViewModel(BillEditorRequest.Edit(BillRef(bill.id, null, false)), FakeBillEnvironment(gated, myUserId = "me-id"))
            vm.start(BillWords.ENGLISH)
            runCurrent()
            vm.addGuest("Kim")
            vm.save()
            runCurrent()
            assertTrue(vm.state.value.saving)
            assertFalse(vm.state.value.canSave)
            gated.gate.complete(Unit)
            runCurrent()
            assertFalse(vm.state.value.saving)
            assertEquals(1, checkNotNull(room.store.bill(bill.id)).participants.count { it.name == "Kim" })
        }

    // N10: typing while a save runs

    @Test
    fun `typing while an edit saves isn't overwritten by the form the save landed`() =
        runTest {
            setUp()
            val bill = room.makeBill()
            val gated = GatedStore(room.store)
            val vm =
                BillEditorViewModel(BillEditorRequest.Edit(BillRef(bill.id, null, false)), FakeBillEnvironment(gated, myUserId = "me-id"))
            vm.start(BillWords.ENGLISH)
            runCurrent()
            vm.addGuest("Kim")
            vm.save()
            runCurrent()
            vm.edit { it.copy(merchant = "Typed during the save") }
            gated.gate.complete(Unit)
            runCurrent()
            val form = vm.state.value.form
            assertEquals("Typed during the save", form.merchant)
            assertNotNull("the save's own work is kept: Kim is on the bill now", form.people.first { it.name == "Kim" }.participantId)
        }

    // N8: guest suggestions

    @Test
    fun `guest suggestions are read once after the last keystroke, and the newest read wins`() =
        runTest {
            val env = setUp()
            env.household = listOf("Ola")
            val vm = newEditor(env)
            assertEquals(listOf("Ola"), vm.state.value.suggestions)
            val reads = env.householdReads
            env.household = listOf("Ola", "Kim")
            repeat(5) { i -> vm.edit { it.copy(merchant = "Dishoom $i") } }
            runCurrent()
            assertEquals("no read per keystroke", reads, env.householdReads)
            assertEquals(listOf("Ola"), vm.state.value.suggestions)
            advanceTimeBy(300)
            runCurrent()
            assertEquals("one read for the five keystrokes", reads + 1, env.householdReads)
            assertEquals(listOf("Ola", "Kim"), vm.state.value.suggestions)
        }

    // S1 and M8: refusals

    private fun TestScope.claimScreen(
        env: FakeBillEnvironment,
        list: UUID,
        bill: BillSnapshot,
    ): BillClaimViewModel {
        val vm = BillClaimViewModel(BillRef(bill.id, list, true), env)
        runCurrent()
        return vm
    }

    @Test
    fun `a refusal that arrives after the claim screen closed is not cleared unseen`() =
        runTest {
            val env = setUp()
            val bill = room.makeBill()
            val list = UUID.randomUUID()
            val closed = claimScreen(env, list, bill)
            closed.setShowing(false) // the screen's composition ended
            runCurrent()
            val refusal = BillSyncError(list, bill.id, "You can't change this bill.")
            env.refused.value = refusal
            runCurrent()
            assertTrue("cleared unseen by a screen that is gone: ${env.cleared}", env.cleared.isEmpty())
            assertEquals("kept for the next bill screen", refusal, env.refused.value)
            assertNull(closed.state.value.toast)
            // The next screen for the bill shows it, as iOS's `initial: true` does.
            val next = claimScreen(env, list, bill)
            assertEquals("You can't change this bill.", next.state.value.toast)
            assertEquals(listOf(refusal), env.cleared)
        }

    @Test
    fun `another bill's refusal waits for its own screen`() =
        runTest {
            val env = setUp()
            val bill = room.makeBill()
            val list = UUID.randomUUID()
            val vm = claimScreen(env, list, bill)
            env.refused.value = BillSyncError(list, UUID.randomUUID(), "Someone already claimed the rest of Wine.")
            runCurrent()
            assertNull("not this bill's", vm.state.value.toast)
            assertTrue(env.cleared.isEmpty())
            env.refused.value = BillSyncError(list, bill.id, "You can't change this bill.")
            runCurrent()
            assertEquals("You can't change this bill.", vm.state.value.toast)
        }

    @Test
    fun `a refusal while Share Among or Everyone's Totals is open is explained there, not under it`() =
        runTest {
            val env = setUp()
            val bill = room.makeBill()
            val list = UUID.randomUUID()
            val vm = claimScreen(env, list, bill)
            vm.setAlertSheetOpen(true)
            env.refused.value = BillSyncError(list, bill.id, "You can't change this bill.")
            runCurrent()
            assertEquals("You can't change this bill.", vm.state.value.alert)
            assertNull(vm.state.value.toast)
            assertEquals(1, env.cleared.size)
            vm.dismissAlert()
            runCurrent()
            assertNull(vm.state.value.alert)
        }

    @Test
    fun `a refusal while the editor is open waits for it`() =
        runTest {
            val env = setUp()
            val bill = room.makeBill()
            val list = UUID.randomUUID()
            val vm = claimScreen(env, list, bill)
            vm.setSheetsOpen(true)
            env.refused.value = BillSyncError(list, bill.id, "You can't change this bill.")
            runCurrent()
            assertNull(vm.state.value.toast)
            assertTrue(env.cleared.isEmpty())
            vm.setSheetsOpen(false)
            runCurrent()
            assertEquals("You can't change this bill.", vm.state.value.toast)
        }

    // M10: joining

    /** A member of a shared list who isn't on the bill yet: [myParticipantId] is null until [addParticipant] adds them. */
    private class JoiningStore(
        private val inner: BillStore,
    ) : BillStore by inner {
        var joined: UUID? = null
        val joins = mutableListOf<BillPerson>()

        override fun myParticipantId(bill: BillSnapshot): UUID? = joined

        override suspend fun addParticipant(
            person: BillPerson,
            bill: UUID,
        ): UUID {
            joins += person
            return checkNotNull(inner.myParticipantId(checkNotNull(inner.bill(bill)))).also { joined = it }
        }
    }

    @Test
    fun `a non-member's first tap joins the bill through addParticipant Me`() =
        runTest {
            setUp()
            val bill = room.makeBill()
            val store = JoiningStore(room.store)
            val vm = BillClaimViewModel(BillRef(bill.id, null, false), FakeBillEnvironment(store, myUserId = "me-id"))
            runCurrent()
            assertNull("not on the bill yet", vm.state.value.myParticipantId)
            vm.tap(bill.lines[0].id)
            runCurrent()
            assertEquals("the first tap joined as you", listOf<BillPerson>(BillPerson.Me), store.joins)
            val joined = checkNotNull(store.joined)
            assertEquals(UNIT, checkNotNull(room.store.bill(bill.id)).parts(joined, bill.lines[0].id))
            vm.tap(bill.lines[1].id)
            runCurrent()
            assertEquals("later taps don't join again", 1, store.joins.size)
        }

    // N4 and N11

    @Test
    fun `each change that goes through counts for the selection haptic, and a refused one does not`() =
        runTest {
            val env = setUp()
            val bill = room.makeBill()
            val vm = BillClaimViewModel(BillRef(bill.id, null, false), env)
            runCurrent()
            assertEquals(0, vm.state.value.revision)
            vm.tap(bill.lines[0].id)
            runCurrent()
            assertEquals(1, vm.state.value.revision)
            vm.tap(UUID.randomUUID()) // a line that isn't there
            runCurrent()
            assertEquals("a failure shows a toast instead", 1, vm.state.value.revision)
            assertNotNull(vm.state.value.toast)
        }

    @Test
    fun `a rotation doesn't pull the list's bills again`() =
        runTest {
            val env = setUp()
            val bill = room.makeBill()
            val list = UUID.randomUUID()
            val vm = claimScreen(env, list, bill)
            vm.shown()
            vm.shown() // the screen's composition came back after a rotation
            assertEquals(listOf(list), env.opened)
            val bills = BillsListViewModel(BillsScope.OfList(BillScope(list, true)), env)
            bills.shown()
            bills.shown()
            assertEquals(listOf(list, list), env.opened)
        }

    // Seams review S1: a trip screen's Bills sheet (iOS `BillsListView.Scope.trip`).

    private suspend fun BillRoom.makeBillOn(
        list: UUID,
        merchant: String,
    ): BillSnapshot =
        store.create(
            BillDraft(currency = "GBP", merchant = merchant, lines = listOf(BillDraft.Line(name = "Tea", quantity = 1, totalMinor = 250))),
            list,
            listOf(BillPerson.Me),
            BillPerson.Me,
            com.mwbm.clearlist.core.featureslogic.BillMode.ONE_PAID,
        )

    @Test
    fun `a trip's bills list is a section per list that has bills, in the scope's order, headed by the list's name`() =
        runTest {
            val env = setUp()
            val trip = UUID.randomUUID()
            val rome = UUID.randomUUID()
            val naples = UUID.randomUUID()
            room.makeBillOn(naples, "Pizzeria")
            room.makeBillOn(trip, "Airport café")
            val lists =
                listOf(
                    com.mwbm.clearlist.feature.listdetail
                        .BillListName(trip, "Italy"),
                    com.mwbm.clearlist.feature.listdetail
                        .BillListName(rome, "Rome"),
                    com.mwbm.clearlist.feature.listdetail
                        .BillListName(naples, "Naples"),
                )
            val vm = BillsListViewModel(BillsScope.OfTrip(BillScope(trip, false), lists), env)
            val state = vm.state.first { it.loaded && it.rows.size == 2 }
            // Rome has no bills, so no section; the trip's own comes first.
            assertEquals(listOf("Italy", "Naples"), state.sections.map { it.title })
            assertEquals(listOf("Airport café"), state.sections[0].rows.map { it.bill.merchant })
            assertEquals(listOf("Pizzeria"), state.sections[1].rows.map { it.bill.merchant })
            assertEquals(2, state.rows.size)
            // New bills go on the node, whose people name them.
            assertTrue(state.canCreate)
        }

    @Test
    fun `a trip's bills list over one list is a plain list, and a shared one pulls every list of its scope`() =
        runTest {
            val env = setUp()
            val stop = UUID.randomUUID()
            val other = UUID.randomUUID()
            room.makeBillOn(stop, "Trattoria")
            val one =
                BillsListViewModel(
                    BillsScope.OfTrip(
                        BillScope(stop, false),
                        listOf(
                            com.mwbm.clearlist.feature.listdetail
                                .BillListName(stop, "Rome"),
                        ),
                    ),
                    env,
                )
            val state = one.state.first { it.loaded && it.rows.isNotEmpty() }
            assertTrue("no sections over one list", state.sections.isEmpty())
            val shared =
                BillsListViewModel(
                    BillsScope.OfTrip(
                        BillScope(stop, true),
                        listOf(
                            com.mwbm.clearlist.feature.listdetail
                                .BillListName(stop, "Rome"),
                            com.mwbm.clearlist.feature.listdetail
                                .BillListName(other, "Naples"),
                        ),
                    ),
                    env,
                )
            shared.shown()
            shared.shown()
            assertEquals(listOf(stop, other), env.opened)
        }
}

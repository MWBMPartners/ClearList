package com.mwbm.clearlist.feature.bills

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.BillStore
import com.mwbm.clearlist.core.data.BillSyncError
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillNames
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillRowContext
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillText
import com.mwbm.clearlist.core.featureslogic.offersSplitTheRest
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Someone who only claims: the bill's participant is theirs, and they manage nothing (a shared list's member). */
private class ClaimerStore(
    private val inner: BillStore,
) : BillStore by inner {
    override suspend fun canManage(bill: BillSnapshot): Boolean = false

    override suspend fun canClaim(
        participant: UUID,
        bill: BillSnapshot,
    ): Boolean = bill.isOpen && participant == inner.myParticipantId(bill)
}

/**
 * The claim screen's view model (holiday plan M7 §5.5, §8.3; iOS `BillClaimView`'s actions): a tap cycles up to the next whole
 * unit then back to none, Claim Part and the adjust actions step by whole units, Share Among and Split the Rest Evenly are the
 * managers', a closed bill only reads, and a refusal arrives as a toast.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class BillClaimViewModelTest {
    private lateinit var room: BillRoom

    @After
    fun tearDown() {
        if (::room.isInitialized) room.close()
        Dispatchers.resetMain()
    }

    private class Screen(
        val vm: BillClaimViewModel,
        val bill: BillSnapshot,
        val env: FakeBillEnvironment,
        val scope: TestScope,
    ) {
        val state get() = vm.state.value
        val current get() = checkNotNull(state.bill)
        val pasta get() = bill.lines[0].id
        val wine get() = bill.lines[1].id
        val me get() = bill.participants[0].id
        val sam get() = bill.participants[1].id

        fun parts(
            who: UUID,
            line: UUID,
        ): Long = current.parts(who, line)

        fun settle() = scope.runCurrent()
    }

    private suspend fun TestScope.screen(wrap: (BillStore) -> BillStore = { it }): Screen {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        room = BillRoom(StandardTestDispatcher(testScheduler))
        val bill = room.makeBill()
        val store = wrap(room.store)
        val env = FakeBillEnvironment(store)
        val vm = BillClaimViewModel(BillRef(bill.id, null, false), env)
        runCurrent()
        return Screen(vm, bill, env, this)
    }

    @Test
    fun `a tap claims one more up to the next whole unit then none`() =
        runTest {
            val s = screen()
            s.vm.tap(s.pasta)
            s.settle()
            assertEquals(UNIT, s.parts(s.me, s.pasta))
            s.vm.tap(s.pasta)
            s.settle()
            assertEquals("a tap at all of it unclaims", 0L, s.parts(s.me, s.pasta))
            // Two units: 1, 2, none.
            val seen = mutableListOf<Long>()
            repeat(3) {
                s.vm.tap(s.wine)
                s.settle()
                seen += s.parts(s.me, s.wine)
            }
            assertEquals(listOf(UNIT, 2 * UNIT, 0L), seen)
        }

    @Test
    fun `claim part takes a half a third or a quarter`() =
        runTest {
            val s = screen()
            s.vm.claimPart(s.pasta, 2)
            s.settle()
            assertEquals(UNIT / 2, s.parts(s.me, s.pasta))
            s.vm.claimPart(s.pasta, 3)
            s.settle()
            assertEquals(UNIT / 3, s.parts(s.me, s.pasta))
            s.vm.claimPart(s.pasta, 4)
            s.settle()
            assertEquals(UNIT / 4, s.parts(s.me, s.pasta))
        }

    @Test
    fun `increment and decrement step by whole units and never cycle`() =
        runTest {
            val s = screen()
            s.vm.claimPart(s.wine, 2)
            s.settle()
            s.vm.increment(s.wine)
            s.settle()
            assertEquals("half goes up to one", UNIT, s.parts(s.me, s.wine))
            s.vm.increment(s.wine)
            s.vm.increment(s.wine)
            s.settle()
            assertEquals("at all of it, increment stays", 2 * UNIT, s.parts(s.me, s.wine))
            s.vm.decrement(s.wine)
            s.settle()
            assertEquals(UNIT, s.parts(s.me, s.wine))
            s.vm.decrement(s.wine)
            s.vm.decrement(s.wine)
            s.settle()
            assertEquals(0L, s.parts(s.me, s.wine))
        }

    @Test
    fun `claim all takes what the others have not and unclaim gives it back`() =
        runTest {
            val s = screen()
            s.vm.setClaimingFor(s.sam)
            s.vm.claimPart(s.wine, 2)
            s.settle()
            s.vm.setClaimingFor(null)
            s.vm.claimAll(s.wine)
            s.settle()
            assertEquals(2 * UNIT - UNIT / 2, s.parts(s.me, s.wine))
            assertEquals(UNIT / 2, s.parts(s.sam, s.wine))
            s.vm.unclaim(s.wine)
            s.settle()
            assertEquals(0L, s.parts(s.me, s.wine))
        }

    @Test
    fun `a manager claims for the person chosen`() =
        runTest {
            val s = screen()
            assertTrue(s.state.manages)
            s.vm.setClaimingFor(s.sam)
            s.settle()
            assertEquals(s.sam, s.state.target)
            s.vm.tap(s.pasta)
            s.settle()
            assertEquals(UNIT, s.parts(s.sam, s.pasta))
            assertEquals(0L, s.parts(s.me, s.pasta))
        }

    @Test
    fun `a non manager claims for themselves whoever is chosen`() =
        runTest {
            val s = screen { ClaimerStore(it) }
            assertTrue(!s.state.manages)
            s.vm.setClaimingFor(s.sam)
            s.settle()
            assertEquals("the choice is ignored", s.me, s.state.target)
            s.vm.tap(s.pasta)
            s.settle()
            assertEquals(UNIT, s.parts(s.me, s.pasta))
            assertEquals(0L, s.parts(s.sam, s.pasta))
        }

    @Test
    fun `share among splits a line evenly between the people chosen`() =
        runTest {
            val s = screen()
            s.vm.shareAmong(s.wine, listOf(s.me, s.sam))
            s.settle()
            assertEquals(UNIT, s.parts(s.me, s.wine))
            assertEquals(UNIT, s.parts(s.sam, s.wine))
            assertNull("no refusal", s.state.toast)
        }

    @Test
    fun `split the rest evenly shares what is unclaimed and running it again changes nothing`() =
        runTest {
            val s = screen()
            s.vm.tap(s.pasta)
            s.settle()
            s.vm.splitTheRestEvenly()
            s.settle()
            val result = checkNotNull(s.current.result)
            assertEquals("everything is claimed", 0L, result.unclaimed.total)
            val before = s.current.claims.sortedBy { it.lineId.toString() + it.participantId }
            s.vm.splitTheRestEvenly()
            s.settle()
            assertEquals(before, s.current.claims.sortedBy { it.lineId.toString() + it.participantId })
        }

    @Test
    fun `a closed bill is read only and says so`() =
        runTest {
            val s = screen()
            s.vm.close()
            s.settle()
            assertTrue(!s.current.isOpen)
            s.vm.tap(s.pasta)
            s.settle()
            assertEquals(0L, s.parts(s.me, s.pasta))
            assertEquals("This bill is closed.", s.state.toast)
            s.vm.reopen()
            s.settle()
            s.vm.tap(s.pasta)
            s.settle()
            assertEquals(UNIT, s.parts(s.me, s.pasta))
        }

    @Test
    fun `a toast goes after three and a half seconds`() =
        runTest {
            val s = screen()
            s.vm.show("Hello")
            s.settle()
            assertEquals("Hello", s.state.toast)
            testScheduler.advanceTimeBy(3_400)
            s.settle()
            assertEquals("Hello", s.state.toast)
            testScheduler.advanceTimeBy(200)
            s.settle()
            assertNull(s.state.toast)
        }

    @Test
    fun `a refusal of this bills list is shown once and cleared`() =
        runTest {
            val s = screen()
            val list = UUID.randomUUID()
            val env = FakeBillEnvironment(room.store)
            val vm = BillClaimViewModel(BillRef(s.bill.id, list, false), env)
            runCurrent()
            val error = BillSyncError(list, s.bill.id, "You can't change this bill.")
            env.refused.value = error
            runCurrent()
            assertEquals("You can't change this bill.", vm.state.value.toast)
            assertEquals(listOf(error), env.cleared)
            // A sheet over the screen explains its own refusals: the toast waits.
            vm.setSheetsOpen(true)
            val second = BillSyncError(list, null, "Someone already claimed the rest of Wine.")
            env.refused.value = second
            runCurrent()
            assertEquals(listOf(error), env.cleared)
            vm.setSheetsOpen(false)
            runCurrent()
            assertEquals(listOf(error, second), env.cleared)
            // Another list's refusal isn't ours.
            env.refused.value = BillSyncError(UUID.randomUUID(), null, "elsewhere")
            runCurrent()
            assertEquals(2, env.cleared.size)
        }

    @Test
    fun `delete removes the bill`() =
        runTest {
            val s = screen()
            s.vm.deleteBill()
            s.settle()
            assertNull(s.state.bill)
            assertNull(room.store.bill(s.bill.id))
        }

    @Test
    fun `removing a line unclaims it and edit line changes only what was edited`() =
        runTest {
            val s = screen()
            s.vm.tap(s.wine)
            s.settle()
            val wine = s.current.line(s.wine)!!
            s.vm.saveLine(wine, wine.copy(totalMinor = 3200, unitPriceMinor = null))
            s.settle()
            assertEquals(3200L, s.current.line(s.wine)!!.totalMinor)
            s.vm.removeLine(s.wine)
            s.settle()
            assertNull(s.current.line(s.wine))
            assertTrue(s.current.claims.none { it.lineId == s.wine })
            // The sheet that read it and the bill it names: a vanished line is a toast, not a crash.
            s.vm.saveLine(wine, wine.copy(name = "Red"))
            s.settle()
            assertEquals("“Wine” was removed by someone else, so your change to it was skipped.", s.state.toast)
        }

    // M9.10: "I didn't have any" (iOS BillUITests.testHadNoneLeavesYouOutOfSplitTheRest, ViewsBillClaimView.swift:515-536)

    /** The device's user has no place on the bill until they join it (a member opening a shared bill the first time). */
    private class NotOnTheBillStore(
        inner: BillStore,
    ) : BillStore by inner {
        private val real = inner
        var joined = false

        override fun myParticipantId(bill: BillSnapshot): UUID? = if (joined) real.myParticipantId(bill) else null

        override suspend fun addParticipant(
            person: BillPerson,
            bill: UUID,
        ): UUID {
            joined = true
            return real.addParticipant(person, bill)
        }

        override suspend fun canManage(bill: BillSnapshot): Boolean = false
    }

    private suspend fun TestScope.wineAndPasta(): Screen {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        room = BillRoom(StandardTestDispatcher(testScheduler))
        val bill =
            room.store.create(
                BillDraft(
                    currency = "GBP",
                    merchant = "None",
                    lines =
                        listOf(
                            BillDraft.Line(name = "Pasta", quantity = 1, totalMinor = 1200),
                            BillDraft.Line(name = "Wine", quantity = 1, totalMinor = 3000),
                        ),
                ),
                null,
                listOf(
                    BillPerson.Me,
                    BillPerson.Guest("Sam"),
                ),
                BillPerson.Me,
                BillMode.ONE_PAID,
            )
        val env = FakeBillEnvironment(room.store)
        val vm = BillClaimViewModel(BillRef(bill.id, null, false), env)
        runCurrent()
        return Screen(vm, bill, env, this)
    }

    @Test
    fun `had none leaves you out of split the rest`() =
        runTest {
            val s = wineAndPasta()
            s.vm.setClaimingFor(s.sam)
            s.settle()
            assertTrue("a guest's place may be marked by the manager", s.state.canMark)
            s.vm.toggleNone(s.wine, isOn = false)
            s.settle()
            assertEquals(
                setOf(s.sam),
                s.current.hadNone
                    .map { it.participantId }
                    .toSet(),
            )
            val row = BillRowContext(s.current, BillNames(), GB)
            assertEquals(true, row.noneState(s.current.lines[1], s.sam, true)?.isOn)
            val sentences = BillSentences(ApplicationProvider.getApplicationContext<Context>().resources, GB)
            assertEquals("Sam didn't have any, 1 unclaimed", sentences.lineValue(row, s.current.lines[1], s.sam))
            assertTrue(BillText.offersSplitTheRest(s.current, manages = true))
            val message = sentences.splitRestMessage(s.current, s.current.result)
            assertTrue(message, "leaving out anyone who didn't have a line." in message)
            s.vm.splitTheRestEvenly()
            s.settle()
            s.vm.setClaimingFor(null)
            s.settle()
            val result = checkNotNull(s.current.result)
            assertEquals("You take the Wine Sam had none of, and share the Pasta", 3600L, result.shares.getValue(s.me).total)
            assertEquals(1200L - 600L, result.shares.getValue(s.sam).total)
            assertEquals(0L, result.unclaimed.total)
            assertEquals(UNIT, s.parts(s.me, s.wine))
        }

    @Test
    fun `toggling none again clears the mark`() =
        runTest {
            val s = wineAndPasta()
            s.vm.toggleNone(s.wine, isOn = false)
            s.settle()
            assertEquals(1, s.current.hadNone.size)
            s.vm.toggleNone(s.wine, isOn = true)
            s.settle()
            assertTrue(s.current.hadNone.isEmpty())
            assertNull("no refusal", s.state.toast)
        }

    @Test
    fun `the None control waits for the store's rule`() =
        runTest {
            val s = wineAndPasta()
            assertTrue("your own place on an open bill", s.state.canMark)
            s.vm.close()
            s.settle()
            assertTrue("a closed bill is read only", !s.state.canMark)
            s.vm.reopen()
            s.settle()
            assertTrue(s.state.canMark)
            val refusing =
                object : BillStore by room.store {
                    override suspend fun canMarkHadNone(
                        participant: UUID,
                        bill: BillSnapshot,
                    ): Boolean = false
                }
            val env = FakeBillEnvironment(refusing)
            val vm = BillClaimViewModel(BillRef(s.bill.id, null, false), env)
            runCurrent()
            assertTrue("the store says no (another member's place): no control", !vm.state.value.canMark)
        }

    @Test
    fun `a person not yet on the bill may mark when the bill is open and the server has the feature`() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            room = BillRoom(StandardTestDispatcher(testScheduler))
            val bill = room.makeBill()
            val store = NotOnTheBillStore(room.store)
            val env = FakeBillEnvironment(store)
            val shared = BillClaimViewModel(BillRef(bill.id, UUID.randomUUID(), true), env)
            runCurrent()
            assertNull("not on the bill", shared.state.value.target)
            assertTrue("a shared bill waits for the probe", !shared.state.value.canMark)
            env.extras.value = false
            runCurrent()
            assertTrue(!shared.state.value.canMark)
            env.extras.value = true
            runCurrent()
            assertTrue(shared.state.value.canMark)
            val personal = BillClaimViewModel(BillRef(bill.id, null, false), env)
            runCurrent()
            env.extras.value = null
            runCurrent()
            assertTrue("a personal bill never asks the server", personal.state.value.canMark)
            // Marking joins first, then marks the new place.
            val wine = bill.lines[1].id
            shared.toggleNone(wine, isOn = false)
            runCurrent()
            assertTrue(store.joined)
            val mine = checkNotNull(room.store.bill(bill.id))
            assertEquals(
                setOf(
                    mine.participants
                        .first {
                            it.kind == BillSnapshot.Participant.Kind.Me
                        }.id,
                ),
                mine.hadNone.map { it.participantId }.toSet(),
            )
        }

    @Test
    fun `a closed bill refuses the join and the mark with its own words`() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            room = BillRoom(StandardTestDispatcher(testScheduler))
            val bill = room.makeBill()
            room.store.close(bill.id)
            val store = NotOnTheBillStore(room.store)
            val vm = BillClaimViewModel(BillRef(bill.id, null, false), FakeBillEnvironment(store))
            runCurrent()
            vm.toggleNone(bill.lines[0].id, isOn = false)
            runCurrent()
            assertEquals("This bill is closed.", vm.state.value.toast)
            assertTrue("no place was added", !store.joined)
        }
}

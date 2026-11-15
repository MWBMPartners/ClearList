package com.mwbm.clearlist.feature.bills

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillWords
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.feature.bills.BillEditorForm.Person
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
import java.util.UUID

/**
 * The editor's view model (holiday plan M7 §5.4, §8.3; iOS `BillEditorView`): the form it opens with, validation before Save,
 * the removal question, guest suggestions, and the save of a new bill and of an edit with its note and its refusals.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class BillEditorViewModelTest {
    private lateinit var room: BillRoom

    @After
    fun tearDown() {
        if (::room.isInitialized) room.close()
        Dispatchers.resetMain()
    }

    private fun TestScope.env(configure: FakeBillEnvironment.() -> Unit = {}): FakeBillEnvironment {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        room = BillRoom(StandardTestDispatcher(testScheduler))
        return FakeBillEnvironment(room.store, myUserId = "me-id").apply(configure)
    }

    private fun draft() =
        BillDraft(
            currency = "GBP",
            source = BillSource.SCAN,
            currencyFromReceipt = false,
            merchant = "Dishoom",
            lines =
                listOf(
                    BillDraft.Line(name = "Pasta", quantity = 1, totalMinor = 1200),
                    BillDraft.Line(name = "Wine", quantity = 2, totalMinor = 3000),
                ),
        )

    private fun TestScope.newEditor(
        env: FakeBillEnvironment,
        draft: BillDraft = draft(),
        scope: BillScope = BillScope(null, false),
    ): BillEditorViewModel {
        val vm = BillEditorViewModel(BillEditorRequest.New(draft, scope, "AI unavailable"), env)
        vm.start(BillWords.ENGLISH)
        runCurrent()
        return vm
    }

    @Test
    fun `a new bill opens with you on it and the scan's note`() =
        runTest {
            val vm = newEditor(env())
            val state = vm.state.value
            assertTrue(state.loaded && state.isNew)
            assertEquals(listOf("You"), state.form.people.map { it.name })
            assertEquals("AI unavailable", state.aiFallbackMessage)
            assertEquals(2, state.form.lines.size)
            assertFalse("the currency was a guess", state.form.currencyFromReceipt)
        }

    @Test
    fun `a shared list's members start on the bill and a manual bill uses the device currency`() =
        runTest {
            val env =
                env {
                    members =
                        listOf(
                            ListShareMember("1", "l", "ME-ID", "owner", "Me"),
                            ListShareMember("2", "l", "SAM-ID", "editor", "Sam"),
                            ListShareMember("3", "l", "jo-id", "editor", null),
                        )
                }
            val vm = newEditor(env, BillDraft(currency = ""), BillScope(UUID.randomUUID(), true))
            val form = vm.state.value.form
            assertEquals(listOf("You", "Sam", "Member"), form.people.map { it.name })
            assertEquals(listOf(Person.Key.Me, Person.Key.Member("sam-id"), Person.Key.Member("jo-id")), form.people.map { it.key })
            assertEquals("GBP", form.currency)
        }

    @Test
    fun `save is off until there is a named line and every amount is an amount`() =
        runTest {
            val vm = newEditor(env(), BillDraft(currency = "GBP"))
            assertFalse(
                vm.state.value.form
                    .canSave(),
            )
            vm.edit { it.copy(lines = listOf(BillEditorForm.Line(name = "Tea", totalText = "2.50"))) }
            assertTrue(
                vm.state.value.form
                    .canSave(),
            )
            vm.edit { it.copy(tipText = "abc") }
            assertFalse(
                vm.state.value.form
                    .canSave(),
            )
            // An amount past the bound is replaced by the bound as it is typed.
            vm.edit { it.copy(tipText = "", lines = listOf(BillEditorForm.Line(name = "Tea", totalText = "10000000.50"))) }
            assertEquals(
                "10000000.00",
                vm.state.value.form.lines[0]
                    .totalText,
            )
        }

    @Test
    fun `saving a new bill creates it with the payer and tells the caller`() =
        runTest {
            val env = env()
            val vm = newEditor(env)
            vm.addGuest("Sam")
            vm.edit { it.copy(payer = Person.Key.Guest("Sam"), merchant = "  Dishoom Soho ") }
            vm.save()
            runCurrent()
            val saved = checkNotNull(vm.state.value.saved)
            val bill = checkNotNull(room.store.bill(saved.id))
            assertEquals("Dishoom Soho", bill.merchant)
            assertEquals(BillMode.ONE_PAID, bill.mode)
            assertEquals("Sam", bill.payer?.name)
            assertEquals(listOf("You", "Sam"), bill.participants.map { it.name ?: "You" })
            assertEquals(2, bill.lines.size)
        }

    @Test
    fun `a saved bill can't be saved twice`() =
        runTest {
            val vm = newEditor(env())
            vm.edit { it.copy(merchant = "Dishoom") }
            vm.save()
            runCurrent()
            val saved = checkNotNull(vm.state.value.saved)
            assertFalse("Save Bill is off once the bill is saved", vm.state.value.canSave)
            // A second tap (or one while the sheet slides away) does nothing, and the editor never resets `saved`.
            vm.edit { it.copy(merchant = "Changed") }
            vm.save()
            runCurrent()
            assertEquals(saved, vm.state.value.saved)
            assertFalse(vm.state.value.canSave)
            assertEquals("Dishoom", room.store.bill(saved.id)?.merchant)
        }

    @Test
    fun `taking someone with claims off asks first and a guest never saved just goes`() =
        runTest {
            val env = env()
            val bill = room.makeBill()
            room.store.setClaim(UNIT, bill.lines[0].id, bill.participants[1].id, bill.id)
            val vm = BillEditorViewModel(BillEditorRequest.Edit(BillRef(bill.id, null, false)), env)
            vm.start(BillWords.ENGLISH)
            runCurrent()
            val sam =
                vm.state.value.form.people
                    .first { it.name == "Sam" }
            vm.requestRemoval(sam.key)
            assertEquals(sam.key, vm.state.value.removal)
            assertEquals("Sam", vm.state.value.removalName)
            vm.cancelRemoval()
            assertTrue(
                vm.state.value.form.people
                    .first { it.name == "Sam" }
                    .included,
            )
            vm.requestRemoval(sam.key)
            vm.confirmRemoval()
            assertFalse(
                vm.state.value.form.people
                    .first { it.name == "Sam" }
                    .included,
            )
            assertNull(vm.state.value.removal)
            // A guest typed here and never saved has no claims: it just goes.
            vm.addGuest("Kim")
            vm.requestRemoval(Person.Key.Guest("Kim"))
            assertTrue(
                vm.state.value.form.people
                    .none { it.name == "Kim" },
            )
        }

    @Test
    fun `guest suggestions come from the household without the people already there`() =
        runTest {
            val vm = newEditor(env { household = listOf("Sam", "Ola", "you", "Sam", "") })
            assertEquals(listOf("Sam", "Ola"), vm.state.value.suggestions)
            vm.addGuest("Sam")
            // The read follows the last keystroke after a short pause (N8).
            advanceTimeBy(300)
            runCurrent()
            assertEquals(listOf("Ola"), vm.state.value.suggestions)
        }

    @Test
    fun `an edit that the rules refuse is explained and nothing is applied`() =
        runTest {
            val env = env()
            val bill = room.makeBill()
            room.store.setClaim(2 * UNIT, bill.lines[1].id, bill.participants[0].id, bill.id)
            val vm = BillEditorViewModel(BillEditorRequest.Edit(BillRef(bill.id, null, false)), env)
            vm.start(BillWords.ENGLISH)
            runCurrent()
            vm.edit { form ->
                form.copy(
                    merchant = "Changed",
                    lines =
                        form.lines.mapIndexed { i, l ->
                            if (i ==
                                1
                            ) {
                                l.copy(quantity = 1)
                            } else {
                                l
                            }
                        },
                )
            }
            vm.save()
            runCurrent()
            assertEquals("Unclaim some of Wine first.", vm.state.value.errorMessage)
            assertNull(vm.state.value.saved)
            assertEquals("Dishoom", room.store.bill(bill.id)?.merchant)
            vm.dismissError()
            assertNull(vm.state.value.errorMessage)
        }

    @Test
    fun `an edit with a line someone removed saves with a note`() =
        runTest {
            val env = env()
            val bill = room.makeBill()
            val vm = BillEditorViewModel(BillEditorRequest.Edit(BillRef(bill.id, null, false)), env)
            vm.start(BillWords.ENGLISH)
            runCurrent()
            vm.edit { form -> form.copy(lines = form.lines.mapIndexed { i, l -> if (i == 0) l.copy(totalText = "13.00") else l }) }
            room.store.removeLine(bill.lines[0].id, bill.id)
            vm.save()
            runCurrent()
            assertEquals("“Pasta” was removed by someone else, so your change to it was skipped.", vm.state.value.skippedNote)
            assertNotNull(vm.state.value.saved)
            vm.dismissSkippedNote()
            assertNull(vm.state.value.skippedNote)
        }
}

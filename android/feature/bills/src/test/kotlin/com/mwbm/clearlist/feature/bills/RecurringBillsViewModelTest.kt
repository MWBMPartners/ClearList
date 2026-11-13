package com.mwbm.clearlist.feature.bills

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillWords
import com.mwbm.clearlist.core.featureslogic.RecurrenceDraft
import com.mwbm.clearlist.core.featureslogic.RecurrenceSnapshot
import com.mwbm.clearlist.core.network.ListShareMember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.UUID

/**
 * The recurring bills' view models (holiday plan M8, docs/plans/designs/M8-balances.md §7, §9.7; iOS `RecurringBillsView` and
 * `RecurringBillEditor`, with T8 review finding 1): the template list, and the editor's form, its first-date window (only a new
 * schedule needs a recent first date), who may edit, and its save, pause and delete.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class RecurringBillsViewModelTest {
    private lateinit var room: BillRoom
    private val list = UUID.randomUUID()
    private val words = BillWords("You", "Former member", "Guest", "Member")
    private val members =
        listOf(
            ListShareMember("1", "l", Ids.ME, "owner", "Me"),
            ListShareMember("2", "l", Ids.SAM, "editor", "Sam"),
        )

    @After
    fun tearDown() {
        if (::room.isInitialized) room.close()
        Dispatchers.resetMain()
    }

    private fun template(
        anchor: String = "2026-11-01",
        repeats: String = "monthly",
        weights: List<Long> = listOf(1, 1),
        payer: String = Ids.SAM,
    ): RecurrenceSnapshot {
        val parts =
            com.mwbm.clearlist.core.featureslogic.QuickSplit
                .parts(weights)
        return RecurrenceSnapshot(
            id = UUID.randomUUID(),
            listId = list,
            createdBy = Ids.SAM,
            name = "Rent",
            currency = "GBP",
            amountMinor = 120_000,
            repeats = repeats,
            anchorDate = anchor,
            payer = RecurrenceSnapshot.Payer.Member(payer),
            shares =
                listOf(
                    RecurrenceSnapshot.Share(Ids.ME, null, weights[0], parts[0]),
                    RecurrenceSnapshot.Share(Ids.SAM, null, weights[1], parts[1]),
                ),
            nextDue = "2026-12-01",
        )
    }

    private class Editor(
        val vm: RecurringEditorViewModel,
        val env: FakeBalancesEnvironment,
        val scope: TestScope,
    ) {
        val state get() = vm.state.value

        fun settle() = scope.runCurrent()
    }

    private suspend fun TestScope.editor(
        template: RecurrenceSnapshot?,
        canManage: Boolean = true,
    ): Editor {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        room = BillRoom(StandardTestDispatcher(testScheduler))
        val env = FakeBalancesEnvironment(room.store, Ids.ME)
        env.canManageTemplates = canManage
        val vm =
            RecurringEditorViewModel(
                RecurringEditorRequest(list, template),
                env,
                FakeBillEnvironment(room.store, members = members, myUserId = Ids.ME),
            )
        vm.start(words, Locale.UK)
        runCurrent()
        return Editor(vm, env, this)
    }

    @Test
    fun `a new recurring bill needs a name and an amount and saves as a template`() =
        runTest {
            val e = editor(null)
            assertEquals(
                listOf("You", "Sam"),
                e.state.form
                    ?.people
                    ?.map { it.name },
            )
            assertEquals("A new template starts monthly, from today", "monthly", e.state.repeats)
            assertTrue(e.state.problems.isNotEmpty())
            e.vm.save()
            e.settle()
            assertTrue("Nothing is saved while it has problems", e.env.savedDrafts.isEmpty())
            e.vm.edit { it.copy(name = "Rent", amountText = "1200.00") }
            e.settle()
            assertEquals(emptyList<RecurrenceDraft.Problem>(), e.state.problems)
            e.vm.save()
            e.settle()
            val (id, draft) = e.env.savedDrafts.single()
            assertEquals(list, id)
            assertEquals(120_000L, draft.amountMinor)
            assertEquals("2026-11-12", draft.anchorDate)
            assertEquals(listOf(BillPerson.Me, BillPerson.Member(Ids.SAM)), draft.people)
            assertTrue(e.state.done)
        }

    /** iOS RecurrenceTests.anOldTemplateIsEditedInPlaceAndOnlyANewScheduleNeedsARecentDate, through the editor's Save. */
    @Test
    fun `an old template can still be saved and only a new schedule needs a recent date`() =
        runTest {
            val old = template(anchor = "2026-06-25")
            val e = editor(old)
            assertEquals("Rent", e.state.form?.name)
            assertEquals(emptyList<RecurrenceDraft.Problem>(), e.state.problems)
            e.vm.edit { it.copy(amountText = "1250.00") }
            e.settle()
            assertEquals("Save stays on for an edit that keeps the schedule", emptyList<RecurrenceDraft.Problem>(), e.state.problems)
            e.vm.save()
            e.settle()
            assertEquals(
                old.id,
                e.env.savedDrafts
                    .single()
                    .first,
            )
            assertEquals(
                125_000L,
                e.env.savedDrafts
                    .single()
                    .second.amountMinor,
            )
            // A new schedule from the same old date is a new template: its first date must be recent.
            val again = editor(old)
            again.vm.setRepeats("weekly")
            again.settle()
            assertEquals(listOf(RecurrenceDraft.Problem.DATE), again.state.problems)
            again.vm.save()
            again.settle()
            assertTrue(again.env.savedDrafts.isEmpty())
            again.vm.edit { it.copy(date = "2026-11-16") }
            again.settle()
            assertEquals(emptyList<RecurrenceDraft.Problem>(), again.state.problems)
        }

    @Test
    fun `the template is read into the form with its shares payer and pause`() =
        runTest {
            val e = editor(template(weights = listOf(2, 1), payer = Ids.ME).copy(paused = true))
            val form = checkNotNull(e.state.form)
            assertTrue(form.byShares)
            assertEquals(listOf(2L, 1L), form.included.map { it.shares })
            assertEquals("You (the device's member) is the payer", BillPerson.Me, form.payer)
            assertTrue(e.state.paused)
            assertEquals(
                "Monthly",
                com.mwbm.clearlist.core.model.RecurringInterval
                    .fromRaw(e.state.repeats)
                    ?.displayName,
            )
        }

    @Test
    fun `someone who can't manage a template sees it read only`() =
        runTest {
            val e = editor(template(), canManage = false)
            assertFalse(e.state.canEdit)
            e.vm.edit { it.copy(name = "Changed") }
            e.vm.setPaused(true)
            e.settle()
            assertEquals("Rent", e.state.form?.name)
            assertFalse(e.state.paused)
            e.vm.save()
            e.settle()
            assertTrue(e.env.savedDrafts.isEmpty())
        }

    @Test
    fun `delete asks first and then removes the template`() =
        runTest {
            val saved = template()
            val e = editor(saved)
            e.vm.askDelete(true)
            e.settle()
            assertTrue(e.state.showDelete)
            assertTrue("Asking deletes nothing", e.env.deleted.isEmpty())
            e.vm.delete()
            e.settle()
            assertEquals(listOf(saved.id), e.env.deleted)
            assertTrue(e.state.done)
        }

    @Test
    fun `the template list shows what is saved and who may add one`() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            room = BillRoom(StandardTestDispatcher(testScheduler))
            val env = FakeBalancesEnvironment(room.store, Ids.ME)
            env.templates.value = listOf(template())
            val vm = RecurringBillsViewModel(list, env, FakeBillEnvironment(room.store, myUserId = Ids.ME))
            runCurrent()
            assertEquals(
                listOf("Rent"),
                vm.state.value.templates
                    .map { it.name },
            )
            assertTrue(vm.state.value.canCreate && vm.state.value.loaded)
            env.canManageTemplates = false
            env.templates.value = emptyList()
            runCurrent()
            assertFalse(vm.state.value.canCreate)
            assertTrue(
                vm.state.value.templates
                    .isEmpty(),
            )
            vm.shown()
            assertEquals(listOf(listOf(list)), env.opened)
        }
}

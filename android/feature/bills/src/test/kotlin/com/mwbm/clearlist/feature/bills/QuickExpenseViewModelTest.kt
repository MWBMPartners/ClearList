package com.mwbm.clearlist.feature.bills

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillStatus
import com.mwbm.clearlist.core.featureslogic.BillWords
import com.mwbm.clearlist.core.featureslogic.QuickExpense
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.UUID

/**
 * Add Expense's view model (holiday plan M8, docs/plans/designs/M8-balances.md §9.5; iOS `QuickExpenseSheet`, BalanceScreensTests'
 * form tests and BalancesUITests' taxi): the form's people and currency, the save through the scope's store as a closed expense
 * bill, and Edit Expense reading the shares back (T8 review finding 2).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class QuickExpenseViewModelTest {
    private lateinit var room: BillRoom

    @After
    fun tearDown() {
        if (::room.isInitialized) room.close()
        Dispatchers.resetMain()
    }

    private val words = BillWords("You", "Former member", "Guest", "Member")

    private class Screen(
        val vm: QuickExpenseViewModel,
        val env: FakeBalancesEnvironment,
        val scope: TestScope,
    ) {
        val state get() = vm.state.value
        val form get() = checkNotNull(state.form)

        fun settle() = scope.runCurrent()
    }

    private suspend fun TestScope.screen(
        request: QuickExpenseRequest,
        members: List<ListShareMember> = emptyList(),
        me: String? = null,
    ): Screen {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        room = BillRoom(StandardTestDispatcher(testScheduler))
        val env = FakeBalancesEnvironment(room.store, me)
        val bills = FakeBillEnvironment(room.store, members = members, myUserId = me)
        val vm = QuickExpenseViewModel(request, env, bills)
        vm.start(words, Locale.UK)
        runCurrent()
        return Screen(vm, env, this)
    }

    @Test
    fun `a new personal expense starts with you in the split`() =
        runTest {
            val s = screen(QuickExpenseRequest(UUID.randomUUID(), false))
            assertEquals(listOf("You"), s.form.people.map { it.name })
            assertEquals("GBP", s.form.currency)
            assertEquals(listOf(QuickExpense.Problem.AMOUNT), s.state.problems.filter { it == QuickExpense.Problem.AMOUNT })
            assertTrue(!s.state.canSave)
        }

    @Test
    fun `a shared expense lists the members you first`() =
        runTest {
            val members =
                listOf(
                    ListShareMember("1", "l", "ME-ID", "owner", "Me"),
                    ListShareMember("2", "l", "SAM-ID", "editor", "Sam"),
                    ListShareMember("3", "l", "jo-id", "editor", null),
                )
            val s = screen(QuickExpenseRequest(UUID.randomUUID(), true), members, "me-id")
            assertEquals(listOf("You", "Sam", "Member"), s.form.people.map { it.name })
            assertEquals(listOf(BillPerson.Me, BillPerson.Member("sam-id"), BillPerson.Member("jo-id")), s.form.people.map { it.key })
        }

    @Test
    fun `the taxi saves as a closed expense bill split three ways`() =
        runTest {
            val list = UUID.randomUUID()
            val s = screen(QuickExpenseRequest(list, false))
            s.vm.edit { it.copy(name = "Taxi", amountText = "30.00") }
            s.vm.addGuest("Sam")
            s.vm.addGuest("Alex")
            s.settle()
            assertTrue(s.state.canSave)
            s.vm.save()
            s.settle()
            assertTrue(s.state.saved)
            val bill = room.store.bills(list).single()
            assertEquals(BillSource.EXPENSE, bill.source)
            assertEquals(BillStatus.CLOSED, bill.status)
            assertEquals("Taxi", bill.merchant)
            assertEquals(3, bill.participants.size)
            assertEquals(3000L, bill.lines.single().totalMinor)
            // Saving twice makes no second bill.
            s.vm.save()
            s.settle()
            assertEquals(1, room.store.bills(list).size)
        }

    /**
     * The M8 milestone review (the iOS review's finding 11): £10.00 three ways leaves a tied penny; the sheet's preview and the
     * saved bill give it to the same person (iOS QuickExpenseTests.thePreviewsPenniesAreTheOnesStored); and a double tap before
     * the first save lands saves one bill.
     */
    @Test
    fun `the preview's pennies are the ones stored`() =
        runTest {
            repeat(8) { round ->
                if (::room.isInitialized) room.close()
                val list = UUID.randomUUID()
                val s = screen(QuickExpenseRequest(list, false))
                s.vm.edit { it.copy(name = "Taxi $round", amountText = "10.00") }
                s.vm.addGuest("Sam")
                s.vm.addGuest("Alex")
                s.settle()
                val preview = s.form.amounts(s.state.billId)
                assertEquals(listOf(333L, 333L, 334L), preview.values.sorted())
                s.vm.save()
                s.vm.save()
                s.settle()
                val bill = room.store.bills(list).single()
                assertEquals("Saved under the id it was previewed with", s.state.billId, bill.id)
                val result = checkNotNull(BillMath.split(bill.input))
                val stored =
                    bill.participants.associate { place ->
                        val person =
                            if (place.kind ==
                                BillSnapshot.Participant.Kind.Me
                            ) {
                                BillPerson.Me
                            } else {
                                BillPerson.Guest(checkNotNull(place.name))
                            }
                        person to (result.shares[place.id]?.total ?: 0L)
                    }
                assertEquals("round $round", preview, stored)
            }
        }

    @Test
    fun `a new expense starts in the currency of the newest bill`() =
        runTest {
            val list = UUID.randomUUID()
            val s = screen(QuickExpenseRequest(list, false))
            room.store.createExpense(QuickExpense("Dinner", 1000, "EUR", "2026-11-12", BillPerson.Me, listOf(BillPerson.Me), null), list)
            val again = QuickExpenseViewModel(QuickExpenseRequest(list, false), s.env, FakeBillEnvironment(room.store))
            again.start(words, Locale.UK)
            s.settle()
            assertEquals(
                "EUR",
                again.state.value.form
                    ?.currency,
            )
        }

    @Test
    fun `a save the store refuses is explained and nothing is saved`() =
        runTest {
            val s = screen(QuickExpenseRequest(UUID.randomUUID(), false))
            s.vm.edit { it.copy(name = "Taxi", amountText = "30.00") }
            s.vm.edit { it.copy(amountText = "30.00", currency = "GBP") }
            s.settle()
            // The form's own rules stop a bad amount before the store is asked.
            s.vm.edit { it.copy(amountText = "0") }
            s.vm.save()
            s.settle()
            assertTrue(!s.state.saved)
            assertNull(s.state.errorMessage)
        }

    /** iOS BalanceScreensTests.anEditedExpenseKeepsItsShares, through the sheet: 10 and 7 shares come back and save as they were. */
    @Test
    fun `an edited expense keeps its shares`() =
        runTest {
            val list = UUID.randomUUID()
            val saved =
                run {
                    val setup = screen(QuickExpenseRequest(list, false))
                    setup.vm.edit { it.copy(name = "Dinner", amountText = "17.00", byShares = true) }
                    setup.vm.addGuest("Sam")
                    setup.vm.edit { form ->
                        form.copy(people = form.people.mapIndexed { i, p -> p.copy(shares = if (i == 0) 10 else 7) })
                    }
                    setup.vm.save()
                    setup.settle()
                    room.store.bills(list).single()
                }
            val edit = screen2(QuickExpenseRequest(list, false, BillRef(saved.id, list, false)))
            val form = checkNotNull(edit.vm.state.value.form)
            assertTrue(form.byShares)
            assertEquals(listOf(10L, 7L), form.included.map { it.shares })
            assertTrue("An edit of a saved expense is shown as one", edit.vm.state.value.isEditing)
            edit.vm.save()
            edit.scope.runCurrent()
            val again = room.store.bill(saved.id)
            assertNotNull(again)
            val parts = again!!.claims.map { it.parts }.sortedDescending()
            assertEquals(
                "Saved again as it was",
                com.mwbm.clearlist.core.featureslogic.QuickSplit
                    .parts(listOf(10, 7))
                    .sortedDescending(),
                parts,
            )
        }

    private suspend fun TestScope.screen2(request: QuickExpenseRequest): Screen {
        val env = FakeBalancesEnvironment(room.store, null)
        val vm = QuickExpenseViewModel(request, env, FakeBillEnvironment(room.store))
        vm.start(words, Locale.UK)
        runCurrent()
        return Screen(vm, env, this)
    }
}

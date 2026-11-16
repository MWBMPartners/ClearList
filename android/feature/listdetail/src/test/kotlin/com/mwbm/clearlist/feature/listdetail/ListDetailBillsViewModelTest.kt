package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

/**
 * A list's bills on its screen (holiday plan M7 §5.2, §8.3; iOS ViewsListDetailView.swift:1195-1224, :1295-1375): More's Scan
 * Bill and Bills (n), the pick banner for the newest bill the user is on and has picked nothing of, its dismissal, and a
 * notification's bill opening once its bills have loaded.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailBillsViewModelTest : ViewModelTestBase() {
    private val fake get() = billsSource as FakeListBills

    private fun bill(
        list: UUID,
        merchant: String? = "Dishoom",
        created: Long = 1_800_000_000,
        picked: Boolean = false,
    ): BillSnapshot {
        val me = UUID.randomUUID()
        val line = UUID.randomUUID()
        return BillSnapshot(
            id = UUID.randomUUID(),
            listId = list,
            createdAt = Instant.ofEpochSecond(created),
            merchant = merchant,
            participants = listOf(BillSnapshot.Participant(me, BillSnapshot.Participant.Kind.Member("me-id"), "Sam", 0)),
            lines = listOf(BillSnapshot.Line(line, "Pasta", 1, null, 1200, 0)),
            claims = if (picked) listOf(BillMath.Claim(line, me, BillMath.PARTS_PER_UNIT)) else emptyList(),
        )
    }

    @Test
    fun `scan bill is offered where bills can be made and bills shows once there are some`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            assertTrue(screen.vm.bills.value.offersScan)
            assertEquals(0, screen.vm.bills.value.count)
            fake.bills.value = listOf(bill(groceries.id), bill(groceries.id))
            runCurrent()
            assertEquals(2, screen.vm.bills.value.count)
            assertNull("a personal list has no pick banner", screen.vm.bills.value.pick)
            fake.creatable.value = false
            runCurrent()
            assertFalse(screen.vm.bills.value.offersScan)
            assertEquals("Bills (2) stays: viewers can claim", 2, screen.vm.bills.value.count)
        }

    /** iOS `.task(id: list.id) { if list.isSharedRemotely { SharedBills.shared.open(listID: list.id) } }`, ViewsListDetailView.swift:330-333. */
    @Test
    fun `a shared list's screen opens its bills when it appears, a personal list's does not`() =
        runTest {
            val sharedScreen = screen(shared) { it.insertList(shared, listOf(milk)) }
            runCurrent()
            assertEquals("the cache is read and the pull started before any bill screen", listOf(shared.id), fake.opened)
            sharedScreen.vm.bills.value
            runCurrent()
            assertEquals("once per appearance", listOf(shared.id), fake.opened)
        }

    @Test
    fun `a personal list's screen doesn't open shared bills`() =
        runTest {
            screen { it.insertList(groceries, listOf(milk)) }
            runCurrent()
            assertTrue(fake.opened.isEmpty())
        }

    @Test
    fun `a viewer's copy and a template don't offer scan bill`() =
        runTest {
            val viewer =
                screen(shared.copy(shareRole = ShareRole.VIEWER)) { it.insertList(shared.copy(shareRole = ShareRole.VIEWER), listOf(milk)) }
            runCurrent()
            assertFalse(viewer.vm.bills.value.offersScan)
        }

    @Test
    fun `the pick banner shows the newest bill you are on and have picked nothing of`() =
        runTest {
            val screen = screen(shared) { it.insertList(shared, listOf(milk)) }
            val old = bill(shared.id, "Old", created = 1_700_000_000)
            val new = bill(shared.id, "New", created = 1_800_000_000)
            fake.bills.value = listOf(old, new)
            runCurrent()
            assertEquals(
                new.id,
                screen.vm.bills.value.pick
                    ?.id,
            )
            assertEquals(
                "New",
                screen.vm.bills.value.pick
                    ?.merchant,
            )
            screen.vm.dismissBillPick(new.id)
            runCurrent()
            assertEquals(
                "a dismissed one is skipped",
                old.id,
                screen.vm.bills.value.pick
                    ?.id,
            )
            fake.bills.value = listOf(bill(shared.id, picked = true))
            runCurrent()
            assertNull("once you've picked something", screen.vm.bills.value.pick)
        }

    @Test
    fun `a notification's bill opens once its list's bills have loaded and is forgotten otherwise`() =
        runTest {
            val screen = screen(shared) { it.insertList(shared, listOf(milk)) }
            val opened = mutableListOf<UUID>()
            val job = backgroundScope.let { scope -> scope.launch { screen.vm.requestedBill.collect { opened += it } } }
            val wanted = bill(shared.id)
            fake.openId.value = wanted.id.toString()
            runCurrent()
            assertTrue("not here yet", opened.isEmpty())
            advanceTimeBy(1_000)
            fake.sharedBills[wanted.id] = wanted
            advanceTimeBy(600)
            runCurrent()
            assertEquals(listOf(wanted.id), opened)
            assertEquals("the stored id is cleared", "", fake.openId.value)

            // A bill that never comes is forgotten after 20 seconds.
            val lost = UUID.randomUUID()
            fake.openId.value = lost.toString()
            runCurrent()
            advanceTimeBy(21_000)
            runCurrent()
            assertEquals("", fake.openId.value)
            assertEquals(1, opened.size)

            // Another list's bill isn't ours to open.
            val elsewhere = bill(UUID.randomUUID())
            fake.sharedBills[elsewhere.id] = elsewhere
            fake.openId.value = elsewhere.id.toString()
            runCurrent()
            advanceTimeBy(1_000)
            assertEquals(1, opened.size)
            job.cancel()
            assertNotNull(job)
        }
}

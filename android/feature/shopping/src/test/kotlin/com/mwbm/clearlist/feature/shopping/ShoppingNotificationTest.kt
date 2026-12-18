package com.mwbm.clearlist.feature.shopping

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.CompanionToggles
import com.mwbm.clearlist.core.data.PurchaseHistoryRecorder
import com.mwbm.clearlist.core.data.ShoppingNotices
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveStart
import com.mwbm.clearlist.core.featureslogic.ShoppingMode
import com.mwbm.clearlist.core.featureslogic.ShoppingNotice
import com.mwbm.clearlist.core.featureslogic.solo
import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * The ongoing shopping notification as shopping mode drives it (iOS `ShoppingModeView` and `CombinedShoppingModeView`
 * with `ShoppingActivityService`): started on show with the next item, following every collection, ended at Done with
 * the last count for a few seconds and started again by Keep Shopping, gone at once when shopping closes; and a tap on
 * one of its rows, which collects the item as iOS's queued toggle does, over Room and the real sync engine.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ShoppingNotificationTest : ShoppingTestBase() {
    private val shopItems get() = listOf(milk, bread, bananas, eggs)

    private fun text(notice: ShoppingNotices.Notice?) = ShoppingNotice.of(checkNotNull(notice).start, notice.state, "GBP", Locale.UK)

    private fun TestScope.toggles(world: Shop) =
        CompanionToggles(world.store, world.repository, PurchaseHistoryRecorder(world.purchases) { now }, world.auth, activities) { now }

    @Test
    fun `showing shopping mode starts the notification at the next item, for this account`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            assertNull(notices.shopping)
            shop.vm.shown()
            runCurrent()
            val shown = checkNotNull(notices.shopping)
            assertEquals(ShoppingLiveStart.solo(groceries, totalItems = 4), shown.start)
            assertEquals(account, shown.accountScope)
            val words = text(shown)
            assertEquals("Shopping · Groceries", words.header)
            assertEquals("Next: Bananas", words.headline)
            assertEquals("1 of 4 items · 🥬 Produce", words.detail)
            assertEquals("Aisle 0/3 · ~£2.95", words.extra)
            // A row shows an emoji only once someone chose one (iOS `shownEmoji`): the list's stands in the ring.
            assertEquals(listOf("○ Bananas"), words.rows.map { it.label })
            assertEquals("🛒", words.emoji)
        }

    @Test
    fun `a list of one item counts it as one item, as iOS's grammar agreement does`() =
        runTest {
            val shop = shop { it.insertList(groceries, listOf(bananas)) }
            shop.vm.shown()
            runCurrent()
            assertEquals("0 of 1 item · 🥬 Produce", text(notices.shopping).detail)
        }

    @Test
    fun `each collection moves it on to the next aisle`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            shop.vm.shown()
            runCurrent()
            shop.vm.collect(bananas.id)
            runCurrent()
            // A row still washed green never holds the notification on a finished aisle.
            assertEquals("Next: Sourdough", text(notices.shopping).headline)
            assertEquals("2 of 4 items · 🍞 Bakery", text(notices.shopping).detail)
            shop.vm.collect(bread.id)
            shop.vm.collect(milk.id)
            advanceTimeBy(ShoppingModeViewModel.FLASH_MILLIS + 1)
            // F3 §17: the last item collected opens the summary, which rests the notification on the whole count, as Done does.
            assertNotNull(shop.vm.state.value.summary)
            val ended = checkNotNull(notices.shopping)
            assertTrue(ended.ending)
            assertEquals(4 to 4, ended.state.checkedCount to ended.state.totalItems)
            // Keep Shopping: it starts again, everything collected.
            shop.vm.keepShopping()
            runCurrent()
            val done = text(notices.shopping)
            assertEquals(listOf("All collected", "Done", "4 of 4 items"), listOf(done.headline, done.chip, done.detail))
            assertFalse(notices.shopping!!.ending)
        }

    @Test
    fun `done keeps the whole list's count for a few seconds, and keep shopping starts it again`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            shop.vm.shown()
            runCurrent()
            shop.vm.done()
            runCurrent()
            val last = checkNotNull(notices.shopping)
            assertTrue(last.ending)
            assertEquals(1 to 4, last.state.checkedCount to last.state.totalItems)
            assertEquals("Groceries", text(last).headline)
            assertTrue(text(last).rows.isEmpty())
            // Nothing redraws it while the summary is up.
            shop.repository.setChecked(groceries, milk.id, true)
            runCurrent()
            assertEquals(last, notices.shopping)

            shop.vm.keepShopping()
            runCurrent()
            assertFalse(notices.shopping!!.ending)
            assertEquals("2 of 4 items · 🥬 Produce", text(notices.shopping).detail)

            // Done, then Finish: shopping closes and the last count is left to go on its own.
            shop.vm.done()
            shop.vm.finish(Locale.UK)
            runCurrent()
            shop.vm.hidden()
            assertTrue(notices.shopping!!.ending)
        }

    @Test
    fun `closing shopping mode without done takes it away at once`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            shop.vm.shown()
            runCurrent()
            shop.vm.hidden()
            assertNull(notices.shopping)
            // A collaborator's tick after it has gone redraws nothing.
            shop.repository.setChecked(groceries, milk.id, true)
            runCurrent()
            assertNull(notices.shopping)
        }

    @Test
    fun `scanning a receipt from the summary doesn't start it again`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            shop.vm.shown()
            runCurrent()
            shop.vm.done()
            shop.vm.scanReceipt()
            runCurrent()
            assertTrue(notices.shopping!!.ending)
            assertEquals(1, notices.history.count { it.ending })
        }

    @Test
    fun `without permission to post shopping goes on with no notification`() =
        runTest {
            notices.enabled = false
            val shop = shop { it.insertList(groceries, shopItems) }
            shop.vm.shown()
            shop.vm.collect(bananas.id)
            runCurrent()
            assertTrue(notices.history.isEmpty())
            assertTrue(
                shop.store
                    .items(groceries.key)
                    .first { it.id == bananas.id }
                    .isChecked,
            )
        }

    @Test
    fun `allowed only once shopping has begun, it starts with the next collection`() =
        runTest {
            notices.enabled = false
            val shop = shop { it.insertList(groceries, shopItems) }
            shop.vm.shown()
            runCurrent()
            assertNull(notices.shopping)
            // The person says yes to Android's prompt.
            notices.enabled = true
            shop.vm.collect(bananas.id)
            runCurrent()
            assertEquals("Next: Sourdough", text(notices.shopping).headline)
            assertEquals(ShoppingLiveStart.solo(groceries, totalItems = 4), notices.shopping!!.start)
        }

    @Test
    fun `a tap on its row collects the item as iOS's queue applies it, bought, and the notification follows`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            shop.vm.shown()
            runCurrent()
            val row = text(notices.shopping).rows.single().item

            val ticked = toggles(shop).toggle(row.listId, row.id, targetChecked = !row.isChecked, accountScope = account)
            runCurrent()

            val stored = shop.store.items(groceries.key).first { it.id == bananas.id }
            assertEquals(stored, ticked)
            assertTrue(stored.isChecked)
            // Ticked at the tap's time; a personal list says nobody.
            assertEquals(now, stored.checkedAt)
            assertNull(stored.checkedBy)
            assertEquals(listOf("bananas"), shop.purchases.all().map { it.itemName })
            assertEquals("Next: Sourdough", text(notices.shopping).headline)

            // Tapped again from its (now ticked) row: unticked, the purchase taken back.
            toggles(shop).toggle(row.listId, row.id, targetChecked = false, accountScope = account)
            runCurrent()
            assertFalse(
                shop.store
                    .items(groceries.key)
                    .first { it.id == bananas.id }
                    .isChecked,
            )
            assertTrue(shop.purchases.all().isEmpty())
        }

    @Test
    fun `a tap for another account, or on a view-only list, changes nothing`() =
        runTest {
            val viewing = shared.copy(shareRole = ShareRole.VIEWER)
            val shop = shop(viewing) { it.insertList(viewing, shopItems) }
            val toggles = toggles(shop)
            val listId = viewing.id.toString().uppercase()
            val itemId = bananas.id.toString().uppercase()
            assertNull(toggles.toggle(listId, itemId, true, accountScope = "someone-else"))
            assertNull(toggles.toggle(listId, itemId, true, accountScope = account))
            assertNull(toggles.toggle("not-a-list", itemId, true, accountScope = account))
            runCurrent()
            assertFalse(
                shop.store
                    .items(viewing.key)
                    .first { it.id == bananas.id }
                    .isChecked,
            )
        }

    @Test
    fun `a tap from a notice shown for another account changes nothing, even on a personal list`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            val tap = toggles(shop).toggle(groceries.id.toString().uppercase(), bananas.id.toString().uppercase(), true, "another-account")
            runCurrent()
            assertNull(tap)
            assertFalse(
                shop.store
                    .items(groceries.key)
                    .first { it.id == bananas.id }
                    .isChecked,
            )
            assertTrue(shop.purchases.all().isEmpty())
        }

    @Test
    fun `on a shared list a tap is signed and sent after the pause, as iOS's save observer sends it, with nothing in the feed`() =
        runTest {
            val shop = shop(shared) { it.insertList(shared, shopItems) }
            backend.calls.clear()
            toggles(shop).toggle(shared.id.toString().uppercase(), bananas.id.toString().uppercase(), true, account)
            runCurrent()
            assertTrue(backend.patches.isEmpty())
            advanceTimeBy(500)
            runCurrent()
            val (patched, fields) = backend.patches.single()
            assertEquals(bananas.id, patched)
            assertEquals(JsonPrimitive(true), fields["is_checked"])
            assertEquals(JsonPrimitive("Sam"), fields["checked_by"])
            assertTrue(backend.activity.none { it.action == ActivityAction.CHECKED })
            assertEquals(
                "Sam",
                shop.store
                    .items(shared.key)
                    .first { it.id == bananas.id }
                    .checkedBy,
            )
        }

    @Test
    fun `with no shopping screen running, the tap shows on the notification itself`() =
        runTest {
            val shop = shop { it.insertList(groceries, shopItems) }
            // A notice an earlier process left: nothing in this one is shopping.
            val start = ShoppingLiveStart.solo(groceries, totalItems = 4)
            val earlier =
                com.mwbm.clearlist.core.featureslogic.ShoppingModeContent
                    .of(groceries, shopItems)
                    .liveState()
            notices.show(ShoppingNotices.Notice(start, earlier, account))
            toggles(shop).toggle(start.listId, bananas.id.toString().uppercase(), true, account)
            runCurrent()
            assertEquals(2, notices.shopping?.state?.checkedCount)
            assertEquals(
                listOf(true),
                notices.shopping
                    ?.state
                    ?.currentAisleItems
                    ?.map { it.isChecked },
            )
        }

    @Test
    fun `combined shopping names the session, follows every list and ends at Done`() =
        runTest {
            val party = groceries.copy(id = id(3), name = "Party", emoji = "🎉")
            val crisps = ListItem(id = id(20), name = "Crisps", category = bread.category, sortOrder = 0, createdAt = t0)
            val world =
                world {
                    it.insertList(groceries, listOf(milk, bread))
                    it.insertList(party, listOf(crisps))
                }
            val vm = combinedShop(world, listOf(groceries, party))
            vm.shown()
            runCurrent()
            val shown = checkNotNull(notices.shopping)
            assertEquals(ShoppingMode.COMBINED, shown.start.mode)
            assertEquals("Combined Shopping · 2 lists combined", text(shown).header)
            assertEquals("0 of 3 items · 🍞 Bakery", text(shown).detail)
            vm.collect(checkNotNull(vm.state.value.content).rows.first { it.name == "Crisps" }.id)
            runCurrent()
            assertEquals(1, notices.shopping?.state?.checkedCount)
            vm.done()
            runCurrent()
            assertTrue(notices.shopping!!.ending)
            assertEquals(1 to 3, notices.shopping!!.state.checkedCount to notices.shopping!!.state.totalItems)
            vm.hidden()
            assertTrue(notices.shopping!!.ending)
        }

    @Test
    fun `combined shopping closed without Done takes it away`() =
        runTest {
            val world = world { it.insertList(groceries, listOf(milk, bread)) }
            val vm = combinedShop(world, listOf(groceries))
            vm.shown()
            runCurrent()
            assertNotNull(notices.shopping)
            vm.hidden()
            assertNull(notices.shopping)
        }
}

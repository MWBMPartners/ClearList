package com.mwbm.clearlist.feature.shopping

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.ShoppingNotices
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveState
import com.mwbm.clearlist.core.featureslogic.ShoppingMode
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ports of iOS `ShoppingActivityLifecycleTests`' starts and ticks (LiveActivityPresentationTests.swift:176-279, TB9):
 * what the shopping notification starts with and what a tick sends it, as shopping mode's view models drive
 * [com.mwbm.clearlist.core.data.ShoppingActivityService] over Room and the real engine. iOS's service builds the
 * activity from the list (`start(for:)`) or from what the combined view hands it (`startCombined`) and cuts a tick's
 * aisle rows to five (`update`); Android's view models build the start (`ShoppingLiveStart.solo`/`combined`) and the
 * state (`ShoppingLiveState.of`, which keeps [ShoppingLiveState.SHOWN_ROWS] rows), so these run through them. Android's
 * notices have no stale date (iOS marks the activity stale after 4 h).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ShoppingActivityStartPortTest : ShoppingTestBase() {
    @Test
    fun `combined shopping starts one activity for the active account`() =
        runTest {
            val party = groceries.copy(id = id(3), name = "Party", emoji = "🎉", accentColorHex = "#FF9500")
            val crisps = ListItem(id = id(20), name = "Crisps", category = AisleCategory.SNACKS, sortOrder = 0, createdAt = t0)
            val world =
                world {
                    it.insertList(party, listOf(crisps))
                    it.insertList(groceries, listOf(milk, bread))
                }
            val vm = combinedShop(world, listOf(party, groceries))
            vm.shown()
            runCurrent()

            assertEquals(setOf(ShoppingNotices.Kind.SHOPPING), notices.onShow.keys)
            val started = notices.shopping!!
            assertEquals(ShoppingMode.COMBINED, started.start.mode)
            assertEquals("2 lists combined", started.start.listName)
            assertEquals("🎉", started.start.listEmoji)
            assertEquals(3, started.start.totalItems)
            assertEquals("#FF9500", started.start.accentColorHex)
            assertEquals(account, started.accountScope)
            assertEquals(0, started.state.checkedCount)
            // Its own id: a combined trip is no one list.
            assertFalse(started.start.listId.lowercase() in setOf(party.id.toString(), groceries.id.toString()))
        }

    @Test
    fun `ticks update the shopping activity with at most five aisle items`() =
        runTest {
            val produce =
                (0 until 8).map {
                    ListItem(
                        id = id(30 + it),
                        name = "Fruit $it",
                        category = AisleCategory.PRODUCE,
                        sortOrder = it,
                        createdAt = t0,
                        estimatedPrice = 1.25,
                    )
                }
            val shop = shop { it.insertList(groceries, produce + listOf(eggs, bread.copy(sortOrder = 20))) }
            shop.vm.shown()
            runCurrent()
            val started = notices.shopping!!

            shop.vm.collect(produce[0].id)
            runCurrent()

            val update = notices.history.last()
            assertEquals(started.start, update.start)
            assertFalse(update.ending)
            assertNotEquals(started.state, update.state)
            val state: ShoppingLiveState = update.state
            assertEquals(2, state.checkedCount)
            assertEquals("🥬 Produce", state.currentAisle)
            assertEquals(4.2, state.estimatedTotal!!, 0.0001)
            assertEquals(1 to 3, state.aisleProgress to state.totalAisles)
            assertEquals((1..5).map { "Fruit $it" }, state.currentAisleItems?.map { it.name })
            assertEquals(10, state.totalItems)
        }

    @Test
    fun `solo shopping counts only the items in the trip`() =
        runTest {
            val weekly = ClearList(id = id(4), name = "Weekly", listType = ListType.GROCERY, createdAt = t0, updatedAt = t0)
            val bought = ListItem(id = id(40), name = "Milk", sortOrder = 0, isChecked = true, checkedAt = t0, createdAt = t0)
            val toGet = ListItem(id = id(41), name = "Eggs", sortOrder = 1, createdAt = t0)
            // Crossed out: on the list, but not part of the trip.
            val crisps = ListItem(id = id(42), name = "Crisps", sortOrder = 2, crossedOutAt = t0, createdAt = t0)
            val shop = shop(weekly) { it.insertList(weekly, listOf(bought, toGet, crisps)) }
            shop.vm.shown()
            runCurrent()

            val started = notices.shopping!!
            assertEquals(ShoppingMode.SOLO, started.start.mode)
            assertEquals(weekly.id.toString().uppercase(), started.start.listId)
            assertEquals("Weekly", started.start.listName)
            assertEquals(2, started.start.totalItems)
            assertEquals(1, started.state.checkedCount)
            assertEquals(account, started.accountScope)
        }
}

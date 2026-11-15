package com.mwbm.clearlist.feature.shopping

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.CompanionToggles
import com.mwbm.clearlist.core.data.PurchaseHistoryRecorder
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** iOS `CompanionInboxTests.toggleRecordsHistoryOnlyForGrocery`: a companion tick records a purchase on a grocery list only. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class CompanionTogglesPortTest : ShoppingTestBase() {
    private val todo = ClearList(id = id(3), name = "To do", createdAt = t0, updatedAt = t0)
    private val call = ListItem(id = id(20), name = "Call", sortOrder = 0, createdAt = t0)

    private fun TestScope.toggles(world: Shop) =
        CompanionToggles(world.store, world.repository, PurchaseHistoryRecorder(world.purchases) { now }, world.auth, activities) { now }

    @Test
    fun `toggle records history only for grocery`() =
        runTest {
            val shop =
                shop {
                    it.insertList(groceries, listOf(milk))
                    it.insertList(todo, listOf(call))
                }
            val toggles = toggles(shop)
            toggles.toggle(groceries.id.toString(), milk.id.toString(), targetChecked = true, accountScope = account)
            toggles.toggle(todo.id.toString(), call.id.toString(), targetChecked = true, accountScope = account)
            runCurrent()

            assertTrue(
                shop.store
                    .items(groceries.key)
                    .single()
                    .isChecked,
            )
            assertTrue(
                shop.store
                    .items(todo.key)
                    .single()
                    .isChecked,
            )
            assertEquals(1, shop.purchases.all().size)

            toggles.toggle(groceries.id.toString(), milk.id.toString(), targetChecked = false, accountScope = account)
            runCurrent()
            assertFalse(
                shop.store
                    .items(groceries.key)
                    .single()
                    .isChecked,
            )
            assertEquals("Unchecking within the window takes the purchase back out", 0, shop.purchases.all().size)
        }
}

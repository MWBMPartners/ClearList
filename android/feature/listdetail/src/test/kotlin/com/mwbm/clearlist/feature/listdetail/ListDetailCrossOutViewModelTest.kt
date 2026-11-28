package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.model.CrossOutGesture
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Crossing out on the list screen's view model (holiday plan M2; iOS `toggleCrossOut`, ViewsListDetailView.swift:1556
 * and Settings ▸ Lists ▸ Cross Out With): the setting reaches the screen's state, and the write goes through the
 * repository without recording a purchase.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailCrossOutViewModelTest : ViewModelTestBase() {
    @Test
    fun `cross out with defaults to double tap and follows the setting`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            runCurrent()
            assertEquals(CrossOutGesture.DOUBLE_TAP, screen.vm.state.value.crossOutGesture)
            settings.set(AppSetting.CROSS_OUT_GESTURE, CrossOutGesture.LONG_PRESS)
            runCurrent()
            assertEquals(CrossOutGesture.LONG_PRESS, screen.vm.state.value.crossOutGesture)
            settings.set(AppSetting.CROSS_OUT_GESTURE, CrossOutGesture.DOUBLE_TAP)
            runCurrent()
            assertEquals(CrossOutGesture.DOUBLE_TAP, screen.vm.state.value.crossOutGesture)
        }

    @Test
    fun `crossing out keeps the item in its aisle and out of Collected, restoring puts it back, and no purchase is recorded`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            screen.vm.toggleCrossOut(milk.id)
            runCurrent()
            assertTrue(
                screen.store
                    .items(groceries.key)
                    .single()
                    .isCrossedOut,
            )
            assertEquals(listOf("Milk"), screen.content.sections.flatMap { s -> s.items.map { it.name } })
            assertTrue(screen.content.collected.isEmpty())
            assertEquals(0, screen.content.stats.countedCount)

            screen.vm.toggleCrossOut(milk.id)
            runCurrent()
            assertFalse(
                screen.store
                    .items(groceries.key)
                    .single()
                    .isCrossedOut,
            )
            assertEquals(1, screen.content.stats.countedCount)
            assertTrue(
                screen.db
                    .purchaseHistoryDao()
                    .all()
                    .isEmpty(),
            )
        }

    @Test
    fun `a shared list sends who crossed it out, and a collected item or a view-only copy can't be crossed out`() =
        runTest {
            val screen = screen(shared) { it.insertList(shared, listOf(milk, eggs)) }
            backend.calls.clear()
            backend.patches.clear()
            screen.vm.toggleCrossOut(milk.id)
            runCurrent()
            val (patched, fields) = backend.patches.single()
            assertEquals(milk.id, patched)
            assertEquals(setOf("crossed_out_at", "crossed_out_by"), fields.keys)
            assertEquals("Sam", (fields["crossed_out_by"] as JsonPrimitive).content)

            // Eggs is collected: a tick wins over a cross-out.
            backend.calls.clear()
            backend.patches.clear()
            screen.vm.toggleCrossOut(eggs.id)
            runCurrent()
            assertNull(
                screen.store
                    .items(shared.key)
                    .single { it.id == eggs.id }
                    .crossedOutAt,
            )
            assertTrue(backend.patches.isEmpty())

            val viewer = shared.copy(id = id(3), shareRole = ShareRole.VIEWER)
            val copy = screen(viewer) { it.insertList(viewer, listOf(milk.copy(id = id(30)))) }
            backend.calls.clear()
            backend.patches.clear()
            copy.vm.toggleCrossOut(id(30))
            runCurrent()
            assertNull(
                copy.store
                    .items(viewer.key)
                    .single()
                    .crossedOutAt,
            )
            assertTrue(backend.patches.isEmpty())
        }
}

package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.ListOpenAction
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What a widget link asks of the list it opens (docs/widgets/DESIGN.md W21; iOS `ListOpenAction.consume`): the screen's view model
 * hands its own list's request on once, and leaves another list's alone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailOpenActionsViewModelTest : ViewModelTestBase() {
    @Test
    fun `a request for this list is delivered once and cleared`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            val got = mutableListOf<ListOpenAction>()
            backgroundScope.launch { screen.vm.openActions.collect { got += it } }
            settings.set(AppSetting.OPEN_LIST_ACTION, ListOpenAction.SHOP.stored(groceries.id.toString()))
            runCurrent()
            assertEquals(listOf(ListOpenAction.SHOP), got)
            assertEquals("", settings[AppSetting.OPEN_LIST_ACTION])
            runCurrent()
            assertEquals("once", 1, got.size)
        }

    @Test
    fun `another list's request is left alone`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            val got = mutableListOf<ListOpenAction>()
            backgroundScope.launch { screen.vm.openActions.collect { got += it } }
            val elsewhere = ListOpenAction.ADD.stored(shared.id.toString())
            settings.set(AppSetting.OPEN_LIST_ACTION, elsewhere)
            runCurrent()
            assertTrue(got.isEmpty())
            assertEquals(elsewhere, settings[AppSetting.OPEN_LIST_ACTION])
        }

    @Test
    fun `a refusal to add says why in the add bar's toast`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            screen.vm.showAddRefusal()
            runCurrent()
            val toast = checkNotNull(screen.vm.state.value.toast)
            assertEquals(ListToast.Kind.RULE_REFUSED, toast.kind)
            assertEquals("Only admins can add items to this list.", toast.text)
        }
}

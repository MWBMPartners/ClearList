package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.TripStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F3 §17 (iOS `ListDetailView`'s `focusAddBar`, taken from `TripStart` as it appears): a list just made in New List opens
 * with its add bar focused, once; opened again, it waits for a tap. The screen composed over the real view model.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailFreshListScreenTest : ViewModelTestBase() {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `a list just made opens with its add bar focused, once`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk, bread)) }
            TripStart.markFresh(groceries.id)
            var shown by mutableStateOf(true)
            compose.setContent {
                ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                    if (shown) ListDetailScreen(screen.vm, onBack = {})
                }
            }
            compose.waitForIdle()
            runCurrent()
            // The bar asks once the screen's entrance has settled.
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag("add-item").assertIsFocused() }.isSuccess }
            assertFalse("The mark is taken", TripStart.takeFresh(groceries.id))

            // Left and opened again: the bar waits for a tap.
            shown = false
            compose.waitForIdle()
            shown = true
            compose.waitForIdle()
            runCurrent()
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
            compose.onNodeWithTag("add-item").assertIsNotFocused()
        }
}

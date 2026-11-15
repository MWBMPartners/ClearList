package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.ItemDeleteUndo
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The list screen's lifecycle wiring (ListDetailScreen's `LifecycleEventEffect(ON_PAUSE)`, iOS's scene-phase handler): the
 * screen composed over the real view model and a lifecycle owner the test drives, so the effect itself is under test, not
 * the view model's two calls.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailPauseScreenTest : ViewModelTestBase() {
    @get:Rule
    val compose = createComposeRule()

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry

        fun resume() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
    }

    @Test
    fun `pausing the list finishes its pending delete and stops listening`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk, bread)) }
            val owner = Owner().also { it.resume() }
            compose.setContent {
                ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                    CompositionLocalProvider(LocalLifecycleOwner provides owner) { ListDetailScreen(screen.vm, onBack = {}) }
                }
            }
            compose.waitForIdle()
            runCurrent()

            // Milk waits out its Undo window; the microphone is open with "butter" heard so far.
            assertTrue(screen.vm.deleteItem(milk))
            screen.vm.toggleDictation()
            speech.listener.heard("butter")
            runCurrent()
            assertEquals(milk, screen.vm.state.value.pendingDelete)
            assertTrue(screen.vm.addPanel.value.isRecording)
            assertNotNull(screen.store.items(screen.content.list.key).firstOrNull { it.id == milk.id })
            // Inside the window, with the screen still resumed, nothing has happened.
            advanceTimeBy(ItemDeleteUndo.UNDO_WINDOW / 3)
            runCurrent()
            assertNotNull(screen.store.items(screen.content.list.key).firstOrNull { it.id == milk.id })

            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            compose.waitForIdle()
            runCurrent()

            assertNull(screen.vm.state.value.pendingDelete)
            val stored =
                screen.store
                    .items(screen.content.list.key)
                    .map { it.name }
                    .sorted()
            assertEquals(listOf("Sourdough", "butter"), stored)
            assertFalse(screen.vm.addPanel.value.isRecording)
        }
}

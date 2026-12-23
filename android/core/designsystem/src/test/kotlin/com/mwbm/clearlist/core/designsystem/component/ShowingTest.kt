package com.mwbm.clearlist.core.designsystem.component

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A showing's view models outlive a rotation; they are cleared when it ends, or (unless told otherwise) once it has gone. */
@RunWith(AndroidJUnit4::class)
class ShowingTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    class Model : ViewModel() {
        var cleared = 0

        override fun onCleared() {
            cleared++
        }
    }

    private var shown by mutableStateOf(true)
    private lateinit var showing: Showing
    private lateinit var model: Model

    private fun show(endsWhenGone: Boolean = true) {
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                if (shown) {
                    showing = rememberShowing("no host", endsWhenGone)
                    model = ViewModelProvider.create(showing.owner.viewModelStore, ViewModelProvider.NewInstanceFactory())[Model::class]
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `a rotation keeps the showing's view models, and going clears them`() {
        show()
        val first = model
        compose.activityRule.scenario.recreate()
        show()
        assertSame(first, model)
        assertEquals(0, first.cleared)
        shown = false
        compose.waitForIdle()
        assertEquals(1, first.cleared)
    }

    @Test
    fun `without endsWhenGone only end clears them`() {
        show(endsWhenGone = false)
        val first = model
        shown = false
        compose.waitForIdle()
        assertEquals(0, first.cleared)
        showing.end()
        assertEquals(1, first.cleared)
        shown = true
        compose.waitForIdle()
        assertNotSame(first, model)
    }
}

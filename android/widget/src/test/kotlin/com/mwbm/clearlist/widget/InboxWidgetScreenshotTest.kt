package com.mwbm.clearlist.widget

import com.mwbm.clearlist.core.featureslogic.WidgetInboxSnapshot
import com.mwbm.clearlist.widget.inbox.InboxBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Smart Inbox widget's states in every look, light and dark (docs/widgets/DESIGN.md §5.5, §11.4):
 * `src/test/screenshots/inbox/inbox-<state>-<style>-<mode>.png`, the small size alone. `n-items`, `one-item`, `none` and `off`.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class InboxWidgetScreenshotTest(
    private val choice: String,
    private val dark: Boolean,
) {
    private fun capture(
        state: String,
        snapshot: WidgetInboxSnapshot,
    ) = captureBodies(shotPath("inbox", state, choice, dark), dark, SMALL_ONLY) { InboxBody(snapshot, lookOfChoice(choice)) }

    @Test
    fun items() = capture("n-items", WidgetInboxSnapshot(count = 3, enabled = true))

    @Test
    fun oneItem() = capture("one-item", WidgetInboxSnapshot(count = 1, enabled = true))

    @Test
    fun none() = capture("none", WidgetInboxSnapshot(count = 0, enabled = true))

    @Test
    fun off() = capture("off", WidgetInboxSnapshot(count = 0, enabled = false))

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}, dark={1}")
        fun modes(): List<Array<Any>> = lookParameters()
    }
}

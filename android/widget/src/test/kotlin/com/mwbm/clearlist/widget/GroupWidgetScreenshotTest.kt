package com.mwbm.clearlist.widget

import com.mwbm.clearlist.core.featureslogic.WidgetGroupSnapshot
import com.mwbm.clearlist.widget.group.GroupBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Group widget's states in every look, light and dark (docs/widgets/DESIGN.md §5.3, §11.4):
 * `src/test/screenshots/group/group-<state>-<style>-<mode>.png`. `filled` is five lists, `one-list` a group with one, `empty` an
 * account with no group ("Make a group in ClearList to see it here").
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class GroupWidgetScreenshotTest(
    private val choice: String,
    private val dark: Boolean,
) {
    private fun capture(
        state: String,
        group: WidgetGroupSnapshot?,
    ) = captureBodies(shotPath("group", state, choice, dark), dark) { GroupBody(group, WidgetFixtures.groupLists, lookOfChoice(choice)) }

    @Test
    fun filled() = capture("filled", WidgetFixtures.group)

    @Test
    fun oneList() = capture("one-list", WidgetFixtures.oneListGroup)

    @Test
    fun empty() = capture("empty", null)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}, dark={1}")
        fun modes(): List<Array<Any>> = lookParameters()
    }
}

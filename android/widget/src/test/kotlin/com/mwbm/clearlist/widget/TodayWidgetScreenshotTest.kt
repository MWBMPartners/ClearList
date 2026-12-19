package com.mwbm.clearlist.widget

import androidx.compose.runtime.Composable
import com.mwbm.clearlist.core.featureslogic.TodayModel
import com.mwbm.clearlist.widget.today.TodayBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Today widget's states in every look, light and dark (docs/widgets/DESIGN.md §5.2, §11.4):
 * `src/test/screenshots/today/today-<state>-<style>-<mode>.png`, each the three sizes as [captureBodies] stacks them.
 *
 * | State | Shows |
 * | `full` | the next plan with its ticking time, due and yours rows, the shopping lists |
 * | `due-only` | a due list and nothing else (no plan, no shopping) |
 * | `shopping-only` | the shopping lists alone |
 * | `empty` | "Nothing due today" |
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class TodayWidgetScreenshotTest(
    private val choice: String,
    private val dark: Boolean,
) {
    private fun capture(
        state: String,
        model: TodayModel,
        hide: Boolean = false,
    ) = captureBodies(shotPath("today", state, choice, dark), dark) { Body(model, hide) }

    @Composable
    private fun Body(
        model: TodayModel,
        hide: Boolean,
    ) = TodayBody(model, true, WidgetFixtures.NOW, lookOfChoice(choice), hide)

    @Test
    fun full() = capture("full", WidgetFixtures.todayFull)

    @Test
    fun dueOnly() = capture("due-only", WidgetFixtures.todayDueOnly)

    @Test
    fun shoppingOnly() = capture("shopping-only", WidgetFixtures.todayShoppingOnly)

    @Test
    fun empty() = capture("empty", WidgetFixtures.todayEmpty)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}, dark={1}")
        fun modes(): List<Array<Any>> = lookParameters()
    }
}

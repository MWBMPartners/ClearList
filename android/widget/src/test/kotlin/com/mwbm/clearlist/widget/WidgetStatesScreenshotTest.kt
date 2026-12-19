package com.mwbm.clearlist.widget

import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.widget.theme.WidgetStyleChoice
import com.mwbm.clearlist.widget.theme.WidgetStyleResolver
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The improved List widget's states in every look, light and dark (docs/widgets/DESIGN.md §5.1, §11.4):
 * `src/test/screenshots/widget/<state>-<style>-<mode>.png`, with Native under the original names (no style) as Phase 1 keeps them.
 * Each image is the three sizes, as [WidgetScreenshotTest] draws them.
 *
 * | State | Covers (the matrix's rows) |
 * | `widget-chips` | medium chips, large chips-adder-assignee, pending (the clock), refused (the bullet), "+", a ticked tail |
 * | `widget-noadd` | medium no-add |
 * | `widget-emptylist` | small empty-list, and the line where the rows would be |
 * | `widget-tickedtail` | large ticked-tail |
 * | `widget-hidden` | keyguard List small hidden-names (and the medium and large with theirs hidden too) |
 * | `widget-done`, `widget-viewonly` | small all-done, refused (viewer): here for the looks Native's goldens don't already hold |
 *
 * The states every look had in Phase 1 (`widget`, `-budget`, `-countdown`, `-pending`, `-empty`) are [WidgetScreenshotTest]'s and
 * [WidgetLooksScreenshotTest]'s.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class WidgetStatesScreenshotTest(
    choiceRaw: String,
    private val dark: Boolean,
) {
    private val choice = WidgetStyleChoice.fromRaw(choiceRaw)
    private val look = WidgetStyleResolver.look(choice, appStyleRaw = null)
    private val native = choice == WidgetStyleChoice.NATIVE

    private fun path(state: String): String {
        val style = if (native) "" else "-${choice.raw.lowercase()}"
        return "src/test/screenshots/widget/$state$style-${if (dark) "dark" else "light"}.png"
    }

    private fun capture(
        state: String,
        snapshot: WidgetListSnapshot,
        hide: Boolean = false,
    ): Unit = captureWidgets(path(state), oneList(snapshot), look, dark, hide = hide)

    @Test
    fun chips() = capture("widget-chips", WidgetFixtures.chores)

    @Test
    fun noAdd() = capture("widget-noadd", WidgetFixtures.groceries.copy(canAdd = false))

    @Test
    fun noItems() = capture("widget-emptylist", WidgetFixtures.groceries.copy(items = emptyList()))

    @Test
    fun tickedTail() = capture("widget-tickedtail", WidgetFixtures.tickedTail)

    @Test
    fun hidden() = capture("widget-hidden", WidgetFixtures.chores, hide = true)

    /** Native's `widget-done` and `widget-viewonly` are [WidgetScreenshotTest]'s. */
    @Test
    fun done() {
        if (!native) capture("widget-done", WidgetFixtures.allDone)
    }

    @Test
    fun viewOnly() {
        if (!native) capture("widget-viewonly", WidgetFixtures.viewOnly)
    }

    companion object {
        private val LOOKS =
            listOf(
                WidgetStyleChoice.NATIVE,
                WidgetStyleChoice.LEDGER,
                WidgetStyleChoice.TINT,
                WidgetStyleChoice.SOFT,
                WidgetStyleChoice.COMPACT,
                WidgetStyleChoice.MATERIAL_YOU,
            )

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}, dark={1}")
        fun modes(): List<Array<Any>> = LOOKS.flatMap { look -> listOf(arrayOf<Any>(look.raw, false), arrayOf<Any>(look.raw, true)) }
    }
}

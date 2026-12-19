package com.mwbm.clearlist.widget

import com.mwbm.clearlist.core.featureslogic.ChoresModel
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.widget.chores.ChoresBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Chores widget's states in every look, light and dark (docs/widgets/DESIGN.md §5.4, §11.4):
 * `src/test/screenshots/chores/chores-<state>-<style>-<mode>.png`.
 *
 * | State | Shows |
 * | `approvals` | a parent's ticks to approve, with Approve on each and "Approve All" on the large widget |
 * | `approvals-notice` | the same with the failure line above the rows |
 * | `mine-with-waiting` | a child's chores with the two-segment ring, one waiting for approval |
 * | `all-done` | a child's chores, every one done |
 * | `nothing-to-approve` | a parent with nothing waiting |
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class ChoresWidgetScreenshotTest(
    private val choice: String,
    private val dark: Boolean,
) {
    private fun capture(
        state: String,
        lists: List<WidgetListSnapshot>,
        mode: ChoresModel.Mode = ChoresModel.Mode.AUTOMATIC,
        notice: String? = null,
        hide: Boolean = false,
    ) = captureBodies(shotPath("chores", state, choice, dark), dark) {
        ChoresBody(ChoresModel.make(lists, mode), notice, lookOfChoice(choice), hide)
    }

    @Test
    fun approvals() = capture("approvals", WidgetFixtures.approvalLists)

    @Test
    fun approvalsNotice() = capture("approvals-notice", WidgetFixtures.approvalLists, notice = WidgetFixtures.NOTICE)

    @Test
    fun mineWithWaiting() = capture("mine-with-waiting", WidgetFixtures.childLists)

    @Test
    fun allDone() = capture("all-done", WidgetFixtures.allDoneLists, mode = ChoresModel.Mode.MY_CHORES)

    @Test
    fun nothingToApprove() =
        capture(
            "nothing-to-approve",
            WidgetFixtures.approvalLists.map {
                it.copy(
                    needsApproval = true,
                    items =
                        it.items.map { item ->
                            item.copy(isPending = false, tick = "allowed")
                        },
                )
            },
        )

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}, dark={1}")
        fun modes(): List<Array<Any>> = lookParameters()
    }
}

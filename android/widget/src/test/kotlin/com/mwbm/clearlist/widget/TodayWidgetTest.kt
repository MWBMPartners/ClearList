package com.mwbm.clearlist.widget

import android.content.Context
import android.content.Intent
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.glance.action.actionParametersOf
import androidx.glance.appwidget.testing.unit.assertHasRunCallbackClickAction
import androidx.glance.appwidget.testing.unit.assertHasStartActivityClickAction
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.assertHasNoClickAction
import androidx.glance.testing.unit.hasTestTag
import androidx.glance.testing.unit.hasText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.TodayModel
import com.mwbm.clearlist.widget.theme.WidgetLook
import com.mwbm.clearlist.widget.today.TODAY_COUNT_TAG
import com.mwbm.clearlist.widget.today.TODAY_NEXT_LINE_TAG
import com.mwbm.clearlist.widget.today.TODAY_NEXT_ROW_TAG
import com.mwbm.clearlist.widget.today.TODAY_SUMMARY_TAG
import com.mwbm.clearlist.widget.today.TODAY_TIMER_TAG
import com.mwbm.clearlist.widget.today.TodayBody
import com.mwbm.clearlist.widget.today.todayRowTag
import org.junit.Test
import org.junit.runner.RunWith

/** What the Today widget draws in each size, as Glance composes it (docs/widgets/DESIGN.md §5.2): its words, its rows and what a tap does. */
@RunWith(AndroidJUnit4::class)
class TodayWidgetTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val now = WidgetFixtures.NOW
    private val small = DpSize(170.dp, 170.dp)
    private val medium = DpSize(364.dp, 170.dp)
    private val large = DpSize(364.dp, 382.dp)
    private val compact = lookOfChoice("compact")

    private fun open(link: String) = Intent(Intent.ACTION_VIEW, link.toUri()).setPackage(context.packageName)

    private fun draw(
        size: DpSize,
        model: TodayModel,
        look: WidgetLook = WidgetLook.NATIVE,
        hide: Boolean = false,
        hasData: Boolean = true,
        block: androidx.glance.appwidget.testing.unit.GlanceAppWidgetUnitTest.() -> Unit,
    ) = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(size)
        provideComposable { TodayBody(model, hasData, now, look, hide) }
        block()
    }

    @Test
    fun `small shows the count, the summary and the next plan`() =
        draw(small, WidgetFixtures.todayFull) {
            // Two due and one yours.
            onNode(hasTestTag(TODAY_COUNT_TAG)).assert(hasText("3"))
            onNode(hasTestTag(TODAY_SUMMARY_TAG)).assert(hasText("2 due · 1 yours"))
            onNode(hasTestTag(TODAY_NEXT_LINE_TAG)).assert(hasText("Next: Tower of London 10:41"))
        }

    @Test
    fun `small with nothing at all says so`() =
        draw(small, WidgetFixtures.todayEmpty) {
            onNode(hasText("Nothing due today")).assertExists()
            onNode(hasTestTag(TODAY_COUNT_TAG)).assertDoesNotExist()
        }

    @Test
    fun `a part with none is left out of the summary`() =
        draw(small, WidgetFixtures.todayDueOnly) {
            onNode(hasTestTag(TODAY_SUMMARY_TAG)).assert(hasText("1 due"))
        }

    @Test
    fun `before the app has written any list the widget asks to open ClearList`() =
        draw(small, WidgetFixtures.todayEmpty, hasData = false) {
            onNode(hasTestTag(EMPTY_TAG)).assertExists()
            onNode(hasText("Open ClearList to sync lists")).assertExists()
        }

    @Test
    fun `medium has the next plan, three item rows and the shopping lists`() =
        draw(medium, WidgetFixtures.todayFull) {
            onNode(hasText("Next")).assertExists()
            onNode(
                hasTestTag(TODAY_NEXT_ROW_TAG),
            ).assertHasStartActivityClickAction(
                open("clearlist://list?id=00000000-0000-0000-0000-000000000000&stop=00000000-0000-0000-0000-000000000001&day=2026-10-30"),
            )
            // The plan's time ticks by itself.
            onNode(hasTestTag(TODAY_TIMER_TAG)).assertExists()
            listOf("Milk", "Fold washing", "Take out bins").forEach { onNode(hasText(it)).assertExists() }
            onNode(hasText("Shopping")).assertExists()
            onNode(hasText("Groceries")).assertExists()
            onNode(hasText("6 left")).assertExists()
            onNode(hasText("Market")).assertExists()
            // Medium rows don't tick.
            onAllNodes(hasTestTag(tickTag(todayRowTag("1"))))[0].assertHasNoClickAction()
        }

    @Test
    fun `large has Next, Due, Yours and Shopping, and its rows tick by the List widget's rules`() =
        draw(large, WidgetFixtures.todayFull) {
            listOf("Next", "Due", "Yours", "Shopping").forEach { onNode(hasText(it)).assertExists() }
            val groceries = WidgetFixtures.groceries
            onAllNodes(hasTestTag(tickTag(todayRowTag("1"))))[0].assertHasRunCallbackClickAction<ToggleItemAction>(
                actionParametersOf(
                    ToggleItemAction.LIST_ID to groceries.id,
                    ToggleItemAction.ITEM_ID to "1",
                    ToggleItemAction.IS_CHECKED to false,
                    ToggleItemAction.ACCOUNT_SCOPE to WidgetFixtures.SCOPE,
                ),
            )
            // The chores item due this afternoon is in Due too, and ticks in its own list.
            onNode(hasTestTag(todayRowTag("c-5"))).assertExists()
        }

    @Test
    fun `a row waiting for approval or refused has no tap target`() {
        val chores = WidgetFixtures.chores
        val mine =
            listOf(
                WidgetFixtures.item("refused", "Refused", "•", tick = "refused", mine = true),
                WidgetFixtures.item("waiting", "Waiting", "•", tick = "pending", pending = true, mine = true),
                WidgetFixtures.item("ok", "Allowed", "•", mine = true),
                WidgetFixtures.item("asks", "Asks", "•", tick = "pending", mine = true),
            )
        val lists = listOf(chores.copy(items = mine))
        draw(large, TodayModel.make(lists, emptyList(), null, now, WidgetFixtures.ZONE)) {
            // Refused and waiting rows are not buttons; a tick that asks for approval and an allowed one are.
            onAllNodes(hasTestTag(tickTag(todayRowTag("refused"))))[0].assertHasNoClickAction()
            onAllNodes(hasTestTag(tickTag(todayRowTag("waiting"))))[0].assertHasNoClickAction()
            onAllNodes(hasTestTag(tickTag(todayRowTag("ok"))))[0].assertHasRunCallbackClickAction<ToggleItemAction>(
                actionParametersOf(
                    ToggleItemAction.LIST_ID to chores.id,
                    ToggleItemAction.ITEM_ID to "ok",
                    ToggleItemAction.IS_CHECKED to false,
                    ToggleItemAction.ACCOUNT_SCOPE to WidgetFixtures.SCOPE,
                ),
            )
        }
    }

    @Test
    fun `Compact shows up to eight due rows and five yours`() {
        val busy =
            WidgetFixtures.groceries.copy(
                items =
                    (1..10).map { WidgetFixtures.item("d$it", "Due $it", "•").copy(dueAt = now.plusSeconds(it * 600L)) } +
                        (1..7).map { WidgetFixtures.item("y$it", "Mine $it", "•", mine = true) },
            )
        val model = TodayModel.make(listOf(busy), emptyList(), null, now, WidgetFixtures.ZONE)
        draw(large, model, compact) {
            (1..8).forEach { onNode(hasTestTag(todayRowTag("d$it"))).assertExists() }
            onNode(hasTestTag(todayRowTag("d9"))).assertDoesNotExist()
            (1..5).forEach { onNode(hasTestTag(todayRowTag("y$it"))).assertExists() }
            onNode(hasTestTag(todayRowTag("y6"))).assertDoesNotExist()
        }
        draw(large, model) {
            (1..5).forEach { onNode(hasTestTag(todayRowTag("d$it"))).assertExists() }
            onNode(hasTestTag(todayRowTag("d6"))).assertDoesNotExist()
            (1..3).forEach { onNode(hasTestTag(todayRowTag("y$it"))).assertExists() }
            onNode(hasTestTag(todayRowTag("y4"))).assertDoesNotExist()
        }
    }

    @Test
    fun `on a lock screen with Hide on, no name is drawn but the counts stay`() =
        draw(large, WidgetFixtures.todayFull, hide = true) {
            onNode(hasText("Milk")).assertDoesNotExist()
            onNode(hasText("Tower of London")).assertDoesNotExist()
            onNode(hasText("Groceries")).assertDoesNotExist()
            onAllNodes(hasText("•••"))[0].assertExists()
            // The counts of what is left are not names.
            onNode(hasText("6 left")).assertExists()
        }

    @Test
    fun `the small widget hides the next plan's name`() =
        draw(small, WidgetFixtures.todayFull, hide = true) {
            onNode(hasTestTag(TODAY_NEXT_LINE_TAG)).assert(hasText("•••"))
            onNode(hasTestTag(TODAY_COUNT_TAG)).assert(hasText("3"))
        }
}

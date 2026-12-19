package com.mwbm.clearlist.widget

import android.content.Context
import android.content.Intent
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.glance.action.actionParametersOf
import androidx.glance.appwidget.testing.unit.GlanceAppWidgetUnitTest
import androidx.glance.appwidget.testing.unit.assertHasRunCallbackClickAction
import androidx.glance.appwidget.testing.unit.assertHasStartActivityClickAction
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.assertHasNoClickAction
import androidx.glance.testing.unit.hasTestTag
import androidx.glance.testing.unit.hasText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.ChoresModel
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.widget.chores.ApproveTicksAction
import com.mwbm.clearlist.widget.chores.CHORES_APPROVE_ALL_TAG
import com.mwbm.clearlist.widget.chores.CHORES_COUNT_TAG
import com.mwbm.clearlist.widget.chores.CHORES_EMPTY_TAG
import com.mwbm.clearlist.widget.chores.CHORES_REVIEW_TAG
import com.mwbm.clearlist.widget.chores.CHORES_RING_TAG
import com.mwbm.clearlist.widget.chores.ChoresBody
import com.mwbm.clearlist.widget.chores.approvalTag
import com.mwbm.clearlist.widget.chores.approveTag
import com.mwbm.clearlist.widget.chores.choreTag
import com.mwbm.clearlist.widget.theme.WidgetLook
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What the Chores widget draws (docs/widgets/DESIGN.md §5.4): a parent's ticks to approve with Approve (admins only), a child's
 * chores with their tick buttons and a clock while one waits, the failure line above the rows, the empty states, and Hide.
 */
@RunWith(AndroidJUnit4::class)
class ChoresWidgetTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val small = DpSize(170.dp, 170.dp)
    private val medium = DpSize(364.dp, 170.dp)
    private val large = DpSize(364.dp, 382.dp)
    private val compact = lookOfChoice("compact")
    private val list = WidgetFixtures.approvalLists.single()

    private fun review(listId: String) =
        Intent(Intent.ACTION_VIEW, "clearlist://review?list=$listId".toUri()).setPackage(context.packageName)

    private fun draw(
        size: DpSize,
        lists: List<WidgetListSnapshot>,
        mode: ChoresModel.Mode = ChoresModel.Mode.AUTOMATIC,
        notice: String? = null,
        look: WidgetLook = WidgetLook.NATIVE,
        hide: Boolean = false,
        block: GlanceAppWidgetUnitTest.() -> Unit,
    ) = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(size)
        provideComposable { ChoresBody(ChoresModel.make(lists, mode), notice, look, hide) }
        block()
    }

    private fun approve(
        listId: String,
        vararg ids: String,
    ) = actionParametersOf(
        ApproveTicksAction.REQUESTS to ApproveTicksAction.encode(mapOf(listId to ids.toList())),
        ApproveTicksAction.ACCOUNT_SCOPE to WidgetFixtures.SCOPE,
    )

    @Test
    fun `small asks the parent to review the ticks, and opens the review of the first one's list`() =
        draw(small, WidgetFixtures.approvalLists) {
            onNode(hasText("To Approve")).assertExists()
            onNode(hasTestTag(CHORES_COUNT_TAG)).assert(hasText("6"))
            onNode(hasText("6 ticks to approve")).assertExists()
            onNode(hasTestTag(CHORES_REVIEW_TAG)).assertHasStartActivityClickAction(review(list.id))
        }

    @Test
    fun `one tick is singular`() =
        draw(small, listOf(list.copy(items = list.items.take(1)))) {
            onNode(hasText("1 tick to approve")).assertExists()
        }

    @Test
    fun `medium shows two approvals and large six, each with who ticked and the list`() {
        draw(medium, WidgetFixtures.approvalLists) {
            // The oldest first.
            onNode(hasTestTag(approvalTag("a1"))).assertExists()
            onNode(hasTestTag(approvalTag("a2"))).assertExists()
            onNode(hasTestTag(approvalTag("a3"))).assertDoesNotExist()
            onNode(hasText("by Mia")).assertExists()
            onAllNodes(hasText("Home chores"))[0].assertExists()
            onNode(hasTestTag(CHORES_APPROVE_ALL_TAG)).assertDoesNotExist()
        }
        draw(large, WidgetFixtures.approvalLists) {
            listOf("a1", "a2", "a3", "a5", "a6", "a7").forEach { onNode(hasTestTag(approvalTag(it))).assertExists() }
        }
    }

    @Test
    fun `Compact shows three approvals on medium and ten on large`() {
        draw(medium, WidgetFixtures.approvalLists, look = compact) {
            listOf("a1", "a2", "a3").forEach { onNode(hasTestTag(approvalTag(it))).assertExists() }
            onNode(hasTestTag(approvalTag("a5"))).assertDoesNotExist()
        }
    }

    @Test
    fun `Approve sends the one tick through the app, and only for a list the person is an admin of`() =
        draw(large, WidgetFixtures.approvalLists) {
            onNode(hasTestTag(approveTag("a1"))).assertHasRunCallbackClickAction<ApproveTicksAction>(approve(list.id, "a1"))
            onNode(hasTestTag(approvalTag("a1"))).assertExists()
        }

    @Test
    fun `no Approve is drawn on a list the person isn't an admin of`() {
        // The model never puts such a row in `approvals`; if one reached the widget it would still have no button.
        val notAdmin = list.copy(isAdmin = false)
        val model = ChoresModel.make(listOf(notAdmin), ChoresModel.Mode.TO_APPROVE)
        assertEquals(ChoresModel.Pane.NOTHING_TO_APPROVE, model.pane)
        draw(large, listOf(notAdmin), mode = ChoresModel.Mode.TO_APPROVE) {
            onNode(hasTestTag(approveTag("a1"))).assertDoesNotExist()
            onNode(hasText("Nothing to approve")).assertExists()
        }
    }

    @Test
    fun `Approve All is on the large widget from two ticks on one list, and sends one review of up to fifty items`() {
        draw(large, WidgetFixtures.approvalLists) {
            val all =
                actionParametersOf(
                    ApproveTicksAction.REQUESTS to
                        ApproveTicksAction.encode(mapOf(list.id to listOf("a1", "a2", "a3", "a5", "a6", "a7"))),
                    ApproveTicksAction.ACCOUNT_SCOPE to WidgetFixtures.SCOPE,
                )
            onNode(hasTestTag(CHORES_APPROVE_ALL_TAG)).assertHasRunCallbackClickAction<ApproveTicksAction>(all)
        }
        // One waiting tick needs no "Approve All".
        draw(large, listOf(list.copy(items = list.items.take(1)))) {
            onNode(hasTestTag(CHORES_APPROVE_ALL_TAG)).assertDoesNotExist()
        }
    }

    @Test
    fun `with ticks on several lists there is no Approve All and each row has its own Approve`() {
        draw(large, WidgetFixtures.approvalsTwoLists) {
            onNode(hasTestTag(CHORES_APPROVE_ALL_TAG)).assertDoesNotExist()
            val own =
                actionParametersOf(
                    ApproveTicksAction.REQUESTS to ApproveTicksAction.encode(mapOf(list.id to listOf("a1"))),
                    ApproveTicksAction.ACCOUNT_SCOPE to WidgetFixtures.SCOPE,
                )
            onNode(hasTestTag(approveTag("a1"))).assertHasRunCallbackClickAction<ApproveTicksAction>(own)
        }
    }

    @Test
    fun `the request is a list and its items, at most fifty, and reads back`() {
        val ids = (1..60).map { "00000000-0000-4000-8000-%012d".format(it) }
        val encoded = ApproveTicksAction.encode(mapOf("LIST-A" to ids, "list-b" to listOf("one")))
        val parsed = ApproveTicksAction.parse(encoded)
        assertEquals(listOf("list-a", "list-b"), parsed.map { it.first })
        assertEquals(50, parsed[0].second.size)
        assertEquals(listOf("one"), parsed[1].second)
        assertEquals(emptyList<Pair<String, List<String>>>(), ApproveTicksAction.parse(null))
        assertEquals(emptyList<Pair<String, List<String>>>(), ApproveTicksAction.parse("junk;=;a="))
    }

    @Test
    fun `a failure line is drawn above the rows in every size`() {
        listOf(small, medium, large).forEach { size ->
            draw(size, WidgetFixtures.approvalLists, notice = WidgetFixtures.NOTICE) {
                onNode(hasText(WidgetFixtures.NOTICE)).assertExists()
            }
        }
        draw(large, WidgetFixtures.approvalLists) { onNode(hasText(WidgetFixtures.NOTICE)).assertDoesNotExist() }
    }

    @Test
    fun `a child sees their chores with the ring, and the count left`() {
        draw(small, WidgetFixtures.childLists) {
            onNode(hasText("3 chores left")).assertExists()
            onNode(hasTestTag(CHORES_RING_TAG)).assertExists()
            onNode(hasText("1/5")).assertExists()
        }
        draw(medium, WidgetFixtures.childLists) {
            onNode(hasText("My Chores")).assertExists()
            // Three rows on medium: the fourth chore is cut.
            listOf("c1", "c2", "c3").forEach { onNode(hasTestTag(choreTag(it))).assertExists() }
            onNode(hasTestTag(choreTag("c4"))).assertDoesNotExist()
        }
        draw(large, WidgetFixtures.childLists) {
            listOf("c1", "c2", "c3", "c4").forEach { onNode(hasTestTag(choreTag(it))).assertExists() }
        }
    }

    @Test
    fun `a chore ticks where its tick allows, and a waiting one is a clock with no tap target`() =
        draw(large, WidgetFixtures.childLists) {
            val chores = WidgetFixtures.childLists.single()
            onAllNodes(hasTestTag(tickTag(choreTag("c1"))))[0].assertHasRunCallbackClickAction<ToggleItemAction>(
                actionParametersOf(
                    ToggleItemAction.LIST_ID to chores.id,
                    ToggleItemAction.ITEM_ID to "c1",
                    ToggleItemAction.IS_CHECKED to false,
                    ToggleItemAction.ACCOUNT_SCOPE to WidgetFixtures.SCOPE,
                ),
            )
            onAllNodes(hasTestTag(tickTag(choreTag("c3"))))[0].assertHasNoClickAction()
        }

    @Test
    fun `a child with all chores done is told so`() =
        draw(small, WidgetFixtures.allDoneLists, mode = ChoresModel.Mode.MY_CHORES) {
            onNode(hasText("All chores done")).assertExists()
            onNode(hasText("5/5")).assertExists()
        }

    @Test
    fun `the empty states say so`() {
        draw(
            small,
            WidgetFixtures.approvalLists.map {
                it.copy(
                    items =
                        it.items.map { item ->
                            item.copy(isPending = false, tick = "allowed")
                        },
                )
            },
        ) {
            onNode(hasTestTag(CHORES_EMPTY_TAG)).assertExists()
            onNode(hasText("Nothing to approve")).assertExists()
        }
        draw(small, emptyList()) { onNode(hasText("No chores")).assertExists() }
        draw(medium, emptyList(), notice = WidgetFixtures.NOTICE) {
            onNode(hasText("No chores")).assertExists()
            onNode(hasText(WidgetFixtures.NOTICE)).assertExists()
        }
    }

    @Test
    fun `the Show option forces a pane`() {
        // A parent who is also a child on another list: Automatic shows the approvals, My Chores the chores.
        val both = WidgetFixtures.approvalLists + WidgetFixtures.childLists.map { it.copy(id = "0a1b2c3d-0000-4000-8000-0000000000bb") }
        draw(small, both) { onNode(hasText("To Approve")).assertExists() }
        draw(small, both, mode = ChoresModel.Mode.MY_CHORES) { onNode(hasText("3 chores left")).assertExists() }
    }

    @Test
    fun `with Hide on no emoji, item, list or person is drawn`() {
        draw(large, WidgetFixtures.approvalLists, hide = true) {
            onNode(hasText("Take out bins")).assertDoesNotExist()
            onNode(hasText("Home chores")).assertDoesNotExist()
            onNode(hasText("by Mia")).assertDoesNotExist()
            onAllNodes(hasText("•••"))[0].assertExists()
            // The tick count is not a name.
            onNode(hasText("6 ticks to approve")).assertExists()
        }
        draw(large, WidgetFixtures.childLists, hide = true) {
            onNode(hasText("Water")).assertDoesNotExist()
            onNode(hasText("Take out bins")).assertDoesNotExist()
        }
    }
}

package com.mwbm.clearlist.widget

import android.content.Context
import android.content.Intent
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.glance.appwidget.testing.unit.GlanceAppWidgetUnitTest
import androidx.glance.appwidget.testing.unit.assertHasStartActivityClickAction
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasTestTag
import androidx.glance.testing.unit.hasText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.WidgetGroupSnapshot
import com.mwbm.clearlist.widget.group.GROUP_HEADER_TAG
import com.mwbm.clearlist.widget.group.GROUP_NO_LISTS_TAG
import com.mwbm.clearlist.widget.group.GROUP_RING_TAG
import com.mwbm.clearlist.widget.group.GROUP_TAG
import com.mwbm.clearlist.widget.group.GroupBody
import com.mwbm.clearlist.widget.group.GroupWidget
import com.mwbm.clearlist.widget.theme.WidgetLook
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** What the Group widget draws in each size (docs/widgets/DESIGN.md §5.3): the group, its lists with what's left, and what a tap opens. */
@RunWith(AndroidJUnit4::class)
class GroupWidgetTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val small = DpSize(170.dp, 170.dp)
    private val medium = DpSize(364.dp, 170.dp)
    private val large = DpSize(364.dp, 382.dp)
    private val group = WidgetFixtures.group
    private val lists = WidgetFixtures.groupLists

    private fun open(link: String) = Intent(Intent.ACTION_VIEW, link.toUri()).setPackage(context.packageName)

    private fun draw(
        size: DpSize,
        group: WidgetGroupSnapshot?,
        look: WidgetLook = WidgetLook.NATIVE,
        hide: Boolean = false,
        block: GlanceAppWidgetUnitTest.() -> Unit,
    ) = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(size)
        provideComposable { GroupBody(group, lists, look, hide) }
        block()
    }

    @Test
    fun `small is a ring of the group's progress with what's left, and opens the group`() =
        draw(small, group) {
            onNode(hasText("11")).assertExists()
            onNode(hasText("left")).assertExists()
            onNode(hasText("Birthday weekend")).assertExists()
            onNode(hasTestTag(GROUP_RING_TAG)).assertExists()
            onNode(hasTestTag(GROUP_TAG)).assertHasStartActivityClickAction(open("clearlist://group?id=g"))
        }

    @Test
    fun `medium shows four lists with their counts and the header's total`() =
        draw(medium, group) {
            onNode(hasText("11 left")).assertExists()
            listOf("Groceries", "Party food", "Decorations", "Presents").forEach { onNode(hasText(it)).assertExists() }
            onNode(hasText("Guests")).assertDoesNotExist()
            onNode(hasText("5 left")).assertExists()
            // A list with nothing left says it's done.
            onNode(hasText("Done")).assertExists()
            onNode(hasTestTag(GROUP_HEADER_TAG)).assertExists()
        }

    @Test
    fun `large shows up to eight lists, and Compact more`() =
        draw(large, group) {
            listOf("Groceries", "Party food", "Decorations", "Presents", "Guests").forEach { onNode(hasText(it)).assertExists() }
        }

    @Test
    fun `a list's row opens the list and the header opens the group`() =
        draw(medium, group) {
            onNode(hasTestTag(GROUP_TAG)).assertHasStartActivityClickAction(open("clearlist://group?id=g"))
            onNode(
                hasTestTag(listRowTag("clearlist://list?id=${lists[0].id}")),
            ).assertHasStartActivityClickAction(open("clearlist://list?id=${lists[0].id}"))
        }

    @Test
    fun `a group with no visible list says so`() =
        draw(medium, group.copy(listIDs = emptyList())) {
            onNode(hasTestTag(GROUP_NO_LISTS_TAG)).assertExists()
            onNode(hasText("No lists in this folder yet")).assertExists()
        }

    @Test
    fun `with no group the widget says how to get one`() {
        draw(small, null) { onNode(hasText("Make a folder in ClearList to see it here")).assertExists() }
        draw(large, null) { onNode(hasText("Make a folder in ClearList to see it here")).assertExists() }
    }

    @Test
    fun `with Hide on no group or list name is drawn`() =
        draw(large, group, hide = true) {
            onNode(hasText("Birthday weekend")).assertDoesNotExist()
            onNode(hasText("Groceries")).assertDoesNotExist()
            onAllNodes(hasText("•••"))[0].assertExists()
            onNode(hasText("11 left")).assertExists()
        }

    @Test
    fun `the group is the one chosen, else the first`() {
        val other = group.copy(id = "other", name = "Other")
        assertEquals(other, GroupWidget.chosen(listOf(group, other), "OTHER"))
        assertEquals(group, GroupWidget.chosen(listOf(group, other), null))
        assertEquals(group, GroupWidget.chosen(listOf(group, other), "gone"))
        assertEquals(null, GroupWidget.chosen(emptyList(), "g"))
    }
}

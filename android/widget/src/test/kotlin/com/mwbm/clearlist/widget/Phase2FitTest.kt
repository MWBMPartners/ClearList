package com.mwbm.clearlist.widget

import android.content.pm.ApplicationInfo
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.ChoresModel
import com.mwbm.clearlist.core.featureslogic.WidgetInboxSnapshot
import com.mwbm.clearlist.testing.screenshot.MainLooper
import com.mwbm.clearlist.widget.chores.ChoresBody
import com.mwbm.clearlist.widget.group.GroupBody
import com.mwbm.clearlist.widget.inbox.InboxBody
import com.mwbm.clearlist.widget.today.TodayBody
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Today, Group, Chores and Smart Inbox widgets at font scale 2.0, Android's largest, left to right and in `ar-XB`'s right to left,
 * in Native and in Compact (the densest look, with the most rows), drawn as the launcher draws them: their text keeps iOS's fixed
 * points (the same rule as [WidgetFitTest]), so no line may be wider than its box or cut off below it. A name that is meant to shorten
 * on one line may end in an ellipsis. No images are recorded.
 */
@OptIn(ExperimentalGlanceRemoteViewsApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi", fontScale = 2.0f)
class Phase2FitTest {
    private val sizes = listOf(DpSize(170.dp, 170.dp), DpSize(364.dp, 170.dp), DpSize(364.dp, 382.dp))
    private val looks = listOf("native", "compact")

    private fun check(
        name: String,
        direction: Int,
        size: DpSize,
        body: @Composable () -> Unit,
    ) {
        lateinit var frame: FrameLayout
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertEquals(2.0f, activity.resources.configuration.fontScale)
                val density = activity.resources.displayMetrics.density
                activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
                frame = FrameLayout(activity)
                frame.layoutDirection = direction
                val views = runBlocking { GlanceRemoteViews().compose(activity, size) { body() }.remoteViews }
                frame.addView(
                    views.apply(activity, frame),
                    FrameLayout.LayoutParams((size.width.value * density).toInt(), (size.height.value * density).toInt()),
                )
                activity.setContentView(
                    frame,
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                )
            }
            MainLooper.idle()
            scenario.onActivity { assertEquals("$name at $size", emptyList<String>(), problems(frame, allowEllipsis = true)) }
        }
    }

    private fun everything(direction: Int) {
        for (choice in looks) {
            val look = lookOfChoice(choice)
            for (size in sizes) {
                check("Today full ($choice)", direction, size) { TodayBody(WidgetFixtures.todayFull, true, WidgetFixtures.NOW, look) }
                check("Today empty ($choice)", direction, size) { TodayBody(WidgetFixtures.todayEmpty, true, WidgetFixtures.NOW, look) }
                check("Group ($choice)", direction, size) { GroupBody(WidgetFixtures.group, WidgetFixtures.groupLists, look) }
                check("Group none ($choice)", direction, size) { GroupBody(null, WidgetFixtures.groupLists, look) }
                check("Approvals ($choice)", direction, size) {
                    ChoresBody(ChoresModel.make(WidgetFixtures.approvalLists, ChoresModel.Mode.AUTOMATIC), WidgetFixtures.NOTICE, look)
                }
                check("Chores ($choice)", direction, size) {
                    ChoresBody(ChoresModel.make(WidgetFixtures.childLists, ChoresModel.Mode.AUTOMATIC), null, look)
                }
                check("Inbox ($choice)", direction, size) { InboxBody(WidgetInboxSnapshot(count = 12, enabled = true), look) }
            }
        }
    }

    @Test
    fun `the Phase 2 widgets fit at the largest text, left to right`() = everything(View.LAYOUT_DIRECTION_LTR)

    @Test
    @Config(qualifiers = "ar-rXB-w402dp-h874dp-hdpi")
    fun `the Phase 2 widgets fit at the largest text and right to left`() = everything(View.LAYOUT_DIRECTION_RTL)
}

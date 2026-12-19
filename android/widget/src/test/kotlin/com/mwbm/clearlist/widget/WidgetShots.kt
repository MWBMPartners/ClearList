package com.mwbm.clearlist.widget

import android.graphics.Color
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
import com.github.takahirom.roborazzi.captureRoboImage
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.testing.screenshot.MainLooper
import com.mwbm.clearlist.widget.theme.WidgetLook
import kotlinx.coroutines.runBlocking
import org.robolectric.RuntimeEnvironment
import java.time.Instant

/**
 * One golden of the List widget in a state and a look (docs/widgets/DESIGN.md §11.4): its three sizes as iOS's gallery lays them out,
 * small, medium and large at 170 × 170, 364 × 170 and 364 × 382 on a 402 × 874 screen, drawn as the launcher draws them (Glance's
 * RemoteViews applied to views). Every screenshot test of the List widget draws through here.
 */
internal fun captureWidgets(
    path: String,
    data: WidgetData,
    look: WidgetLook,
    dark: Boolean,
    now: Instant = Instant.parse("2026-10-30T09:41:00Z"),
    hide: Boolean = false,
) = captureBodies(path, dark) { WidgetBody(data, null, now, look, hide) }

/** The three sizes (small, medium, large), as the gallery lays them out, and the small one alone. */
internal val ALL_SIZES: List<DpSize> = listOf(DpSize(170.dp, 170.dp), DpSize(364.dp, 170.dp), DpSize(364.dp, 382.dp))
internal val SMALL_ONLY: List<DpSize> = ALL_SIZES.take(1)

/**
 * A golden of any widget: [body] drawn at each of [sizes], stacked as iOS's gallery stacks them (20 apart, the widest 19 in, centred
 * between the status bar and the home indicator), as the launcher draws them. The Today, Group, Chores and Smart Inbox goldens
 * are made here.
 */
@OptIn(ExperimentalGlanceRemoteViewsApi::class)
internal fun captureBodies(
    path: String,
    dark: Boolean,
    sizes: List<DpSize> = ALL_SIZES,
    body: @Composable () -> Unit,
) {
    if (dark) RuntimeEnvironment.setQualifiers("+night")
    ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
        scenario.onActivity { activity ->
            val density = activity.resources.displayMetrics.density

            fun px(dp: Int) = (dp * density).toInt()
            val screen = FrameLayout(activity).apply { setBackgroundColor(if (dark) Color.BLACK else 0xFFF2F2F7.toInt()) }
            val top = 62 + (874 - 62 - 34 - 762) / 2
            sizes.forEachIndexed { index, size ->
                val views = runBlocking { GlanceRemoteViews().compose(activity, size) { body() }.remoteViews }
                val widget: View = views.apply(activity, screen)
                val params = FrameLayout.LayoutParams(px(size.width.value.toInt()), px(size.height.value.toInt()))
                params.leftMargin = px(19)
                params.topMargin = px(top + index * 190)
                screen.addView(widget, params)
            }
            activity.setContentView(
                screen,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
        }
        MainLooper.idle()
        scenario.onActivity { activity -> awaitDrawn(activity.window.decorView) }
        scenario.onActivity { activity -> activity.window.decorView.captureRoboImage(path) }
    }
}

/** [snapshot] as the widget's only list. */
internal fun oneList(snapshot: WidgetListSnapshot?): WidgetData = WidgetData(listOfNotNull(snapshot), groceryId = "")

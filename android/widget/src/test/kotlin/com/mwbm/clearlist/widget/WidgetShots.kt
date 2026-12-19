package com.mwbm.clearlist.widget

import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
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
@OptIn(ExperimentalGlanceRemoteViewsApi::class)
internal fun captureWidgets(
    path: String,
    data: WidgetData,
    look: WidgetLook,
    dark: Boolean,
    now: Instant = Instant.parse("2026-10-30T09:41:00Z"),
    hide: Boolean = false,
) {
    if (dark) RuntimeEnvironment.setQualifiers("+night")
    ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
        scenario.onActivity { activity ->
            val density = activity.resources.displayMetrics.density

            fun px(dp: Int) = (dp * density).toInt()
            val screen = FrameLayout(activity).apply { setBackgroundColor(if (dark) Color.BLACK else 0xFFF2F2F7.toInt()) }
            // iOS's gallery: the three tiles stacked 20 apart, the widest 19 in, centred between the status bar (62)
            // and the home indicator (34).
            val top = 62 + (874 - 62 - 34 - 762) / 2
            listOf(
                Triple(DpSize(170.dp, 170.dp), 19, top),
                Triple(DpSize(364.dp, 170.dp), 19, top + 190),
                Triple(DpSize(364.dp, 382.dp), 19, top + 380),
            ).forEach { (size, x, y) ->
                val views =
                    runBlocking {
                        GlanceRemoteViews().compose(activity, size) { WidgetBody(data, null, now, look, hide) }.remoteViews
                    }
                val widget: View = views.apply(activity, screen)
                val params = FrameLayout.LayoutParams(px(size.width.value.toInt()), px(size.height.value.toInt()))
                params.leftMargin = px(x)
                params.topMargin = px(y)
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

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
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.time.Instant

/**
 * The widget's three sizes in each state, light and dark (src/test/screenshots/widget/<state>-<mode>.png), drawn as the
 * launcher draws them (Glance's RemoteViews applied to views) and laid out as iOS's references are,
 * docs/ios-reference/widget/<state>-<mode>.png (`tools/capture_ios_extensions.sh`): small, medium and large at
 * 170 × 170, 364 × 170 and 364 × 382 on a 402 × 874 screen. `check` compares them pixel for pixel.
 */
@OptIn(ExperimentalGlanceRemoteViewsApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class WidgetScreenshotTest(
    private val dark: Boolean,
) {
    private val now = Instant.parse("2026-10-30T09:41:00Z")

    /** The widget's sample as the app writes a list the user can change (iOS's gallery screens but `widget-preview`). */
    private val sample = WidgetListSnapshot.SAMPLE.copy(isReadOnly = false)

    private fun capture(
        state: String,
        data: WidgetData,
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
                            GlanceRemoteViews().compose(activity, size) { WidgetBody(data, null, now) }.remoteViews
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
            scenario.onActivity { activity ->
                activity.window.decorView.captureRoboImage("src/test/screenshots/widget/$state-${if (dark) "dark" else "light"}.png")
            }
        }
    }

    private fun one(snapshot: WidgetListSnapshot?) = WidgetData(listOfNotNull(snapshot), groceryId = "")

    /** iOS `widget-*`: the sample, two of eight collected. */
    @Test
    fun widget() = capture("widget", one(sample))

    /** iOS `widget-preview-*`: the sample as the widget picker shows it; it doesn't say the list can be changed. */
    @Test
    fun preview() = capture("widget-preview", one(WidgetListSnapshot.SAMPLE))

    /** iOS `widget-budget-*`: £34 of £40, "85%", orange. */
    @Test
    fun budget() = capture("widget-budget", one(sample.copy(budget = 40.0, estimatedSpend = 34.0)))

    /** iOS `widget-over-*`: £36.60 of £30, "122%", red. */
    @Test
    fun over() = capture("widget-over", one(sample.copy(budget = 30.0, estimatedSpend = 36.6)))

    /** iOS `widget-countdown-*`: "2 days, 14 hrs". */
    @Test
    fun countdown() = capture("widget-countdown", one(sample.copy(eventDate = now.plus(Duration.ofDays(2).plusHours(14).plusMinutes(30)))))

    /** iOS `widget-timer-*`: the final day's timer, 5 hours 12 minutes to go. */
    @Test
    fun timer() = capture("widget-timer", one(sample.copy(eventDate = now.plus(Duration.ofHours(5).plusMinutes(12).plusSeconds(25)))))

    /** iOS `widget-time-*`: "It's time!" ten minutes after. */
    @Test
    fun time() = capture("widget-time", one(sample.copy(eventDate = now.minusSeconds(600))))

    /** iOS `widget-viewonly-*`: a view-only copy's rows, which can't be ticked. */
    @Test
    fun viewOnly() = capture("widget-viewonly", one(sample.copy(isReadOnly = true)))

    /** iOS `widget-done-*`: everything collected. */
    @Test
    fun done() = capture("widget-done", one(sample.copy(items = sample.items.map { it.copy(isChecked = true) })))

    /** Two of the unticked items have a tick waiting for an admin (docs/groups/DESIGN.md D40): a clock on the medium rows, in the large circles. */
    @Test
    fun pending() =
        capture(
            "widget-pending",
            one(sample.copy(items = sample.items.map { if (it.id == "1" || it.id == "4") it.copy(isPending = true) else it })),
        )

    /** iOS `widget-empty-*`: no list yet. */
    @Test
    fun empty() = capture("widget-empty", one(null))

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun modes(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
    }
}

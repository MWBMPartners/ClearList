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
import com.mwbm.clearlist.core.data.NowNextData
import com.mwbm.clearlist.core.featureslogic.NowNextPlan
import com.mwbm.clearlist.core.featureslogic.NowNextTrip
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.testing.screenshot.MainLooper
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant

/**
 * The Now and Next widget small and medium in each phase, light and dark (src/test/screenshots/now-next/<state>-<mode>.png),
 * drawn as the launcher draws them (Glance's RemoteViews applied to views), 170 × 170 and 364 × 170 as iOS's families are.
 * `check` compares them pixel for pixel.
 */
@OptIn(ExperimentalGlanceRemoteViewsApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class TripNowNextWidgetScreenshotTest(
    private val dark: Boolean,
) {
    private val trip = "0a1b2c3d-0000-4000-8000-0000000000aa"
    private val stop = "0a1b2c3d-0000-4000-8000-0000000000bb"

    /** 11:00 in London. */
    private val start = Instant.parse("2026-06-02T10:00:00Z").epochSecond

    private fun plan(
        id: String,
        name: String,
        at: Long,
        travel: Long? = null,
    ) = NowNextPlan(
        id = id,
        tripId = trip,
        stopId = stop,
        day = "2026-06-02",
        name = name,
        start = at,
        zoneId = "Europe/London",
        travelSeconds = travel,
        travelMode = if (travel == null) null else TravelMode.WALK,
    )

    private val data =
        NowNextData(
            plans = listOf(plan("a", "Tower of London", start, travel = 840), plan("b", "Dinner at the Wharf", start + 28_800)),
            trips = mapOf(trip to NowNextTrip("Spring tour", "🧭", "#2DD4BF")),
        )

    private fun capture(
        state: String,
        data: NowNextData,
        now: Long,
    ) {
        if (dark) RuntimeEnvironment.setQualifiers("+night")
        val instant = Instant.ofEpochSecond(now)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val density = activity.resources.displayMetrics.density

                fun px(dp: Int) = (dp * density).toInt()
                val screen = FrameLayout(activity).apply { setBackgroundColor(if (dark) Color.BLACK else 0xFFF2F2F7.toInt()) }
                listOf(Triple(DpSize(170.dp, 170.dp), 19, 100), Triple(DpSize(364.dp, 170.dp), 19, 290)).forEach { (size, x, y) ->
                    val views =
                        runBlocking {
                            GlanceRemoteViews().compose(activity, size) { NowNextBody(nowNextContent(data, instant), instant) }.remoteViews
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
                activity.window.decorView.captureRoboImage("src/test/screenshots/now-next/$state-${if (dark) "dark" else "light"}.png")
            }
        }
    }

    /** "Leave in 46:00", the journey and the Then line. */
    @Test
    fun leaveIn() = capture("now-next-leave-in", data, start - 3_600)

    /** "Time to leave", no timer. */
    @Test
    fun timeToLeave() = capture("now-next-time-to-leave", data, start - 300)

    /** "Starts in 30:00" for a plan with no travel time. */
    @Test
    fun startsIn() = capture("now-next-starts-in", data.copy(plans = listOf(plan("a", "Tower of London", start))), start - 1_800)

    /** No plans coming up. */
    @Test
    fun empty() = capture("now-next-empty", NowNextData(), start)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun modes(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
    }
}

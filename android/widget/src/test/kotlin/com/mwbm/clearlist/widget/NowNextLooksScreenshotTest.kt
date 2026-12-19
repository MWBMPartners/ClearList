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
import com.mwbm.clearlist.widget.theme.WidgetStyleChoice
import com.mwbm.clearlist.widget.theme.WidgetStyleResolver
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant

/**
 * The Now and Next widget in the looks besides Native, light and dark (src/test/screenshots/now-next/<state>-<style>-<mode>.png),
 * small and medium as [TripNowNextWidgetScreenshotTest] draws Native. `check` compares them pixel for pixel.
 */
@OptIn(ExperimentalGlanceRemoteViewsApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class NowNextLooksScreenshotTest(
    choiceRaw: String,
    private val dark: Boolean,
) {
    private val choice = WidgetStyleChoice.fromRaw(choiceRaw)
    private val look = WidgetStyleResolver.look(choice, appStyleRaw = null)

    private fun path(state: String) = "src/test/screenshots/now-next/$state-${choice.raw.lowercase()}-${if (dark) "dark" else "light"}.png"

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
                            GlanceRemoteViews()
                                .compose(
                                    activity,
                                    size,
                                ) { NowNextBody(nowNextContent(data, instant), instant, look) }
                                .remoteViews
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
                activity.window.decorView.captureRoboImage(path(state))
            }
        }
    }

    @Test
    fun leaveIn() = capture("now-next-leave-in", data, start - 3_600)

    @Test
    fun startsIn() = capture("now-next-starts-in", data.copy(plans = listOf(plan("a", "Tower of London", start))), start - 1_800)

    @Test
    fun empty() = capture("now-next-empty", NowNextData(), start)

    companion object {
        private val LOOKS =
            listOf(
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

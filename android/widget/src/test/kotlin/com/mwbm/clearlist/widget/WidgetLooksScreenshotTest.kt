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
import com.mwbm.clearlist.widget.theme.WidgetStyleChoice
import com.mwbm.clearlist.widget.theme.WidgetStyleResolver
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
 * The List widget in the looks besides Native (Ledger, Tint, Soft, Compact, Material You), light and dark
 * (src/test/screenshots/widget/<state>-<style>-<mode>.png), drawn as [WidgetScreenshotTest] draws Native: small, medium
 * and large at 170 × 170, 364 × 170 and 364 × 382. The states are the ones that show what a look changes; the rest of
 * DESIGN §11.4's states belong to Phase 2 with their content. `check` compares them pixel for pixel.
 */
@OptIn(ExperimentalGlanceRemoteViewsApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class WidgetLooksScreenshotTest(
    choiceRaw: String,
    private val dark: Boolean,
) {
    private val choice = WidgetStyleChoice.fromRaw(choiceRaw)
    private val look = WidgetStyleResolver.look(choice, appStyleRaw = null)
    private val now = Instant.parse("2026-10-30T09:41:00Z")
    private val sample = WidgetListSnapshot.SAMPLE.copy(isReadOnly = false)

    private fun path(state: String) = "src/test/screenshots/widget/$state-${choice.raw.lowercase()}-${if (dark) "dark" else "light"}.png"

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
                            GlanceRemoteViews().compose(activity, size) { WidgetBody(data, null, now, look) }.remoteViews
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

    private fun one(snapshot: WidgetListSnapshot?) = WidgetData(listOfNotNull(snapshot), groceryId = "")

    @Test
    fun widget() = capture("widget", one(sample))

    @Test
    fun budget() = capture("widget-budget", one(sample.copy(budget = 40.0, estimatedSpend = 34.0)))

    @Test
    fun countdown() = capture("widget-countdown", one(sample.copy(eventDate = now.plus(Duration.ofDays(2).plusHours(14).plusMinutes(30)))))

    @Test
    fun pending() =
        capture(
            "widget-pending",
            one(sample.copy(items = sample.items.map { if (it.id == "1" || it.id == "4") it.copy(isPending = true) else it })),
        )

    @Test
    fun empty() = capture("widget-empty", one(null))

    companion object {
        /** Every look but Native, which [WidgetScreenshotTest] records under the original names. */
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

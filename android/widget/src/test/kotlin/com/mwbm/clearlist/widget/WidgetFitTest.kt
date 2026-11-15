package com.mwbm.clearlist.widget

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.testing.screenshot.MainLooper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.time.Instant

/**
 * The widget's three sizes at font scale 2.0, Android's largest, left to right and in `ar-XB`'s right to left (AND-T23),
 * drawn as the launcher draws them (Glance's RemoteViews applied to views): iOS sets its widget text in fixed point
 * sizes, so [fixed] keeps each at its points whatever the font scale, and every line must still show whole (no "…", no
 * line cut by its box or wider than it). Right to left puts a row's emoji at the right and its amount at the left. No
 * images are recorded.
 */
@OptIn(ExperimentalGlanceRemoteViewsApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi", fontScale = 2.0f)
class WidgetFitTest {
    private val now = Instant.parse("2026-10-30T09:41:00Z")
    private val sample = WidgetListSnapshot.SAMPLE.copy(isReadOnly = false)
    private val small = DpSize(170.dp, 170.dp)
    private val medium = DpSize(364.dp, 170.dp)
    private val large = DpSize(364.dp, 382.dp)

    /** Draws [data] at [size] as the launcher does, in [direction], and runs [check] on the laid out views. */
    private fun drawn(
        size: DpSize,
        data: WidgetData,
        direction: Int,
        check: (frame: ViewGroup, activity: Activity) -> Unit,
    ) {
        lateinit var frame: FrameLayout
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertEquals(2.0f, activity.resources.configuration.fontScale)
                val density = activity.resources.displayMetrics.density
                // The app's manifest says supportsRtl; this library's test application doesn't, and views then stay left to right.
                activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
                frame = FrameLayout(activity)
                frame.layoutDirection = direction
                val views = runBlocking { GlanceRemoteViews().compose(activity, size) { WidgetBody(data, null, now) }.remoteViews }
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
            scenario.onActivity { activity -> check(frame, activity) }
        }
    }

    private fun texts(view: View): List<TextView> =
        when (view) {
            is TextView -> listOf(view)
            is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
            else -> emptyList()
        }

    private fun shown(frame: ViewGroup) = texts(frame).filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }

    /** Every line whole: nothing ended in "…", no line wider than its box, and no more lines than the box holds. */
    private fun problems(frame: ViewGroup): List<String> =
        shown(frame).flatMap { view ->
            val layout = view.layout ?: return@flatMap listOf("\"${view.text}\" has no layout")
            val room = view.width - view.totalPaddingLeft - view.totalPaddingRight
            buildList {
                for (line in 0 until layout.lineCount) {
                    if (layout.getEllipsisCount(line) > 0) add("\"${view.text}\" ends in an ellipsis")
                    if (layout.getLineWidth(line) >
                        room + 1f
                    ) {
                        add("\"${view.text}\" is wider than its box (${layout.getLineWidth(line)} > $room)")
                    }
                }
                // As TextFit allows: more than half a line below its box is cut off.
                val line = layout.height / layout.lineCount.coerceAtLeast(1)
                if (layout.height - view.height > line / 2) add("\"${view.text}\" is cut off below (${layout.height} in ${view.height})")
            }
        }

    private fun at(
        frame: ViewGroup,
        text: String,
    ): Float {
        val view = shown(frame).first { it.text.toString() == text }
        val where = IntArray(2)
        view.getLocationInWindow(where)
        return where[0] + view.width / 2f
    }

    private fun one(snapshot: WidgetListSnapshot) = WidgetData(listOf(snapshot), groceryId = "")

    private val states =
        mapOf(
            "a list" to sample,
            "a budget" to sample.copy(budget = 40.0, estimatedSpend = 34.0),
            "a countdown" to sample.copy(eventDate = now.plus(Duration.ofDays(2).plusHours(14).plusMinutes(30))),
            "a timer" to sample.copy(eventDate = now.plus(Duration.ofHours(5).plusMinutes(12).plusSeconds(25))),
        )

    @Test
    @Config(qualifiers = "ar-rXB-w402dp-h874dp-hdpi")
    fun `widget rows fit at the largest text and mirror right to left`() {
        drawn(large, one(sample), View.LAYOUT_DIRECTION_RTL) { frame, _ ->
            assertEquals(emptyList<String>(), problems(frame))
            // The emoji leads each row and its amount trails it: right and left of the row's name's middle.
            assertTrue(at(frame, "🥛") > at(frame, "Milk"))
            val cheddarAmount = shown(frame).first { it.text.endsWith(" g") }.text.toString()
            assertTrue(at(frame, "Cheddar") > at(frame, cheddarAmount))
        }
    }

    @Test
    fun `widget rows fit at the largest text, left to right`() {
        drawn(large, one(sample), View.LAYOUT_DIRECTION_LTR) { frame, _ ->
            assertEquals(emptyList<String>(), problems(frame))
            assertTrue(at(frame, "🥛") < at(frame, "Milk"))
        }
    }

    @Test
    fun `every size's text keeps iOS's points at the largest text and fits in each state`() {
        listOf(small, medium, large).forEach { size ->
            states.forEach { (name, snapshot) ->
                drawn(size, one(snapshot), View.LAYOUT_DIRECTION_LTR) { frame, activity ->
                    assertEquals("$name at $size", emptyList<String>(), problems(frame))
                    // The list's name is 12 pt in the small widget, 15 in the medium and 17 in the large.
                    val points = mapOf(small to 12f, medium to 15f, large to 17f).getValue(size)
                    val title = shown(frame).first { it.text.toString() == "Groceries" }
                    assertEquals(points * activity.resources.displayMetrics.density, title.textSize, 0.6f)
                }
            }
        }
    }

    @Test
    @Config(qualifiers = "ar-rXB-w402dp-h874dp-hdpi")
    fun `every size fits at the largest text and right to left`() {
        listOf(small, medium, large).forEach { size ->
            states.forEach { (name, snapshot) ->
                drawn(size, one(snapshot), View.LAYOUT_DIRECTION_RTL) { frame, _ ->
                    assertEquals("$name at $size", emptyList<String>(), problems(frame))
                }
            }
        }
    }
}

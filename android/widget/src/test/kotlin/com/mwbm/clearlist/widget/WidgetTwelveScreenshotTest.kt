package com.mwbm.clearlist.widget

import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.widget.theme.WidgetStyleChoice
import com.mwbm.clearlist.widget.theme.WidgetStyleResolver
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant

/** Compact's twelve rows in the large widget (DESIGN §3.3), light and dark (src/test/screenshots/widget/widget-twelve-compact-<mode>.png). */
@OptIn(ExperimentalGlanceRemoteViewsApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class WidgetTwelveScreenshotTest(
    private val dark: Boolean,
) {
    private val look = WidgetStyleResolver.look(WidgetStyleChoice.COMPACT, appStyleRaw = null)
    private val now = Instant.parse("2026-10-30T09:41:00Z")
    private val sample = WidgetFixtures.groceries

    private fun path(state: String) = "src/test/screenshots/widget/$state-compact-${if (dark) "dark" else "light"}.png"

    private fun capture(
        state: String,
        data: WidgetData,
    ) = captureWidgets(path(state), data, look, dark, now)

    @Test
    fun twelve() {
        val items = (1..12).map { n -> sample.items.first().copy(id = "n$n", name = "Item $n", isChecked = false, isPending = false) }
        capture("widget-twelve", WidgetData(listOf(sample.copy(items = items)), groceryId = ""))
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun modes(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
    }
}

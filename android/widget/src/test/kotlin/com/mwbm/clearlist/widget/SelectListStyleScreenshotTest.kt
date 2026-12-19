package com.mwbm.clearlist.widget

import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import com.mwbm.clearlist.widget.theme.WidgetStyleChoice
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Select List's Style row with each choice ticked, light and dark
 * (src/test/screenshots/select-list/select-list-style-<choice>-<mode>.png): Match App, Material You and the five styles.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class SelectListStyleScreenshotTest(
    choiceRaw: String,
    private val dark: Boolean,
) {
    private val choice = WidgetStyleChoice.fromRaw(choiceRaw)

    @get:Rule
    val compose = createComposeRule()

    private val groceries = WidgetListSnapshot.SAMPLE.copy(id = "groceries")
    private val lists = listOf(groceries, groceries.copy(id = "packing", name = "Generic packing", emoji = "🧳"))

    @Test
    fun styleRow() {
        compose.setContentForCapture {
            ClearlistTheme(ClearlistStyle.NATIVE, darkMode = dark) { SelectListScreen(lists, "groceries", style = choice) {} }
        }
        compose.captureRoot(
            "src/test/screenshots/select-list/select-list-style-${choice.raw.lowercase()}-${if (dark) "dark" else "light"}.png",
        )
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}, dark={1}")
        fun choices(): List<Array<Any>> =
            WidgetStyleChoice.entries.flatMap { choice -> listOf(arrayOf<Any>(choice.raw, false), arrayOf<Any>(choice.raw, true)) }
    }
}

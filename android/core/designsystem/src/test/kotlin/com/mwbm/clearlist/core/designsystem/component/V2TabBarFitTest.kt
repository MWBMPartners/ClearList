package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.testing.screenshot.TextFit
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * ClearList V2's three-tab bar at font scale 2.0 on the narrowest screen (320 dp), with New list (the Lists tab's) and
 * without, in every style: every word whole, on one line and clear of its neighbour. Images are recorded in
 * src/test/screenshots/tabbar.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h400dp-xhdpi", fontScale = 2.0f)
class V2TabBarFitTest(
    private val style: ClearlistStyle,
    private val newList: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun fits() {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = false) {
                StyleTabBar(ClearlistTab.LISTS, {}, onNewList = {}.takeIf { newList }, tabs = ClearlistTab.BAR)
            }
        }
        assertEquals(2.0f, compose.density.fontScale)
        assertEquals(emptyList<String>(), TextFit.problems(compose, compose.density))
        compose.captureRoot("src/test/screenshots/tabbar/${style.raw}${if (newList) "-new-list" else ""}.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} newList={1}")
        fun cases(): List<Array<Any>> =
            ClearlistStyle.entries.flatMap { style ->
                // Compact keeps New list in the list, not in its bar.
                listOfNotNull(arrayOf<Any>(style, false), arrayOf<Any>(style, true).takeIf { style != ClearlistStyle.COMPACT })
            }
    }
}

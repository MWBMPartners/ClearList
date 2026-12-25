package com.mwbm.clearlist.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.LayoutDirection
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.testing.screenshot.TextFit
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * V2's Lists header with all six buttons on the narrowest screen (320 dp), at both text sizes: every button is wholly on
 * the screen, none over another, and the title isn't cut (src/test/screenshots/home/header-six-<style>-<mode>.png).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w320dp-h640dp-hdpi")
class HomeHeaderFitTest(
    private val style: ClearlistStyle,
    private val mode: String,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `six buttons fit`() {
        if (mode == "large") RuntimeEnvironment.setFontScale(2f)
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = mode == "dark") {
                val direction = if (mode == "rtl") LayoutDirection.Rtl else LayoutDirection.Ltr
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    Column(Modifier.fillMaxWidth().background(ClearlistTheme.colors.canvas)) {
                        HomeTopBar(2, {}, {}, {}, HomeInbox(shown = true, badge = "3"), onShowRecipes = {}, onShowReceipts = {})
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(500)
        assertEquals(emptyList<String>(), TextFit.problems(compose, compose.density))
        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val buttons =
            compose
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
                .fetchSemanticsNodes()
                .map { it.boundsInRoot }
        // Compact's bar has New List too.
        assertEquals(if (style == ClearlistStyle.COMPACT) 6 else 5, buttons.size)
        for ((index, button) in buttons.withIndex()) {
            assertTrue("$button is off $screen", button.left >= screen.left && button.right <= screen.right && button.width > 0)
            for (other in buttons.drop(index + 1)) assertTrue("$button is over $other", !button.overlaps(other))
        }
        compose.captureRoot("src/test/screenshots/home/header-six-${style.raw}-$mode.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun cases(): List<Array<Any>> =
            ClearlistStyle.entries.flatMap { style -> listOf("light", "dark", "large", "rtl").map { arrayOf(style, it) } }
    }
}

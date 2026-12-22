package com.mwbm.clearlist.feature.groups

import androidx.compose.runtime.Composable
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

/** The group page and the share choice at font scale 2.0 on the narrowest screen (src/test/screenshots/groups/fit-*.png). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w320dp-h1400dp-hdpi", fontScale = 2.0f)
class GroupsFitTest(
    private val style: ClearlistStyle,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun shoot(
        name: String,
        content: @Composable () -> Unit,
    ) {
        compose.setContentForCapture { ClearlistTheme(style = style, darkMode = false) { content() } }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/groups/fit-$name-${style.raw}.png")
        assertEquals(emptyList<String>(), TextFit.problems(compose, compose.density))
    }

    private val none = {}

    @Test
    fun groupPage() = shoot("group-page") { GroupPage(GroupsSamples.pageOwner, none, {}, none, none, {}, none, none, none) }

    @Test
    fun shareChoice() = shoot("share-choice") { ShareChoice("Holiday", "Packing", none, none, none) }

    public companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        public fun styles(): List<Array<Any>> = ClearlistStyle.entries.map { arrayOf(it) }
    }
}

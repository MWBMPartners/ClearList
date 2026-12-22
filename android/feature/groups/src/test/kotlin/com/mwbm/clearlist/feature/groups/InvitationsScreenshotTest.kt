package com.mwbm.clearlist.feature.groups

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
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

/** The Invitations section in the five styles, light, dark and largest text (src/test/screenshots/groups-invitations). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w360dp-h640dp-hdpi")
class InvitationsScreenshotTest(
    private val style: ClearlistStyle,
    private val mode: String,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun section() {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = mode == "dark") {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, if (mode == "large") 2f else 1f)) {
                    Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas).padding(16.dp)) {
                        InvitationsCard(InvitationSamples.state, {}, {})
                    }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), TextFit.problems(compose, compose.density))
        compose.captureRoot("src/test/screenshots/groups-invitations/${style.raw}-$mode.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun cases(): List<Array<Any>> =
            ClearlistStyle.entries.flatMap { style ->
                listOf("light", "dark", "large").map { arrayOf(style, it) }
            }
    }
}

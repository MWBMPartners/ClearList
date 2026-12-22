package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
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

/** The Saved places card in the five styles, light, dark and largest text (src/test/screenshots/trip-hub-places). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w360dp-h1000dp-hdpi")
class SavedPlacesScreenshotTest(
    private val style: ClearlistStyle,
    private val mode: String,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun card() {
        compose.setContentForCapture {
            TripFrame(style, dark = mode == "dark") {
                val density = LocalDensity.current
                CompositionLocalProvider(
                    LocalDensity provides Density(density.density, if (mode == "large") 2f else 1f),
                    LocalHubAddIdea provides {},
                ) {
                    Box(Modifier.padding(16.dp)) { SavedPlacesCard(SavedPlacesSample.facts, rememberHubText(), TripHubTaps()) }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), TextFit.problems(compose, compose.density))
        compose.captureRoot("src/test/screenshots/trip-hub-places/${style.raw}-$mode.png")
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

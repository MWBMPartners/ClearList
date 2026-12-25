package com.mwbm.clearlist.feature.cooking

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.InPlacePrompts
import com.mwbm.clearlist.core.designsystem.component.LocalPromptWindow
import com.mwbm.clearlist.core.featureslogic.CookEvent
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.testing.screenshot.TextFit
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone

internal enum class Look(
    val label: String,
    val dark: Boolean = false,
    val fontScale: Float = 1f,
    val rtl: Boolean = false,
    val narrow: Boolean = false,
) {
    LIGHT("light"),
    DARK("dark", dark = true),
    FONT2("font2", fontScale = 2f),
    RTL("rtl", rtl = true),
    NARROW("w320", narrow = true),
}

/**
 * Cooking's screens in all five styles: light, dark, font scale 2.0 and right to left, and Native at 320 dp
 * (src/test/screenshots/cooking/<screen>-<style>-<look>.png). Every one is also checked for cut or split words.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
internal class CookingScreenshotTest(
    private val style: ClearlistStyle,
    private val look: Look,
) {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var density: Density

    @Before
    fun zone() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        if (look.narrow) RuntimeEnvironment.setQualifiers("+w320dp-h640dp")
    }

    private fun shoot(
        name: String,
        content: @Composable () -> Unit,
    ) {
        compose.setContentForCapture {
            val base = LocalDensity.current
            val scaled = Density(base.density, look.fontScale)
            density = scaled
            CompositionLocalProvider(
                LocalDensity provides scaled,
                LocalLayoutDirection provides if (look.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) {
                ClearlistTheme(style = style, darkMode = look.dark) {
                    CompositionLocalProvider(LocalPromptWindow provides InPlacePrompts) {
                        // A status bar and a home indicator, as the other goldens leave them.
                        Column(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
                            Spacer(Modifier.height(24.dp))
                            Box(Modifier.weight(1f)) { content() }
                            Spacer(Modifier.height(16.dp))
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/cooking/$name-${style.raw}-${look.label}.png")
        assertEquals(emptyList<String>(), TextFit.problems(compose, density))
    }

    private val actions = CookingActions({ _, _ -> false }, {}, {}, {}, {})

    @Test
    fun review() =
        shoot("review") {
            val dishes = listOf(CookingSamples.pasta)
            CookingReviewPage(
                CookingReviewUi(dishes, CookingSamples.draft(dishes), false, CookingSamples.NOW, null, true, null, false),
                {},
                { _, _ -> },
                {},
                { _, _ -> },
                {},
            )
        }

    @Test
    fun reviewQuestions() =
        shoot("review-questions") {
            val dishes = listOf(CookingSamples.bread)
            CookingReviewPage(
                CookingReviewUi(dishes, CookingSamples.draft(dishes), false, CookingSamples.NOW, listOf("You", "Sam"), true, null, false),
                {},
                { _, _ -> },
                {},
                { _, _ -> },
                {},
            )
        }

    @Test
    fun cooking() =
        shoot("cooking") {
            val state =
                CookingSamples.alone(listOf(CookingSamples.pasta)).let {
                    it.copy(
                        events =
                            listOf(
                                CookEvent("x", "started", "a/s2", CookingSamples.NOW, "me"),
                            ),
                    )
                }
            CookingPage(state, CookingSamples.NOW + 95, false, null, false, {}, {}, actions)
        }

    @Test
    fun together() =
        shoot("together") {
            CookingPage(CookingSamples.together(), CookingSamples.NOW, true, null, false, {}, {}, actions)
        }

    private val stepActions = StepActions({}, { _, _ -> }, { _, _ -> }, { _, _ -> }, {})

    @Test
    fun steps() =
        shoot("steps") {
            CookingStepsPage(CookingSamples.stepByStep(), CookingSamples.NOW, false, {}, {}, {}, stepActions)
        }

    @Test
    fun stepTimers() =
        shoot("step-timers") {
            val events =
                listOf(
                    CookEvent("x", "started", "a/s2", CookingSamples.NOW, "me"),
                    CookEvent("y", "started", "a/s4", CookingSamples.NOW, "me"),
                )
            val state = CookingSamples.stepByStep("a/s4", events)
            CookingStepsPage(state, CookingSamples.NOW + 603, false, {}, null, {}, stepActions)
        }

    @Test
    fun chooser() =
        shoot("chooser") {
            CookingChooser(listOf(Recipe(name = "Green Curry"), Recipe(name = "Tomato pasta")), {}, {})
        }

    @Test
    fun stopped() = shoot("stopped") { CookingStopped("This cooking session has ended.") {} }

    @Test
    fun bar() = shoot("bar") { CookingBarRow(listOf("Tomato pasta", "Garlic bread"), 597, {}) }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun cases(): List<Array<Any>> =
            ClearlistStyle.entries.flatMap { style ->
                Look.entries.filter { !it.narrow || style == ClearlistStyle.NATIVE }.map { arrayOf<Any>(style, it) }
            }
    }
}

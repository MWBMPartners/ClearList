package com.mwbm.clearlist.feature.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The chooser and its picker in Native and Soft: light, dark, font scale 2.0 and right to left
 * (src/test/screenshots/inbox-destination/<screen>-<style>-<mode>.png).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class InboxDestinationScreenshotTest(
    private val style: ClearlistStyle,
    private val mode: String,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun shoot(
        name: String,
        content: @Composable () -> Unit,
    ) {
        if (mode == "large") RuntimeEnvironment.setFontScale(2f)
        compose.setContentForCapture {
            val direction = if (mode == "rtl") LayoutDirection.Rtl else LayoutDirection.Ltr
            ClearlistTheme(style = style, darkMode = mode == "dark") {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) { content() }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/inbox-destination/$name-${style.raw}-$mode.png")
    }

    @Test
    fun suggested() =
        shoot("suggested") {
            InboxSheetContent(
                DestinationSamples.state(DestinationSamples.booking()),
                ChoosingHost(),
                InboxOpeners(),
                onDone = {},
            )
        }

    @Test
    fun askedAgain() =
        shoot("asked-again") {
            InboxSheetContent(
                DestinationSamples.state(DestinationSamples.booking(askedAgain = "view_only")),
                ChoosingHost(),
                InboxOpeners(),
                onDone = {},
            )
        }

    @Test
    fun chosen() =
        shoot("calendar-and-list") {
            InboxSheetContent(
                DestinationSamples.state(
                    DestinationSamples.booking(
                        "applied",
                        DestinationSamples.chosen(true, "list", DestinationSamples.DAYS_OUT, "opened"),
                        undo = obj("calendar_stays" to flag(true)),
                    ),
                ),
                ChoosingHost(),
                InboxOpeners(),
                onDone = {},
            )
        }

    @Test
    fun picker() = shoot("picker") { InboxDestinationPicker(DestinationSamples.model(), null, {}, {}) }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}")
        fun cases(): List<Array<Any>> =
            ClearlistStyle.entries
                .filter { it.raw.equals("native", true) || it.raw.equals("soft", true) }
                .flatMap { style -> listOf("light", "dark", "large", "rtl").map { arrayOf(style, it) } }
    }
}

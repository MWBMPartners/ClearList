package com.mwbm.clearlist.feature.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.inbox.InboxAppCapture
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.captureScreen
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Smart Inbox's in-app capture entry in each of the five styles, light and dark
 * (src/test/screenshots/inbox-capture/<screen>-<style>-<mode>.png; docs/STYLE_COVERAGE.md row 15): the sheet with its Add button
 * over a row, the line while a capture saves, the line after ("Saved on device", never "sent"), and the open Add menu.
 * `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class InboxCaptureScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val mode get() = if (dark) "dark" else "light"

    private fun model(state: InboxCaptureState) =
        InboxCaptureModel(CoroutineScope(Job()), { InboxAppCapture(null, { null }, { false }) }, initial = state)

    private fun shoot(
        name: String,
        screen: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) {
                    Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) { content() }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        val path = "src/test/screenshots/inbox-capture/$name-${style.raw}-$mode.png"
        if (screen) compose.captureScreen(path) else compose.captureRoot(path)
    }

    private fun sheet(state: InboxCaptureState): @Composable () -> Unit =
        {
            val sheetState = rememberClearlistSheetState(InboxDetents, SheetDetent.Large)
            InboxSheet(
                InboxSamples.state(InboxSamples.held),
                FakeInboxHost(capture = model(state)),
                InboxOpeners(),
                onDismiss = {},
                sheetState = sheetState,
            )
        }

    @Test
    fun addButton() = shoot("add", content = sheet(InboxCaptureState.Idle))

    @Test
    fun saving() = shoot("saving", content = sheet(InboxCaptureState.Saving))

    @Test
    fun saved() =
        shoot(
            "saved",
            content =
                sheet(InboxCaptureState.Done("Saved 2 items on device. ClearList sends them when it can. 1 not saved.")),
        )

    @Test
    fun menu() =
        shoot("menu", screen = true) {
            Box(Modifier.padding(start = 16.dp, top = 80.dp)) {
                InboxAddButton(enabled = true, actions = InboxCaptureActions(), initiallyOpen = true)
            }
        }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

package com.mwbm.clearlist.feature.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.featureslogic.ExportDays
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.captureScreen
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate

/**
 * Export Data in each style, light and dark (src/test/screenshots/analytics/<state>-<style>-<mode>.png), beside the iOS
 * references docs/ios-reference/components/<state>-<style>-<mode>.png that tools/ios_gallery_export.patch opens over
 * Analytics on 29 October 2026: as it opens (`export`), preparing a file (`export-preparing`) and after one couldn't be
 * written (`export-failed`). iOS draws Analytics under the sheet; here it covers the style's canvas. `check` compares
 * them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = ANALYTICS_QUALIFIERS)
internal class ExportScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) : LondonTest() {
    @get:Rule
    val compose = createComposeRule()

    private val opened = ExportState(ExportDays(LocalDate.of(2025, 10, 29), LocalDate.of(2026, 10, 29)))

    private fun show(state: ExportState) {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) {
                    Box(
                        Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas),
                    ) { ExportSheet(state, ExportActions(), onDismiss = {}) }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
    }

    private fun path(name: String) = "src/test/screenshots/analytics/$name-${style.raw}-${if (dark) "dark" else "light"}.png"

    /** iOS `export-*`: the date range and the three cards. */
    @Test
    fun opened() {
        show(opened)
        compose.captureRoot(path("export"))
    }

    /** iOS `export-preparing-*`: "Preparing Export…" over the cards. */
    @Test
    fun preparing() {
        show(opened.copy(isExporting = true))
        compose.captureRoot(path("export-preparing"))
    }

    /** iOS `export-failed-*`: "Couldn't Export Spending" with the reason the patch gives. */
    @Test
    fun failed() {
        show(opened.copy(failure = "write failed: ENOSPC (No space left on device)"))
        compose.captureScreen(path("export-failed"))
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings ▸ Account's Sign Out, Download My Data and Delete Account group, idle and while the export builds, in each of the five
 * styles, light and dark (src/test/screenshots/account-styles/<state>-<style>-<mode>.png). `check` compares
 * them pixel for pixel (docs/STYLE_COVERAGE.md).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class AccountDownloadStylesScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val mode get() = if (dark) "dark" else "light"

    private fun shoot(
        name: String,
        content: @Composable () -> Unit,
    ) {
        compose.setContentForCapture {
            ClearlistTheme(
                style = style,
                darkMode = dark,
            ) { Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) { content() } }
        }
        compose.captureRoot("src/test/screenshots/account-styles/$name-${style.raw}-$mode.png")
    }

    private fun actions(download: AccountDownload): @Composable () -> Unit =
        {
            Column(Modifier.fillMaxSize().statusBarsPadding().padding(top = 12.dp)) {
                val section = accountActionsSection(AccountRows(isSignedIn = true), {}, {}, {}, download)
                FormSections(listOfNotNull(section))
            }
        }

    @Test
    fun accountActions() = shoot("account-actions", actions(AccountDownload()))

    @Test
    fun accountActionsBusy() = shoot("account-actions-busy", actions(AccountDownload(busy = true)))

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

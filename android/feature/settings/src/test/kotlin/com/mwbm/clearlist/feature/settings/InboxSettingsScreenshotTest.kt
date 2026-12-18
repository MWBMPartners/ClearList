package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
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
 * Settings ▸ Smart Inbox and Learned Rules, light, dark and right to left (src/test/screenshots/inbox/<state>-<mode>.png): the section
 * with smart filing on (the lane, automatic filing, Learned Rules, the digest and its time, urgent alerts, retention, Capture Shortcuts,
 * Export, Delete and Withdraw Consent) and off (the first visit), after an export that left an original behind; and the rules page with
 * a rule in each state, with no rules, and with a failure. There is no iOS capture of these screens to lay beside them (the simulator
 * can't run, B1), so these are the Android reference; `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class InboxSettingsScreenshotTest(
    private val mode: String,
) {
    @get:Rule
    val compose = createComposeRule()

    private val dark get() = mode == "dark"
    private val rtl get() = mode == "rtl"

    private fun shoot(
        name: String,
        content: @Composable () -> Unit,
    ) {
        compose.setContentForCapture {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = dark) {
                CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) { content() }
                }
            }
        }
        compose.captureRoot("src/test/screenshots/inbox/$name-$mode.png")
    }

    private fun section(state: InboxSettingsState): @Composable () -> Unit =
        {
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(top = 12.dp),
            ) {
                FormSections(listOf(inboxSettingsSection(state, InboxSettingsActions(), {}, {})))
            }
        }

    @Test
    fun smartFilingOn() = shoot("settings-on", section(InboxSettingsSamples.on))

    @Test
    fun smartFilingOff() = shoot("settings-off", section(InboxSettingsSamples.off))

    @Test
    fun exportLeftAnOriginalBehind() = shoot("settings-exported", section(InboxSettingsSamples.exported))

    @Test
    fun rules() = shoot("rules", { InboxRulesPage(InboxSettingsSamples.rules, InboxRulesActions(), onBack = {}) })

    @Test
    fun rulesEmpty() = shoot("rules-empty", { InboxRulesPage(InboxSettingsSamples.empty, InboxRulesActions(), onBack = {}) })

    @Test
    fun rulesOffline() = shoot("rules-offline", { InboxRulesPage(InboxSettingsSamples.offline, InboxRulesActions(), onBack = {}) })

    @Test
    fun captureShortcuts() = shoot("capture-shortcuts", { InboxCaptureHelpPage(onBack = {}) })

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun modes(): List<Array<Any>> = listOf("light", "dark", "rtl").map { arrayOf(it) }
    }
}

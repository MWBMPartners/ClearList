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
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationRule
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings ▸ Smart Inbox, Learned Rules and Capture Shortcuts in each of the five styles, light and dark
 * (src/test/screenshots/inbox-styles/<screen>-<style>-<mode>.png), beside [InboxSettingsScreenshotTest]'s Native ones. `check` compares
 * them pixel for pixel (docs/STYLE_COVERAGE.md).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class InboxSettingsStylesScreenshotTest(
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
        compose.captureRoot("src/test/screenshots/inbox-styles/$name-${style.raw}-$mode.png")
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
    fun rules() = shoot("rules", { InboxRulesPage(InboxSettingsSamples.rules, InboxRulesActions(), onBack = {}) })

    @Test
    fun rulesEmpty() = shoot("rules-empty", { InboxRulesPage(InboxSettingsSamples.empty, InboxRulesActions(), onBack = {}) })

    /** ClearList V2 G8: the switch and the places usually chosen, above the rules. */
    @Test
    fun learned() =
        shoot("rules-learned") {
            val state =
                InboxLearnedState(
                    shown = true,
                    loaded = true,
                    rules = listOf(DestinationRule("type:event", "type", Destination(true), 3)),
                )
            InboxRulesPage(InboxSettingsSamples.empty, InboxRulesActions(), onBack = {}, learned = inboxLearnedSections(state, {}, {}))
        }

    @Test
    fun captureShortcuts() = shoot("capture-shortcuts", { InboxCaptureHelpPage(onBack = {}) })

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.testing.screenshot.captureRoot
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * AI & Automation ▸ AI Shortcuts Pack in each style, light and dark, beside docs/ios-reference/settings/
 * (tools/ios_gallery_ai.patch, tools/capture_ios_components.sh): pushed in Settings at the top (settings-aishortcuts),
 * with AI Meal Planner's How to set up open (settings-aishortcuts-open) and at its foot (settings-aishortcuts-end).
 * Android's steps and buttons are worded for Android (iOS's name the Shortcuts app and Siri), and iOS cuts the longest
 * step to one line where Android wraps it. Written to src/test/screenshots/settings/; `check` compares them pixel for
 * pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class AiShortcutsScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val mode get() = if (dark) "dark" else "light"

    private fun capture(
        name: String,
        list: LazyListState = LazyListState(),
        open: Set<Int> = emptySet(),
        settle: () -> Unit = {},
    ) {
        compose.showSettings(style, dark) {
            SettingsFrame(
                SettingsSamples.aiOn(style, dark),
                page = SettingsPage.AI_SHORTCUTS,
                subpages = SettingsSubpages(aiShortcuts = { onBack -> AiShortcutsPage(onBack, {}, list, open) }),
            )
        }
        settle()
        compose.waitForIdle()
        compose.captureRoot("src/test/screenshots/settings/$name-${style.raw}-$mode.png")
    }

    @Test
    fun top() = capture("settings-aishortcuts")

    @Test
    fun open() = capture("settings-aishortcuts-open", open = setOf(0))

    @Test
    fun end() {
        val list = LazyListState()
        capture("settings-aishortcuts-end", list) { compose.runOnIdle { runBlocking { list.scrollToItem(ShortcutConcept.ALL.size) } } }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

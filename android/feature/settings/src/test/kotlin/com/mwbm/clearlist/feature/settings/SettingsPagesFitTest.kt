package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.featureslogic.LocationProblem
import com.mwbm.clearlist.testing.screenshot.TextFit
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings' pushed pages at font scale 2.0, Android's largest (AND-T24; the app's `FontScaleScreensTest.settings`
 * checks only the root): the Currency picker, AI Shortcuts and Store Locations' prompts. No text is cut off, split
 * across lines or run into the next ([TextFit]). No images are recorded.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS, fontScale = 2.0f)
class SettingsPagesFitTest {
    @get:Rule
    val compose = createComposeRule()

    private val style = ClearlistStyle.NATIVE

    private fun fits(content: @Composable () -> Unit) {
        compose.showSettings(style, dark = false, content)
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals(2.0f, compose.density.fontScale)
        assertEquals(emptyList<String>(), TextFit.problems(compose, compose.density))
    }

    private fun settings(
        page: SettingsPage,
        query: String = "",
    ): @Composable () -> Unit = { SettingsFrame(SettingsSamples.opened(style, dark = false), page = page, query = query) }

    @Test
    fun `settings pages fit at the largest text, the currency picker first`() = fits(settings(SettingsPage.CURRENCY))

    @Test
    fun `the currency picker's search results fit at the largest text`() = fits(settings(SettingsPage.CURRENCY, query = "yen"))

    @Test
    fun `ai shortcuts fit at the largest text`() =
        fits {
            SettingsFrame(
                SettingsSamples.aiOn(style, dark = false),
                page = SettingsPage.AI_SHORTCUTS,
                subpages = SettingsSubpages(aiShortcuts = { onBack -> AiShortcutsPage(onBack, {}, LazyListState(), setOf(0)) }),
            )
        }

    @Test
    fun `the add store prompt fits at the largest text`() = fits { WithPrompts(CenteredPrompts) { AddStorePrompt("", {}, {}, {}) } }

    @Test
    fun `the location disclosure fits at the largest text`() =
        fits {
            WithPrompts(CenteredPrompts) { BackgroundLocationDisclosure(StoreLocationsActions()) }
        }

    @Test
    fun `the location problem prompt fits at the largest text`() =
        fits { WithPrompts(CenteredPrompts) { LocationProblemPrompt(LocationProblem.DENIED, StoreLocationsActions()) } }
}

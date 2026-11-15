package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.testing.screenshot.TextFit
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.ZoneId

/**
 * Settings' pushed pages at font scale 2.0, Android's largest (AND-T24; the app's `FontScaleScreensTest.settings`
 * checks only the root): the Currency picker, Store Locations and its prompts, Loyalty Cards with its sheets, and AI
 * Shortcuts. No text is cut off, split across lines or run into the next ([TextFit]). No images are recorded.
 */
@RunWith(AndroidJUnit4::class)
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
    fun `settings pages fit at the largest text, the currency picker`() = fits(settings(SettingsPage.CURRENCY))

    @Test
    fun `the currency picker's search results fit at the largest text`() = fits(settings(SettingsPage.CURRENCY, query = "yen"))

    @Test
    fun `store locations fit at the largest text`() =
        fits { StoreLocationsFrame(style, false) { onBack -> StoreLocationsPage(StoreLocationsSamples.state(), StoreLocationsActions(), onBack, zone = LONDON) } }

    @Test
    fun `store locations without access fit at the largest text`() =
        fits {
            StoreLocationsFrame(style, false) { onBack ->
                StoreLocationsPage(StoreLocationsSamples.state(LocationAccess.WHEN_IN_USE), StoreLocationsActions(), onBack, zone = LONDON)
            }
        }

    @Test
    fun `the store prompts fit at the largest text`() =
        fits {
            Box {
                StoreLocationsFrame(style, false) { onBack -> StoreLocationsPage(StoreLocationsSamples.state(), StoreLocationsActions(), onBack, zone = LONDON) }
                WithPrompts(CenteredPrompts) { BackgroundLocationDisclosure(StoreLocationsActions()) }
            }
        }

    @Test
    fun `loyalty cards fit at the largest text`() =
        fits { LoyaltyFrame(style, false) { onBack -> LoyaltyCardsPage(LoyaltySamples.STATE, LoyaltyCardsActions(), onBack) } }

    @Test
    fun `the add loyalty card sheet fits at the largest text`() =
        fits {
            OverSettings({ LoyaltyFrame(style, false) { onBack -> LoyaltyCardsPage(LoyaltySamples.STATE, LoyaltyCardsActions(), onBack) } }) {
                AddLoyaltyCardSheet("GBP", { true }, {}, LoyaltyScreenshotTest.TESCO_FORM)
            }
        }

    @Test
    fun `a loyalty card's detail fits at the largest text`() =
        fits {
            OverSettings({ LoyaltyFrame(style, false) { onBack -> LoyaltyCardsPage(LoyaltySamples.STATE, LoyaltyCardsActions(), onBack) } }) {
                LoyaltyCardDetailSheet(LoyaltySamples.TESCO, "GBP", {})
            }
        }

    @Test
    fun `ai shortcuts fit at the largest text`() =
        fits {
            SettingsFrame(
                SettingsSamples.aiOn(style, dark = false),
                page = SettingsPage.AI_SHORTCUTS,
                subpages = SettingsSubpages(aiShortcuts = { onBack -> AiShortcutsPage(onBack, {}, androidx.compose.foundation.lazy.LazyListState(), setOf(0)) }),
            )
        }

    private companion object {
        val LONDON: ZoneId = ZoneId.of("Europe/London")
    }
}

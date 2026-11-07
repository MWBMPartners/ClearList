package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.featureslogic.LoyaltyCardForm
import com.mwbm.clearlist.core.model.LoyaltyCard
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.captureScreen
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings ▸ Loyalty Cards in each style, light and dark, beside docs/ios-reference/loyalty/ (tools/ios_gallery_loyalty.patch,
 * tools/capture_ios_components.sh): the four cards (loyalty), none (loyalty-empty), Add Loyalty Card as it opens
 * (loyalty-add), with Tesco Clubcard chosen and its number typed (loyalty-add-tesco) and scrolled to its foot
 * (loyalty-add-tesco-foot), each card's detail (loyalty-detail-ean13, -code128, -qr and -none) and Delete's question
 * (loyalty-delete). Written to src/test/screenshots/loyalty/; `check` compares them pixel for pixel. A sheet over
 * Settings rests where Settings does (iOS 26 sets the second sheet 11 points lower and Settings back behind it).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class LoyaltyScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val mode get() = if (dark) "dark" else "light"

    private fun path(name: String) = "src/test/screenshots/loyalty/$name-${style.raw}-$mode.png"

    /** Shows [content], lets the sheets slide up, and captures the screen's root as [name]. */
    private fun capture(
        name: String,
        content: @Composable () -> Unit,
    ) {
        compose.showSettings(style, dark, content)
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.captureRoot(path(name))
    }

    @Composable
    private fun cards(
        state: LoyaltyCardsState = LoyaltySamples.STATE,
        deleting: LoyaltyCard? = null,
    ) = LoyaltyFrame(style, dark) { onBack -> LoyaltyCardsPage(state, LoyaltyCardsActions(), onBack, initialDeleting = deleting?.id) }

    @Test
    fun list() = capture("loyalty") { cards() }

    @Test
    fun empty() = capture("loyalty-empty") { cards(LoyaltySamples.EMPTY) }

    @Test
    fun add() = capture("loyalty-add") { OverSettings({ cards() }) { AddLoyaltyCardSheet("GBP", { true }, {}) } }

    @Test
    fun addTesco() = capture("loyalty-add-tesco") { OverSettings({ cards() }) { AddLoyaltyCardSheet("GBP", { true }, {}, TESCO_FORM) } }

    @Test
    fun addTescoFoot() {
        val scroll = ScrollState(0)
        compose.showSettings(style, dark) { OverSettings({ cards() }) { AddLoyaltyCardSheet("GBP", { true }, {}, TESCO_FORM, scroll) } }
        compose.mainClock.advanceTimeBy(2_000)
        compose.runOnIdle { runBlocking { scroll.scrollTo(scroll.maxValue) } }
        compose.waitForIdle()
        compose.captureRoot(path("loyalty-add-tesco-foot"))
    }

    @Test
    fun ean13() = capture("loyalty-detail-ean13") { detail(LoyaltySamples.TESCO) }

    @Test
    fun code128() = capture("loyalty-detail-code128") { detail(LoyaltySamples.NECTAR) }

    @Test
    fun qr() = capture("loyalty-detail-qr") { detail(LoyaltySamples.LIDL) }

    @Test
    fun noNumber() = capture("loyalty-detail-none") { detail(LoyaltySamples.BOOTS) }

    /** "Delete "Tesco Clubcard"?" over the cards: Material's alert, a window of its own. */
    @Test
    fun delete() {
        compose.showSettings(style, dark) { cards(deleting = LoyaltySamples.TESCO) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.captureScreen(path("loyalty-delete"))
    }

    @Composable
    private fun detail(card: LoyaltyCard) = OverSettings({ cards() }) { LoyaltyCardDetailSheet(card, "GBP", {}) }

    companion object {
        /** tools/ios_gallery_loyalty.patch's `loyalty-add-tesco`: the Tesco template chosen and the card's number typed. */
        val TESCO_FORM: LoyaltyCardForm = LoyaltyCardForm().applying(LoyaltyCard.ukTemplates[0]).copy(cardNumber = "5012345678900")

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

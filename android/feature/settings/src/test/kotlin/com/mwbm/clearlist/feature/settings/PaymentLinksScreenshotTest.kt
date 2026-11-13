package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.featureslogic.PaymentProvider
import com.mwbm.clearlist.testing.screenshot.captureRoot
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings ▸ Payments in each style, light and dark (holiday plan M8, docs/plans/designs/M8-balances.md §9.8, §10): a Monzo and a
 * PayPal handle saved, and the same with a handle that broke its rule and its rule under it. Written to
 * src/test/screenshots/settings/settings-payments-<style>-<mode>.png and settings-payments-invalid-<style>-<mode>.png.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class PaymentLinksScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val mode get() = if (dark) "dark" else "light"

    private fun shoot(
        name: String,
        payments: PaymentLinksState,
    ) {
        val scroll = ScrollState(0)
        val subpages =
            SettingsSubpages(
                payments = { signedIn -> if (signedIn) paymentLinksSection(payments, { _, _ -> }, {}) else null },
            )
        compose.showSettings(style, dark) {
            SettingsFrame(SettingsSamples.alerts(style, dark), scroll = scroll, subpages = subpages)
        }
        val header =
            compose
                .onNode(hasText("Payments") and isHeading())
                .fetchSemanticsNode()
                .positionInRoot.y
        val density =
            compose
                .onRoot()
                .fetchSemanticsNode()
                .layoutInfo.density.density
        compose.runOnIdle { runBlocking { scroll.scrollBy(header - HEADER_TOP * density) } }
        compose.waitForIdle()
        compose.captureRoot("src/test/screenshots/settings/$name-${style.raw}-$mode.png")
    }

    @Test
    fun payments() =
        shoot(
            "settings-payments",
            PaymentLinksState(texts = mapOf(PaymentProvider.MONZO to "sam-smith", PaymentProvider.PAYPAL to "samsmith")),
        )

    @Test
    fun invalid() =
        shoot(
            "settings-payments-invalid",
            PaymentLinksState(
                texts = mapOf(PaymentProvider.MONZO to "sam smith!", PaymentProvider.PAYPAL to "samsmith"),
                errors = mapOf(PaymentProvider.MONZO to "Use 2 to 40 letters, numbers or hyphens."),
            ),
        )

    companion object {
        /** Where the Payments header's top is, in points from the top of the screen: under Shared List Alerts, near the top. */
        private const val HEADER_TOP = 150f

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

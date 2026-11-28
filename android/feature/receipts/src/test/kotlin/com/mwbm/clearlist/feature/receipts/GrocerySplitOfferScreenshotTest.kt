package com.mwbm.clearlist.feature.receipts

import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.featureslogic.ReceiptReviewForm
import com.mwbm.clearlist.testing.screenshot.captureScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

/**
 * The grocery split's offer over the saved review (holiday plan M9.9; new baselines only, src/test/screenshots/receipts/<state>-<style>-<mode>.png):
 * "Split this shop?" after Save Receipt (`review-split-offer`) and "This receipt is already split." (`review-split-already`), in each style, light and
 * dark. iOS: ViewsGrocerySplitSheet.swift:211-224.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class GrocerySplitOfferScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val form = ReceiptReviewForm.of(ReviewSamples.tesco, ReviewSamples.now)

    private fun shoot(
        name: String,
        stage: SplitStage,
    ) {
        val state = ReceiptReviewState(form, priceDeltas = ReviewSamples.deltas, isSaving = true, split = stage)
        val scanned = ReceiptScannerState(phase = ScanPhase.REVIEW, parsed = ReviewSamples.tesco)
        compose.showForCapture(style, dark) {
            ReceiptScannerSheet(
                scanned,
                ReceiptScannerActions(),
                true,
                null,
                { _, _ -> ReceiptReviewScreen(state, ReceiptReviewActions()) },
            ) {}
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureScreen("src/test/screenshots/receipts/$name-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    @Test
    fun offer() = shoot("review-split-offer", SplitStage.Offer)

    @Test
    fun alreadySplit() = shoot("review-split-already", SplitStage.AlreadySplit(UUID.fromString("00000000-0000-4000-8000-0000000000e1")))

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

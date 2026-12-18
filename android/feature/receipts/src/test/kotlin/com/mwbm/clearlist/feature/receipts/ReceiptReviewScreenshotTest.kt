package com.mwbm.clearlist.feature.receipts

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.featureslogic.ReceiptReviewForm
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.captureScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The receipt review in each style, light and dark (src/test/screenshots/receipts/<state>-<style>-<mode>.png), beside
 * the iOS references docs/ios-reference/components/<state>-<style>-<mode>.png that tools/ios_gallery_review.patch
 * opens in the scanner over Analytics, on the same receipt (Tesco, 28 Oct 2026, Contactless; £10.75 of lines against
 * £11.50 read; the bananas to check; milk 21% dearer and eggs 12% cheaper than their medians): as it opens (`review`),
 * the first line's editor open (`review-edit`), scrolled to the totals (`review-bottom`), after the AI read failed
 * (`review-fallback`), and "Check Off Grocery Items?" after Save Receipt (`review-checkoff`). `check` compares them
 * pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class ReceiptReviewScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val form = ReceiptReviewForm.of(ReviewSamples.tesco, ReviewSamples.now)

    private fun show(
        state: ReceiptReviewState,
        atFoot: Boolean = false,
    ) {
        val scanned =
            ReceiptScannerState(phase = ScanPhase.REVIEW, parsed = ReviewSamples.tesco, aiFallbackMessage = state.aiFallbackMessage)
        compose.showForCapture(style, dark) {
            val list: LazyListState = rememberLazyListState()
            if (atFoot) LaunchedEffect(Unit) { list.scrollToItem(Int.MAX_VALUE / 2) }
            ReceiptScannerSheet(
                scanned,
                ReceiptScannerActions(),
                true,
                null,
                { _, _ -> ReceiptReviewScreen(state, ReceiptReviewActions(), list) },
            ) {}
        }
    }

    private fun capture(
        name: String,
        dialog: Boolean = false,
    ) {
        compose.mainClock.advanceTimeBy(2_000)
        val path = "src/test/screenshots/receipts/$name-${style.raw}-${if (dark) "dark" else "light"}.png"
        if (dialog) compose.captureScreen(path) else compose.captureRoot(path)
    }

    private fun state(form: ReceiptReviewForm = this.form) = ReceiptReviewState(form, priceDeltas = ReviewSamples.deltas)

    /** iOS `review-*`: Store Details, the five lines with milk's and eggs' price alerts, "1 item to review". */
    @Test
    fun opened() {
        show(state())
        capture("review")
    }

    /** iOS `review-edit-*`: the milk's editor open under its row. */
    @Test
    fun editing() {
        show(state(form.toggleEditing(form.items.first().id)))
        capture("review-edit")
    }

    /** iOS `review-bottom-*`: scrolled to the foot, the totals and "Items total (£10.75) doesn't match …". */
    @Test
    fun atTheFoot() {
        show(state(), atFoot = true)
        capture("review-bottom")
    }

    /** iOS `review-fallback-*`: why the AI read failed, over Store Details. */
    @Test
    fun afterTheAiFailed() {
        show(state().copy(aiFallbackMessage = ReviewSamples.LIMIT_MESSAGE))
        capture("review-fallback")
    }

    /** The line "Read with your own Anthropic key" over Store Details (GDPR sweep DEV-04): `review-personal-key`. */
    @Test
    fun readWithYourOwnKey() {
        show(state().copy(usedPersonalKey = true))
        capture("review-personal-key")
    }

    /** iOS `review-checkoff-*`: "Check Off Grocery Items?" over the saved review (the patch's count and list). */
    @Test
    fun checkingOff() {
        show(state().copy(isSaving = true, checkOff = CheckOffPrompt(1, "Groceries")))
        capture("review-checkoff", dialog = true)
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

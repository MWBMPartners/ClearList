package com.mwbm.clearlist.feature.receipts

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.ReceiptReviewForm
import com.mwbm.clearlist.core.featureslogic.ScannedListItems
import com.mwbm.clearlist.core.featureslogic.ScannedListLines
import com.mwbm.clearlist.testing.screenshot.TextFit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Receipt review and Scan List at font scale 2.0, Android's largest, and right to left (AND-T21): no text cut off, split
 * across lines or running into the next ([TextFit]), and the sheet bar's Cancel, its leading button, on the right
 * where right to left puts it. No images are recorded.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS, fontScale = 2.0f)
class ReceiptsFitTest {
    @get:Rule
    val compose = createComposeRule()

    private val form = ReceiptReviewForm.of(ReviewSamples.tesco, ReviewSamples.now)
    private val read = ScannedListItems.of(ScannedListLines.parse(ReceiptSamples.listLines, mapOf("milk" to "🥛")))

    private fun show(
        direction: LayoutDirection,
        content: @Composable () -> Unit,
    ) {
        compose.setContent {
            // The library's test application doesn't declare supportsRtl, so the direction is given as the screenshot tests do.
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) { Phone(content) }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals(2.0f, compose.density.fontScale)
    }

    private fun review(
        state: ReceiptReviewState,
        direction: LayoutDirection,
    ) = show(direction) {
        val scanned =
            ReceiptScannerState(phase = ScanPhase.REVIEW, parsed = ReviewSamples.tesco, aiFallbackMessage = state.aiFallbackMessage)
        ReceiptScannerSheet(scanned, ReceiptScannerActions(), true, null, { _, _ -> ReceiptReviewScreen(state, ReceiptReviewActions()) }) {}
    }

    private fun scan(
        state: OcrScanState,
        direction: LayoutDirection,
    ) = show(direction) {
        OcrScanSheet(state, OcrScanActions(), true, ClearlistTheme.tokens.listColors(ReceiptSamples.GROCERIES_HEX).base) {}
    }

    private fun assertFits() = assertEquals(emptyList<String>(), TextFit.problems(compose, compose.density))

    /** Cancel is the bar's leading button: in the window's left half left to right, its right half right to left. */
    private fun assertCancelLeads(direction: LayoutDirection) {
        val cancel: SemanticsNodeInteraction = compose.onNode(hasText("Cancel", substring = true) and hasClickAction())
        val bounds = cancel.getBoundsInRoot()
        val centre = (bounds.left + bounds.right) / 2
        val window = 402.dp
        if (direction == LayoutDirection.Rtl) assertTrue("$centre", centre > window / 2) else assertTrue("$centre", centre < window / 2)
    }

    private fun state(form: ReceiptReviewForm = this.form) = ReceiptReviewState(form, priceDeltas = ReviewSamples.deltas)

    @Test
    @Config(qualifiers = "ar-rXB-w402dp-h874dp-hdpi")
    fun `receipt review fits at the largest text and right to left`() {
        review(state(), LayoutDirection.Rtl)
        assertFits()
        assertCancelLeads(LayoutDirection.Rtl)
    }

    @Test
    fun `receipt review fits at the largest text, left to right`() {
        review(state(), LayoutDirection.Ltr)
        assertFits()
        assertCancelLeads(LayoutDirection.Ltr)
    }

    @Test
    fun `the receipt's line editor and AI notice fit at the largest text`() {
        review(state(form.toggleEditing(form.items.first().id)).copy(aiFallbackMessage = ReviewSamples.LIMIT_MESSAGE), LayoutDirection.Ltr)
        assertFits()
    }

    @Test
    @Config(qualifiers = "ar-rXB-w402dp-h874dp-hdpi")
    fun `scan list fits at the largest text and right to left`() {
        scan(OcrScanState(OcrScanPhase.PREVIEW, read), LayoutDirection.Rtl)
        assertFits()
        assertCancelLeads(LayoutDirection.Rtl)
    }

    @Test
    fun `scan list's sources fit at the largest text`() {
        scan(OcrScanState(), LayoutDirection.Ltr)
        assertFits()
    }

    @Test
    fun `scan list's lines fit at the largest text`() {
        scan(OcrScanState(OcrScanPhase.PREVIEW, read), LayoutDirection.Ltr)
        assertFits()
        assertCancelLeads(LayoutDirection.Ltr)
    }

    @Test
    fun `scan list finding no text fits at the largest text`() {
        scan(OcrScanState(phase = OcrScanPhase.NO_TEXT), LayoutDirection.Ltr)
        assertFits()
    }
}

package com.mwbm.clearlist.feature.receipts

import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.ScannedListItems
import com.mwbm.clearlist.core.featureslogic.ScannedListLines
import com.mwbm.clearlist.testing.screenshot.captureRoot
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Scan List in each style, light and dark (src/test/screenshots/receipts/<state>-<style>-<mode>.png), beside the iOS
 * references docs/ios-reference/components/<state>-<style>-<mode>.png that tools/ios_gallery_ocr.patch opens over
 * Groceries: the sources (`ocr`), reading (`ocr-reading`), the gallery's photo read with milk's emoji chosen before
 * (`ocr-preview`), only Milk chosen (`ocr-some`), none chosen (`ocr-none`) and no text found (`ocr-notext`). `check`
 * compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class OcrScanScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val read = ScannedListItems.of(ScannedListLines.parse(ReceiptSamples.listLines, mapOf("milk" to "🥛")))

    private fun capture(
        name: String,
        state: OcrScanState,
    ) {
        compose.showForCapture(style, dark) {
            OcrScanSheet(state, OcrScanActions(), true, ClearlistTheme.tokens.listColors(ReceiptSamples.GROCERIES_HEX).base) {}
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/receipts/$name-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    /** iOS `ocr-*`: "Scan a List", Take a Photo (the gallery forces it on the simulator) and Choose from Library. */
    @Test
    fun sources() = capture("ocr", OcrScanState())

    /** iOS `ocr-reading-*`: the spinner and "Reading text…". */
    @Test
    fun reading() = capture("ocr-reading", OcrScanState(phase = OcrScanPhase.PROCESSING))

    /** iOS `ocr-preview-*`: "6 items found", Deselect All, every line chosen, "Add 6 Items". */
    @Test
    fun preview() = capture("ocr-preview", OcrScanState(OcrScanPhase.PREVIEW, read))

    /** iOS `ocr-some-*`: only Milk chosen: Select All, "Add 1 Item". */
    @Test
    fun some() = capture("ocr-some", OcrScanState(OcrScanPhase.PREVIEW, read.allToggled().toggled(0)))

    /** iOS `ocr-none-*`: none chosen: a grey "Select Items to Add". */
    @Test
    fun none() = capture("ocr-none", OcrScanState(OcrScanPhase.PREVIEW, read.allToggled()))

    /** iOS `ocr-notext-*`: "No Text Found" and Try Again. */
    @Test
    fun noText() = capture("ocr-notext", OcrScanState(phase = OcrScanPhase.NO_TEXT))

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

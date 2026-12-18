package com.mwbm.clearlist.feature.receipts

import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.captureScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The receipt scanner in each style, light and dark (src/test/screenshots/receipts/<state>-<style>-<mode>.png), beside
 * the iOS references docs/ios-reference/components/<state>-<style>-<mode>.png that tools/ios_gallery_scanner.patch
 * opens over Analytics: the sources with 3 of 4 AI scans left (`scanner`) and none left (`scanner-limit`), reading with
 * AI (`scanner-ai`), reading on the device after the AI read failed (`scanner-ocr`) and nothing found
 * (`scanner-empty`). `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class ReceiptScannerScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun show(state: ReceiptScannerState) {
        compose.showForCapture(style, dark) { ReceiptScannerSheet(state, ReceiptScannerActions(), true, null, null) {} }
    }

    private fun capture(name: String) {
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/receipts/$name-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    /** iOS `scanner-*`: "Add Receipt", the camera (the gallery forces it on the simulator), and "AI scans: 3 of 4 left this month". */
    @Test
    fun sources() {
        show(ReceiptScannerState(allowance = ReceiptSamples.threeLeft))
        capture("scanner")
    }

    /** iOS `scanner-limit-*`: "No AI scans left · Resets 1 Nov". */
    @Test
    fun noScansLeft() {
        show(ReceiptScannerState(allowance = ReceiptSamples.noneLeft))
        capture("scanner-limit")
    }

    /**
     * The one-time AI notice over the scanner (iOS `confirmationDialog`, a system dialog in each platform, so it follows the style only
     * through the sheet beneath it; new in the GDPR sweep, DEV-01): `scanner-notice`.
     */
    @Test
    fun aiNotice() {
        compose.showForCapture(style, dark) {
            ReceiptScannerSheet(
                ReceiptScannerState(allowance = ReceiptSamples.threeLeft, noticePending = true),
                ReceiptScannerActions(),
                true,
                null,
                null,
            ) {
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureScreen("src/test/screenshots/receipts/scanner-notice-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    /** iOS `scanner-ai-*`: the photo, the sparkles, "Analysing with AI…". */
    @Test
    fun readingWithAi() {
        show(ReceiptScannerState(phase = ScanPhase.PROCESSING, photo = ReceiptSamples.receiptPhoto(), usingAi = true))
        capture("scanner-ai")
    }

    /** iOS `scanner-ocr-*`: the photo, the spinner, "Reading receipt…" and the AI's reason in the banner. */
    @Test
    fun readingOnTheDevice() {
        show(
            ReceiptScannerState(
                phase = ScanPhase.PROCESSING,
                photo = ReceiptSamples.receiptPhoto(),
                aiFallbackMessage = ReceiptSamples.LIMIT_MESSAGE,
            ),
        )
        capture("scanner-ocr")
    }

    /** iOS `scanner-empty-*`: "No Items Found", Try Another Photo, Enter Items Manually. */
    @Test
    fun nothingFound() {
        show(ReceiptScannerState(phase = ScanPhase.NO_ITEMS))
        capture("scanner-empty")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

/**
 * The camera in each style (it's dark in either mode, as UIKit's is; no iOS reference: the simulator has no camera):
 * the live view with Cancel and the shutter (`camera`), a photo taken with Retake and Use Photo (`camera-photo`), and
 * the camera refused (`camera-refused`).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class ReceiptCameraScreenshotTest(
    private val style: ClearlistStyle,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun show(
        access: CameraAccess,
        taken: Boolean = false,
    ) {
        val photo = ReceiptSamples.receiptPhoto()
        compose.showForCapture(style, dark = false) {
            ReceiptCameraScreen(access, FakeCamera(photo), {}, {}, {}, initialPhoto = photo.takeIf { taken })
        }
        compose.mainClock.advanceTimeBy(1_000)
    }

    private fun capture(name: String) = compose.captureRoot("src/test/screenshots/receipts/$name-${style.raw}-light.png")

    @Test
    fun liveView() {
        show(CameraAccess.GRANTED)
        capture("camera")
    }

    @Test
    fun photoTaken() {
        show(CameraAccess.GRANTED, taken = true)
        capture("camera-photo")
    }

    @Test
    fun refused() {
        show(CameraAccess.DENIED)
        capture("camera-refused")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.map { arrayOf(it) }
    }
}

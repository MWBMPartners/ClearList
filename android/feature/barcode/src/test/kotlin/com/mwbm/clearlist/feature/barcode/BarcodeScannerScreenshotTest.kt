package com.mwbm.clearlist.feature.barcode

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.data.BarcodeScanSession
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.featureslogic.BarcodeScanError
import com.mwbm.clearlist.testing.screenshot.captureRoot
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The barcode scanner in each style, light and dark (always dark, as iOS's `.preferredColorScheme(.dark)` keeps it;
 * src/test/screenshots/barcode/<state>-<style>-<mode>.png), beside the iOS references
 * docs/ios-reference/components/<state>-<style>-<mode>.png that tools/ios_gallery_barcode.patch opens over Groceries
 * (the simulator has no camera, so the live view is black in both): pointing (`barcode`), looking up
 * (`barcode-lookup`), a miss (`barcode-error`), the camera refused (`barcode-denied`) and none (`barcode-nocamera`).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class BarcodeScannerScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun show(
        access: CameraAccess,
        status: BarcodeScanSession.Status = BarcodeScanSession.Status(),
    ) {
        compose.showForCapture(style, dark) {
            BarcodeScannerScreen(access, status, { Box(Modifier.fillMaxSize().background(Color.Black)) }, {}, {})
        }
        // The spinner turns on the test's clock: one place for every run.
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(500)
    }

    private fun capture(name: String) =
        compose.captureRoot("src/test/screenshots/barcode/$name-${style.raw}-${if (dark) "dark" else "light"}.png")

    /** iOS `barcode-*`: the frame and its corner marks, "Point at a product barcode". */
    @Test
    fun pointing() {
        show(CameraAccess.GRANTED)
        capture("barcode")
    }

    /** iOS `barcode-lookup-*`: "Looking up product…" with the spinner. */
    @Test
    fun lookingUp() {
        show(CameraAccess.GRANTED, BarcodeScanSession.Status(isLookingUp = true))
        capture("barcode-lookup")
    }

    /** iOS `barcode-error-*`: "Product not found. Try adding it by name instead." */
    @Test
    fun notFound() {
        show(CameraAccess.GRANTED, BarcodeScanSession.Status(error = BarcodeScanError.PRODUCT_NOT_FOUND.message))
        capture("barcode-error")
    }

    /** iOS `barcode-denied-*`: "Camera Access Needed" with Open Settings. */
    @Test
    fun refused() {
        show(CameraAccess.DENIED)
        capture("barcode-denied")
    }

    /** iOS `barcode-nocamera-*`: "No Camera Available". */
    @Test
    fun noCamera() {
        show(CameraAccess.UNAVAILABLE)
        capture("barcode-nocamera")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

package com.mwbm.clearlist.feature.settings

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.Result
import com.google.zxing.common.HybridBinarizer
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.featureslogic.LoyaltyBarcode
import com.mwbm.clearlist.core.model.LoyaltyCard
import com.mwbm.clearlist.testing.screenshot.awaitWindowsDrawn
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A card's barcode as the screen draws it, read back by ZXing's decoder from the rendered pixels (Robolectric's native
 * graphics), so a till's scanner reads what the detail shows: each symbology, on its own at the detail's size and at
 * densities a phone has, and the whole detail sheet as it shows a card, its coloured card around the code.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class LoyaltyBarcodeViewTest {
    @get:Rule
    val compose = createComposeRule()

    /** What ZXing reads in the rendered screen (once its window has drawn it), looking only for [format]. */
    private fun decode(format: BarcodeFormat): Result {
        compose.awaitWindowsDrawn()
        val bitmap =
            compose
                .onRoot()
                .captureToImage()
                .asAndroidBitmap()
                .copy(Bitmap.Config.ARGB_8888, false)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val binary = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(bitmap.width, bitmap.height, pixels)))
        return MultiFormatReader().decode(
            binary,
            mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(format), DecodeHintType.TRY_HARDER to true),
        )
    }

    /** [number]'s barcode alone, 266 × 80 as the detail draws it, on a card's colour. */
    private fun showAlone(
        number: String,
        format: String,
        width: Int = 266,
    ) {
        val barcode = checkNotNull(LoyaltyBarcode.make(number, format))
        compose.setContent {
            Box(Modifier.background(Color(0xFF6A0DAD)).padding(24.dp)) {
                LoyaltyBarcodeView(barcode, Modifier.size(width.dp, 80.dp))
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `an EAN-13 reads back as its number`() {
        showAlone("5012345678900", "ean13")
        val read = decode(BarcodeFormat.EAN_13)
        assertEquals("5012345678900", read.text)
        assertEquals(BarcodeFormat.EAN_13, read.barcodeFormat)
    }

    @Test
    fun `a Code 128 reads back as its number`() {
        showAlone("9826300012345678", "code128")
        assertEquals("9826300012345678", decode(BarcodeFormat.CODE_128).text)
    }

    @Test
    fun `a member number too long for EAN-13 reads back from its Code 128`() {
        showAlone("634004012345678901", "ean13")
        assertEquals("634004012345678901", decode(BarcodeFormat.CODE_128).text)
    }

    @Test
    fun `a QR code reads back as its number`() {
        showAlone("4821773019", "qr")
        assertEquals("4821773019", decode(BarcodeFormat.QR_CODE).text)
    }

    // A denser, narrower phone (360 dp at 3×, where the detail's barcode is 224 wide): module edges fall elsewhere.

    @Test
    @Config(qualifiers = DENSE_PHONE)
    fun `on a denser, narrower screen an EAN-13 still reads`() {
        showAlone("5012345678900", "ean13", width = 224)
        assertEquals("5012345678900", decode(BarcodeFormat.EAN_13).text)
    }

    @Test
    @Config(qualifiers = DENSE_PHONE)
    fun `on a denser, narrower screen a Code 128 still reads`() {
        showAlone("9826300012345678", "code128", width = 224)
        assertEquals("9826300012345678", decode(BarcodeFormat.CODE_128).text)
    }

    @Test
    @Config(qualifiers = DENSE_PHONE)
    fun `on a denser, narrower screen a QR code still reads`() {
        showAlone("4821773019", "qr", width = 224)
        assertEquals("4821773019", decode(BarcodeFormat.QR_CODE).text)
    }

    @Composable
    private fun detail(card: LoyaltyCard) {
        ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
            CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) {
                Box(Modifier.fillMaxSize()) { LoyaltyCardDetailSheet(card, "GBP", onDismiss = {}) }
            }
        }
    }

    @Test
    fun `the detail sheet's EAN-13 reads back`() {
        compose.setContent { detail(LoyaltySamples.TESCO) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals("5012345678900", decode(BarcodeFormat.EAN_13).text)
    }

    @Test
    fun `the detail sheet's Code 128 reads back`() {
        compose.setContent { detail(LoyaltySamples.NECTAR) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals("9826300012345678", decode(BarcodeFormat.CODE_128).text)
    }

    @Test
    fun `the detail sheet's QR code reads back`() {
        compose.setContent { detail(LoyaltySamples.LIDL) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals("4821773019", decode(BarcodeFormat.QR_CODE).text)
    }

    private companion object {
        const val DENSE_PHONE = "en-rGB-w360dp-h800dp-xxhdpi"
    }
}

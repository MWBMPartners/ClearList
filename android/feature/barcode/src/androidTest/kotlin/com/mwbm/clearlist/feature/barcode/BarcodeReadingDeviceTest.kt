package com.mwbm.clearlist.feature.barcode

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * ML Kit reading barcodes on a device (`connectedDebugAndroidTest`; it doesn't run on the JVM), with the kinds the
 * scanner asks for and what it then looks up ([MlKitCodes]): an EAN-13, a UPC-A (looked up as the EAN-13 iOS reads),
 * an EAN-8 and a Code 128, each drawn by ZXing as a shop's label would print it.
 */
@RunWith(AndroidJUnit4::class)
class BarcodeReadingDeviceTest {
    private val scanner =
        BarcodeScanning.getClient(
            BarcodeScannerOptions
                .Builder()
                .setBarcodeFormats(
                    Barcode.FORMAT_EAN_13,
                    Barcode.FORMAT_EAN_8,
                    Barcode.FORMAT_UPC_A,
                    Barcode.FORMAT_UPC_E,
                    Barcode.FORMAT_CODE_128,
                ).build(),
        )

    /** [contents] drawn as a [format] barcode, black on white with a quiet zone, 4 px a module. */
    private fun drawn(
        contents: String,
        format: BarcodeFormat,
    ): Bitmap {
        val matrix = MultiFormatWriter().encode(contents, format, 0, 0)
        val scale = 4
        val margin = 40
        val width = matrix.width * scale + margin * 2
        val height = 300
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        for (x in 0 until matrix.width) {
            if (!matrix.get(x, 0)) continue
            for (dx in 0 until scale) for (y in margin until height - margin) bitmap.setPixel(margin + x * scale + dx, y, Color.BLACK)
        }
        return bitmap
    }

    private fun read(bitmap: Bitmap): List<String> {
        val codes = Tasks.await(scanner.process(InputImage.fromBitmap(bitmap, 0)), 30, TimeUnit.SECONDS)
        return codes.mapNotNull(MlKitCodes::value)
    }

    @Test
    fun anEan13IsReadAsPrinted() {
        assertEquals(listOf("5000112548167"), read(drawn("5000112548167", BarcodeFormat.EAN_13)))
    }

    @Test
    fun aUpcAIsLookedUpAsTheEan13IosReads() {
        assertEquals(listOf("0036000291452"), read(drawn("036000291452", BarcodeFormat.UPC_A)))
    }

    @Test
    fun anEan8AndACode128AreReadAsPrinted() {
        assertEquals(listOf("96385074"), read(drawn("96385074", BarcodeFormat.EAN_8)))
        assertEquals(listOf("CLEARLIST-42"), read(drawn("CLEARLIST-42", BarcodeFormat.CODE_128)))
    }

    @Test
    fun aBlankImageReadsNothing() {
        val blank = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        assertEquals(emptyList<String>(), read(blank))
    }
}

package com.mwbm.clearlist.feature.receipts

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mwbm.clearlist.core.featureslogic.OcrLayout
import com.mwbm.clearlist.core.featureslogic.ParsedReceipt
import com.mwbm.clearlist.core.featureslogic.ReceiptParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * ML Kit and PdfRenderer on a device (`connectedDebugAndroidTest`; neither runs on the JVM): the synthetic receipts in
 * src/androidTest/assets/receipts/ (tools/generate_receipt_fixtures.py) read with ML Kit, put into lines and parsed,
 * as the JVM tests parse what Apple Vision read from the same images (RecordedReceiptOcr); a PDF receipt's first page
 * rendered; and an image with nothing on it read as nothing (iOS Round2ReceiptPhotoTests
 * `ocrOfAnImageWithoutPixelsFindsNothing`).
 */
@RunWith(AndroidJUnit4::class)
class ReceiptOcrDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val recognizer = MlKitReceiptTextRecognizer()

    private fun asset(name: String): Bitmap =
        instrumentation.context.assets
            .open("receipts/$name")
            .use(BitmapFactory::decodeStream)

    private fun read(photo: Bitmap): ParsedReceipt = runBlocking { ReceiptParser.parse(OcrLayout.lines(recognizer.recognise(photo))) }

    @Test
    fun tillReceiptReadsItsSixItemsAndTotal() {
        val receipt = read(asset("tesco-till.png"))
        assertEquals("TESCO", receipt.storeName)
        assertEquals(13.60, receipt.total)
        assertEquals(listOf(1.45, 1.40, 3.70, 0.95, 3.25, 2.85), receipt.items.map { it.totalPrice })
        assertEquals(2, receipt.items[2].quantity)
    }

    @Test
    fun tiltedPhotoReadsItsLines() {
        val receipt = read(asset("sainsburys-photo.png"))
        assertTrue(receipt.storeName, receipt.storeName.lowercase().contains("sainsbury"))
        assertEquals(10.10, receipt.total)
        assertEquals(listOf(4.50, 2.10, 1.60, 0.75, 1.65), receipt.items.map { it.totalPrice })
    }

    @Test
    fun screenshotReadsItsWrittenDateAndApplePay() {
        val receipt = read(asset("corner-shop-screenshot.png"))
        assertEquals("Apple Pay", receipt.paymentMethod)
        assertEquals(9.09, receipt.total)
        assertEquals(5, receipt.items.size)
    }

    @Test
    fun ocrOfAnImageWithoutPixelsFindsNothing() {
        val blank = createBitmap(10, 10).apply { eraseColor(Color.WHITE) }
        assertTrue(runBlocking { recognizer.recognise(blank) }.isEmpty())
    }

    @Test
    fun pdfReceiptsFirstPageRendersAtTwiceItsSizeAndReads() {
        val file = File(instrumentation.targetContext.cacheDir, "receipt.pdf")
        val document = PdfDocument()
        val page = document.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
        val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.MONOSPACE
                textSize = 18f
                color = Color.BLACK
            }
        listOf("TESCO", "MILK 1.45", "BREAD 1.40", "TOTAL 2.85").forEachIndexed { index, line ->
            page.canvas.drawText(line, 60f, 80f + index * 30f, paint)
        }
        document.finishPage(page)
        file.outputStream().use(document::writeTo)
        document.close()

        val rendered = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use(ReceiptPdfPages::firstPage)!!
        assertEquals(1190, rendered.width)
        assertEquals(1684, rendered.height)
        val receipt = read(rendered)
        assertEquals(listOf("MILK", "BREAD"), receipt.items.map { it.name })
        assertEquals(2.85, receipt.total)
    }
}

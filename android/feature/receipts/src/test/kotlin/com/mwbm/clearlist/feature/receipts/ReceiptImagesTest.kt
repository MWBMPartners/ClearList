package com.mwbm.clearlist.feature.receipts

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.net.Uri
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.OcrQuad
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.random.Random

/**
 * The scanner's photos on the platform (Robolectric's native graphics): a PDF page's render size and transform (iOS
 * `renderPDFFirstPage`), the upload JPEG (iOS `receiptUploadJPEG`), a picked photo decoded upright and bounded, and ML
 * Kit's corners as the line layout reads them.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReceiptImagesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    // PDF pages

    @Test
    fun `an A4 page renders at twice its size in points, on white, through a 2x transform`() {
        var transform: Matrix? = null
        val page =
            ReceiptPdfPages.render(595, 842) { bitmap, matrix ->
                transform = matrix
                // What PdfRenderer does with the transform: page points to bitmap pixels. A 10-point black square at
                // the page's (100, 100) lands at (200, 200), 20 px wide.
                Canvas(bitmap).apply {
                    concat(matrix)
                    drawRect(100f, 100f, 110f, 110f, Paint().apply { color = Color.BLACK })
                }
            }
        assertNotNull(page)
        page!!
        assertEquals(1190, page.width)
        assertEquals(1684, page.height)
        val values = FloatArray(9).also { transform!!.getValues(it) }
        assertEquals(2f, values[Matrix.MSCALE_X])
        assertEquals(2f, values[Matrix.MSCALE_Y])
        assertEquals(Color.WHITE, page[10, 10])
        assertEquals(Color.BLACK, page[210, 210])
        assertEquals(Color.WHITE, page[222, 222])
    }

    @Test
    fun `a poster-sized page fits 4096 pixels, and an empty page renders nothing`() {
        var drawn = 0
        val poster = ReceiptPdfPages.render(14_400, 14_400) { _, _ -> drawn++ }!!
        assertEquals(4096, poster.width)
        assertEquals(4096, poster.height)
        assertNull(ReceiptPdfPages.render(0, 842) { _, _ -> drawn++ })
        assertEquals(1, drawn)
    }

    @Test
    fun `a picked file that isn't an image reads as nothing, so the scanner goes back to its sources`() {
        // (PdfRenderer itself runs only on a device: Robolectric's file descriptors lack what it needs. The device
        // test renders a real PDF.)
        val file = File(context.cacheDir, "notes.txt").apply { writeText("MILK 1.45") }
        val images = AndroidReceiptImages(context, { emptyList() }, PhotoRedactor({ emptyList() }, { emptyList() }))
        assertNull(runBlocking { images.load(Uri.fromFile(file)) })
        assertNull(runBlocking { images.load(Uri.fromFile(File(context.cacheDir, "missing.jpg"))) })
    }

    // Uploads

    /** A 12-megapixel photo of noise, the hardest kind to compress (iOS `twelveMegapixelPhoto`). */
    private fun twelveMegapixelPhoto(): Bitmap {
        val bitmap = createBitmap(4032, 3024)
        val canvas = Canvas(bitmap)
        val random = Random(7)
        val paint = Paint()
        for (x in 0 until 4032 step 24) {
            for (y in 0 until 3024 step 24) {
                val shade = random.nextInt(256)
                paint.color = Color.rgb(shade, shade, shade)
                canvas.drawRect(x.toFloat(), y.toFloat(), (x + random.nextInt(6, 25)).toFloat(), (y + 24).toFloat(), paint)
            }
        }
        return bitmap
    }

    /** iOS Round2ReceiptPhotoTests `uploadedReceiptPhotoIsDownscaledAndCapped`. */
    @Test
    fun `uploaded receipt photo is downscaled and capped`() {
        val photo = twelveMegapixelPhoto()
        val before =
            java.io
                .ByteArrayOutputStream()
                .also { photo.compress(Bitmap.CompressFormat.JPEG, 70, it) }
                .size()
        val after = ReceiptJpeg.encode(photo, maxDimension = 1600, maxBytes = 500_000)!!
        val uploaded = BitmapFactory.decodeByteArray(after, 0, after.size)
        assertTrue(after.size <= 500_000)
        assertTrue(after.size < before)
        assertTrue(maxOf(uploaded.width, uploaded.height) <= 1600)
    }

    @Test
    fun `an upload is a JPEG at most 2000 pixels on its longest side, the photo itself untouched`() {
        val photo = twelveMegapixelPhoto()
        val jpeg = ReceiptJpeg.encode(photo)!!
        assertArrayEquals(byteArrayOf(0xFF.toByte(), 0xD8.toByte()), jpeg.copyOf(2))
        val uploaded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        assertEquals(2000, uploaded.width)
        assertEquals(1500, uploaded.height)
        assertTrue(jpeg.size <= 4_194_304)
        assertTrue(!photo.isRecycled)
        assertEquals(4032, photo.width)
    }

    // Picked photos

    @Test
    fun `a picked photo is turned upright as its EXIF says`() {
        val file = File(context.cacheDir, "turned.jpg")
        val landscape = createBitmap(300, 200).apply { eraseColor(Color.WHITE) }
        file.outputStream().use { landscape.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        val decoded = ReceiptBitmaps.decode(context.contentResolver, Uri.fromFile(file))!!
        assertEquals(200, decoded.width)
        assertEquals(300, decoded.height)
    }

    @Test
    fun `a huge photo is decoded at most 4096 on its longest side`() {
        val file = File(context.cacheDir, "huge.png")
        createBitmap(8200, 1000).apply { eraseColor(Color.WHITE) }.let { big ->
            file.outputStream().use { big.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val decoded = ReceiptBitmaps.decode(context.contentResolver, Uri.fromFile(file))!!
        assertTrue(maxOf(decoded.width, decoded.height) <= ReceiptBitmaps.MAX_SIDE)
        assertEquals(2050, decoded.width)
    }

    @Test
    fun `a camera frame is turned by the degrees the camera reports`() {
        val frame = createBitmap(40, 30)
        val upright = ReceiptBitmaps.rotated(frame, 90)
        assertEquals(30, upright.width)
        assertEquals(40, upright.height)
        val same = createBitmap(40, 30)
        assertTrue(ReceiptBitmaps.rotated(same, 0) === same)
    }

    // ML Kit's lines

    @Test
    fun `ML Kit's corners run clockwise from the top left, as the layout reads them, else its box`() {
        val corners = arrayOf(Point(10, 20), Point(110, 18), Point(111, 40), Point(11, 42))
        assertEquals(
            OcrQuad(10.0, 20.0, 110.0, 18.0, 111.0, 40.0, 11.0, 42.0),
            MlKitReceiptTextRecognizer.quad(corners, Rect(0, 0, 1, 1)),
        )
        assertEquals(OcrQuad(5.0, 6.0, 50.0, 6.0, 50.0, 26.0, 5.0, 26.0), MlKitReceiptTextRecognizer.quad(null, Rect(5, 6, 50, 26)))
        assertNull(MlKitReceiptTextRecognizer.quad(null, null))
    }
}

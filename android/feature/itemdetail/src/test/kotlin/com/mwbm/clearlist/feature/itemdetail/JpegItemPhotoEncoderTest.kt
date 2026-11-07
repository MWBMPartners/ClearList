package com.mwbm.clearlist.feature.itemdetail

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.ItemPhoto
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Random

/** The photo an item keeps, from real images on Robolectric's native graphics: upright, at most 1600 px, a megabyte. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class JpegItemPhotoEncoderTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val encoder = JpegItemPhotoEncoder(context)

    /** A [width] × [height] JPEG at [quality], noisy (so it compresses badly) or flat, left half red; with [orientation] in its EXIF. */
    private fun photo(
        width: Int,
        height: Int,
        orientation: Int = ExifInterface.ORIENTATION_NORMAL,
        noisy: Boolean = false,
        quality: Int = 95,
    ): Uri {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        if (noisy) {
            val random = Random(7)
            val pixels = IntArray(width * height) { random.nextInt() or (0xFF shl 24) }
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        } else {
            bitmap.eraseColor(Color.BLUE)
            for (x in 0 until width / 2) for (y in 0 until height) bitmap.setPixel(x, y, Color.RED)
        }
        val file = File.createTempFile("photo", ".jpg", context.cacheDir)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }
        if (orientation != ExifInterface.ORIENTATION_NORMAL) {
            ExifInterface(file.path).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                saveAttributes()
            }
        }
        return Uri.fromFile(file)
    }

    private fun decode(jpeg: ByteArray): Bitmap = checkNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size))

    @Test
    fun `a camera-sized photo comes down to 1600 on its longest side`() =
        runBlocking {
            val jpeg = checkNotNull(encoder.encode(photo(4032, 3024)))
            val image = decode(jpeg)
            assertEquals(1600, image.width)
            assertEquals(1200, image.height)
            assertTrue(jpeg.size <= ItemPhoto.MAX_BYTES)
        }

    @Test
    fun `a small photo keeps its size`() =
        runBlocking {
            val image = decode(checkNotNull(encoder.encode(photo(800, 600))))
            assertEquals(800, image.width)
            assertEquals(600, image.height)
        }

    @Test
    fun `a photo taken on its side is turned upright, as UIImage draws it`() =
        runBlocking {
            val image = decode(checkNotNull(encoder.encode(photo(2000, 1000, ExifInterface.ORIENTATION_ROTATE_90))))
            assertEquals(800, image.width)
            assertEquals(1600, image.height)
            // The left half was red; turned a quarter clockwise, it's the top half.
            assertEquals(Color.RED, nearest(image.getPixel(400, 100)))
            assertEquals(Color.BLUE, nearest(image.getPixel(400, 1500)))
        }

    @Test
    fun `a photo that won't fit in a megabyte at 85 percent is compressed further`() =
        runBlocking {
            val uri = photo(1600, 1600, noisy = true, quality = 100)
            val jpeg = checkNotNull(encoder.encode(uri))
            assertTrue("${jpeg.size} bytes", jpeg.size <= ItemPhoto.MAX_BYTES)
            assertEquals(1600, decode(jpeg).width)
            // At the first quality it would have been too big.
            val first = java.io.ByteArrayOutputStream()
            decode(context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }).compress(Bitmap.CompressFormat.JPEG, 85, first)
            assertTrue("${first.size()} bytes at 85%", first.size() > ItemPhoto.MAX_BYTES)
        }

    @Test
    fun `something that isn't an image, or isn't there, gives nothing`() =
        runBlocking {
            val text = File.createTempFile("note", ".txt", context.cacheDir).apply { writeText("not a photo") }
            assertNull(encoder.encode(Uri.fromFile(text)))
            assertNull(encoder.encode(Uri.fromFile(File(context.cacheDir, "missing.jpg"))))
        }

    /** Red or blue, whichever [pixel] is closer to (JPEG blurs the edge). */
    private fun nearest(pixel: Int): Int = if (Color.red(pixel) > Color.blue(pixel)) Color.RED else Color.BLUE
}

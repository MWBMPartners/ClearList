package com.mwbm.clearlist.core.designsystem.component

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/**
 * Link favicons decode at the size they are drawn, never the size they were sent (a 32 KiB PNG can be tens of
 * megabytes decoded), and each is decoded once (holiday plan M1 review finding 2).
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class LinkIconsTest {
    @After
    fun clear() = LinkIcons.clear()

    private fun png(
        width: Int,
        height: Int,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    @Test
    fun `a big synthetic PNG decodes to a bitmap no larger than the target`() {
        val bytes = png(3000, 2000)
        for (target in listOf(14, 20, 42, 60)) {
            val decoded = checkNotNull(LinkIcons.decode(bytes, target))
            assertTrue("$target: ${decoded.width}x${decoded.height}", maxOf(decoded.width, decoded.height) <= target)
            assertEquals(target, maxOf(decoded.width, decoded.height))
        }
    }

    @Test
    fun `a small icon is left at its own size`() {
        val decoded = checkNotNull(LinkIcons.decode(png(16, 16), 42))
        assertEquals(16, decoded.width)
    }

    @Test
    fun `bytes that are not an image decode to nothing`() {
        assertNull(LinkIcons.decode(byteArrayOf(1, 2, 3), 20))
    }

    @Test
    fun `the cache returns the same instance, and decodes once`() {
        var reads = 0
        val bytes = png(300, 300)
        val first = LinkIcons.load("icon-a", 42) { bytes.also { reads++ } }
        val second = LinkIcons.load("icon-a", 42) { bytes.also { reads++ } }
        assertNotNull(first)
        assertSame(first, second)
        assertSame(first, LinkIcons.cached("icon-a", 42))
        assertEquals(1, reads)
        // Another size is another entry.
        assertNull(LinkIcons.cached("icon-a", 60))
    }
}

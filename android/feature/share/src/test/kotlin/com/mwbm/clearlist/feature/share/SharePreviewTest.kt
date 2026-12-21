package com.mwbm.clearlist.feature.share

import com.mwbm.clearlist.core.data.inbox.InboxShareInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream

/** The confirm sheet's preview drops control and bidi characters and never shows the raw share. */
class SharePreviewTest {
    @Test
    fun `control and bidi characters are removed from the preview`() {
        val sneaky = "Milk\u202EEggs\u0000\u2066Shop"
        val preview = SharePreview.sanitize(sneaky)
        assertEquals("MilkEggsShop", preview)
        assertFalse(preview!!.contains('\u202E'))
        assertFalse(preview.contains('\u0000'))
    }

    @Test
    fun `the preview is the first text or file name, sanitised`() {
        val text = SharePreview.of(listOf(InboxShareInput.Text("  https://example.com/a  ", "A page")))
        assertEquals("https://example.com/a", text)
        val file =
            SharePreview.of(
                listOf(InboxShareInput.Stream("Shot\u202Ename.png", "image/png") { ByteArrayInputStream(byteArrayOf(1)) }),
            )
        assertEquals("Shotname.png", file)
    }

    @Test
    fun `an empty or fully stripped share has no preview`() {
        assertNull(SharePreview.sanitize("\u202E\u0000"))
        assertNull(SharePreview.of(emptyList()))
    }

    @Test
    fun `ZWJ emoji stay and ZWJ between letters goes`() {
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        assertEquals(family, SharePreview.sanitize(family))
        assertEquals("AB", SharePreview.sanitize("A\u200DB"))
    }

    @Test
    fun `a preview longer than 40 graphemes ends with an ellipsis`() {
        val preview = checkNotNull(SharePreview.sanitize("a".repeat(80)))
        assertEquals(40, preview.length)
        assertEquals('…', preview.last())
    }
}

package com.mwbm.clearlist.feature.receipts

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.OcrFragment
import com.mwbm.clearlist.core.featureslogic.OcrQuad
import com.mwbm.clearlist.core.featureslogic.OcrSymbol
import com.mwbm.clearlist.core.featureslogic.OcrWord
import com.mwbm.clearlist.core.featureslogic.PaintLabel
import com.mwbm.clearlist.core.featureslogic.PaintPoint
import com.mwbm.clearlist.core.featureslogic.PaintShape
import com.mwbm.clearlist.core.featureslogic.RedactionPaintPlan
import com.mwbm.clearlist.core.network.RedactPlan
import com.mwbm.clearlist.core.network.RedactSpan
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * Redaction on real pixels (Robolectric's native graphics; GDPR sweep DV-02, IMAGE_REDACTION §3): the Canvas half paints the
 * padded box black and nothing else, and the whole read (ML Kit stood in for by boxes of a synthetic receipt) paints a plan's
 * run and every barcode into a JPEG with no metadata, and nothing is sent when a step can't be done.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoRedactorTest {
    /** A bitmap with a pattern, so "unchanged" means something: every pixel's colour comes from its place. */
    private fun patterned(
        width: Int,
        height: Int,
    ): Bitmap {
        val bitmap = createBitmap(width, height)
        for (x in 0 until width) {
            for (y in 0 until height) bitmap.setPixel(x, y, Color.rgb(120 + (x * 7) % 100, 120 + (y * 5) % 100, 150 + (x + y) % 90))
        }
        return bitmap
    }

    private fun rect(
        left: Double,
        top: Double,
        right: Double,
        bottom: Double,
    ) = OcrQuad(left, top, right, top, right, bottom, left, bottom)

    private fun polygon(box: OcrQuad) =
        listOf(
            PaintPoint(box.topLeftX, box.topLeftY),
            PaintPoint(box.topRightX, box.topRightY),
            PaintPoint(box.bottomRightX, box.bottomRightY),
            PaintPoint(box.bottomLeftX, box.bottomLeftY),
        )

    @Test
    fun `a shape is filled black inside and the photo is unchanged outside`() {
        val base = patterned(300, 120)
        val before = IntArray(300 * 120).also { base.getPixels(it, 0, 300, 0, 0, 300, 120) }
        val painted = BitmapRedactor.paint(base, listOf(PaintShape(polygon(rect(50.0, 40.0, 150.0, 70.0)), null)), BitmapRedactor.font())!!
        for (x in 0 until 300) {
            for (y in 0 until 120) {
                val inside = x in 50 until 150 && y in 40 until 70
                if (inside) {
                    assertEquals("($x, $y) is filled", Color.BLACK, painted[x, y])
                } else {
                    assertEquals("($x, $y) is unchanged", before[y * 300 + x], painted[x, y])
                }
            }
        }
        // The original is never painted: only the copy is.
        assertEquals(before[50 * 0 + 60 * 300 + 60], base[60, 60])
        assertTrue(painted !== base)
    }

    @Test
    fun `a box running off the photo is clipped to it`() {
        val base = patterned(100, 60)
        val painted = BitmapRedactor.paint(base, listOf(PaintShape(polygon(rect(70.0, 40.0, 140.0, 90.0)), null)), BitmapRedactor.font())!!
        assertEquals(Color.BLACK, painted[99, 59])
        assertEquals(Color.BLACK, painted[70, 40])
        assertEquals(base[69, 40], painted[69, 40])
        assertEquals(base[70, 39], painted[70, 39])
    }

    @Test
    fun `a tilted box is a quad along the text`() {
        val base = patterned(200, 200)
        val quad = OcrQuad(40.0, 60.0, 160.0, 90.0, 156.0, 110.0, 36.0, 80.0)
        val painted = BitmapRedactor.paint(base, listOf(PaintShape(polygon(quad), null)), BitmapRedactor.font())!!
        assertEquals(Color.BLACK, painted[100, 85])
        // The axis-aligned bounds' corners are not part of a tilted quad.
        assertEquals(base[42, 108], painted[42, 108])
        assertEquals(base[155, 62], painted[155, 62])
    }

    @Test
    fun `a label is white inside its box and nothing outside changes`() {
        val base = patterned(300, 120)
        val box = rect(40.0, 30.0, 260.0, 90.0)
        val label = PaintLabel("⟦REF_1⟧", 30.0, PaintPoint(150.0, 60.0), 0.0)
        val painted = BitmapRedactor.paint(base, listOf(PaintShape(polygon(box), label)), BitmapRedactor.font())!!
        var white = 0
        for (x in 0 until 300) {
            for (y in 0 until 120) {
                if (x in 40 until 260 && y in 30 until 90) {
                    if (painted[x, y] == Color.WHITE) white++
                    assertTrue("($x, $y) is black or label ink", Color.red(painted[x, y]) == Color.green(painted[x, y]))
                } else {
                    assertEquals(base[x, y], painted[x, y])
                }
            }
        }
        assertTrue("the label is drawn: $white white pixels", white > 50)
    }

    // The whole read

    /** A 400 x 200 receipt: "TOTAL 14.82   VISA 4111 1111 1111 1111" on one row, 10 px a character from x = 20. */
    private val text = "TOTAL 14.82 VISA 4111 1111 1111 1111"
    private val cw = 10.0
    private val originX = 20.0
    private val rowTop = 60.0
    private val rowHeight = 30.0

    private fun box(
        from: Int,
        to: Int,
    ) = rect(originX + from * cw, rowTop, originX + to * cw, rowTop + rowHeight)

    private fun fragment(withSymbols: Boolean): OcrFragment {
        val words =
            Regex("\\S+").findAll(text).map { m ->
                OcrWord(
                    m.value,
                    box(m.range.first, m.range.last + 1),
                    if (withSymbols) m.range.map { OcrSymbol(text.substring(it, it + 1), box(it, it + 1)) } else emptyList(),
                )
            }
        return OcrFragment(text, 1f, box(0, text.length), words.toList())
    }

    /** The receipt: grey paper, black type where the characters are (to show the total stays readable). */
    private fun receipt(
        width: Int = 800,
        height: Int = 300,
    ): Bitmap {
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(235, 235, 235))
        val ink = Paint().apply { color = Color.rgb(60, 60, 60) }
        // Type under every character of the row.
        for (i in text.indices) {
            if (text[i] !=
                ' '
            ) {
                canvas.drawRect(
                    (originX + i * cw + 2).toFloat(),
                    (rowTop + 6).toFloat(),
                    (originX + i * cw + 8).toFloat(),
                    (
                        rowTop +
                            24
                    ).toFloat(),
                    ink,
                )
            }
        }
        return bitmap
    }

    private val plan = RedactPlan(1, listOf(RedactSpan(0, 17, 36, "card", "•••• 1111", "label")), "2cc3e52383a87353994ca17f17beb30d")

    private fun redactor(
        fragments: List<OcrFragment>,
        codes: List<OcrQuad>? = emptyList(),
        seen: MutableList<Bitmap> = mutableListOf(),
    ) = PhotoRedactor(
        { bitmap ->
            seen += bitmap
            fragments
        },
        { codes },
    )

    private fun decode(jpeg: ByteArray): Bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)!!

    private fun dark(
        bitmap: Bitmap,
        x: Int,
        y: Int,
    ) = Color.red(bitmap[x, y]) < 40 && Color.green(bitmap[x, y]) < 40 && Color.blue(bitmap[x, y]) < 40

    @Test
    fun `a run is painted in the JPEG, the rest of its line is left readable, and there is no metadata`() =
        runBlocking<Unit> {
            val photo = redactor(listOf(fragment(withSymbols = true))).redactable(receipt())!!
            assertEquals(listOf(text), photo.lines)
            val jpeg = photo.paint(plan)!!
            assertTrue("a JPEG", jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte())
            assertFalse("no EXIF", String(jpeg, Charsets.ISO_8859_1).contains("Exif"))
            val painted = decode(jpeg)
            assertEquals(800, painted.width)
            // The card's 19 characters (17..36) are black, in the padding above them too (4.5 px: the label sits in the middle).
            for (i in 17 until 36) assertTrue("character $i painted", dark(painted, (originX + i * cw + 5).toInt(), (rowTop - 2).toInt()))
            assertTrue("padding painted", dark(painted, (originX + 17 * cw - 3).toInt(), (rowTop + 15).toInt()))
            assertTrue("padding painted", dark(painted, (originX + 36 * cw + 3).toInt(), (rowTop + 15).toInt()))
            assertTrue("past the padding", Color.red(painted[(originX + 36 * cw + 9).toInt(), (rowTop + 15).toInt()]) > 200)
            // Outside the padded box the paper and the total's type are as they were.
            for (i in 0 until 16) {
                val x = (originX + i * cw + 5).toInt()
                if (text[i] != ' ') assertTrue("character $i still type", Color.red(painted[x, (rowTop + 15).toInt()]) in 40..90)
            }
            assertTrue("paper", Color.red(painted[700, 200]) > 220)
            assertTrue("above the row", Color.red(painted[250, (rowTop - 10).toInt()]) > 220)
        }

    @Test
    fun `every barcode is filled too`() =
        runBlocking<Unit> {
            val code = rect(500.0, 100.0, 600.0, 200.0)
            val photo = redactor(listOf(fragment(true)), codes = listOf(code)).redactable(receipt())!!
            val painted = decode(photo.paint(plan)!!)
            assertTrue(dark(painted, 550, 150))
            assertTrue(dark(painted, 505, 105))
            assertTrue("clear of the code", Color.red(painted[450, 150]) > 220)
        }

    @Test
    fun `a barcode reader that fails, a missing box or no text means nothing is painted or sent`() =
        runBlocking<Unit> {
            assertNull(redactor(listOf(fragment(true)), codes = null).redactable(receipt())!!.paint(plan))
            val noWords = fragment(true).copy(words = emptyList())
            assertNull("no word-level box", redactor(listOf(noWords)).redactable(receipt())!!.paint(plan))
            assertNull(redactor(emptyList()).redactable(receipt()))
            assertNull(redactor(listOf(OcrFragment("  ", 1f, box(0, 2), emptyList()))).redactable(receipt()))
            // A plan that nothing in the photo can be matched to is no plan.
            val outside = plan.copy(spans = listOf(RedactSpan(3, 0, 4, "ref", "⟦REF_1⟧", "label")))
            assertNull(redactor(listOf(fragment(true))).redactable(receipt())!!.paint(outside))
        }

    @Test
    fun `OCR and painting run on the bitmap at upload size, so the boxes are in the pixels that are sent`() =
        runBlocking<Unit> {
            val seen = mutableListOf<Bitmap>()
            // A 3000 x 1200 photo is read at 2000 x 800.
            val big = createBitmap(3000, 1200).also { it.eraseColor(Color.rgb(235, 235, 235)) }
            val photo = redactor(listOf(fragment(false)), seen = seen).redactable(big)!!
            assertEquals(listOf(2000 to 800), seen.map { it.width to it.height })
            val painted = decode(photo.paint(plan)!!)
            assertEquals(2000 to 800, painted.width to painted.height)
            assertTrue(dark(painted, (originX + 25 * cw).toInt(), (rowTop - 2).toInt()))
        }

    @Test
    fun `the plan's labels are drawn white on the painted run`() =
        runBlocking<Unit> {
            val fragment = fragment(true)
            val laid =
                com.mwbm.clearlist.core.featureslogic.OcrLayout
                    .layout(listOf(fragment))
            val shapes = RedactionPaintPlan.build(plan, laid, listOf(fragment), true) { label, size -> label.length * size * 0.6 }!!
            assertEquals(1, shapes.size)
            assertEquals("•••• 1111", shapes.single().label?.text)
            val painted = BitmapRedactor.paint(receipt(), shapes, BitmapRedactor.font())!!
            val x0 = (originX + 17 * cw).toInt()
            var white = 0
            for (x in x0 until x0 + 150) {
                for (y in rowTop.toInt() until (rowTop + rowHeight).toInt()) {
                    if (painted[x, y] ==
                        Color.WHITE
                    ) {
                        white++
                    }
                }
            }
            assertTrue("label ink: $white", white > 30)
            assertNotNull(shapes.single().polygon)
        }
}

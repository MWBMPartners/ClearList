package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.network.RedactPlan
import com.mwbm.clearlist.core.network.RedactSpan
import com.mwbm.clearlist.core.network.RedactionStaleError
import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * On-device photo redaction (GDPR sweep DV-02; docs/gdpr/IMAGE_REDACTION.md §3-§5) against the server's own vectors
 * (supabase/tests/redact-plan-vectors.json): the constants, slicing, mapping a plan's runs to boxes (with synthetic boxes of
 * 10 px a UTF-16 unit), the painting plan, and the fail-closed flow with its one retry on a 409. The pixels are tested in
 * :feature:receipts.
 */
class PhotoRedactionTest {
    private class Vector(
        val name: String,
        val lines: List<String>,
        val ocrText: String,
        val spans: List<RedactSpan>,
        val covered: List<String>,
        val digest: String,
    ) {
        val plan = RedactPlan(1, spans, digest)
    }

    private val file = File(IosSources.ios.parentFile, "supabase/tests/redact-plan-vectors.json")
    private val root: JsonObject = Json.parseToJsonElement(file.readText()).jsonObject
    private val vectors: List<Vector> = cases(root, "vectors")

    /** A value of each kind broken over two lines (WrappedRedactionVectors.json, shared with iOS). */
    private val wrapped: List<Vector> =
        cases(Json.parseToJsonElement(IosSources.read("ClearlistTests/WrappedRedactionVectors.json")).jsonObject, "cases")

    private fun cases(
        file: JsonObject,
        key: String,
    ): List<Vector> =
        file[key]!!.jsonArray.map { element ->
            val v = element.jsonObject
            Vector(
                v["name"]!!.jsonPrimitive.content,
                v["lines"]!!.jsonArray.map { it.jsonPrimitive.content },
                v["ocrText"]?.jsonPrimitive?.content.orEmpty(),
                v["spans"]!!.jsonArray.map {
                    val s = it.jsonObject
                    RedactSpan(
                        s["line"]!!.jsonPrimitive.int,
                        s["start"]!!.jsonPrimitive.int,
                        s["end"]!!.jsonPrimitive.int,
                        s["kind"]!!.jsonPrimitive.content,
                        s["label"]!!.jsonPrimitive.content,
                        s["draw"]!!.jsonPrimitive.content,
                    )
                },
                v["covered"]!!.jsonArray.map { it.jsonPrimitive.content },
                v["digest"]?.jsonPrimitive?.content ?: "0".repeat(32),
            )
        }

    // Constants

    @Test
    fun `the drawing constants are the server's RENDER`() {
        val render = root["render"]!!.jsonObject
        assertEquals(render["version"]!!.jsonPrimitive.int, RedactionRender.VERSION)
        assertEquals(render["padding"]!!.jsonPrimitive.double, RedactionRender.PADDING)
        assertEquals(render["minPaddingPx"]!!.jsonPrimitive.int.toDouble(), RedactionRender.MIN_PADDING_PX)
        assertEquals(render["labelHeight"]!!.jsonPrimitive.double, RedactionRender.LABEL_HEIGHT)
        assertEquals(render["labelInset"]!!.jsonPrimitive.double, RedactionRender.LABEL_INSET)
        assertEquals(render["minLabelPx"]!!.jsonPrimitive.int.toDouble(), RedactionRender.MIN_LABEL_PX)
        assertEquals("#000000", render["fill"]!!.jsonPrimitive.content)
        assertEquals(0x000000, RedactionRender.FILL)
        assertEquals("#FFFFFF", render["ink"]!!.jsonPrimitive.content)
        assertEquals(0xFFFFFF, RedactionRender.INK)
        assertEquals("monospace-bold", render["font"]!!.jsonPrimitive.content)
    }

    @Test
    fun `the vectors are all here, and every plan is usable and slices to what it covers`() {
        assertEquals(11, vectors.size)
        for (vector in vectors) {
            assertTrue(vector.plan.isUsable(vector.lines), vector.name)
            assertEquals(vector.spans.size, vector.covered.size, vector.name)
            vector.spans.forEachIndexed { i, span ->
                assertEquals(vector.covered[i], vector.lines[span.line].substring(span.start, span.end), "${vector.name} #$i")
            }
        }
    }

    @Test
    fun `a plan this build can't paint is not usable`() {
        val lines = listOf("Ref: K8DPQ2", "TOTAL 1.00")
        val good = RedactSpan(0, 5, 11, "ref", "⟦REF_1⟧", "label")
        val digest = "0758d3e6bad84d88a95f4c36403d7d44"
        assertTrue(RedactPlan(1, listOf(good), digest).isUsable(lines))
        assertFalse(RedactPlan(2, listOf(good), digest).isUsable(lines))
        assertFalse(RedactPlan(1, listOf(good), digest.uppercase()).isUsable(lines))
        assertFalse(RedactPlan(1, listOf(good), digest.dropLast(1)).isUsable(lines))
        assertFalse(RedactPlan(1, listOf(good.copy(line = 2)), digest).isUsable(lines))
        assertFalse(RedactPlan(1, listOf(good.copy(start = 5, end = 5)), digest).isUsable(lines))
        assertFalse(RedactPlan(1, listOf(good.copy(end = 12)), digest).isUsable(lines))
        assertFalse(RedactPlan(1, listOf(good.copy(start = 4)), digest).isUsable(lines), "a run never starts in white space")
        assertFalse(RedactPlan(1, listOf(good.copy(draw = "draw")), digest).isUsable(lines))
    }

    // Synthetic boxes: 10 px per UTF-16 unit, 20 px tall, one line to a row of 40 px

    private val cw = 10.0

    private fun quad(
        startUnit: Int,
        endUnit: Int,
        row: Int,
        shiftX: Double = 0.0,
    ) = OcrQuad(
        shiftX + startUnit * cw,
        row * 40.0,
        shiftX + endUnit * cw,
        row * 40.0,
        shiftX + endUnit * cw,
        row * 40.0 + 20,
        shiftX + startUnit * cw,
        row * 40.0 + 20,
    )

    /** [text] as a fragment on [row], its words split on white space, with a symbol per code point when [withSymbols]. */
    private fun fragment(
        text: String,
        row: Int,
        withSymbols: Boolean,
        shiftX: Double = 0.0,
    ): OcrFragment {
        val words =
            Regex("\\S+").findAll(text).map { match ->
                val symbols =
                    if (!withSymbols) {
                        emptyList()
                    } else {
                        val out = mutableListOf<OcrSymbol>()
                        var at = match.range.first
                        while (at <= match.range.last) {
                            val units = Character.charCount(match.value.codePointAt(at - match.range.first))
                            out += OcrSymbol(text.substring(at, at + units), quad(at, at + units, row, shiftX))
                            at += units
                        }
                        out
                    }
                OcrWord(match.value, quad(match.range.first, match.range.last + 1, row, shiftX), symbols)
            }
        return OcrFragment(text, 1f, quad(0, text.length, row, shiftX), words.toList())
    }

    @Test
    fun `the layout reproduces each vector's lines, and a run maps to its own characters' box`() {
        for (vector in vectors.filter { v -> v.lines.all { it.isNotBlank() && it == it.trim() } }) {
            val fragments = vector.lines.mapIndexed { row, line -> fragment(line, row, withSymbols = true) }
            val laid = OcrLayout.layout(fragments)
            assertEquals(vector.lines, laid.map { it.text }, vector.name)
            for (span in vector.spans) {
                val boxes = RedactionBoxes.boxes(span.start, span.end, laid[span.line], fragments)
                assertNotNull(boxes, vector.name)
                assertEquals(listOf(quad(span.start, span.end, span.line)), boxes, "${vector.name} line ${span.line}")
            }
        }
    }

    @Test
    fun `without symbols a run paints the whole of each word it touches, never the line`() {
        for (vector in vectors.filter { v -> v.lines.all { it.isNotBlank() && it == it.trim() } }) {
            val fragments = vector.lines.mapIndexed { row, line -> fragment(line, row, withSymbols = false) }
            val laid = OcrLayout.layout(fragments)
            for (span in vector.spans) {
                val words =
                    Regex("\\S+")
                        .findAll(vector.lines[span.line])
                        .filter {
                            it.range.first < span.end &&
                                it.range.last + 1 > span.start
                        }.toList()
                val box = RedactionBoxes.boxes(span.start, span.end, laid[span.line], fragments)!!.single()
                assertEquals(words.first().range.first * cw, box.topLeftX, "${vector.name} left")
                assertEquals((words.last().range.last + 1) * cw, box.topRightX, "${vector.name} right")
                val line = vector.lines[span.line]
                assertTrue(
                    box.topRightX - box.topLeftX < line.length * cw || words.size == Regex("\\S+").findAll(line).count(),
                    vector.name,
                )
            }
        }
    }

    @Test
    fun `a card beside a total is its own digits and nothing of the total`() {
        val vector = vectors.single { it.name == "card-beside-total" }
        val fragments = vector.lines.mapIndexed { row, line -> fragment(line, row, withSymbols = true) }
        val laid = OcrLayout.layout(fragments)
        val box = RedactionBoxes.boxes(18, 37, laid[0], fragments)!!.single()
        assertEquals(180.0, box.topLeftX)
        assertEquals(370.0, box.topRightX)
        assertEquals("•••• 1111", vector.spans[0].label)
    }

    @Test
    fun `a value across two lines is one box in each, the label on the first`() {
        val vector = vectors.single { it.name == "card-across-lines" }
        val fragments = vector.lines.mapIndexed { row, line -> fragment(line, row, withSymbols = true) }
        val laid = OcrLayout.layout(fragments)
        val shapes =
            RedactionPaintPlan.build(vector.plan, laid, fragments, true) { text, size -> text.length * size * 0.6 }!!
        assertEquals(2, shapes.size)
        assertEquals("•••• 1111", shapes[0].label?.text)
        assertNull(shapes[1].label, "the rest of a value is filled only")
    }

    @Test
    fun `both halves of a wrapped value of any kind are covered`() {
        assertEquals(17, wrapped.size)
        for (vector in wrapped) {
            assertTrue(vector.plan.isUsable(vector.lines), vector.name)
            val fragments = vector.lines.mapIndexed { row, line -> fragment(line, row, withSymbols = true) }
            val laid = OcrLayout.layout(fragments)
            val boxes = vector.spans.map { RedactionBoxes.boxes(it.start, it.end, laid[it.line], fragments)!!.single() }
            assertEquals(vector.spans.map { quad(it.start, it.end, it.line) }, boxes, vector.name)
            assertEquals(vector.covered, vector.spans.map { vector.lines[it.line].substring(it.start, it.end) }, vector.name)
            val shapes = RedactionPaintPlan.build(vector.plan, laid, fragments, true) { _, _ -> 1.0 }!!
            assertEquals(listOf(vector.spans[0].label, null), shapes.map { it.label?.text }, vector.name)
        }
    }

    @Test
    fun `a trimmed fragment's offsets index its own untrimmed text`() {
        val vector = vectors.single { it.name == "trimmed-edges" }
        // The device sends trimmed lines; here the fragment is "   Guest: Lena Voss  " (3 units trimmed at the start).
        val fragments = listOf(fragment("   Guest: Lena Voss  ", 0, true), fragment("Ref: K8DPQ2", 1, true))
        val laid = OcrLayout.layout(fragments)
        assertEquals(listOf("Guest: Lena Voss", "Ref: K8DPQ2"), laid.map { it.text })
        assertEquals(LinePart(0, 0, 16, 3), laid[0].parts.single())
        // "Lena Voss" is [7, 16) of the laid line, and [10, 19) of the fragment: the vector's own range for the untrimmed line.
        assertEquals(10, vector.spans[0].start)
        assertEquals(listOf(FragmentSlice(0, 10 until 19)), RedactionBoxes.slices(7, 16, laid[0]))
        assertEquals(listOf(quad(10, 19, 0)), RedactionBoxes.boxes(7, 16, laid[0], fragments))
    }

    @Test
    fun `a run across two columns is a box in each fragment and the gap between is never painted`() {
        val fragments = listOf(fragment("Card 5555 5555", 0, true), fragment("5555 4444   Total", 0, true, shiftX = 400.0))
        val laid = OcrLayout.layout(fragments)
        assertEquals("Card 5555 5555 5555 4444   Total", laid.single().text)
        val boxes = RedactionBoxes.boxes(5, 24, laid.single(), fragments)!!
        assertEquals(2, boxes.size)
        assertEquals(50.0, boxes[0].topLeftX)
        assertEquals(140.0, boxes[0].topRightX)
        assertEquals(400.0, boxes[1].topLeftX)
        assertEquals(490.0, boxes[1].topRightX)
    }

    @Test
    fun `a tilted fragment's box is a quad along the text`() {
        // 10 degrees: the symbols' own corners, the run's union from the first symbol's left edge to the last's right edge.
        fun tilted(
            from: Int,
            to: Int,
        ): OcrQuad {
            val c = Math.cos(Math.toRadians(10.0))
            val s = Math.sin(Math.toRadians(10.0))

            fun at(
                u: Double,
                v: Double,
            ) = (u * c - v * s) to (u * s + v * c)
            val (tlx, tly) = at(from * cw, 0.0)
            val (trx, tryy) = at(to * cw, 0.0)
            val (brx, bry) = at(to * cw, 20.0)
            val (blx, bly) = at(from * cw, 20.0)
            return OcrQuad(tlx, tly, trx, tryy, brx, bry, blx, bly)
        }
        val text = "Ref K8DPQ2"
        val word = OcrWord("K8DPQ2", tilted(4, 10), (4 until 10).map { OcrSymbol(text.substring(it, it + 1), tilted(it, it + 1)) })
        val fragments = listOf(OcrFragment(text, 1f, tilted(0, 10), listOf(OcrWord("Ref", tilted(0, 3)), word)))
        val laid = OcrLayout.layout(fragments)
        val box = RedactionBoxes.boxes(6, 10, laid.single(), fragments)!!.single()
        assertEquals(tilted(6, 10), box)
        // Padded along the text's own axes: the padded quad keeps its angle.
        val padded = RedactionPaintPlan.padded(box)
        assertEquals(box.angle, padded.angle, 1e-9)
    }

    // Fail closed: a box not found at word level means no photo

    @Test
    fun `a box that can't be found at word level is not painted by falling back to the line`() {
        val text = "TOTAL 14.82  VISA 4111 1111"
        val whole = fragment(text, 0, true)

        fun boxes(f: OcrFragment) = RedactionBoxes.boxes(18, 27, OcrLayout.layout(listOf(f)).single(), listOf(f))
        assertNotNull(boxes(whole))
        assertNull(boxes(whole.copy(words = emptyList())), "no words: the fragment's own box is never used")
        assertNull(boxes(whole.copy(words = whole.words.map { it.copy(quad = null, symbols = emptyList()) })), "words without boxes")
        assertNull(boxes(whole.copy(words = whole.words + OcrWord("ghost", quad(0, 5, 0)))), "any word that can't be found")
        assertNull(
            boxes(whole.copy(words = listOf(OcrWord("xyz", quad(0, 3, 0)), *whole.words.toTypedArray()))),
            "a word missing from the text",
        )
        assertNull(boxes(whole.copy(words = whole.words.filterNot { it.text == "1111" })), "a character of the run in no word")
        val flat = whole.words.map { it.copy(quad = OcrQuad(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0), symbols = emptyList()) }
        assertNull(boxes(whole.copy(words = flat)), "an empty box")
        // A symbol with no box falls back to its word (still word level), never to the line.
        val noSymbolBoxes = whole.words.map { w -> w.copy(symbols = w.symbols.map { it.copy(quad = null) }) }
        assertEquals(
            quad(18, 22, 0),
            RedactionBoxes.boxes(18, 22, OcrLayout.layout(listOf(whole)).single(), listOf(whole.copy(words = noSymbolBoxes)))!!.single(),
        )
        // A fragment that isn't in the list, and a run in a join space.
        val laid = OcrLayout.layout(listOf(whole))
        assertNull(RedactionBoxes.boxes(0, 5, laid.single(), emptyList()))
        assertNull(RedactionBoxes.boxes(30, 31, laid.single(), listOf(whole)))
    }

    @Test
    fun `any run without a box stops the whole painting plan`() {
        val vector = vectors.single { it.name == "card-beside-total" }
        val fragments = vector.lines.mapIndexed { row, line -> fragment(line, row, withSymbols = true) }
        val laid = OcrLayout.layout(fragments)
        assertNotNull(RedactionPaintPlan.build(vector.plan, laid, fragments, true) { _, _ -> 1.0 })
        val broken = fragments.mapIndexed { i, f -> if (i == 1) f.copy(words = emptyList()) else f }
        assertNull(RedactionPaintPlan.build(vector.plan, laid, broken, true) { _, _ -> 1.0 })
    }

    // Padding, labels and brackets

    @Test
    fun `padding is 15 percent of the height, at least 2 px, on every side`() {
        val tall = RedactionPaintPlan.padded(quad(10, 30, 0))
        assertEquals(97.0, tall.topLeftX, 1e-9)
        assertEquals(-3.0, tall.topLeftY, 1e-9)
        assertEquals(303.0, tall.topRightX, 1e-9)
        assertEquals(23.0, tall.bottomRightY, 1e-9)
        val small = RedactionPaintPlan.padded(OcrQuad(0.0, 0.0, 10.0, 0.0, 10.0, 8.0, 0.0, 8.0))
        assertEquals(-2.0, small.topLeftX, 1e-9)
        assertEquals(12.0, small.topRightX, 1e-9)
        assertEquals(10.0, small.bottomLeftY, 1e-9)
    }

    @Test
    fun `a label is 0_6 of the padded height, shrunk to fit, and none below 9 px`() {
        val box = RedactionPaintPlan.padded(quad(0, 10, 0)) // 100 x 20 -> 106 x 26 padded
        val size = RedactionPaintPlan.labelFontSize(box.width, box.height) { 6.0 * it / 2 }
        assertEquals(15.6, RedactionPaintPlan.labelFontSize(box.width, box.height) { 1.0 }!!, 1e-9)
        assertNotNull(size)
        // Reduced in half pixels until it fits the width less 4% each side.
        val room = box.width * 0.92
        assertTrue(6.0 * size / 2 <= room)
        assertTrue(size >= 9.0)
        assertNull(RedactionPaintPlan.labelFontSize(box.width, box.height) { 1_000.0 }, "never fits: filled only")
        assertNull(RedactionPaintPlan.labelFontSize(100.0, 14.0) { 1.0 }, "0.6 x 14 is below 9 px")
    }

    @Test
    fun `without the brackets the label is drawn without them, with them it is exact`() {
        assertEquals("⟦REF_1⟧", RedactionPaintPlan.drawnLabel("⟦REF_1⟧", true))
        assertEquals("REF_1", RedactionPaintPlan.drawnLabel("⟦REF_1⟧", false))
        assertEquals("•••• 1111", RedactionPaintPlan.drawnLabel("•••• 1111", false))
        val shape =
            RedactionPaintPlan.shape(
                quad(0, 10, 0),
                "⟦REF_1⟧",
                bracketsAvailable = false,
            ) { text, size -> text.length * size * 0.6 }
        assertEquals("REF_1", shape.label?.text)
        assertEquals(4, shape.polygon.size)
        assertEquals(PaintPoint(50.0, 10.0), shape.label?.centre)
        assertEquals(0.0, shape.label!!.angle, 1e-9)
    }

    // The flow

    private val digest = "0758d3e6bad84d88a95f4c36403d7d44"
    private val oneRun = RedactPlan(1, listOf(RedactSpan(0, 5, 11, "ref", "⟦REF_1⟧", "label")), digest)
    private val lines = listOf("Ref: K8DPQ2", "TOTAL 1.00")

    private class Photo(
        override val lines: List<String>,
        val result: () -> ByteArray?,
    ) : RedactablePhoto {
        var paints = 0

        override suspend fun paint(plan: RedactPlan): ByteArray? {
            paints++
            return result()
        }
    }

    private val jpeg = byteArrayOf(1, 2, 3)

    private fun refusal(block: suspend () -> Unit): PhotoRedactionRefused = assertFailsWith { runBlocking { block() } }

    @Test
    fun `a photo is sent painted, with its OCR text and the plan's digest`() =
        runBlocking<Unit> {
            val photo = Photo(lines) { jpeg }
            var plans = 0
            val sent =
                PhotoRedaction {
                    plans++
                    assertEquals(lines, it)
                    oneRun
                }.scan({ photo }) { it }
            assertEquals(jpeg.toList(), sent.jpeg.toList())
            assertEquals("Ref: K8DPQ2\nTOTAL 1.00", sent.attachment.ocrText)
            assertEquals(digest, sent.attachment.digest)
            assertEquals(1, plans)
        }

    @Test
    fun `a plan with no runs still sends the photo, barcodes painted`() =
        runBlocking<Unit> {
            val sent = PhotoRedaction { RedactPlan(1, emptyList(), digest) }.scan({ Photo(lines) { jpeg } }) { it }
            assertEquals(jpeg.toList(), sent.jpeg.toList())
        }

    @Test
    fun `no text, a failed plan, an unusable plan or a failed paint never reach the send`() {
        var sends = 0
        val send: suspend (RedactedUpload) -> Unit = { sends++ }
        val ok = PhotoRedaction { oneRun }
        assertEquals(PhotoRedactionRefused.Reason.NO_TEXT, refusal { ok.scan({ null }, send) }.reason)
        assertEquals(PhotoRedactionRefused.Reason.NO_TEXT, refusal { ok.scan({ Photo(listOf("", "  ")) { jpeg } }, send) }.reason)
        // Offline, a refusal (401, 413, 422 `Unsupported mode`, 429) or a server error all read as one thing: the plan failed.
        for (error in listOf<Exception>(
            IOException("offline"),
            com.mwbm.clearlist.core.network.SupabaseError
                .Http(422, "Unsupported mode"),
        )) {
            val failing = PhotoRedaction { throw error }
            assertEquals(PhotoRedactionRefused.Reason.PLAN_FAILED, refusal { failing.scan({ Photo(lines) { jpeg } }, send) }.reason)
        }
        assertEquals(
            PhotoRedactionRefused.Reason.PLAN_FAILED,
            refusal { PhotoRedaction { oneRun.copy(version = 2) }.scan({ Photo(lines) { jpeg } }, send) }.reason,
        )
        assertEquals(
            PhotoRedactionRefused.Reason.PLAN_FAILED,
            refusal {
                PhotoRedaction {
                    oneRun.copy(
                        spans = listOf(RedactSpan(5, 0, 1, "ref", "x", "label")),
                    )
                }.scan({ Photo(lines) { jpeg } }, send)
            }.reason,
        )
        assertEquals(PhotoRedactionRefused.Reason.PAINT_FAILED, refusal { ok.scan({ Photo(lines) { null } }, send) }.reason)
        assertEquals(
            PhotoRedactionRefused.Reason.PAINT_FAILED,
            refusal { ok.scan({ Photo(lines) { throw IllegalStateException("oom") } }, send) }.reason,
        )
        assertEquals(0, sends)
    }

    @Test
    fun `more lines or text than the plan call takes is refused before any call`() {
        var plans = 0
        val redaction = PhotoRedaction { plans++.let { oneRun } }
        val many = List(1001) { "line $it" }
        assertEquals(PhotoRedactionRefused.Reason.PLAN_FAILED, refusal { redaction.scan({ Photo(many) { jpeg } }) { } }.reason)
        val long = listOf("x".repeat(20_001))
        assertEquals(PhotoRedactionRefused.Reason.PLAN_FAILED, refusal { redaction.scan({ Photo(long) { jpeg } }) { } }.reason)
        assertEquals(0, plans)
    }

    @Test
    fun `a stale redaction plans again once with the same lines and paints again, and a second is a plan failure`() =
        runBlocking<Unit> {
            val photo = Photo(lines) { jpeg }
            val asked = mutableListOf<List<String>>()
            var sends = 0
            val result =
                PhotoRedaction {
                    asked += it
                    oneRun
                }.scan({ photo }) {
                    if (++sends == 1) throw RedactionStaleError("stale")
                    "read"
                }
            assertEquals("read", result)
            assertEquals(listOf(lines, lines), asked)
            assertEquals(2, photo.paints)

            val twice = Photo(lines) { jpeg }
            var attempts = 0
            val refused =
                refusal {
                    PhotoRedaction { oneRun }.scan({ twice }) {
                        attempts++
                        throw RedactionStaleError("stale")
                    }
                }
            assertEquals(PhotoRedactionRefused.Reason.PLAN_FAILED, refused.reason)
            assertEquals(2, attempts)
            assertEquals(2, twice.paints)
        }

    @Test
    fun `other scan errors pass through and a cancelled scan stays cancelled`() {
        val photo = Photo(lines) { jpeg }
        assertFailsWith<IOException> { runBlocking { PhotoRedaction { oneRun }.scan({ photo }) { throw IOException("offline") } } }
        assertFailsWith<CancellationException> {
            runBlocking { PhotoRedaction { throw CancellationException("gone") }.scan({ photo }) { } }
        }
        assertFailsWith<CancellationException> {
            runBlocking { PhotoRedaction { oneRun }.scan({ Photo(lines) { throw CancellationException("gone") } }) { } }
        }
    }

    @Test
    fun `the refusal reads the same on both platforms`() {
        assertEquals(PhotoRedactionRefused.MESSAGE, PhotoRedactionRefused(PhotoRedactionRefused.Reason.PLAN_FAILED).message)
        assertTrue(IosSources.swift("ServicesPhotoRedactionLogic.swift").contains("\"${PhotoRedactionRefused.MESSAGE}\""))
    }
}

package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.LocalizedError
import com.mwbm.clearlist.core.network.PhotoRedactionWire
import com.mwbm.clearlist.core.network.RedactPlan
import com.mwbm.clearlist.core.network.RedactionAttachment
import com.mwbm.clearlist.core.network.RedactionStaleError
import kotlinx.coroutines.CancellationException
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

// On-device redaction of the photo of a receipt, bill or booking (GDPR sweep DV-02; docs/gdpr/IMAGE_REDACTION.md §3-§5).
// Pure logic only, so the JVM tests run it against supabase/tests/redact-plan-vectors.json: the constants, mapping a plan's
// runs to word boxes, the painting plan (which shapes, which labels), and the fail-closed flow with its one 409 retry.
// The Canvas and ML Kit halves are in :feature:receipts. iOS has the same (ServicesPhotoRedactionLogic.swift).

/** The version 1 drawing rules (`RENDER` in `parse-receipt/redact-plan.ts`, copied into the vectors file). */
public object RedactionRender {
    public const val VERSION: Int = 1
    public const val FILL: Int = 0x000000
    public const val INK: Int = 0xFFFFFF
    public const val PADDING: Double = 0.15
    public const val MIN_PADDING_PX: Double = 2.0
    public const val LABEL_HEIGHT: Double = 0.6
    public const val LABEL_INSET: Double = 0.04
    public const val MIN_LABEL_PX: Double = 9.0
}

/**
 * Whether this build can paint the plan for [lines], the lines it was asked about: version 1, a 32-digit lowercase hex
 * digest, and every run inside its line (UTF-16 units, never empty, never starting or ending in white space).
 */
public fun RedactPlan.isUsable(lines: List<String>): Boolean {
    if (version != RedactionRender.VERSION ||
        digest.length != DIGEST_LENGTH ||
        !digest.all { it in '0'..'9' || it in 'a'..'f' }
    ) {
        return false
    }
    return spans.all { span ->
        val line = lines.getOrNull(span.line) ?: return@all false
        (span.draw == "label" || span.draw == "fill") &&
            span.start >= 0 &&
            span.start < span.end &&
            span.end <= line.length &&
            !line[span.start].isWhitespace() &&
            !line[span.end - 1].isWhitespace()
    }
}

private const val DIGEST_LENGTH = 32

/** A run's part in one fragment: [range] is in the fragment's own (untrimmed) text. */
public data class FragmentSlice(
    val fragment: Int,
    val range: IntRange,
)

/** Where a run is on the photo (section 4.1 mapping, section 4.3 boxes). */
public object RedactionBoxes {
    /**
     * The fragments the run `[start, end)` of [line] touches, each with the run's range in the fragment's own text:
     * `[max(start, offset) − offset + trimmed, min(end, offset + length) − offset + trimmed)`. Empty when none does.
     */
    public fun slices(
        start: Int,
        end: Int,
        line: LaidLine,
    ): List<FragmentSlice> =
        line.parts.mapNotNull { part ->
            val lower = max(start, part.offset)
            val upper = min(end, part.offset + part.length)
            if (lower >= upper) {
                null
            } else {
                FragmentSlice(part.fragment, (lower - part.offset + part.trimmed) until (upper - part.offset + part.trimmed))
            }
        }

    /**
     * One box for each fragment the run touches, in line order; null when any can't be found at word level or finer
     * (so the photo isn't sent). A run touching two fragments gets two boxes, and the gap between is never painted.
     */
    public fun boxes(
        start: Int,
        end: Int,
        line: LaidLine,
        fragments: List<OcrFragment>,
    ): List<OcrQuad>? {
        val slices = slices(start, end, line)
        if (slices.isEmpty()) return null
        return slices.map { slice ->
            val fragment = fragments.getOrNull(slice.fragment) ?: return null
            box(fragment, slice.range.first, slice.range.last + 1) ?: return null
        }
    }

    /**
     * The box of `[from, to)` of [fragment]'s text, found as section 4.3 says: walk the text with a cursor to give each word
     * its range, use the symbols covering the run (a symbol's length is its text's UTF-16 units), or the whole word with
     * no symbols. Null when a word can't be found in the text, a needed box is missing or unusable, or a character of the
     * run is in no word: never the fragment's own box.
     */
    internal fun box(
        fragment: OcrFragment,
        from: Int,
        to: Int,
    ): OcrQuad? {
        val text = OcrLayout.noBreaks(fragment.text)
        if (fragment.words.isEmpty() || from < 0 || to > text.length || from >= to) return null
        val covered = BooleanArray(to - from)
        val pieces = mutableListOf<OcrQuad>()
        var cursor = 0
        for (word in fragment.words) {
            if (word.text.isEmpty()) return null
            val at = text.indexOf(word.text, cursor)
            if (at < 0) return null
            val wordEnd = at + word.text.length
            cursor = wordEnd
            if (at >= to) break
            val lower = max(from, at)
            val upper = min(to, wordEnd)
            if (lower >= upper) continue
            for (position in lower until upper) covered[position - from] = true
            pieces += piece(word, lower - at, upper - at) ?: return null
        }
        for (position in from until to) if (!covered[position - from] && !text[position].isWhitespace()) return null
        return union(pieces)
    }

    /** The box of `[from, to)` of [word]: its symbols' when they are there and add up to the word, else the word's own. */
    private fun piece(
        word: OcrWord,
        from: Int,
        to: Int,
    ): OcrQuad? {
        val symbols = word.symbols
        if (symbols.isNotEmpty() && symbols.sumOf { it.text.length } == word.text.length && symbols.all { usable(it.quad) }) {
            var position = 0
            val chosen = mutableListOf<OcrQuad>()
            for (symbol in symbols) {
                val symbolEnd = position + symbol.text.length
                if (position < to && symbolEnd > from) chosen += symbol.quad!!
                position = symbolEnd
            }
            if (chosen.isNotEmpty()) return union(chosen)
        }
        return word.quad?.takeIf(::usable)
    }

    private fun usable(quad: OcrQuad?): Boolean =
        quad != null &&
            listOf(
                quad.topLeftX,
                quad.topLeftY,
                quad.topRightX,
                quad.topRightY,
                quad.bottomRightX,
                quad.bottomRightY,
                quad.bottomLeftX,
                quad.bottomLeftY,
            ).all { it.isFinite() } &&
            quad.height > 0 &&
            quad.width > 0

    /** One quad along the text, from the first piece's left edge to the last piece's right edge (pieces are in reading order). */
    private fun union(pieces: List<OcrQuad>): OcrQuad? {
        val first = pieces.firstOrNull() ?: return null
        val last = pieces.last()
        return OcrQuad(
            first.topLeftX,
            first.topLeftY,
            last.topRightX,
            last.topRightY,
            last.bottomRightX,
            last.bottomRightY,
            first.bottomLeftX,
            first.bottomLeftY,
        )
    }
}

/** A point on the photo, in pixels from the top left. */
public data class PaintPoint(
    val x: Double,
    val y: Double,
)

/** A label to draw in white, centred on [centre], [angle] radians along the text, at [fontSize] pixels. */
public data class PaintLabel(
    val text: String,
    val fontSize: Double,
    val centre: PaintPoint,
    val angle: Double,
)

/** One filled box: the padded polygon (top left, top right, bottom right, bottom left), and its label when it has one. */
public data class PaintShape(
    val polygon: List<PaintPoint>,
    val label: PaintLabel?,
)

/** The painting plan: which shapes, which labels (section 3). */
public object RedactionPaintPlan {
    /** [quad] grown on every side by 0.15 × its height, at least 2 px, along the text's own axes. The painter clips to the photo. */
    public fun padded(quad: OcrQuad): OcrQuad {
        val pad = max(RedactionRender.PADDING * quad.height, RedactionRender.MIN_PADDING_PX)
        val (alongX, alongY) = unit(quad.topRightX - quad.topLeftX, quad.topRightY - quad.topLeftY, 1.0, 0.0)
        val (downX, downY) = unit(quad.bottomLeftX - quad.topLeftX, quad.bottomLeftY - quad.topLeftY, 0.0, 1.0)

        fun x(
            value: Double,
            sx: Int,
            sy: Int,
        ) = value + sx * pad * alongX + sy * pad * downX

        fun y(
            value: Double,
            sx: Int,
            sy: Int,
        ) = value + sx * pad * alongY + sy * pad * downY
        return OcrQuad(
            x(quad.topLeftX, -1, -1),
            y(quad.topLeftY, -1, -1),
            x(quad.topRightX, 1, -1),
            y(quad.topRightY, 1, -1),
            x(quad.bottomRightX, 1, 1),
            y(quad.bottomRightY, 1, 1),
            x(quad.bottomLeftX, -1, 1),
            y(quad.bottomLeftY, -1, 1),
        )
    }

    private fun unit(
        dx: Double,
        dy: Double,
        fallbackX: Double,
        fallbackY: Double,
    ): Pair<Double, Double> {
        val length = hypot(dx, dy)
        return if (length > 0) dx / length to dy / length else fallbackX to fallbackY
    }

    /**
     * The label's font size: 0.6 × the padded box height, reduced until the label fits the box width less 0.04 of it on each
     * side; null below 9 px (the box is filled only). [width] is the label's width at a size.
     */
    public fun labelFontSize(
        paddedWidth: Double,
        paddedHeight: Double,
        width: (Double) -> Double,
    ): Double? {
        var size = RedactionRender.LABEL_HEIGHT * paddedHeight
        val room = paddedWidth * (1 - 2 * RedactionRender.LABEL_INSET)
        if (!size.isFinite() || room <= 0) return null
        while (size >= RedactionRender.MIN_LABEL_PX) {
            if (width(size) <= room) return size
            size -= 0.5
        }
        return null
    }

    /** The label as drawn: exact when the font can draw the brackets, else without them (`REF_1`). */
    public fun drawnLabel(
        label: String,
        bracketsAvailable: Boolean,
    ): String = if (bracketsAvailable) label else label.replace("⟦", "").replace("⟧", "")

    /** The shape for one box: the padded polygon, and the label when it is wanted and fits. */
    public fun shape(
        quad: OcrQuad,
        label: String?,
        bracketsAvailable: Boolean,
        labelWidth: (String, Double) -> Double,
    ): PaintShape {
        val box = padded(quad)
        var paintLabel: PaintLabel? = null
        if (label != null) {
            val text = drawnLabel(label, bracketsAvailable)
            val size = labelFontSize(box.width, box.height) { labelWidth(text, it) }
            if (size != null) {
                paintLabel = PaintLabel(text, size, PaintPoint(box.centreX, box.centreY), box.angle)
            }
        }
        return PaintShape(
            listOf(
                PaintPoint(box.topLeftX, box.topLeftY),
                PaintPoint(box.topRightX, box.topRightY),
                PaintPoint(box.bottomRightX, box.bottomRightY),
                PaintPoint(box.bottomLeftX, box.bottomLeftY),
            ),
            paintLabel,
        )
    }

    /**
     * Every shape [plan] asks for on [fragments] laid out as [laid] (the lines the plan was made for): one per box of each run,
     * the label on a `label` run's first box. Null when any run's box can't be found, so nothing is painted and the photo isn't sent.
     */
    public fun build(
        plan: RedactPlan,
        laid: List<LaidLine>,
        fragments: List<OcrFragment>,
        bracketsAvailable: Boolean,
        labelWidth: (String, Double) -> Double,
    ): List<PaintShape>? {
        val shapes = mutableListOf<PaintShape>()
        for (span in plan.spans) {
            val line = laid.getOrNull(span.line) ?: return null
            val boxes = RedactionBoxes.boxes(span.start, span.end, line, fragments) ?: return null
            for ((position, box) in boxes.withIndex()) {
                val label = if (position == 0 && span.draw == "label") span.label else null
                shapes += shape(box, label, bracketsAvailable, labelWidth)
            }
        }
        return shapes
    }
}

/** Why a photo was not sent. Every case reads the same to the person: the photo stayed on the phone. */
public class PhotoRedactionRefused(
    public val reason: Reason,
) : Exception(MESSAGE),
    LocalizedError {
    public enum class Reason {
        /** OCR found no text, or only blank lines. */
        NO_TEXT,

        /** The plan call failed, was refused or was unusable; or a second 409. */
        PLAN_FAILED,

        /** A run's box wasn't found at word level, or painting or encoding failed. */
        PAINT_FAILED,
    }

    public companion object {
        // OWNER REVIEW: the line shown after "The AI didn't read this receipt, so your phone did. Check the items." (same words as iOS).
        public const val MESSAGE: String = "Personal details couldn't be hidden on the photo, so it stayed on your phone."
    }
}

/** A photo whose text the device has read, ready to be painted over by a plan. */
public interface RedactablePhoto {
    /** The OCR lines the plan is asked about (no CR or LF, none blank at the ends). */
    public val lines: List<String>

    /**
     * The photo painted by [plan] and encoded without metadata, always from the unpainted bitmap; null when a run's box
     * isn't found or painting or encoding fails.
     */
    public suspend fun paint(plan: RedactPlan): ByteArray?
}

/** What a scan sends: the painted JPEG, and the OCR text and plan digest that go with it (section 2.2). */
public class RedactedUpload(
    public val jpeg: ByteArray,
    public val attachment: RedactionAttachment,
)

/**
 * Plan, paint, send (section 4.1), failing closed (section 5): [send] is reached only with a painted photo. A 409
 * `REDACTION_STALE` from it plans again once with the same lines and paints the unpainted bitmap again; a second one is a
 * plan failure. [plan] is the plan call (`SupabaseRpc.redactPlan`).
 */
public class PhotoRedaction(
    private val plan: suspend (List<String>) -> RedactPlan,
) {
    /**
     * [source] reads the photo's text (null: none found). Throws [PhotoRedactionRefused] when the photo can't be redacted,
     * and whatever [send] throws otherwise.
     */
    public suspend fun <T> scan(
        source: suspend () -> RedactablePhoto?,
        send: suspend (RedactedUpload) -> T,
    ): T {
        val photo = source() ?: throw PhotoRedactionRefused(PhotoRedactionRefused.Reason.NO_TEXT)
        val lines = photo.lines
        if (lines.none { it.isNotBlank() }) throw PhotoRedactionRefused(PhotoRedactionRefused.Reason.NO_TEXT)
        val ocrText = lines.joinToString("\n")
        if (lines.size > PhotoRedactionWire.MAX_LINES || ocrText.length > PhotoRedactionWire.MAX_TEXT_UNITS) {
            throw PhotoRedactionRefused(PhotoRedactionRefused.Reason.PLAN_FAILED)
        }
        var attempt = 0
        while (true) {
            attempt++
            val redactPlan =
                try {
                    plan(lines)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    throw PhotoRedactionRefused(PhotoRedactionRefused.Reason.PLAN_FAILED)
                }
            if (!redactPlan.isUsable(lines)) throw PhotoRedactionRefused(PhotoRedactionRefused.Reason.PLAN_FAILED)
            val jpeg =
                try {
                    photo.paint(redactPlan)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } ?: throw PhotoRedactionRefused(PhotoRedactionRefused.Reason.PAINT_FAILED)
            try {
                return send(RedactedUpload(jpeg, RedactionAttachment(ocrText, redactPlan.digest)))
            } catch (_: RedactionStaleError) {
                if (attempt >= 2) throw PhotoRedactionRefused(PhotoRedactionRefused.Reason.PLAN_FAILED)
            }
        }
    }
}

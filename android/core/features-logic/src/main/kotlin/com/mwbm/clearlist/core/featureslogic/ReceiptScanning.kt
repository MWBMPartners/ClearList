package com.mwbm.clearlist.core.featureslogic

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin

/** Sizing for rendering a PDF receipt's first page to an image (iOS `ReceiptPDF`, ViewsReceiptScannerView.swift:454-492). */
public object ReceiptPdf {
    /** Longest rendered side; a poster-sized page at 2× would need gigabytes of bitmap. */
    public const val MAX_PIXEL_DIMENSION: Double = 4096.0

    /**
     * 2× for OCR accuracy, reduced so the longest side fits [MAX_PIXEL_DIMENSION]; null for an empty or malformed
     * page box ([width] × [height] in points, a PDF page's units).
     */
    public fun renderScale(
        width: Double,
        height: Double,
    ): Double? {
        if (!width.isFinite() || !height.isFinite() || width < 1 || height < 1) return null
        return min(2.0, MAX_PIXEL_DIMENSION / max(width, height))
    }

    /** The bitmap a [width] × [height] page renders to (iOS rounds each side of `size × scale`); null as [renderScale]. */
    public fun renderSize(
        width: Double,
        height: Double,
    ): Pair<Int, Int>? {
        val scale = renderScale(width, height) ?: return null
        // Swift's `rounded()` rounds half away from zero; the sides are positive, so half up.
        return (width * scale).roundToLong().toInt() to (height * scale).roundToLong().toInt()
    }
}

/**
 * The JPEG a receipt photo is sent as (iOS `receiptUploadJPEG()`, UtilitiesExtensions.swift:152-172): the longest side
 * at most [MAX_DIMENSION] (Claude downsamples anything past ~1600 px, so a full camera photo only costs upload time),
 * then 85% quality and lower until it fits in [MAX_BYTES] ([ItemPhoto.qualities]).
 */
public object ReceiptUpload {
    public const val MAX_DIMENSION: Int = 2000
    public const val MAX_BYTES: Int = 4_194_304

    /** The size to draw a [width] × [height] photo at for upload: at most [maxDimension] on its longest side, at least 1 × 1. */
    public fun targetSize(
        width: Int,
        height: Int,
        maxDimension: Int = MAX_DIMENSION,
    ): Pair<Int, Int> = ItemPhoto.targetSize(width, height, maxDimension)

    /** The JPEG qualities to try in order (iOS `compressedJPEG(maxBytes:initialQuality: 0.85)`). */
    public val qualities: List<Int> get() = ItemPhoto.qualities
}

/** A recognised text's four corners in the image's pixels (top-left origin): top left, top right, bottom right, bottom left. */
public data class OcrQuad(
    val topLeftX: Double,
    val topLeftY: Double,
    val topRightX: Double,
    val topRightY: Double,
    val bottomRightX: Double,
    val bottomRightY: Double,
    val bottomLeftX: Double,
    val bottomLeftY: Double,
) {
    internal val centreX: Double get() = (topLeftX + topRightX + bottomRightX + bottomLeftX) / 4
    internal val centreY: Double get() = (topLeftY + topRightY + bottomRightY + bottomLeftY) / 4

    internal val width: Double
        get() = (hypot(topRightX - topLeftX, topRightY - topLeftY) + hypot(bottomRightX - bottomLeftX, bottomRightY - bottomLeftY)) / 2

    internal val height: Double
        get() = (hypot(bottomLeftX - topLeftX, bottomLeftY - topLeftY) + hypot(bottomRightX - topRightX, bottomRightY - topRightY)) / 2

    /** The slope of the text's top edge, in radians (positive when it runs down to the right). */
    internal val angle: Double get() = atan2(topRightY - topLeftY, topRightX - topLeftX)
}

/** One run of text a recogniser found, with its confidence (0–1) and, when known, where it is. */
public data class OcrFragment(
    val text: String,
    val confidence: Float,
    val quad: OcrQuad?,
)

/**
 * Puts a recogniser's fragments back into the receipt's printed lines, top to bottom. Till receipts print the price
 * in a right-hand column, and both Vision and ML Kit report the two columns as separate runs, the names first (see
 * RecordedReceiptOcr): the parser needs "MILK 1.45" on one line. Fragments whose centres sit on one line, once the
 * photo's tilt is taken out, are joined left to right with a space, with the lowest confidence among them; fragments
 * with no position keep their own lines, after the rest.
 */
public object OcrLayout {
    /** Fragments at least this many times wider than tall show the tilt reliably; short ones (prices) don't. */
    private const val LONG_RUN = 3.0

    /** Two fragments share a line when their centres are closer than this share of the shorter one's height. */
    private const val SAME_LINE = 0.5

    private class Run(
        val fragment: OcrFragment,
        val x: Double,
        val y: Double,
        val height: Double,
    )

    public fun lines(fragments: List<OcrFragment>): List<OcrLine> {
        val placed = fragments.filter { it.text.isNotBlank() }.mapNotNull { fragment -> fragment.quad?.let { fragment to it } }
        val skew = skew(placed.map { it.second })
        val cos = cos(-skew)
        val sin = sin(-skew)
        val runs =
            placed
                .map { (fragment, quad) ->
                    Run(fragment, quad.centreX * cos - quad.centreY * sin, quad.centreX * sin + quad.centreY * cos, quad.height)
                }.sortedBy { it.y }
        val rows = mutableListOf<MutableList<Run>>()
        for (run in runs) {
            val row = rows.lastOrNull()
            val anchor = row?.first()
            if (row != null && anchor != null && abs(run.y - anchor.y) <= SAME_LINE * min(run.height, anchor.height)) {
                row.add(run)
            } else {
                rows.add(mutableListOf(run))
            }
        }
        val joined =
            rows.map { row ->
                val ordered = row.sortedBy { it.x }
                OcrLine(ordered.joinToString(" ") { it.fragment.text.trim() }, ordered.minOf { it.fragment.confidence })
            }
        val unplaced = fragments.filter { it.quad == null && it.text.isNotBlank() }.map { OcrLine(it.text.trim(), it.confidence) }
        return joined + unplaced
    }

    /** The photo's tilt: the median slope of the long runs, or none when there are none. */
    private fun skew(quads: List<OcrQuad>): Double {
        val angles = quads.filter { it.height > 0 && it.width >= LONG_RUN * it.height }.map { it.angle }.sorted()
        if (angles.isEmpty()) return 0.0
        val middle = angles.size / 2
        return if (angles.size % 2 == 1) angles[middle] else (angles[middle - 1] + angles[middle]) / 2
    }
}

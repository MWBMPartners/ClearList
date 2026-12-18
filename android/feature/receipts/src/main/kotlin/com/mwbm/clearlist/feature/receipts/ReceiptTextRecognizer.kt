package com.mwbm.clearlist.feature.receipts

import android.graphics.Bitmap
import android.graphics.Point
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.mwbm.clearlist.core.featureslogic.OcrFragment
import com.mwbm.clearlist.core.featureslogic.OcrQuad
import com.mwbm.clearlist.core.featureslogic.OcrSymbol
import com.mwbm.clearlist.core.featureslogic.OcrWord
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.inject.Inject
import kotlin.coroutines.resume

/**
 * Reads the text in a photo on the device (iOS `ReceiptScannerService.recogniseText`, Vision's accurate recogniser):
 * each line the recogniser found, with its confidence and corners; [com.mwbm.clearlist.core.featureslogic.OcrLayout]
 * puts them back into the receipt's printed lines. Nothing found, or a failure, is no text, as iOS's `try?` gives.
 */
public fun interface ReceiptTextRecognizer {
    public suspend fun recognise(bitmap: Bitmap): List<OcrFragment>
}

/**
 * [ReceiptTextRecognizer] with ML Kit Text Recognition v2 and its bundled Latin model (PLAN §2.2), on the device and
 * offline, as Vision is. The recogniser is made at the first read, so nothing loads until a receipt is scanned.
 */
public class MlKitReceiptTextRecognizer
    @Inject
    constructor() : ReceiptTextRecognizer {
        private val client: TextRecognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

        override suspend fun recognise(bitmap: Bitmap): List<OcrFragment> =
            suspendCancellableCoroutine { continuation ->
                client
                    .process(InputImage.fromBitmap(bitmap, 0))
                    .addOnSuccessListener { text -> continuation.resume(fragments(text)) }
                    .addOnFailureListener { continuation.resume(emptyList()) }
            }

        internal companion object {
            /** Every line of every block, in ML Kit's order; the layout sorts them. */
            fun fragments(text: Text): List<OcrFragment> =
                text.textBlocks.flatMap { block ->
                    block.lines.map { line ->
                        OcrFragment(line.text, line.confidence, quad(line.cornerPoints, line.boundingBox), words(line))
                    }
                }

            /** A line's words (ML Kit elements) and their characters (symbols), for painting over part of it (IMAGE_REDACTION §4.3). */
            fun words(line: Text.Line): List<OcrWord> =
                line.elements.map { element ->
                    OcrWord(
                        element.text,
                        quad(element.cornerPoints, element.boundingBox),
                        element.symbols.map { symbol -> OcrSymbol(symbol.text, quad(symbol.cornerPoints, symbol.boundingBox)) },
                    )
                }

            /** ML Kit's corners run clockwise from the top left, as [OcrQuad]'s do; else the line's box. */
            fun quad(
                corners: Array<Point>?,
                box: Rect?,
            ): OcrQuad? {
                if (corners != null && corners.size == 4) {
                    val (topLeft, topRight, bottomRight, bottomLeft) = corners
                    return OcrQuad(
                        topLeft.x.toDouble(),
                        topLeft.y.toDouble(),
                        topRight.x.toDouble(),
                        topRight.y.toDouble(),
                        bottomRight.x.toDouble(),
                        bottomRight.y.toDouble(),
                        bottomLeft.x.toDouble(),
                        bottomLeft.y.toDouble(),
                    )
                }
                box ?: return null
                val left = box.left.toDouble()
                val top = box.top.toDouble()
                val right = box.right.toDouble()
                val bottom = box.bottom.toDouble()
                return OcrQuad(left, top, right, top, right, bottom, left, bottom)
            }
        }
    }

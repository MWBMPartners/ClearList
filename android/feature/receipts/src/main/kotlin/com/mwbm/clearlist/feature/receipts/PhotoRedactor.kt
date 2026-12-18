package com.mwbm.clearlist.feature.receipts

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import androidx.core.graphics.scale
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.mwbm.clearlist.core.featureslogic.LaidLine
import com.mwbm.clearlist.core.featureslogic.OcrFragment
import com.mwbm.clearlist.core.featureslogic.OcrLayout
import com.mwbm.clearlist.core.featureslogic.OcrQuad
import com.mwbm.clearlist.core.featureslogic.PaintShape
import com.mwbm.clearlist.core.featureslogic.ReceiptUpload
import com.mwbm.clearlist.core.featureslogic.RedactablePhoto
import com.mwbm.clearlist.core.featureslogic.RedactionPaintPlan
import com.mwbm.clearlist.core.featureslogic.RedactionRender
import com.mwbm.clearlist.core.network.RedactPlan
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.coroutines.resume

// On-device redaction of a photo before an AI scan (GDPR sweep DV-02; docs/gdpr/IMAGE_REDACTION.md §3-§4.3): ML Kit's text
// and barcodes on the upload bitmap, then Canvas painting by the version 1 rules. What decides what to paint is pure and
// in :core:features-logic (PhotoRedaction.kt); this is the Android half that reads and draws.

/** Every barcode and 2D code on a photo, as quads in its pixels (a boarding pass's code holds the name and the booking reference); null when the reader fails. */
public fun interface BarcodeFinder {
    public suspend fun find(bitmap: Bitmap): List<OcrQuad>?
}

/** [BarcodeFinder] with ML Kit's bundled barcode model, every format, as iOS reads every symbology Vision finds. */
public class MlKitBarcodeFinder
    @Inject
    constructor() : BarcodeFinder {
        private val client by lazy {
            BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS).build())
        }

        override suspend fun find(bitmap: Bitmap): List<OcrQuad>? =
            suspendCancellableCoroutine { continuation ->
                client
                    .process(InputImage.fromBitmap(bitmap, 0))
                    .addOnSuccessListener { codes ->
                        val quads = codes.map { MlKitReceiptTextRecognizer.quad(it.cornerPoints, it.boundingBox) }
                        // A code with no corners and no box can't be painted: the photo isn't sent.
                        continuation.resume(if (quads.any { it == null }) null else quads.filterNotNull())
                    }.addOnFailureListener { continuation.resume(null) }
            }
    }

@Module
@InstallIn(SingletonComponent::class)
public interface PhotoRedactionModule {
    @Binds
    public fun barcodeFinder(finder: MlKitBarcodeFinder): BarcodeFinder
}

/**
 * Reads a photo's text for redaction: the bitmap at upload size (at most 2000 px), OCR on that same bitmap, and a
 * [RedactablePhoto] whose [RedactablePhoto.paint] fills the plan's runs and every barcode, then encodes without metadata
 * ([ReceiptJpeg], which writes no EXIF or GPS). The unpainted bitmap is never encoded.
 */
public class PhotoRedactor
    @Inject
    constructor(
        private val recognizer: ReceiptTextRecognizer,
        private val barcodes: BarcodeFinder,
    ) {
        /** [bitmap] (upright) as a [RedactablePhoto], or null when the device's OCR finds no text. */
        public suspend fun redactable(bitmap: Bitmap): RedactablePhoto? {
            val upload = atUploadSize(bitmap)
            val fragments = recognizer.recognise(upload)
            val laid = OcrLayout.layout(fragments)
            if (laid.none { it.text.isNotBlank() }) return null
            return Prepared(upload, fragments, laid, barcodes)
        }

        private fun atUploadSize(bitmap: Bitmap): Bitmap {
            val (width, height) = ReceiptUpload.targetSize(bitmap.width, bitmap.height)
            return if (width == bitmap.width && height == bitmap.height) bitmap else bitmap.scale(width, height)
        }

        private class Prepared(
            private val bitmap: Bitmap,
            private val fragments: List<OcrFragment>,
            private val laid: List<LaidLine>,
            private val barcodes: BarcodeFinder,
        ) : RedactablePhoto {
            override val lines: List<String> = laid.map { it.text }

            override suspend fun paint(plan: RedactPlan): ByteArray? {
                val codes = barcodes.find(bitmap) ?: return null
                return withContext(Dispatchers.Default) {
                    val font = BitmapRedactor.font()
                    val shapes =
                        RedactionPaintPlan.build(
                            plan,
                            laid,
                            fragments,
                            BitmapRedactor.bracketsAvailable(font),
                            BitmapRedactor.labelWidth(font),
                        )
                            ?: return@withContext null
                    val filled = codes.map { RedactionPaintPlan.shape(it, null, true) { _, _ -> 0.0 } }
                    val painted = BitmapRedactor.paint(bitmap, shapes + filled, font) ?: return@withContext null
                    try {
                        ReceiptJpeg.encode(painted)
                    } finally {
                        painted.recycle()
                    }
                }
            }
        }
    }

/** The Canvas half of painting (section 3): black fills, then white monospaced labels, on a copy of the bitmap. */
internal object BitmapRedactor {
    /** `Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)` in white, as the rules say. */
    fun font(): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            color = RedactionRender.INK or OPAQUE
        }

    /** Whether the font chain can draw the label's brackets (`Paint.hasGlyph`). */
    fun bracketsAvailable(font: Paint): Boolean = font.hasGlyph("⟦") && font.hasGlyph("⟧")

    /** The width of a label at a font size. */
    fun labelWidth(font: Paint): (String, Double) -> Double =
        { text, size ->
            font.textSize = size.toFloat()
            font.measureText(text).toDouble()
        }

    /**
     * A copy of [base] with every shape filled `#000000`, opaque, without antialiasing, clipped to the photo, and each
     * label drawn on top, centred and rotated to the text's angle. Null when no copy can be made.
     */
    fun paint(
        base: Bitmap,
        shapes: List<PaintShape>,
        font: Paint,
    ): Bitmap? {
        val copy =
            try {
                base.copy(Bitmap.Config.ARGB_8888, true)
            } catch (_: OutOfMemoryError) {
                null
            } ?: return null
        val canvas = Canvas(copy)
        val fill =
            Paint().apply {
                isAntiAlias = false
                style = Paint.Style.FILL
                color = RedactionRender.FILL or OPAQUE
            }
        for (shape in shapes) {
            val first = shape.polygon.firstOrNull() ?: continue
            val path = Path()
            path.moveTo(first.x.toFloat(), first.y.toFloat())
            shape.polygon.drop(1).forEach { path.lineTo(it.x.toFloat(), it.y.toFloat()) }
            path.close()
            canvas.drawPath(path, fill)
        }
        for (shape in shapes) {
            val label = shape.label ?: continue
            font.textSize = label.fontSize.toFloat()
            val metrics = font.fontMetrics
            canvas.save()
            canvas.translate(label.centre.x.toFloat(), label.centre.y.toFloat())
            canvas.rotate(Math.toDegrees(label.angle).toFloat())
            canvas.drawText(label.text, -font.measureText(label.text) / 2, -(metrics.ascent + metrics.descent) / 2, font)
            canvas.restore()
        }
        return copy
    }

    private const val OPAQUE = 0xFF000000.toInt()
}

package com.mwbm.clearlist.feature.receipts

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import com.mwbm.clearlist.core.data.ReceiptPhoto
import com.mwbm.clearlist.core.featureslogic.OcrLayout
import com.mwbm.clearlist.core.featureslogic.OcrLine
import com.mwbm.clearlist.core.featureslogic.ReceiptPdf
import com.mwbm.clearlist.core.featureslogic.ReceiptUpload
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import javax.inject.Inject

/**
 * The scanner's photos: one picked from the library or Files, turned upright (a PDF's first page rendered, iOS
 * `ReceiptDocumentPicker`), and for each photo the JPEG an AI read sends and the text read on the device. Photos stay
 * in memory only: a receipt keeps what was read from it, never the picture (as on iOS since its photo clean-up).
 */
public interface ReceiptImages {
    /** The image at [uri] upright, or a PDF's first page; null when it can't be read. Runs off the main thread. */
    public suspend fun load(uri: Uri): Bitmap?

    /** [bitmap] as the scanner reads it. */
    public fun photo(bitmap: Bitmap): ReceiptPhoto
}

/** [ReceiptImages] with the platform's decoders, PdfRenderer and [recognizer]. */
public class AndroidReceiptImages
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val recognizer: ReceiptTextRecognizer,
    ) : ReceiptImages {
        override suspend fun load(uri: Uri): Bitmap? =
            withContext(Dispatchers.IO) {
                val resolver = context.contentResolver
                try {
                    if (isPdf(resolver, uri)) ReceiptPdfPages.firstPage(resolver, uri) else ReceiptBitmaps.decode(resolver, uri)
                } catch (_: IOException) {
                    null
                } catch (_: SecurityException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                } catch (_: OutOfMemoryError) {
                    null
                }
            }

        override fun photo(bitmap: Bitmap): ReceiptPhoto =
            object : ReceiptPhoto {
                override suspend fun uploadJpeg(): ByteArray? = withContext(Dispatchers.Default) { ReceiptJpeg.encode(bitmap) }

                override suspend fun recognisedLines(): List<OcrLine> = OcrLayout.lines(recognizer.recognise(bitmap))
            }

        /** iOS tells a PDF by its extension; a picked document says its type (and may have no name). */
        private fun isPdf(
            resolver: ContentResolver,
            uri: Uri,
        ): Boolean = resolver.getType(uri) == "application/pdf" || uri.lastPathSegment?.endsWith(".pdf", ignoreCase = true) == true
    }

/** A picked image decoded upright (its EXIF orientation, as `UIImage` draws it), at most [MAX_SIDE] on its longest side. */
internal object ReceiptBitmaps {
    /** Plenty for text recognition (the bound iOS puts on a rendered PDF page), and a decode that fits in memory. */
    const val MAX_SIDE = 4096

    fun decode(
        resolver: ContentResolver,
        uri: Uri,
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        (resolver.openInputStream(uri) ?: return null).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2
        val decoded =
            resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return null
        val orientation =
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        return upright(decoded, orientation)
    }

    /**
     * A picked image decoded upright, sampled down only while its longest side stays at least [side] (the detector
     * then fits it into [side] × [side], as iOS asks Photos for its 1200-point image); null when it can't be read.
     */
    fun decodeAtLeast(
        resolver: ContentResolver,
        uri: Uri,
        side: Int,
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        (resolver.openInputStream(uri) ?: return null).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= side) sample *= 2
        val decoded =
            resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return null
        val orientation =
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        return upright(decoded, orientation)
    }

    /** [bitmap] turned as its EXIF [orientation] says. */
    fun upright(
        bitmap: Bitmap,
        orientation: Int,
    ): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also { if (it !== bitmap) bitmap.recycle() }
    }

    /** A camera frame turned upright by the degrees the camera reports. */
    fun rotated(
        bitmap: Bitmap,
        degrees: Int,
    ): Bitmap {
        if (degrees % 360 == 0) return bitmap
        val matrix = Matrix().apply { setRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also { if (it !== bitmap) bitmap.recycle() }
    }
}

/** A PDF receipt's first page as an image (iOS `renderPDFFirstPage`): on white, at [ReceiptPdf.renderScale]. */
internal object ReceiptPdfPages {
    fun firstPage(
        resolver: ContentResolver,
        uri: Uri,
    ): Bitmap? = resolver.openFileDescriptor(uri, "r")?.use(::firstPage)

    fun firstPage(descriptor: ParcelFileDescriptor): Bitmap? =
        PdfRenderer(descriptor).use { renderer ->
            if (renderer.pageCount < 1) return null
            renderer.openPage(0).use { page ->
                render(page.width, page.height) { bitmap, transform ->
                    page.render(bitmap, null, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
        }

    /**
     * A page [width] × [height] points in size, drawn by [draw] (given the bitmap and the points-to-pixels transform)
     * over white at twice its size, or less so its longest side fits 4096 px; null for an empty or malformed page.
     */
    fun render(
        width: Int,
        height: Int,
        draw: (Bitmap, Matrix) -> Unit,
    ): Bitmap? {
        val scale = ReceiptPdf.renderScale(width.toDouble(), height.toDouble()) ?: return null
        val (pixelsWide, pixelsHigh) = ReceiptPdf.renderSize(width.toDouble(), height.toDouble()) ?: return null
        val bitmap = createBitmap(pixelsWide, pixelsHigh)
        bitmap.eraseColor(Color.WHITE)
        draw(bitmap, Matrix().apply { setScale(scale.toFloat(), scale.toFloat()) })
        return bitmap
    }
}

/** The JPEG an AI read sends (iOS `receiptUploadJPEG()`): at most 2000 px, 85% and lower until it fits 4 MiB. */
internal object ReceiptJpeg {
    fun encode(
        bitmap: Bitmap,
        maxDimension: Int = ReceiptUpload.MAX_DIMENSION,
        maxBytes: Int = ReceiptUpload.MAX_BYTES,
    ): ByteArray? {
        val (width, height) = ReceiptUpload.targetSize(bitmap.width, bitmap.height, maxDimension)
        val scaled = if (width == bitmap.width && height == bitmap.height) bitmap else bitmap.scale(width, height)
        try {
            var data: ByteArray? = null
            for (quality in ReceiptUpload.qualities) {
                val out = ByteArrayOutputStream()
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)) continue
                data = out.toByteArray()
                if (data.size <= maxBytes) return data
            }
            return data
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }
}

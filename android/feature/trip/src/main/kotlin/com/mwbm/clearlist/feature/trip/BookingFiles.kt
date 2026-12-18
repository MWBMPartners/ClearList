package com.mwbm.clearlist.feature.trip

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.core.graphics.scale
import com.mwbm.clearlist.core.data.inbox.InboxSidecarReader
import com.mwbm.clearlist.core.data.inbox.InboxTextSidecar
import com.mwbm.clearlist.core.featureslogic.RedactablePhoto
import com.mwbm.clearlist.feature.receipts.PhotoRedactor
import com.mwbm.clearlist.feature.receipts.ReceiptImages
import com.mwbm.clearlist.feature.receipts.ReceiptJpeg
import com.mwbm.clearlist.feature.receipts.ReceiptPdfPages
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject

/** A photo the person chose or took, ready to send: its JPEG and a small picture of it for the screen's row. */
public class BookingPhoto(
    public val jpeg: ByteArray,
    public val thumbnail: ByteArray?,
)

/**
 * What the Import screen reads from the device (M9b design §1.3, §1.11; the work behind iOS's `BookingImportView.use(_:)` and
 * `usePDF(at:)`): the bytes of a `content://` PDF, a PDF's page count and its first page rendered as a JPEG, and a chosen
 * photo as the JPEG a read sends. Nothing is kept: PDFs are read through a cache file that is deleted at once. Locked or
 * damaged PDFs (`PdfRenderer` throwing `SecurityException` or `IOException`) answer null, so they never reach the server.
 */
public class BookingFiles
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val images: ReceiptImages,
        private val redactor: PhotoRedactor,
        private val sidecarReader: InboxSidecarReader,
    ) {
        /** The PDF's bytes, or null when it can't be read or is over [MAX_PDF_READ] (iOS: "That PDF is too large to read."). */
        public suspend fun pdfBytes(uri: Uri): ByteArray? =
            withContext(Dispatchers.IO) {
                try {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val out = ByteArrayOutputStream()
                        val buffer = ByteArray(BUFFER)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > MAX_PDF_READ) return@use null
                            out.write(buffer, 0, count)
                        }
                        out.toByteArray()
                    }
                } catch (_: IOException) {
                    null
                } catch (_: SecurityException) {
                    null
                }
            }

        /** The file's display name, else "Booking.pdf" (iOS's default for a shared file). */
        public suspend fun displayName(uri: Uri): String =
            withContext(Dispatchers.IO) {
                try {
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0) else null
                    }
                } catch (_: RuntimeException) {
                    null
                } ?: DEFAULT_PDF_NAME
            }

        /** A PDF's page count, or null when it can't be opened or is locked (`PdfRenderer` refuses it). */
        public suspend fun pdfPages(bytes: ByteArray): Int? = withPdf(bytes) { descriptor -> PdfRenderer(descriptor).use { it.pageCount } }

        /** A PDF's first page as the JPEG a read sends, or null when it can't be rendered. */
        public suspend fun firstPageJpeg(bytes: ByteArray): ByteArray? =
            withPdf(bytes) { descriptor -> ReceiptPdfPages.firstPage(descriptor)?.let { ReceiptJpeg.encode(it) } }

        /**
         * The text the device reads from a PDF (GDPR sweep DV-03): ML Kit over its first pages, rendered one at a time, the same
         * reader the Smart Inbox sidecar uses (`PdfRenderer` has no text layer). Null when nothing was read. The bytes are sent
         * nowhere: only this text, which the server turns into placeholders, or (when none is usable) a painted page 1.
         */
        public suspend fun pdfText(bytes: ByteArray): String? =
            withPdfFile(bytes) { file -> sidecarReader.read(file, "application/pdf", InboxTextSidecar.TIMEOUT_MILLIS).text }

        /**
         * A photo's JPEG (the one a read would send, at most 2000 px) read for painting over (GDPR sweep DV-02): its text on the
         * device, and a painter for what the plan finds. Null when it can't be decoded or no text is found.
         */
        public suspend fun redactable(jpeg: ByteArray): RedactablePhoto? {
            val bitmap = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) } ?: return null
            return redactor.redactable(bitmap)
        }

        /** The photo at [uri] (the system picker's) as a JPEG, or null when it can't be read. */
        public suspend fun photo(uri: Uri): BookingPhoto? = images.load(uri)?.let { photo(it) }

        /** [bitmap] (the camera's, or a loaded photo) as a JPEG and a thumbnail; null when it can't be encoded. */
        public suspend fun photo(bitmap: Bitmap): BookingPhoto? =
            withContext(Dispatchers.Default) {
                val jpeg = ReceiptJpeg.encode(bitmap) ?: return@withContext null
                BookingPhoto(jpeg, thumbnail(bitmap))
            }

        private fun thumbnail(bitmap: Bitmap): ByteArray? {
            val side = THUMBNAIL_PIXELS
            val longest = maxOf(bitmap.width, bitmap.height).coerceAtLeast(1)
            val small = bitmap.scale((bitmap.width * side / longest).coerceAtLeast(1), (bitmap.height * side / longest).coerceAtLeast(1))
            return try {
                ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, THUMBNAIL_QUALITY, it) }.toByteArray()
            } finally {
                if (small !== bitmap) small.recycle()
            }
        }

        private suspend fun <T : Any> withPdfFile(
            bytes: ByteArray,
            read: (File) -> T?,
        ): T? =
            withContext(Dispatchers.IO) {
                val file = File(context.cacheDir, "booking-${UUID.randomUUID()}.pdf")
                try {
                    file.writeBytes(bytes)
                    read(file)
                } catch (_: IOException) {
                    null
                } finally {
                    file.delete()
                }
            }

        /** Runs [read] on a cache copy of [bytes], null for a PDF `PdfRenderer` refuses. The copy is deleted either way. */
        private suspend fun <T : Any> withPdf(
            bytes: ByteArray,
            read: (ParcelFileDescriptor) -> T?,
        ): T? =
            withContext(Dispatchers.IO) {
                val file = File(context.cacheDir, "booking-${UUID.randomUUID()}.pdf")
                try {
                    file.writeBytes(bytes)
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use(read)
                } catch (_: IOException) {
                    null
                } catch (_: SecurityException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                } catch (_: OutOfMemoryError) {
                    null
                } finally {
                    file.delete()
                }
            }

        public companion object {
            /** iOS reads a PDF of at most 100 MB (`size <= 100_000_000`). */
            public const val MAX_PDF_READ: Long = 100_000_000L
            public const val DEFAULT_PDF_NAME: String = "Booking.pdf"
            private const val BUFFER = 64 * 1024
            private const val THUMBNAIL_PIXELS = 96
            private const val THUMBNAIL_QUALITY = 70
        }
    }

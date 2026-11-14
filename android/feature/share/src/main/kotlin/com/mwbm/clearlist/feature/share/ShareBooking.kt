package com.mwbm.clearlist.feature.share

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import com.mwbm.clearlist.core.featureslogic.BookingInbox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * A PDF a share carries (iOS `SharedContent.pdfFile` and `pdfName`, ShareViewController.swift): its display name, its size when
 * the sender says, and [read], which gives its bytes, or null when it can't be read or is over [BookingInbox.MAX_PDF_BYTES].
 * Nothing is read until "Import into a Trip" asks.
 */
internal class SharedPdf(
    val name: String,
    val size: Long?,
    val read: suspend () -> ByteArray?,
) {
    /** iOS: a file over 10,000,000 bytes isn't copied, and the view says so. */
    val isTooLarge: Boolean get() = size != null && size > BookingInbox.MAX_PDF_BYTES

    companion object {
        fun of(
            uri: Uri,
            resolver: ContentResolver,
        ): SharedPdf {
            var name: String? = null
            var size: Long? = null
            try {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        name = cursor.getString(0)
                        if (!cursor.isNull(1)) size = cursor.getLong(1)
                    }
                }
            } catch (_: RuntimeException) {
                // A sender with no columns still shares a file: it has no name here.
            }
            return SharedPdf(name?.takeIf { it.isNotBlank() } ?: DEFAULT_NAME, size) {
                withContext(Dispatchers.IO) {
                    try {
                        resolver.openInputStream(uri)?.use { input ->
                            val out = ByteArrayOutputStream()
                            val buffer = ByteArray(BUFFER)
                            var total = 0L
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                if (total > BookingInbox.MAX_PDF_BYTES) return@use null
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
            }
        }

        const val DEFAULT_NAME: String = "Booking.pdf"
        private const val BUFFER = 64 * 1024
    }
}

/** What a share could import as a booking: its text (a PDF share has none), or the PDF. */
internal class ShareBooking(
    val text: String?,
    val pdf: SharedPdf?,
)

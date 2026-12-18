package com.mwbm.clearlist.feature.inbox

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.mwbm.clearlist.core.data.inbox.InboxAppFile
import com.mwbm.clearlist.core.data.inbox.InboxCaptureTemp
import com.mwbm.clearlist.core.data.inbox.InboxOutbox
import com.mwbm.clearlist.core.data.inbox.InboxShareCapture
import java.io.File
import java.io.IOException

/**
 * Copies what the system's pickers lend into the app's cache, under [InboxCaptureTemp]'s prefixes, so the capture reads files the
 * launch sweep can find (iOS `InboxPickedPhoto` and `saveScan`, ViewsInboxCapture.swift). A choice over the outbox's 10 MB is
 * refused before it is copied; a file is never held whole in memory.
 */
internal object InboxPickedFiles {
    /** The first [InboxShareCapture.MAX_ITEMS] of [uris], each copied to [directory] under [prefix]. */
    fun copy(
        context: Context,
        uris: List<Uri>,
        prefix: String,
        directory: File = context.cacheDir,
    ): InboxPickedCopy {
        val resolver = context.contentResolver
        val items = ArrayList<InboxAppFile>()
        val temporaries = ArrayList<File>()
        var tooLarge = 0
        var failed = 0
        for (uri in uris.take(InboxShareCapture.MAX_ITEMS)) {
            try {
                val (name, size) = describe(resolver, uri)
                // Too large to save: refused before it is copied (iOS S2-22, P1-L6).
                if (size != null && size > InboxOutbox.MAX_FILE_BYTES) {
                    tooLarge += 1
                    continue
                }
                val mime = resolver.getType(uri)
                val file = InboxCaptureTemp.newFile(directory, prefix, extension(name, mime))
                temporaries += file
                if (!stream(resolver, uri, file)) {
                    tooLarge += 1
                    file.delete()
                    temporaries.remove(file)
                    continue
                }
                items += InboxAppFile(file, name, mime)
            } catch (_: IOException) {
                failed += 1
            } catch (_: SecurityException) {
                failed += 1
            }
        }
        return InboxPickedCopy(items, temporaries, tooLarge, failed)
    }

    /** A camera page as a JPEG (the longest side at most [LONGEST_SIDE], quality 70), the name "Scan [number].jpg". */
    fun page(
        bitmap: Bitmap,
        number: Int,
        directory: File,
    ): InboxPickedCopy {
        val file = InboxCaptureTemp.newFile(directory, InboxCaptureTemp.SCAN, "jpg")
        val longest = maxOf(bitmap.width, bitmap.height)
        val scaled =
            if (longest > LONGEST_SIDE) {
                Bitmap.createScaledBitmap(bitmap, bitmap.width * LONGEST_SIDE / longest, bitmap.height * LONGEST_SIDE / longest, true)
            } else {
                bitmap
            }
        val written =
            try {
                file.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 70, it) }
            } catch (_: IOException) {
                false
            }
        if (scaled !== bitmap) scaled.recycle()
        if (!written) {
            file.delete()
            return InboxPickedCopy(failed = 1)
        }
        return InboxPickedCopy(listOf(InboxAppFile(file, "Scan $number.jpg", "image/jpeg")), listOf(file))
    }

    const val LONGEST_SIDE: Int = 2_600

    private fun describe(
        resolver: ContentResolver,
        uri: Uri,
    ): Pair<String?, Long?> {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val name = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let(cursor::getString)
                val size = cursor.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !cursor.isNull(it) }?.let(cursor::getLong)
                return name to size
            }
        }
        return null to null
    }

    private fun extension(
        name: String?,
        mime: String?,
    ): String {
        val fromName = name?.substringAfterLast('.', "")?.takeIf { it.isNotEmpty() && it.length <= 5 && it.all(Char::isLetterOrDigit) }
        return fromName ?: mime?.let(MimeTypeMap.getSingleton()::getExtensionFromMimeType) ?: "bin"
    }

    /** Copies [uri] to [file], 64 KiB at a time; false (and no promise about [file]) once it passes the outbox's limit. */
    private fun stream(
        resolver: ContentResolver,
        uri: Uri,
        file: File,
    ): Boolean {
        val input = resolver.openInputStream(uri) ?: throw IOException("no stream")
        input.use { source ->
            file.outputStream().use { sink ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = source.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > InboxOutbox.MAX_FILE_BYTES) return false
                    sink.write(buffer, 0, read)
                }
            }
        }
        return true
    }
}

package com.mwbm.clearlist.core.network.inbox

import java.io.File
import java.io.IOException
import java.util.UUID

/** Why the outbox or the request writer refused something (iOS `InboxOutboxError`). */
public enum class InboxOutboxError(
    public val message: String,
) {
    UNAVAILABLE("ClearList couldn't reach its storage."),
    TOO_LARGE("This item is too large to save."),
    FULL("Too many items are waiting. Open ClearList to send them."),
    NOT_FOUND("That item is no longer waiting."),
    INVALID_MOVE("That status change isn't allowed."),
    INVALID_INPUT("There was nothing to save."),
}

public class InboxOutboxException(
    public val error: InboxOutboxError,
) : IOException(error.message)

/** One file of a request: `file-0` ... `file-99`, matching the envelope item's `part`. */
public data class InboxFilePart(
    val part: String,
    val file: File,
    val fileName: String,
    val mimeType: String,
)

/**
 * The multipart body written to a FILE (iOS `InboxMultipart`), so nothing large sits in memory and the request streams it from
 * disk. Files are copied in 64 KiB chunks. Nothing here logs.
 */
public object InboxMultipart {
    private const val CHUNK = 64 * 1024

    public fun newBoundary(): String = "clearlist-" + UUID.randomUUID().toString().replace("-", "")

    public fun contentType(boundary: String): String = "multipart/form-data; boundary=$boundary"

    /** A header-safe file name: no quotes, backslashes, control characters or path parts; at most 120 characters. */
    public fun headerFileName(name: String): String {
        val last = name.trimEnd('/').substringAfterLast('/')
        val cleaned =
            buildString {
                last.codePoints().forEach { scalar ->
                    if (scalar >= 32 &&
                        scalar != 127 &&
                        scalar != '"'.code &&
                        scalar != '\\'.code &&
                        scalar != '/'.code
                    ) {
                        appendCodePoint(scalar)
                    }
                }
            }
        if (cleaned.isEmpty()) return "file"
        return cutScalars(cleaned, 120)
    }

    /**
     * Writes the body to [destination] (replacing it) and returns its length. The envelope part comes first, then each file
     * part in order, streamed from disk. A body that fails is deleted. Throws [InboxOutboxException] ([InboxOutboxError.TOO_LARGE])
     * for an envelope over the cap, before anything is written, and [IOException] for a file that can't be read or written.
     */
    public fun writeBody(
        envelope: ByteArray,
        files: List<InboxFilePart>,
        boundary: String,
        destination: File,
    ): Long {
        if (envelope.size > InboxLimits.MAX_ENVELOPE_BYTES) throw InboxOutboxException(InboxOutboxError.TOO_LARGE)
        destination.delete()
        destination.absoluteFile.parentFile?.mkdirs()
        var total = 0L
        try {
            destination.outputStream().buffered(CHUNK).use { out ->
                fun write(text: String) {
                    val bytes = text.encodeToByteArray()
                    total += bytes.size
                    out.write(bytes)
                }
                write("--$boundary\r\nContent-Disposition: form-data; name=\"envelope\"\r\nContent-Type: application/json\r\n\r\n")
                total += envelope.size
                out.write(envelope)
                val chunk = ByteArray(CHUNK)
                for (file in files) {
                    write(
                        "\r\n--$boundary\r\nContent-Disposition: form-data; name=\"${file.part}\"; " +
                            "filename=\"${headerFileName(file.fileName)}\"\r\nContent-Type: ${file.mimeType}\r\n\r\n",
                    )
                    file.file.inputStream().use { input ->
                        while (true) {
                            val read = input.read(chunk)
                            if (read < 0) break
                            total += read
                            out.write(chunk, 0, read)
                        }
                    }
                }
                write("\r\n--$boundary--\r\n")
            }
        } catch (e: Throwable) {
            destination.delete()
            throw e
        }
        return total
    }

    /** At most [limit] Unicode scalars, never splitting a surrogate pair. */
    private fun cutScalars(
        text: String,
        limit: Int,
    ): String = if (text.codePointCount(0, text.length) <= limit) text else text.substring(0, text.offsetByCodePoints(0, limit))
}

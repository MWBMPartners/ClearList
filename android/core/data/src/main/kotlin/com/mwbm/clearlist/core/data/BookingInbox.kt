package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.AtomicFiles
import com.mwbm.clearlist.core.common.LocalizedError
import com.mwbm.clearlist.core.featureslogic.BookingInbox
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * A booking another app shared (iOS `BookingImportItem` in an `InboxEntry`): the prepared text, or a PDF copied into the
 * inbox ([hasPdf], read through [BookingInboxStore.pdf]). Android opens the import screen for it at once, so an entry waits
 * only until the person adds it, discards it, or the app is next opened.
 */
public data class SharedBooking(
    /** A lowercase UUID: the entry's file name. */
    val id: String,
    /** [BookingInbox.prepare]'d, at most 20,000 UTF-16 units. */
    val text: String?,
    val hasPdf: Boolean,
    /** The shared file's name, for display (at most [BookingInbox.MAX_PDF_NAME_LENGTH]). */
    val pdfName: String?,
    val sharedAt: Instant,
    /** The account that was signed in when it was shared: another account never sees it. */
    val accountScope: String,
)

/**
 * The share target's hand-off to the import screen (M9b design §1.12, Android): `filesDir/booking-inbox/<uuid>.json`, plus
 * `<uuid>.pdf` for a shared PDF of at most [BookingInbox.MAX_PDF_BYTES]. No new deep link is exported: the share activity
 * starts the app with [EXTRA_ID], and the shell also drains the inbox at start, so an interrupted share still shows. An entry
 * is acknowledged ([acknowledge]) when it is added or discarded, and swept after [SWEEP_AFTER] either way. Nothing here reads
 * a path it didn't build from a validated id (iOS `BookingInbox.pdfURL`).
 */
public class BookingInboxStore(
    private val directory: File,
    private val clock: () -> Instant = Instant::now,
) {
    /** The PDF was larger than [BookingInbox.MAX_PDF_BYTES]: nothing was kept. */
    public class TooLarge :
        IOException("This PDF is too large to import (over 10 MB)."),
        LocalizedError

    /**
     * Keeps a shared booking for [accountScope]: [text] prepared ([BookingInbox.prepare]), and a PDF's [pdf] bytes with its
     * [pdfName] when given. Null when there is nothing to read (no PDF, and the text is empty). Throws [TooLarge] for a PDF
     * over the limit, and [IOException] when the files can't be written (nothing is left behind).
     */
    public fun enqueue(
        text: String?,
        pdf: ByteArray?,
        pdfName: String?,
        accountScope: String,
    ): SharedBooking? {
        val prepared = text?.let { BookingInbox.prepare(it).text }?.takeIf { it.isNotEmpty() }
        if (prepared == null && pdf == null) return null
        if (pdf != null && pdf.size > BookingInbox.MAX_PDF_BYTES) throw TooLarge()
        val id = UUID.randomUUID().toString().lowercase(Locale.ROOT)
        val name = pdfName?.let { cleanName(it) }
        val entry = SharedBooking(id, prepared, pdf != null, name, clock(), accountScope)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Couldn't make the booking inbox")
        try {
            if (pdf != null) write(File(directory, "$id.pdf"), pdf)
            write(File(directory, "$id.json"), json(entry).toString().toByteArray(Charsets.UTF_8))
        } catch (e: IOException) {
            delete(id)
            throw e
        }
        return entry
    }

    /** The waiting entries of [accountScope], oldest first. */
    public fun entries(accountScope: String): List<SharedBooking> =
        directory
            .listFiles { file -> file.name.endsWith(".json") && VALID_ID.matches(file.name.removeSuffix(".json")) }
            .orEmpty()
            .mapNotNull { read(it.name.removeSuffix(".json")) }
            .filter { it.accountScope == accountScope }
            .sortedWith(compareBy<SharedBooking>({ it.sharedAt }, { it.id }))

    /** One entry of [accountScope] by id, or null when it is gone, isn't a valid id, or belongs to another account. */
    public fun entry(
        id: String,
        accountScope: String,
    ): SharedBooking? = if (VALID_ID.matches(id)) read(id)?.takeIf { it.accountScope == accountScope } else null

    /** The entry's PDF, or null when it has none or the file is gone. */
    public fun pdf(entry: SharedBooking): ByteArray? {
        if (!entry.hasPdf || !VALID_ID.matches(entry.id)) return null
        val file = File(directory, "${entry.id}.pdf")
        return try {
            if (file.isFile && file.length() <= BookingInbox.MAX_PDF_BYTES) file.readBytes() else null
        } catch (_: IOException) {
            null
        }
    }

    /** The entry is done (added or discarded): its files go. */
    public fun acknowledge(id: String) {
        if (VALID_ID.matches(id)) delete(id)
    }

    /** Removes entries (and stray files) older than [SWEEP_AFTER], whoever's they are. */
    public fun sweep() {
        val cutoff = clock().minus(SWEEP_AFTER)
        for (file in directory.listFiles().orEmpty()) {
            val id = file.name.substringBefore('.')
            if (!VALID_ID.matches(id)) continue
            val shared = read(id)?.sharedAt ?: Instant.ofEpochMilli(file.lastModified())
            if (shared.isBefore(cutoff)) delete(id)
        }
    }

    private fun read(id: String): SharedBooking? {
        val file = File(directory, "$id.json")
        return try {
            val o = Json.parseToJsonElement(file.readText(Charsets.UTF_8)) as? JsonObject ?: return null
            SharedBooking(
                id = id,
                text = o.string("text"),
                hasPdf = o.string("pdfFile") == "$id.pdf" && File(directory, "$id.pdf").isFile,
                pdfName = o.string("pdfName"),
                sharedAt = Instant.ofEpochSecond((o["sharedAt"] as? JsonPrimitive)?.longOrNull ?: return null),
                accountScope = o.string("accountScope") ?: return null,
            )
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun json(entry: SharedBooking): JsonObject =
        buildJsonObject {
            put("text", entry.text?.let(::JsonPrimitive) ?: JsonNull)
            put("pdfFile", if (entry.hasPdf) JsonPrimitive("${entry.id}.pdf") else JsonNull)
            put("pdfName", entry.pdfName?.let(::JsonPrimitive) ?: JsonNull)
            put("sharedAt", entry.sharedAt.epochSecond)
            put("accountScope", entry.accountScope)
        }

    private fun write(
        file: File,
        bytes: ByteArray,
    ) {
        if (!AtomicFiles.write(file, bytes, uniqueTemporary = false)) throw IOException("Couldn't keep the shared booking")
    }

    private fun delete(id: String) {
        File(directory, "$id.json").delete()
        File(directory, "$id.pdf").delete()
        File(directory, "$id.json.tmp").delete()
        File(directory, "$id.pdf.tmp").delete()
    }

    private fun cleanName(name: String): String? =
        name
            .filter { it != '/' && it != '\\' && it.code >= 0x20 }
            .take(BookingInbox.MAX_PDF_NAME_LENGTH)
            .trim()
            .ifEmpty { null }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content

    public companion object {
        /** The intent extra that carries an entry's id from the share activity to the app. */
        public const val EXTRA_ID: String = "com.mwbm.clearlist.BOOKING_INBOX_ID"

        /** Entries older than this are swept (iOS `sweepBookingFiles(olderThan: 7 days)`). */
        public val SWEEP_AFTER: Duration = Duration.ofDays(7)

        /** What an entry's file name must be: a lowercase UUID. */
        private val VALID_ID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    }
}

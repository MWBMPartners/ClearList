package com.mwbm.clearlist.core.network.inbox

import com.mwbm.clearlist.core.network.HttpResponse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.cancellation.CancellationException

/*
 * Settings ▸ Smart Inbox ▸ Export and Delete (iOS ServicesInboxExport.swift, S2-14; CONTRACT 16.5, BRIEF 5, UK GDPR).
 *
 * Export pages through `inbox-api` `{"op":"export"}` (25 imports a page) and joins the pages into one JSON file. Unlike iOS's first
 * version, Android bundles the retained originals too, because the export is the person's right of access: each original the server
 * still keeps is downloaded through its signed link (valid 600 seconds, so right after its page) into `originals/` of one zip beside
 * the JSON and a short README. The signed links themselves are dropped before anything is written, and nothing here logs the export's
 * content or a link. The zip is handed to the share sheet and its folder removed when the sheet closes.
 *
 * Delete calls `inbox_delete_my_data()` (migration 20261218120300), then clears this device's inbox data. It never touches the lists and
 * trips the inbox already filed into. If the server call fails, the device's copy stays, so the person can try again.
 */

/** The export and delete calls. [edge] posts to an Edge Function as the signed-in account; [transport] is the RPC seam. */
public class InboxExportApi(
    private val transport: InboxTransport,
    private val edge: suspend (name: String, body: JsonObject) -> HttpResponse,
) {
    /** One page of the export (`inbox-api`, `op: export`). */
    public suspend fun page(
        cursor: String?,
        limit: Int,
    ): JsonObject {
        val reply =
            try {
                edge(
                    InboxOriginalLinks.FUNCTION,
                    buildJsonObject {
                        put("op", "export")
                        put("limit", limit)
                        if (cursor != null) put("cursor", cursor)
                    },
                )
            } catch (e: Throwable) {
                throw InboxApiError.from(e)
            }
        if (reply.status !in 200..299) throw InboxApiError.from(reply.status, reply.body)
        val obj = runCatching { Json.parseToJsonElement(reply.body) as? JsonObject }.getOrNull()
        if (obj == null || obj["imports"] !is JsonArray) throw InboxApiError.Malformed
        return obj
    }

    /** Removes the person's server-side inbox data (`inbox_delete_my_data`). */
    public suspend fun deleteMyData() {
        val reply =
            try {
                transport.rpc("inbox_delete_my_data", JsonObject(emptyMap()))
            } catch (e: Throwable) {
                throw InboxApiError.from(e)
            }
        if (reply.status !in 200..299) throw InboxApiError.from(reply.status, reply.body)
    }
}

/** How the export reaches the originals: which links it may follow (the project's own storage host) and how it downloads one. */
public class InboxExportOriginals(
    public val isAllowed: (url: String) -> Boolean,
    public val download: suspend (url: String) -> InboxDownload,
)

/** An original the export couldn't carry, and why (iOS `InboxExportMissing`); [reason] is the sentence the JSON and README give. */
public data class InboxExportMissing(
    val importId: String,
    val attachmentId: String,
    val reason: Reason,
) {
    public enum class Reason(
        public val text: String,
    ) {
        NO_LINK("no download link"),
        FAILED("couldn't be downloaded"),
        TOO_LARGE("too large for this export"),
    }
}

/** Joins the export's pages into one document and one zip. */
public object InboxExportBuilder {
    public const val PAGE_SIZE: Int = 25

    /** A stop against a server that never ends the list (400 pages is 10,000 imports). */
    public const val MAX_PAGES: Int = 400

    /** The folder of originals inside the zip. */
    public const val ORIGINALS_FOLDER: String = "originals"

    /** The most all originals together may take, and the most one may (bytes). Beyond either, an original is listed instead. */
    public const val MAX_TOTAL_BYTES: Long = 200L * 1024 * 1024
    public const val MAX_ORIGINAL_BYTES: Long = 50L * 1024 * 1024

    /** [json] is the whole document. [originals] counts the kept originals the server listed; [included] those downloaded into the zip. */
    public class Built(
        public val json: ByteArray,
        public val imports: Int,
        public val originals: Int,
        public val included: Int,
        public val missing: List<InboxExportMissing>,
    )

    private val PRETTY = Json { prettyPrint = true }

    /** The file extension for a mime type the server stores (iOS `fileExtension(forMime:)`). */
    public fun fileExtension(mime: String?): String =
        when (mime?.lowercase()) {
            "application/pdf" -> "pdf"
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/heic" -> "heic"
            "image/webp" -> "webp"
            "text/plain" -> "txt"
            "text/html" -> "html"
            "text/calendar" -> "ics"
            "message/rfc822" -> "eml"
            else -> "bin"
        }

    /** An attachment id is a uuid; anything else is never used as a file name. */
    public fun safeName(id: String): Boolean =
        id.isNotEmpty() && id.length <= 64 && id.all { it.code < 128 && (it.isLetterOrDigit() || it == '-') }

    /**
     * Pages the export and writes each page's originals into [zip] (under [prefix]) before their links expire. An original with no usable
     * link, over the bounds or that fails is listed in [Built.missing] and marked `not_included` in the JSON; the rest carries on.
     */
    public suspend fun build(
        api: InboxExportApi,
        originals: InboxExportOriginals?,
        zip: ZipOutputStream,
        prefix: String = "",
    ): Built {
        var cursor: String? = null
        var first: JsonObject = JsonObject(emptyMap())
        val imports = ArrayList<kotlinx.serialization.json.JsonElement>()
        val listed = ArrayList<kotlinx.serialization.json.JsonElement>()
        val missing = ArrayList<InboxExportMissing>()
        var included = 0
        var bytes = 0L
        for (page in 0 until MAX_PAGES) {
            val obj = api.page(cursor, PAGE_SIZE)
            if (page == 0) first = obj
            imports += (obj["imports"] as? JsonArray).orEmpty()
            for (element in (obj["originals"] as? JsonArray).orEmpty()) {
                val entry = element as? JsonObject ?: continue
                val url = (entry["url"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                // A signed link is a credential for 10 minutes; it has no place in a file the person keeps.
                val plain = entry.filterKeys { it != "url" && it != "expires_in" }
                val outcome = fetch(entry, url, originals, zip, prefix, bytes)
                val extra =
                    when (outcome) {
                        is Outcome.Saved -> {
                            included++
                            bytes += outcome.size
                            mapOf("file" to JsonPrimitive(outcome.relative))
                        }
                        is Outcome.Left -> {
                            missing += InboxExportMissing(text(entry["import_id"]), text(entry["attachment_id"]), outcome.reason)
                            mapOf("not_included" to JsonPrimitive(outcome.reason.text))
                        }
                    }
                listed += JsonObject(plain + extra)
            }
            if ((obj["more"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull != true) {
                val document =
                    JsonObject(
                        mapOf(
                            "v" to (first["v"] ?: JsonPrimitive(1)),
                            "generated_at" to (first["generated_at"] ?: JsonPrimitive(Instant.now().toString())),
                            "owner_id" to (first["owner_id"] ?: JsonNull),
                            "account" to (first["account"] ?: JsonNull),
                            "imports" to JsonArray(imports),
                            "originals" to JsonArray(listed),
                        ),
                    )
                val json = PRETTY.encodeToString(JsonObject.serializer(), document).toByteArray(Charsets.UTF_8)
                return Built(json, imports.size, listed.size, included, missing)
            }
            // The next cursor must move, or the loop would never end.
            val next = (obj["cursor"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            if (next == null || next == cursor) throw InboxApiError.Malformed
            cursor = next
        }
        throw InboxApiError.Malformed
    }

    private sealed interface Outcome {
        class Saved(
            val relative: String,
            val size: Long,
        ) : Outcome

        class Left(
            val reason: InboxExportMissing.Reason,
        ) : Outcome
    }

    private fun text(value: kotlinx.serialization.json.JsonElement?): String = (value as? JsonPrimitive)?.contentOrNull.orEmpty()

    /** One original: never throws except to stop the whole export (cancellation). */
    private suspend fun fetch(
        entry: JsonObject,
        url: String?,
        source: InboxExportOriginals?,
        zip: ZipOutputStream,
        prefix: String,
        bytes: Long,
    ): Outcome {
        val attachment = text(entry["attachment_id"])
        // A link that isn't https on the project's own storage host is never followed (the preview's check), nor an id that isn't a name.
        if (source == null ||
            url == null ||
            !url.startsWith("https://", ignoreCase = true) ||
            !safeName(attachment) ||
            !source.isAllowed(url)
        ) {
            return Outcome.Left(InboxExportMissing.Reason.NO_LINK)
        }
        val declared =
            (entry["byte_size"] as? JsonPrimitive)
                ?.takeIf { !it.isString }
                ?.contentOrNull
                ?.toDoubleOrNull()
                ?.toLong() ?: 0L
        if (declared > MAX_ORIGINAL_BYTES || bytes + declared > MAX_TOTAL_BYTES) return Outcome.Left(InboxExportMissing.Reason.TOO_LARGE)
        val downloaded =
            try {
                source.download(url)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return Outcome.Left(InboxExportMissing.Reason.FAILED)
            }
        try {
            if (downloaded.status !in 200..299) return Outcome.Left(InboxExportMissing.Reason.FAILED)
            val size = downloaded.file.length()
            if (size > MAX_ORIGINAL_BYTES || bytes + size > MAX_TOTAL_BYTES) return Outcome.Left(InboxExportMissing.Reason.TOO_LARGE)
            val relative = "$ORIGINALS_FOLDER/$attachment.${fileExtension(text(entry["mime"]).ifEmpty { null })}"
            try {
                zip.putNextEntry(ZipEntry(prefix + relative))
                downloaded.file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            } catch (_: IOException) {
                return Outcome.Left(InboxExportMissing.Reason.FAILED)
            }
            return Outcome.Saved(relative, size)
        } finally {
            downloaded.file.delete()
        }
    }
}

/** The zip handed to the share sheet, in a folder of its own. */
public class InboxExportFiles(
    public val directory: File,
    public val zip: File,
) {
    public fun remove() {
        directory.deleteRecursively()
    }

    public companion object {
        public const val FOLDER_PREFIX: String = "clearlist-inbox-export-"
        public const val JSON_NAME: String = "clearlist-smart-inbox-export.json"
        public const val README_NAME: String = "README.txt"

        /** The folder the zip holds (and so the zip's own name). */
        public const val CONTENT_NAME: String = "ClearList Smart Inbox export"
        public const val ZIP_NAME: String = "$CONTENT_NAME.zip"

        /** One short note that travels with the file. [missing] adds the originals that couldn't be included. */
        public fun readme(missing: List<InboxExportMissing> = emptyList()): String {
            val text =
                StringBuilder(
                    "ClearList Smart Inbox export\n\n" +
                        "This is a copy of the Smart Inbox data ClearList holds for your account: what you sent, " +
                        "what ClearList read from it, " +
                        "what it proposed and what you decided, your Smart Inbox settings and the rules it learned.\n\n" +
                        "clearlist-smart-inbox-export.json is plain JSON. \"imports\" lists everything you sent. " +
                        "\"originals\" lists the files " +
                        "ClearList still keeps. Each one saved here has a \"file\" path inside the \"originals\" folder next to it.\n\n" +
                        "Records already filed into your lists and trips are not part of this file; they stay in ClearList.\n\n" +
                        "Keep this file somewhere private. It can contain the full text of what you sent, and your original files.",
                )
            if (missing.isNotEmpty()) {
                text.append(
                    "\n\nOriginals not included (${missing.size}). Each is marked \"not_included\" in the JSON. Export again later to try once more.\n",
                )
                for (item in missing) text.append("\n- import ${item.importId}, attachment ${item.attachmentId}: ${item.reason.text}")
            }
            return text.toString()
        }

        public val README: String get() = readme()

        /** Writes the zip (the JSON, the README and what [build] puts in `originals/`, all in one folder) into a new folder under [base]. */
        public suspend fun write(
            base: File,
            build: suspend (zip: ZipOutputStream, prefix: String) -> InboxExportBuilder.Built,
        ): Pair<InboxExportFiles, InboxExportBuilder.Built> {
            val directory = File(base, FOLDER_PREFIX + UUID.randomUUID())
            if (!directory.mkdirs()) throw IOException("couldn't make $directory")
            try {
                val zip = File(directory, ZIP_NAME)
                val prefix = "$CONTENT_NAME/"
                val built =
                    ZipOutputStream(zip.outputStream().buffered()).use { out ->
                        val built = build(out, prefix)
                        out.putNextEntry(ZipEntry(prefix + JSON_NAME))
                        out.write(built.json)
                        out.closeEntry()
                        out.putNextEntry(ZipEntry(prefix + README_NAME))
                        out.write(readme(built.missing).toByteArray(Charsets.UTF_8))
                        out.closeEntry()
                        built
                    }
                return InboxExportFiles(directory, zip) to built
            } catch (e: Throwable) {
                directory.deleteRecursively()
                throw e
            }
        }

        /** Removes folders an earlier export left behind (the app was closed while the sheet was open). */
        public fun removeStale(base: File) {
            base.listFiles { file -> file.isDirectory && file.name.startsWith(FOLDER_PREFIX) }?.forEach { it.deleteRecursively() }
        }
    }
}

/** What the export and delete rows show and do (iOS `InboxDataModel`). */
public class InboxDataModel(
    private val api: InboxExportApi,
    private val originals: InboxExportOriginals?,
    /** A folder the share sheet's file provider can serve (the app's `cacheDir/exports`). */
    private val tempDirectory: File,
    private val forgetDevice: suspend () -> Unit,
) {
    public enum class Phase { IDLE, EXPORTING, DELETING }

    public var phase: Phase = Phase.IDLE
        private set

    /** The zip for the share sheet; set when an export is ready, cleared (and its folder removed) when the sheet closes. */
    public var shareFiles: InboxExportFiles? = null
        private set

    /** A plain sentence for the last failure or result, or null. */
    public var message: String? = null
        private set
    public var isFailure: Boolean = false
        private set

    public val isBusy: Boolean get() = phase != Phase.IDLE

    /** Builds the export and offers it. The share sheet shows while [shareFiles] is set. */
    public suspend fun export() {
        if (phase != Phase.IDLE) return
        phase = Phase.EXPORTING
        message = null
        isFailure = false
        try {
            InboxExportFiles.removeStale(tempDirectory)
            tempDirectory.mkdirs()
            val (files, built) =
                InboxExportFiles.write(
                    tempDirectory,
                ) { zip, prefix -> InboxExportBuilder.build(api, originals, zip, prefix) }
            shareFiles = files
            if (built.missing.isNotEmpty()) {
                isFailure = true
                message = missingNote(built.missing.size)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            fail(EXPORT_FAILED)
        } finally {
            phase = Phase.IDLE
        }
    }

    /** The share sheet closed (shared or cancelled): the temporary files go. */
    public fun exportFinished() {
        shareFiles?.remove()
        shareFiles = null
    }

    /** Deletes the server's Smart Inbox data, then this device's. A server failure leaves both untouched. */
    public suspend fun deleteAll() {
        if (phase != Phase.IDLE) return
        phase = Phase.DELETING
        message = null
        isFailure = false
        try {
            exportFinished()
            try {
                api.deleteMyData()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail(DELETE_FAILED)
                return
            }
            forgetDevice()
            isFailure = false
            message = DELETED
        } finally {
            phase = Phase.IDLE
        }
    }

    private fun fail(text: String) {
        isFailure = true
        message = text
    }

    public companion object {
        public const val EXPORT_FAILED: String = "ClearList couldn't prepare your export. Check your connection and try again."
        public const val DELETE_FAILED: String =
            "ClearList couldn't delete your Smart Inbox data. Nothing was removed. Check your connection and try again."
        public const val DELETED: String = "Your Smart Inbox data was deleted. What's already filed stays in your lists and trips."

        /** Android's own: the export includes the originals, and says so when some couldn't come. */
        public fun missingNote(count: Int): String =
            if (count == 1) {
                "Your export is ready, but 1 original couldn't be downloaded. Export again to include it."
            } else {
                "Your export is ready, but $count originals couldn't be downloaded. Export again to include them."
            }
    }
}

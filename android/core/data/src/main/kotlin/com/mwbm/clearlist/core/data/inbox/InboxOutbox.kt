package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.network.inbox.InboxEnvelope
import com.mwbm.clearlist.core.network.inbox.InboxLimits
import com.mwbm.clearlist.core.network.inbox.InboxOutboxError
import com.mwbm.clearlist.core.network.inbox.InboxOutboxException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

/** A UUID stored as its lowercase text. */
internal object InboxUuidSerializer : KSerializer<UUID> {
    override val descriptor = PrimitiveSerialDescriptor("InboxUuid", PrimitiveKind.STRING)

    override fun serialize(
        encoder: Encoder,
        value: UUID,
    ) = encoder.encodeString(value.toString())

    override fun deserialize(decoder: Decoder): UUID = UUID.fromString(decoder.decodeString())
}

/** An instant stored as epoch milliseconds. */
internal object InboxInstantSerializer : KSerializer<Instant> {
    override val descriptor = PrimitiveSerialDescriptor("InboxInstant", PrimitiveKind.LONG)

    override fun serialize(
        encoder: Encoder,
        value: Instant,
    ) = encoder.encodeLong(value.toEpochMilli())

    override fun deserialize(decoder: Decoder): Instant = Instant.ofEpochMilli(decoder.decodeLong())
}

/** One waiting item (iOS `InboxOutboxItem`). */
@Serializable
public data class InboxOutboxItem(
    /** The envelope `item_id`. */
    @Serializable(with = InboxUuidSerializer::class) val id: UUID,
    @Serializable(with = InboxUuidSerializer::class) val captureId: UUID,
    val accountScope: String,
    val kind: Kind,
    val url: String? = null,
    val title: String? = null,
    val fileName: String? = null,
    val mimeType: String? = null,
    val byteCount: Long = 0,
    val sha256: String? = null,
    val status: InboxStatus,
    val attempts: Int = 0,
    val lastError: String? = null,
    @Serializable(with = InboxUuidSerializer::class) val importId: UUID? = null,
    @Serializable(with = InboxInstantSerializer::class) val createdAt: Instant,
    @Serializable(with = InboxInstantSerializer::class) val updatedAt: Instant,
    /** The envelope `channel`. Null reads as `android_share`. */
    val channel: String? = null,
    /** Page count of a PDF or scan, sent as the envelope's `pages`. Null when unknown (iOS `pages`). */
    val pages: Int? = null,
    /** Where the capture was started, when it was from a list or item. Null in indexes written before it. */
    val origin: InboxEnvelope.Origin? = null,
) {
    @Serializable
    public enum class Kind {
        @SerialName("text")
        TEXT,

        @SerialName("url")
        URL,

        @SerialName("file")
        FILE,
    }
}

/**
 * The durable Smart Inbox outbox (iOS `InboxOutbox`, ServicesInboxOutbox.swift): an index (`outbox.json`) and the stored bytes
 * (`files/<item id>`) under [directory], which the app keeps in its private, never-backed-up storage. Small in memory: files are
 * streamed in 64 KiB chunks and hashed as they go, never loaded whole. Writers hold an exclusive lock (a lock per directory in
 * this process, and a file lock for any other) and replace the index atomically, so a crash leaves the old index or the new one.
 *
 * Calls block on storage: call them from a background thread.
 */
public class InboxOutbox(
    public val directory: File,
    private val clock: () -> Instant = { Instant.now() },
) {
    @Serializable
    private class State(
        val version: Int = 1,
        val items: List<InboxOutboxItem> = emptyList(),
    )

    private val indexFile: File get() = File(directory, "outbox.json")
    private val filesDirectory: File get() = File(directory, "files")

    /** Where the request bodies are written while they are sent. */
    public val uploadsDirectory: File get() = File(directory, "uploads")

    // MARK: Enqueue

    /** Saves [text] (not blank, at most 400 KB) as a `text/plain` item. */
    public fun enqueueText(
        text: String,
        scope: String,
        captureId: UUID,
        title: String? = null,
        itemId: UUID = UUID.randomUUID(),
        channel: String = InboxEnvelope.CHANNEL_SHARE,
        origin: InboxEnvelope.Origin? = null,
    ): InboxOutboxItem {
        val data = text.encodeToByteArray()
        if (SwiftText.trimmed(text).isEmpty()) throw InboxOutboxException(InboxOutboxError.INVALID_INPUT)
        if (data.size > MAX_TEXT_BYTES) throw InboxOutboxException(InboxOutboxError.TOO_LARGE)
        prepareDirectories()
        val part = File(filesDirectory, "$itemId.part")
        part.writeBytes(data)
        val now = clock()
        val item =
            InboxOutboxItem(
                id = itemId,
                captureId = captureId,
                accountScope = scope,
                kind = InboxOutboxItem.Kind.TEXT,
                title = title,
                fileName = "text.txt",
                mimeType = "text/plain",
                byteCount = data.size.toLong(),
                sha256 = hex(MessageDigest.getInstance("SHA-256").digest(data)),
                status = InboxStatus.LOCAL_PENDING,
                createdAt = now,
                updatedAt = now,
                channel = channel,
                origin = origin,
            )
        return commit(item, part)
    }

    /**
     * Saves an http or https link of at most 2,048 characters, without its fragment or its tracking and secret parameters
     * ([InboxUrlSanitizer], GDPR sweep DEV-07).
     */
    public fun enqueueUrl(
        link: String,
        scope: String,
        captureId: UUID,
        title: String? = null,
        itemId: UUID = UUID.randomUUID(),
        channel: String = InboxEnvelope.CHANNEL_SHARE,
        origin: InboxEnvelope.Origin? = null,
    ): InboxOutboxItem {
        val url = InboxUrlSanitizer.clean(link)
        val scheme = runCatching { URI(url).scheme?.lowercase() }.getOrNull()
        if (url.length > MAX_URL || (scheme != "http" && scheme != "https")) throw InboxOutboxException(InboxOutboxError.INVALID_INPUT)
        val now = clock()
        val item =
            InboxOutboxItem(
                id = itemId,
                captureId = captureId,
                accountScope = scope,
                kind = InboxOutboxItem.Kind.URL,
                url = url,
                title = title,
                status = InboxStatus.LOCAL_PENDING,
                createdAt = now,
                updatedAt = now,
                channel = channel,
                origin = origin,
            )
        return commit(item, null)
    }

    /** [enqueueFile] for a file on disk; [name] defaults to the file's name. */
    public fun enqueueFile(
        copying: File,
        name: String? = null,
        mimeType: String?,
        scope: String,
        captureId: UUID,
        itemId: UUID = UUID.randomUUID(),
        channel: String = InboxEnvelope.CHANNEL_SHARE,
        sidecar: InboxSidecarReader? = null,
    ): InboxOutboxItem =
        copying.inputStream().use { enqueueFile(it, name ?: copying.name, mimeType, scope, captureId, itemId, channel, sidecar) }

    /**
     * Streams [source] into the outbox in 64 KiB chunks (hashing as it goes) and stops as soon as it passes the size cap
     * (10 MiB, [InboxOutboxError.TOO_LARGE]); an empty source is [InboxOutboxError.INVALID_INPUT]. The caller closes [source].
     *
     * [sidecar], when given, reads the text of the stored file (a PDF or an image, after its metadata is stripped, so the OCR
     * reads what the server will hold) and keeps it beside the file for the envelope (GDPR sweep DEV-12; iOS's `sidecar:`
     * and `pages:` come from the same read). A read that fails or finds nothing leaves the file going without one.
     */
    public fun enqueueFile(
        source: InputStream,
        name: String?,
        mimeType: String?,
        scope: String,
        captureId: UUID,
        itemId: UUID = UUID.randomUUID(),
        channel: String = InboxEnvelope.CHANNEL_SHARE,
        sidecar: InboxSidecarReader? = null,
        origin: InboxEnvelope.Origin? = null,
    ): InboxOutboxItem {
        prepareDirectories()
        val part = File(filesDirectory, "$itemId.part")
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            part.outputStream().use { out ->
                val chunk = ByteArray(CHUNK)
                while (true) {
                    val read = source.read(chunk)
                    if (read < 0) break
                    total += read
                    if (total > MAX_FILE_BYTES) throw InboxOutboxException(InboxOutboxError.TOO_LARGE)
                    digest.update(chunk, 0, read)
                    out.write(chunk, 0, read)
                }
            }
            if (total == 0L) throw InboxOutboxException(InboxOutboxError.INVALID_INPUT)
            // A photo or screenshot loses its EXIF, GPS, XMP and maker notes before anything is hashed or sent (DEV-03), and the
            // size and SHA-256 are those of the stripped file, which the envelope and the server's check then carry.
            if (mimeType == null || mimeType.startsWith("image/", ignoreCase = true)) {
                val original = part.readBytes()
                val stripped = InboxImageMetadata.strip(original)
                if (stripped !== original) {
                    if (stripped.size > MAX_FILE_BYTES) throw InboxOutboxException(InboxOutboxError.TOO_LARGE)
                    part.writeBytes(stripped)
                    total = stripped.size.toLong()
                    digest.reset()
                    digest.update(stripped)
                }
            }
        } catch (e: Throwable) {
            part.delete()
            throw e
        }
        // The device's text for the stored file (DEV-12), read after the strip and before anything commits, so an upload never
        // sees the file without it. A sidecar that can't be written is dropped: the file still goes.
        val read = readSidecar(sidecar, part, mimeType)
        val sidecarFile = sidecarFile(itemId)
        val wroteSidecar = read.text?.let { runCatching { sidecarFile.writeBytes(it.encodeToByteArray()) }.isSuccess } == true
        val now = clock()
        val item =
            InboxOutboxItem(
                id = itemId,
                captureId = captureId,
                accountScope = scope,
                kind = InboxOutboxItem.Kind.FILE,
                fileName = safeName(name ?: "file"),
                mimeType = mimeType,
                byteCount = total,
                sha256 = hex(digest.digest()),
                status = InboxStatus.LOCAL_PENDING,
                createdAt = now,
                updatedAt = now,
                channel = channel,
                pages = read.pages,
                origin = origin,
            )
        return try {
            commit(item, part)
        } catch (e: Throwable) {
            if (wroteSidecar) sidecarFile.delete()
            throw e
        }
    }

    private fun readSidecar(
        reader: InboxSidecarReader?,
        file: File,
        mimeType: String?,
    ): InboxSidecar {
        val mime = InboxLimits.normalizeMime(mimeType)
        if (reader == null || (mime != "application/pdf" && !mime.startsWith("image/"))) return InboxSidecar()
        return try {
            reader.read(file, mime, InboxTextSidecar.TIMEOUT_MILLIS)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            InboxSidecar()
        }
    }

    /** The device-read text stored beside a file item, if any (never more than the contract's sidecar bound is written). */
    public fun sidecarText(item: InboxOutboxItem): String? =
        if (item.kind !=
            InboxOutboxItem.Kind.FILE
        ) {
            null
        } else {
            runCatching { sidecarFile(item.id).takeIf { it.exists() }?.readText() }.getOrNull()
        }

    private fun sidecarFile(id: UUID): File = File(filesDirectory, "$id.text")

    private fun commit(
        item: InboxOutboxItem,
        part: File?,
    ): InboxOutboxItem {
        try {
            access(write = true) { items ->
                if (items.size >= MAX_ITEMS) throw InboxOutboxException(InboxOutboxError.FULL)
                if (items.any { it.id == item.id }) throw InboxOutboxException(InboxOutboxError.INVALID_INPUT)
                if (part != null) moveInto(part, payloadFile(item.id))
                items.add(item)
            }
        } catch (e: Throwable) {
            part?.delete()
            throw e
        }
        return item
    }

    // MARK: Read

    public fun items(
        scope: String,
        status: InboxStatus? = null,
    ): List<InboxOutboxItem> =
        access(write = false) { items ->
            items.filter {
                it.accountScope == scope &&
                    (status == null || it.status == status)
            }
        }

    public fun item(
        id: UUID,
        scope: String,
    ): InboxOutboxItem? = items(scope).firstOrNull { it.id == id }

    /** Items waiting to upload, oldest first. */
    public fun pendingUpload(scope: String): List<InboxOutboxItem> =
        items(scope).filter { it.status == InboxStatus.LOCAL_PENDING }.sortedBy { it.createdAt }

    /** The account scopes with something waiting to upload. */
    public fun scopesWithPendingUpload(): Set<String> =
        access(
            write = false,
        ) { items -> items.filter { it.status == InboxStatus.LOCAL_PENDING }.mapTo(LinkedHashSet()) { it.accountScope } }

    public fun unresolvedCount(scope: String): Int = items(scope).count { it.status.isUnresolved }

    /** The stored bytes of a text or file item (null for a link). */
    public fun payloadFile(item: InboxOutboxItem): File? = if (item.kind == InboxOutboxItem.Kind.URL) null else payloadFile(item.id)

    private fun payloadFile(id: UUID): File = File(filesDirectory, id.toString())

    // MARK: Change

    /**
     * Moves an item to [status] when the move is allowed. [error] is kept only for [InboxStatus.FAILED]; [importId], when given,
     * is stored.
     */
    public fun move(
        id: UUID,
        scope: String,
        to: InboxStatus,
        error: String? = null,
        importId: UUID? = null,
    ): InboxOutboxItem =
        update(id, scope) { current ->
            if (!current.status.canMove(to)) throw InboxOutboxException(InboxOutboxError.INVALID_MOVE)
            current.copy(
                status = to,
                lastError = if (to == InboxStatus.FAILED) error else null,
                importId = importId ?: current.importId,
                updatedAt = clock(),
            )
        }

    /** Counts one failed send. */
    public fun recordAttempt(
        id: UUID,
        scope: String,
    ) {
        update(id, scope) { it.copy(attempts = it.attempts + 1, updatedAt = clock()) }
    }

    /** Drops an item and its bytes; false when it isn't there for [scope]. */
    public fun remove(
        id: UUID,
        scope: String,
    ): Boolean =
        access(write = true) { items ->
            val index = items.indexOfFirst { it.id == id && it.accountScope == scope }
            if (index < 0) return@access false
            items.removeAt(index)
            payloadFile(id).delete()
            sidecarFile(id).delete()
            true
        }

    // MARK: Links read from codes

    private fun codeLinksFile(scope: String): File = File(directory, "codes-${scope.filter { it.isLetterOrDigit() || it == '-' }}.txt")

    /**
     * Keeps the web addresses this device read from codes, so a detail that names one says it came from a code (API_CONTRACT
     * §19: `from` `code`). The newest [MAX_CODE_LINKS], on this device only.
     */
    public fun noteCodeLinks(
        scope: String,
        urls: List<String>,
    ) {
        if (urls.isEmpty()) return
        prepareDirectories()
        val kept = (codeLinks(scope) - urls.toSet() + urls).takeLast(MAX_CODE_LINKS)
        codeLinksFile(scope).writeText(kept.joinToString("\n"))
    }

    public fun codeLinks(scope: String): List<String> =
        runCatching { codeLinksFile(scope).takeIf { it.exists() }?.readLines() }.getOrNull().orEmpty().filter { it.isNotEmpty() }

    /** Sign-out or account deletion: drops every item (and its bytes) for [scope]. */
    public fun removeAccountData(scope: String) {
        codeLinksFile(scope).delete()
        access(write = true) { items ->
            items.filter { it.accountScope == scope }.forEach {
                payloadFile(it.id).delete()
                sidecarFile(it.id).delete()
            }
            items.removeAll { it.accountScope == scope }
        }
    }

    /** Frees the stored bytes of filed items older than [age]; returns how many were dropped. */
    public fun sweepFiled(
        age: Duration = 7.days,
        now: Instant = clock(),
    ): Int =
        access(write = true) { items ->
            val stale =
                items.filter {
                    it.status == InboxStatus.FILED &&
                        now.toEpochMilli() - it.updatedAt.toEpochMilli() > age.inWholeMilliseconds
                }
            stale.forEach {
                payloadFile(it.id).delete()
                sidecarFile(it.id).delete()
            }
            val ids = stale.mapTo(HashSet()) { it.id }
            items.removeAll { it.id in ids }
            stale.size
        }

    private fun update(
        id: UUID,
        scope: String,
        change: (InboxOutboxItem) -> InboxOutboxItem,
    ): InboxOutboxItem =
        access(write = true) { items ->
            val index = items.indexOfFirst { it.id == id && it.accountScope == scope }
            if (index < 0) throw InboxOutboxException(InboxOutboxError.NOT_FOUND)
            change(items[index]).also { items[index] = it }
        }

    // MARK: Storage

    private fun prepareDirectories() {
        if (!filesDirectory.isDirectory && !filesDirectory.mkdirs() && !filesDirectory.isDirectory) {
            throw InboxOutboxException(InboxOutboxError.UNAVAILABLE)
        }
    }

    private fun moveInto(
        from: File,
        to: File,
    ) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /**
     * Runs [action] on the items under the lock. A corrupt or unknown-version index reads as empty; the next writer moves it
     * aside (kept for recovery) and starts fresh. A write replaces the index through a temporary file and an atomic rename.
     */
    private fun <T> access(
        write: Boolean,
        action: (MutableList<InboxOutboxItem>) -> T,
    ): T {
        if (write) {
            prepareDirectories()
        } else if (!directory.isDirectory) {
            return action(ArrayList())
        }
        val lock = lockFor(directory)
        return synchronized(lock) {
            try {
                val lockFile = File(directory, "outbox.lock").toPath()
                FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
                    channel.lock().use { withLock(write, action) }
                }
            } catch (e: InboxOutboxException) {
                throw e
            } catch (e: IOException) {
                throw InboxOutboxException(InboxOutboxError.UNAVAILABLE).also { it.initCause(e) }
            }
        }
    }

    private fun <T> withLock(
        write: Boolean,
        action: (MutableList<InboxOutboxItem>) -> T,
    ): T {
        var items: MutableList<InboxOutboxItem> = ArrayList()
        var stored: String? = null
        if (indexFile.exists()) {
            val text = indexFile.readText()
            val decoded = runCatching { JSON.decodeFromString(State.serializer(), text) }.getOrNull()
            if (decoded != null && decoded.version == 1) {
                items = ArrayList(decoded.items)
                stored = text
            } else if (write) {
                indexFile.renameTo(File(directory, "outbox.corrupt-${clock().epochSecond}.json"))
            }
        }
        val result = action(items)
        if (write) {
            val text = JSON.encodeToString(State.serializer(), State(1, items))
            if (text != stored) {
                val temporary = File(directory, "outbox.json.tmp")
                temporary.writeText(text)
                moveInto(temporary, indexFile)
            }
        }
        return result
    }

    public companion object {
        public const val FOLDER_NAME: String = "InboxOutbox"
        public const val MAX_ITEMS: Int = 500
        private const val MAX_CODE_LINKS = 200

        public const val MAX_FILE_BYTES: Long = 10L * 1024 * 1024
        public const val MAX_TEXT_BYTES: Int = 400 * 1024
        private const val MAX_URL = 2048
        private const val CHUNK = 64 * 1024

        private val JSON =
            Json {
                encodeDefaults = true
                ignoreUnknownKeys = true
            }
        private val LOCKS = ConcurrentHashMap<String, Any>()

        // One monitor per directory in this process (a FileChannel lock alone refuses overlapping threads of one JVM).
        private fun lockFor(directory: File): Any = LOCKS.getOrPut(directory.canonicalPath) { Any() }

        private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

        /** The last path component, without control characters or separators, at most 120 characters; `file` when nothing is left. */
        internal fun safeName(name: String): String {
            val last = name.trimEnd('/').substringAfterLast('/')
            val cleaned =
                buildString {
                    last.codePoints().forEach { if (it >= 32 && it != '/'.code && it != '\\'.code) appendCodePoint(it) }
                }
            return if (cleaned.isEmpty()) "file" else ServerBounds.text(cleaned, 120)
        }
    }
}

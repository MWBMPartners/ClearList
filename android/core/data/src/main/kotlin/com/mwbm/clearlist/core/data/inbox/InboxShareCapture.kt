package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.network.inbox.InboxEnvelope
import com.mwbm.clearlist.core.network.inbox.InboxLimits
import com.mwbm.clearlist.core.network.inbox.InboxOutboxError
import com.mwbm.clearlist.core.network.inbox.InboxOutboxException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What one share offers, as plain values (iOS `InboxShareInput`'s providers): the text or link in `EXTRA_TEXT`, or one stream
 * (`EXTRA_STREAM`, an item of `ClipData`) whose bytes are read only when it is saved.
 */
public sealed interface InboxShareInput {
    /** Shared text or a link. [title] is the subject the sending app gave. */
    public data class Text(
        val text: String,
        val title: String? = null,
    ) : InboxShareInput

    /** One file. [open] gives a fresh stream (null when it can't be read); the capture closes it. */
    public class Stream(
        public val name: String?,
        public val mimeType: String?,
        public val open: () -> InputStream?,
    ) : InboxShareInput
}

/** What a capture saved and what it could not (iOS `InboxShareReport`). */
public data class InboxShareReport(
    val saved: List<UUID> = emptyList(),
    /** Attachments of a type the inbox doesn't take (GIF, video, Office files ...). */
    val unsupported: Int = 0,
    val tooLarge: Int = 0,
    /** Past the item cap, the deadline, or a stream that never answered. */
    val skipped: Int = 0,
    val failed: Int = 0,
) {
    val savedCount: Int get() = saved.size
    val hasProblems: Boolean get() = unsupported + tooLarge + skipped + failed > 0
}

/**
 * Reads what a share carries into the Smart Inbox outbox (iOS `InboxShareCapture`, ServicesInboxShareCapture.swift). Memory and
 * time are bounded:
 * - inputs are handled one at a time, files are copied by streaming ([InboxOutbox.enqueueFile] reads 64 KiB at a time), never
 *   loaded whole;
 * - at most [MAX_ITEMS] items are saved from one share, each input gets [providerTimeout], and the whole read stops at [deadline].
 * Nothing is logged: no names, URLs or text.
 */
public class InboxShareCapture(
    private val outbox: InboxOutbox,
    private val scope: String,
    private val channel: String = InboxEnvelope.CHANNEL_SHARE,
    private val captureId: UUID = UUID.randomUUID(),
    private val providerTimeout: Duration = PROVIDER_TIMEOUT,
    private val deadline: Duration = DEADLINE,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val nanoTime: () -> Long = System::nanoTime,
    /** Reads the text of a PDF or image on the device, so the server can skip the image path (DEV-12); null sends none. */
    private val sidecars: InboxSidecarReader? = null,
    /** Where the capture was started (V2), for each item it saves. */
    private val origin: InboxEnvelope.Origin? = null,
    /** V2: QR and bar codes are read from a photo, on the device, and go with its text. */
    private val readCodes: Boolean = false,
    /** V2: the text of a picture is read in blocks ([InboxReadsBlocks]). */
    private val readBlocks: Boolean = false,
    private val onRead: ((String) -> Unit)? = null,
) {
    private enum class Outcome { SAVED, DUPLICATE, UNSUPPORTED, TOO_LARGE, TIMED_OUT, FAILED }

    public suspend fun capture(inputs: List<InboxShareInput>): InboxShareReport {
        var report = InboxShareReport()
        val started = nanoTime()
        val seenText = HashSet<String>()
        var examined = 0
        for (input in inputs) {
            examined += 1
            val elapsed = (nanoTime() - started).nanoseconds
            if (examined > MAX_PROVIDERS || report.savedCount >= MAX_ITEMS || elapsed > deadline) {
                report = report.copy(skipped = report.skipped + 1)
                continue
            }
            val remaining = minOf(providerTimeout, deadline - elapsed).coerceAtLeast(1.seconds)
            val saved = ArrayList<UUID>()
            var outcome =
                withTimeoutOrNull(remaining) { runInterruptible(io) { save(input, seenText, saved, remaining) } } ?: Outcome.TIMED_OUT
            // An item written just as the time ran out is in the outbox, so it counts.
            if (outcome == Outcome.TIMED_OUT && saved.isNotEmpty()) outcome = Outcome.SAVED
            report =
                when (outcome) {
                    Outcome.SAVED -> report.copy(saved = report.saved + saved)
                    Outcome.DUPLICATE -> report
                    Outcome.UNSUPPORTED -> report.copy(unsupported = report.unsupported + 1)
                    Outcome.TOO_LARGE -> report.copy(tooLarge = report.tooLarge + 1)
                    Outcome.TIMED_OUT -> report.copy(skipped = report.skipped + 1)
                    Outcome.FAILED -> report.copy(failed = report.failed + 1)
                }
        }
        return report
    }

    private fun save(
        input: InboxShareInput,
        seenText: MutableSet<String>,
        saved: MutableList<UUID>,
        window: Duration,
    ): Outcome =
        try {
            when (input) {
                is InboxShareInput.Text -> saveText(input.text, input.title, seenText, saved)
                is InboxShareInput.Stream -> saveStream(input, saved, window)
            }
        } catch (e: InboxOutboxException) {
            when (e.error) {
                InboxOutboxError.TOO_LARGE -> Outcome.TOO_LARGE
                InboxOutboxError.INVALID_INPUT -> Outcome.UNSUPPORTED
                else -> Outcome.FAILED
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            Outcome.FAILED
        } catch (_: SecurityException) {
            Outcome.FAILED
        }

    private fun saveStream(
        input: InboxShareInput.Stream,
        saved: MutableList<UUID>,
        window: Duration,
    ): Outcome {
        val begun = nanoTime()
        val raw = input.open() ?: return Outcome.FAILED
        BufferedInputStream(raw).use { stream ->
            stream.mark(SNIFF_BYTES)
            val head = ByteArray(SNIFF_BYTES)
            var read = 0
            while (read < SNIFF_BYTES) {
                val n = stream.read(head, read, SNIFF_BYTES - read)
                if (n < 0) break
                read += n
            }
            stream.reset()
            val declared = InboxLimits.normalizeMime(input.mimeType)
            val mime = fileMime(declared) ?: sniff(head, read)?.takeIf { declared.isGeneric() }
            if (mime == null) return if (declared == "text/plain") saveTextFile(stream, input, saved) else Outcome.UNSUPPORTED
            val item =
                outbox.enqueueFile(
                    stream,
                    fileName(input.name, mime),
                    mime,
                    scope,
                    captureId,
                    channel = channel,
                    sidecar = within(window, begun),
                    origin = origin,
                )
            saved += item.id
            return Outcome.SAVED
        }
    }

    /**
     * [sidecars] held to what is left of this input's [window] (less a margin to finish saving), so reading the text can
     * never make the file itself time out; with under a second left it isn't read at all.
     */
    private fun within(
        window: Duration,
        begun: Long,
    ): InboxSidecarReader? {
        val reader = sidecars ?: return null
        return InboxSidecarReader { file, mime, timeoutMillis ->
            val left = window - (nanoTime() - begun).nanoseconds - SIDECAR_MARGIN
            val budget = minOf(timeoutMillis, left.inWholeMilliseconds)
            if (budget < MIN_SIDECAR_MILLIS) {
                InboxSidecar()
            } else {
                val read = if (readBlocks) reader.readBlocks(file, mime, budget) else reader.read(file, mime, budget)
                read.text?.let { onRead?.invoke(it) }
                if (!readCodes || !mime.startsWith("image/")) read else read.copy(text = withCodes(reader.codes(file), read.text))
            }
        }
    }

    private fun withCodes(
        codes: List<String>,
        text: String?,
    ): String? {
        outbox.noteCodeLinks(scope, InboxTextSidecar.webLinks(codes))
        return InboxTextSidecar.adding(codes, text)
    }

    /** A text file (from Files): copied as a `text/plain` file, as iOS copies a text file URL. */
    private fun saveTextFile(
        stream: InputStream,
        input: InboxShareInput.Stream,
        saved: MutableList<UUID>,
    ): Outcome {
        val item = outbox.enqueueFile(stream, input.name ?: "text.txt", "text/plain", scope, captureId, channel = channel, origin = origin)
        saved += item.id
        return Outcome.SAVED
    }

    private fun saveLink(
        text: String,
        title: String?,
        seenText: MutableSet<String>,
        saved: MutableList<UUID>,
    ): Outcome {
        val link = SwiftText.trimmed(text)
        if (!seenText.add(link)) return Outcome.DUPLICATE
        saved += outbox.enqueueUrl(link, scope, captureId, title = title?.let(::clip), channel = channel, origin = origin).id
        return Outcome.SAVED
    }

    private fun saveText(
        text: String,
        title: String?,
        seenText: MutableSet<String>,
        saved: MutableList<UUID>,
    ): Outcome {
        val trimmed = SwiftText.trimmed(text)
        if (trimmed.isEmpty()) return Outcome.UNSUPPORTED
        // Text that is just a web link is a link item.
        if (trimmed.none(SwiftText::isWhitespaceOrNewline) && isWebLink(trimmed)) return saveLink(trimmed, title, seenText, saved)
        if (!seenText.add(trimmed)) return Outcome.DUPLICATE
        saved +=
            outbox
                .enqueueText(
                    ServerBounds.text(trimmed, InboxLimits.MAX_TEXT_CHARACTERS),
                    scope,
                    captureId,
                    title = title?.let(::clip),
                    channel = channel,
                    origin = origin,
                ).id
        return Outcome.SAVED
    }

    private fun isWebLink(text: String): Boolean {
        val scheme = runCatching { URI(text).scheme?.lowercase() }.getOrNull()
        return scheme == "http" || scheme == "https"
    }

    private fun clip(title: String): String? = SwiftText.trimmed(ServerBounds.text(title, 500)).takeIf { it.isNotEmpty() }

    private fun fileName(
        suggested: String?,
        mime: String,
    ): String {
        val base = suggested?.takeIf { it.isNotEmpty() } ?: "shared"
        return if (base.substringAfterLast('/').contains('.')) base else "$base.${EXTENSIONS.getValue(mime)}"
    }

    private fun String.isGeneric(): Boolean = isEmpty() || this == "application/octet-stream" || this == "*/*" || this == "image/*"

    public companion object {
        /** One share makes one capture of at most this many items (the contract's per-request cap). */
        public const val MAX_ITEMS: Int = InboxLimits.MAX_ITEMS

        /** Inputs looked at, saved or not. */
        public const val MAX_PROVIDERS: Int = 30
        private val SIDECAR_MARGIN: Duration = 2.seconds
        private const val MIN_SIDECAR_MILLIS: Long = 1_000
        public val PROVIDER_TIMEOUT: Duration = 15.seconds
        public val DEADLINE: Duration = 25.seconds
        private const val SNIFF_BYTES = 16

        /** The document and image types the server takes (CONTRACT section 6), by their MIME type. */
        private val EXTENSIONS =
            mapOf(
                "application/pdf" to "pdf",
                "image/png" to "png",
                "image/jpeg" to "jpg",
                "image/heic" to "heic",
                "image/heif" to "heif",
            )

        private fun fileMime(declared: String): String? = declared.takeIf { it in EXTENSIONS }

        /**
         * Whether a file's declared type is one a PDF or image capture goes on with: a type the inbox takes, or none usable (the
         * bytes then decide). The in-app capture ([InboxAppCapture]) turns every other type away, text included.
         */
        internal fun takesFileType(declared: String): Boolean =
            fileMime(declared) != null ||
                declared.isEmpty() ||
                declared == "application/octet-stream" ||
                declared == "*/*" ||
                declared == "image/*"

        /** A file's type from its first bytes, for a sender that gave no usable one (the server checks them again). */
        internal fun sniff(
            head: ByteArray,
            count: Int,
        ): String? {
            fun starts(vararg bytes: Int) = count >= bytes.size && bytes.indices.all { head[it] == bytes[it].toByte() }
            if (starts('%'.code, 'P'.code, 'D'.code, 'F'.code, '-'.code)) return "application/pdf"
            if (starts(0xFF, 0xD8, 0xFF)) return "image/jpeg"
            if (starts(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) return "image/png"
            if (count >= 12 &&
                head[4] == 'f'.code.toByte() &&
                head[5] == 't'.code.toByte() &&
                head[6] == 'y'.code.toByte() &&
                head[7] == 'p'.code.toByte()
            ) {
                val brand = String(head, 8, 4, Charsets.ISO_8859_1)
                if (brand in HEIC_BRANDS) return "image/heic"
                if (brand in HEIF_BRANDS) return "image/heif"
            }
            return null
        }

        private val HEIC_BRANDS = setOf("heic", "heix", "hevc", "hevx", "heim", "heis", "hevm", "hevs")
        private val HEIF_BRANDS = setOf("mif1", "msf1")
    }
}

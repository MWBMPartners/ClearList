package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.network.inbox.InboxEnvelope
import com.mwbm.clearlist.core.network.inbox.InboxLimits
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import java.io.File
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The temporary copies the in-app capture makes (a picked file or photo, a camera page) before the outbox takes its own copy
 * (iOS `InboxCaptureTemp`, ServicesInboxAppCapture.swift). They live in the app's cache folder under these prefixes, so a sweep at
 * launch removes what an earlier run left and nothing else. iOS's two prefixes are `inbox-photo-` and `inbox-scan-`; Android adds
 * `inbox-file-` because a file picked from Files is lent as a content stream and copied here too, where iOS reads its URL in place.
 */
public object InboxCaptureTemp {
    public const val PHOTO: String = "inbox-photo-"
    public const val SCAN: String = "inbox-scan-"
    public const val FILE: String = "inbox-file-"
    public val prefixes: List<String> = listOf(PHOTO, SCAN, FILE)

    /** A new, unused path for a copy: [prefix], a random id and [extension]. */
    public fun newFile(
        directory: File,
        prefix: String,
        extension: String,
    ): File = File(directory, "$prefix${UUID.randomUUID()}.$extension")

    /** Over what the outbox takes (10 MB): known before anything is copied, read or written (iOS S2-22, P1-L6). */
    public fun isTooLarge(file: File): Boolean = file.length() > InboxOutbox.MAX_FILE_BYTES

    /** At launch no capture is running, so every leftover copy (a crash, a kill, an earlier build) goes, and nothing else. */
    public fun sweep(directory: File) {
        val names = directory.listFiles() ?: return
        for (file in names) {
            if (prefixes.any { file.name.startsWith(it) }) file.deleteRecursively()
        }
    }
}

/** One thing the person picked or took, as a file the capture can read: its [name] and the type the picker gave. */
public class InboxAppFile(
    public val file: File,
    public val name: String?,
    public val mimeType: String?,
)

/**
 * What an in-app capture saved and what it didn't (iOS `InboxIntentResult`, ServicesInboxIntentCapture.swift). [message] is one honest
 * line: "Saved on device" only when the outbox write happened, never "received" or "uploaded".
 */
public data class InboxAppResult(
    val report: InboxShareReport = InboxShareReport(),
    /** Smart filing is off: nothing was saved. */
    val smartFilingOff: Boolean = false,
    /** No signed-in account on this device: nothing was saved. */
    val unavailable: Boolean = false,
    /** Guest mode (sign-in skipped): Smart Inbox has no account to send to, so nothing was saved. */
    val signInRequired: Boolean = false,
) {
    val savedCount: Int get() = report.savedCount

    /** The result with what the caller already turned away (a picked file too large to copy, one that couldn't be read). */
    public fun plus(
        tooLarge: Int,
        failed: Int,
    ): InboxAppResult = copy(report = report.copy(tooLarge = report.tooLarge + tooLarge, failed = report.failed + failed))

    val message: String
        get() {
            if (smartFilingOff) return SMART_FILING_OFF
            if (signInRequired) return SIGN_IN
            if (unavailable) return UNAVAILABLE
            if (savedCount == 0) {
                if (report.tooLarge > 0) return TOO_LARGE
                if (report.unsupported > 0) return UNSUPPORTED
                return FAILED
            }
            var line = if (savedCount == 1) "Saved on device." else "Saved $savedCount items on device."
            line += " ClearList sends ${if (savedCount == 1) "it" else "them"} when it can."
            val missed = report.unsupported + report.tooLarge + report.skipped + report.failed
            if (missed > 0) line += " $missed not saved."
            return line
        }

    public companion object {
        public const val SMART_FILING_OFF: String = "Smart filing is off, so nothing was saved. Turn it on in ClearList Settings."
        public const val SIGN_IN: String = "Sign in to ClearList to use Smart Inbox. Nothing was saved."
        public const val UNAVAILABLE: String = "Couldn't save: open ClearList and sign in first. Nothing was saved."
        public const val TOO_LARGE: String = "Nothing saved: that file is too large (10 MB at most)."
        public const val UNSUPPORTED: String = "Nothing saved: ClearList takes text, links, PDFs and photos."
        public const val FAILED: String = "Couldn't save that. Nothing was saved."
    }
}

/**
 * What the in-app "Add" entry (Files, Photos, the camera) puts into the Smart Inbox (iOS `InboxAppCapture`): the share target's
 * path ([InboxShareCapture]: strip metadata, read the text on the device, hash, enqueue) with the contract's `android_app` channel,
 * and the upload asked for afterwards by the caller. A file the outbox would refuse is turned away before its text is read. Nothing
 * is logged: no names, URLs or text.
 *
 * Nothing is saved with smart filing off, with no account ([scope] null), or in guest mode.
 */
public class InboxAppCapture(
    private val outbox: InboxOutbox?,
    /** The signed-in account's scope, or null; "guest" is guest mode. */
    public val scope: () -> String?,
    private val smartFilingEnabled: () -> Boolean,
    /** Reads a PDF's or image's text on the device; null (or an empty read) saves the file without one. */
    private val sidecars: InboxSidecarReader? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val providerTimeout: Duration = PROVIDER_TIMEOUT,
    private val deadline: Duration = DEADLINE,
    /** Where the capture was started (V2). */
    private val origin: InboxEnvelope.Origin? = null,
    /** V2: codes in a photo are read on the device. */
    private val readCodes: Boolean = false,
    /** V2: the text of a picture is read in blocks ([InboxReadsBlocks]). */
    private val readBlocks: Boolean = false,
    /** Chosen beforehand when something is kept beside the capture (where its photo was taken). */
    private val captureId: UUID? = null,
    /** The words read from each file, for what is kept beside the capture. */
    private val onRead: ((String) -> Unit)? = null,
) {
    /** Saves [items] one at a time, all in one capture. Stops early when cancelled (the rest count as skipped). */
    public suspend fun save(items: List<InboxAppFile>): InboxAppResult {
        refusal()?.let { return it }
        val box = outbox!!
        val account = scope()!!
        var unsupported = 0
        var tooLarge = 0
        var skipped = 0
        val inputs = ArrayList<InboxShareInput>()
        for (item in items) {
            if (!currentCoroutineContext().isActive) {
                skipped += 1
                continue
            }
            if (!InboxShareCapture.takesFileType(InboxLimits.normalizeMime(item.mimeType))) {
                unsupported += 1
                continue
            }
            // The size is checked before the text is read: a file the outbox would refuse isn't worth reading.
            if (InboxCaptureTemp.isTooLarge(item.file)) {
                tooLarge += 1
                continue
            }
            inputs +=
                InboxShareInput.Stream(item.name ?: item.file.name, item.mimeType) { runCatching { item.file.inputStream() }.getOrNull() }
        }
        val report =
            InboxShareCapture(
                box,
                account,
                channel = InboxEnvelope.CHANNEL_APP,
                providerTimeout = providerTimeout,
                deadline = deadline,
                io = io,
                sidecars = sidecars,
                origin = origin,
                readCodes = readCodes,
                readBlocks = readBlocks,
                captureId = captureId ?: UUID.randomUUID(),
                onRead = onRead,
            ).capture(inputs)
        return InboxAppResult(
            report.copy(
                unsupported = report.unsupported + unsupported,
                tooLarge = report.tooLarge + tooLarge,
                skipped = report.skipped + skipped,
            ),
        )
    }

    /** What was pasted: a web address or some words, on the same terms as a file (V2; iOS `savePasted`). */
    public suspend fun savePasted(text: String): InboxAppResult {
        refusal()?.let { return it }
        val report =
            InboxShareCapture(outbox!!, scope()!!, channel = InboxEnvelope.CHANNEL_APP, io = io, origin = origin)
                .capture(listOf(InboxShareInput.Text(text)))
        return InboxAppResult(report)
    }

    /** Why nothing may be saved now, or null. */
    private fun refusal(): InboxAppResult? {
        if (!smartFilingEnabled()) return InboxAppResult(smartFilingOff = true)
        val account = scope()
        if (outbox == null || account == null) return InboxAppResult(unavailable = true)
        return if (account == GUEST_SCOPE) InboxAppResult(signInRequired = true) else null
    }

    public companion object {
        /** iOS `InboxOutbox.guestScope`. */
        public const val GUEST_SCOPE: String = "guest"

        /** A person is waiting on this and reads are on the device: more room than a share's 15 s and 25 s. */
        public val PROVIDER_TIMEOUT: Duration = 60.seconds
        public val DEADLINE: Duration = 180.seconds
    }
}

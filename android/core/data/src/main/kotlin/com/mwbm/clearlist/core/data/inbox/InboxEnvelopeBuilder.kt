package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.network.inbox.InboxEnvelope
import com.mwbm.clearlist.core.network.inbox.InboxFilePart
import com.mwbm.clearlist.core.network.inbox.InboxLimits
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/** An item the device can't send as it is, with the error code it fails with. */
public data class InboxRejection(
    val id: UUID,
    val code: String,
)

/** One HTTP request: an envelope, its file parts, and the outbox items it carries (iOS `InboxRequestPlan`). */
public class InboxRequestPlan(
    public val envelope: InboxEnvelope,
    public val files: List<InboxFilePart>,
    public val itemIds: List<UUID>,
    public val rejected: List<InboxRejection>,
) {
    public val captureId: String get() = envelope.captureId
}

/** Turns waiting outbox items into requests (iOS `InboxEnvelopeBuilder`, UtilitiesInboxMultipart.swift). */
public object InboxEnvelopeBuilder {
    /**
     * Groups waiting items into requests: one capture per request where it fits, at most 10 items, 30,000,000 file bytes and
     * ~56 KiB of envelope each. Item and capture ids come from the outbox, so every retry (and a replay after a crash) sends the
     * same ids.
     */
    public fun plans(
        items: List<InboxOutboxItem>,
        outbox: InboxOutbox,
        deviceId: UUID,
        now: Instant = Instant.now(),
        timeZone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): List<InboxRequestPlan> {
        val plans = ArrayList<InboxRequestPlan>()
        val groups =
            items
                .groupBy { it.captureId }
                .map { (id, group) -> id to group.sortedBy { it.createdAt } }
                .sortedBy { (_, group) -> group.firstOrNull()?.createdAt ?: now }
        for ((captureId, group) in groups) {
            var rejected = ArrayList<InboxRejection>()
            val prepared = ArrayList<Prepared>()
            for (item in group) {
                when (val result = envelopeItem(item, outbox)) {
                    is Built -> prepared.add(Prepared(item, result.item, result.file))
                    is Failure -> rejected.add(InboxRejection(item.id, result.code))
                }
            }
            val current = ArrayList<Prepared>()

            fun flush() {
                if (current.isEmpty()) return
                plans.add(plan(captureId, current.toList(), rejected, deviceId, now, timeZone, locale))
                rejected = ArrayList()
                current.clear()
            }
            for (entry in prepared) {
                if (current.isNotEmpty() && !fits(current + entry, captureId, deviceId, now, timeZone, locale)) flush()
                current.add(entry)
            }
            flush()
            if (prepared.isEmpty() && rejected.isNotEmpty()) {
                // Only rejects: still reported, with no request to send.
                plans.add(
                    InboxRequestPlan(
                        shell(captureId.toString(), group, deviceId, now, timeZone, locale, emptyList()),
                        emptyList(),
                        emptyList(),
                        rejected,
                    ),
                )
            }
        }
        return plans
    }

    private class Prepared(
        val item: InboxOutboxItem,
        val envelopeItem: InboxEnvelope.Item,
        val file: File?,
    )

    private sealed interface Result

    private class Built(
        val item: InboxEnvelope.Item,
        val file: File?,
    ) : Result

    private class Failure(
        val code: String,
    ) : Result

    private fun envelopeItem(
        item: InboxOutboxItem,
        outbox: InboxOutbox,
    ): Result {
        val id = item.id.toString()
        return when (item.kind) {
            InboxOutboxItem.Kind.URL -> {
                val url = item.url ?: return Failure("invalid_item")
                Built(InboxEnvelope.Item(itemId = id, kind = "url", url = url, title = item.title?.let(::clip500)), null)
            }
            InboxOutboxItem.Kind.TEXT -> {
                val payload = outbox.payloadFile(item)?.takeIf { it.exists() } ?: return Failure("payload_missing")
                val text = if (item.byteCount <= InboxLimits.MAX_INLINE_TEXT_BYTES) readText(payload) else null
                if (text != null && text.codePointCount(0, text.length) <= InboxLimits.MAX_TEXT_CHARACTERS) {
                    Built(InboxEnvelope.Item(itemId = id, kind = "text", text = text), null)
                } else {
                    fileItem(item, payload, id, "text.txt", "text/plain")
                }
            }
            InboxOutboxItem.Kind.FILE -> {
                val payload = outbox.payloadFile(item)?.takeIf { it.exists() } ?: return Failure("payload_missing")
                val mime = InboxLimits.normalizeMime(item.mimeType)
                val result = fileItem(item, payload, id, item.fileName ?: "file", mime)
                // The device's text for a PDF or image (DEV-12; iOS S2-07), when it fits the envelope: the server then skips the
                // image path. The page count goes whether or not the text does.
                if (result is Built && mime != "text/plain") {
                    val text = outbox.sidecarText(item)?.takeIf { InboxTextSidecar.fits(it) }
                    Built(result.item.copy(text = text, pages = item.pages), result.file)
                } else {
                    result
                }
            }
        }
    }

    private fun readText(file: File): String? =
        runCatching {
            Charsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(file.readBytes()))
                .toString()
        }.getOrNull()

    private fun fileItem(
        item: InboxOutboxItem,
        payload: File,
        id: String,
        name: String,
        mime: String,
    ): Result {
        if (mime !in InboxLimits.allowedMimes) return Failure("unsupported_type")
        if (item.byteCount < 1 || item.byteCount > InboxLimits.MAX_FILE_BYTES) return Failure("too_large")
        val sha = item.sha256 ?: return Failure("invalid_item")
        // `part` is assigned when the request is assembled.
        val envelopeItem =
            InboxEnvelope.Item(
                itemId = id,
                kind = "file",
                name = ServerBounds.text(name, 255),
                declaredMime = mime,
                byteSize = item.byteCount,
                sha256 = sha,
            )
        return Built(envelopeItem, payload)
    }

    private fun clip500(title: String): String? = ServerBounds.text(title, 500).ifEmpty { null }

    private fun fits(
        entries: List<Prepared>,
        captureId: UUID,
        deviceId: UUID,
        now: Instant,
        timeZone: ZoneId,
        locale: Locale,
    ): Boolean {
        if (entries.size > InboxLimits.MAX_ITEMS) return false
        val bytes = entries.sumOf { if (it.file == null) 0L else it.envelopeItem.byteSize ?: 0L }
        if (bytes > InboxLimits.MAX_REQUEST_FILE_BYTES) return false
        val shell = shell(captureId.toString(), entries.map { it.item }, deviceId, now, timeZone, locale, entries.map { it.envelopeItem })
        return shell.encoded().size <= InboxLimits.ENVELOPE_BUDGET_BYTES
    }

    private fun plan(
        captureId: UUID,
        entries: List<Prepared>,
        rejected: List<InboxRejection>,
        deviceId: UUID,
        now: Instant,
        timeZone: ZoneId,
        locale: Locale,
    ): InboxRequestPlan {
        val files = ArrayList<InboxFilePart>()
        val items = ArrayList<InboxEnvelope.Item>()
        for (entry in entries) {
            var envelopeItem = entry.envelopeItem
            if (entry.file != null) {
                val part = "file-${files.size}"
                envelopeItem = envelopeItem.copy(part = part)
                files.add(
                    InboxFilePart(
                        part,
                        entry.file,
                        envelopeItem.name ?: "file",
                        envelopeItem.declaredMime ?: "application/octet-stream",
                    ),
                )
            }
            items.add(envelopeItem)
        }
        val envelope = shell(captureId.toString(), entries.map { it.item }, deviceId, now, timeZone, locale, items)
        return InboxRequestPlan(envelope, files, entries.map { it.item.id }, rejected)
    }

    private fun shell(
        captureId: String,
        group: List<InboxOutboxItem>,
        deviceId: UUID,
        now: Instant,
        timeZone: ZoneId,
        locale: Locale,
        items: List<InboxEnvelope.Item>,
    ): InboxEnvelope {
        val captured = group.minOfOrNull { it.createdAt } ?: now
        return InboxEnvelope(
            captureId = captureId,
            channel = group.firstOrNull()?.channel ?: InboxEnvelope.CHANNEL_SHARE,
            deviceId = deviceId.toString(),
            capturedAt = timestamp(captured),
            timeZone = timeZone.id.take(64),
            locale = localeTag(locale),
            items = items,
            origin = group.firstOrNull()?.origin,
        )
    }

    /** `2026-12-18T09:30:00Z`: ISO 8601 with a zone and no fractional seconds. */
    public fun timestamp(date: Instant): String = Instant.ofEpochSecond(date.epochSecond).toString()

    /**
     * `en_GB`, or `fr`: the language and region only (the contract allows letters, digits, `_` and `-`). A region that isn't two
     * letters is left out; the old codes Java keeps for Hebrew, Indonesian and Yiddish are given as `he`, `id` and `yi`.
     */
    public fun localeTag(locale: Locale): String {
        val language =
            when (val code = locale.language) {
                "" -> "en"
                "iw" -> "he"
                "in" -> "id"
                "ji" -> "yi"
                else -> code
            }
        val region = locale.country
        return if (region.length == 2 && region.all { it in 'A'..'Z' || it in 'a'..'z' }) "${language}_$region" else language
    }
}

package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.network.LinkPreview
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant

/**
 * Link previews kept as files, one per link, in the app's cache folder (`context.cacheDir/link-previews`): iOS
 * `LinkPreviewCache` (ServicesLinkPreviewService.swift:113-192), same names and format. At most [MAX_ENTRIES] files
 * (the oldest by `fetchedAt` go first). The system may purge them; they're never backed up or synced, and not cleared
 * on sign-out (device data derived from public pages). The format:
 * `{"v":1,"link":"https://…","fetchedAt":<epoch s>,"preview":{…}}`. Blocking file I/O: call it off the main thread.
 */
public class LinkPreviewCache(
    private val directory: File,
) {
    @Serializable
    public data class Entry(
        val v: Int,
        val link: String,
        /** Whole seconds since 1970. */
        val fetchedAt: Long,
        val preview: LinkPreview,
    ) {
        public val fetchedInstant: Instant get() = Instant.ofEpochSecond(fetchedAt)

        public companion object {
            /** An entry fetched at [fetched] (whole seconds, as iOS stores `ServerBounds.epochSeconds`). */
            public fun of(
                link: String,
                fetched: Instant,
                preview: LinkPreview,
            ): Entry = Entry(VERSION, link, ServerBounds.epochSeconds(fetched), preview)
        }
    }

    public companion object {
        public const val VERSION: Int = 1
        public const val MAX_ENTRIES: Int = 300

        /** An entry is fresh for 7 days; a stale one still shows, and is refreshed. */
        public val FRESH_FOR: Duration = Duration.ofDays(7)

        /** Swift's `JSONEncoder` and `Codable`: absent optionals left out, unknown keys ignored. */
        private val json =
            Json {
                ignoreUnknownKeys = true
                explicitNulls = false
            }

        /** The file name's stem: the link's SHA-256 of its UTF-8, lowercase hex (ServicesLinkPreviewService.swift:149-152). */
        public fun key(link: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(link.toByteArray(Charsets.UTF_8))
            // Hex by hand: no locale's digits.
            return buildString(digest.size * 2) {
                for (byte in digest) {
                    append(HEX[(byte.toInt() shr 4) and 0xF])
                    append(HEX[byte.toInt() and 0xF])
                }
            }
        }

        private const val HEX = "0123456789abcdef"
    }

    public fun file(link: String): File = File(directory, key(link) + ".json")

    /** The stored entry for [link], null when there's none or it's unreadable (ServicesLinkPreviewService.swift:158-166). */
    public fun read(link: String): Entry? {
        val entry =
            try {
                json.decodeFromString(Entry.serializer(), file(link).readText(Charsets.UTF_8))
            } catch (_: IOException) {
                return null
            } catch (_: SerializationException) {
                return null
            } catch (_: IllegalArgumentException) {
                return null
            }
        if (entry.v != VERSION || entry.link != link) return null
        val preview = entry.preview.validated() ?: return null
        return entry.copy(preview = preview)
    }

    /** Writes [entry] atomically, then deletes the oldest files beyond [limit] (ServicesLinkPreviewService.swift:168-175). */
    public fun write(
        entry: Entry,
        limit: Int = MAX_ENTRIES,
    ) {
        try {
            directory.mkdirs()
            val target = file(entry.link)
            val temporary = File.createTempFile(target.name, ".tmp", directory)
            try {
                temporary.writeText(json.encodeToString(Entry.serializer(), entry), Charsets.UTF_8)
                if (!temporary.renameTo(target)) return
            } finally {
                temporary.delete()
            }
        } catch (_: IOException) {
            return
        }
        prune(limit)
    }

    /** Keeps the [limit] newest entries by `fetchedAt`; unreadable files go first (ServicesLinkPreviewService.swift:177-191). */
    public fun prune(limit: Int = MAX_ENTRIES) {
        val files = directory.listFiles { file -> file.extension == "json" } ?: return
        if (files.size <= limit) return
        val oldestFirst =
            files
                .map { file -> Triple(stamp(file), file.name, file) }
                .sortedWith(compareBy<Triple<Long, String, File>> { it.first }.thenBy { it.second })
        for ((_, _, file) in oldestFirst.take(files.size - limit)) file.delete()
    }

    private fun stamp(file: File): Long =
        try {
            ((json.parseToJsonElement(file.readText(Charsets.UTF_8)) as? JsonObject)?.get("fetchedAt") as? JsonPrimitive)
                ?.takeUnless { it.isString }
                ?.longOrNull ?: Long.MIN_VALUE
        } catch (_: IOException) {
            Long.MIN_VALUE
        } catch (_: SerializationException) {
            Long.MIN_VALUE
        }
}

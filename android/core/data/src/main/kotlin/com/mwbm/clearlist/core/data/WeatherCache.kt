package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.model.WeatherForecast
import com.mwbm.clearlist.core.network.WeatherMarkFetcher
import com.mwbm.clearlist.core.network.WeatherReply
import com.mwbm.clearlist.core.sync.SyncJson
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.time.Instant

/**
 * Forecasts kept as files in the app's cache folder (`context.cacheDir/weather`), one per request, and Apple's marks:
 * iOS `WeatherCache` (ServicesWeatherService.swift:378-471), same names and format. At most [MAX_ENTRIES] forecasts (the
 * oldest by `fetchedAt` go first; marks aren't counted). The system may purge them; they're never backed up or synced,
 * and not cleared on sign-out (device data derived from public answers). The format:
 * `{"v":1,"key":"…","fetchedAt":<epoch s>,"forecast":{…the reply…}}`; marks are `mark-<sha256 of the URL>.png`. Blocking
 * file I/O: call it off the main thread.
 */
public class WeatherCache(
    private val directory: File,
) {
    public data class Entry(
        val key: String,
        /** Whole seconds since 1970. */
        val fetchedAt: Long,
        val forecast: WeatherForecast,
    ) {
        public val fetchedInstant: Instant get() = Instant.ofEpochSecond(fetchedAt)

        public companion object {
            /** An entry fetched at [fetched] (whole seconds, as iOS stores `ServerBounds.epochSeconds`). */
            public fun of(
                key: String,
                fetched: Instant,
                forecast: WeatherForecast,
            ): Entry = Entry(key, ServerBounds.epochSeconds(fetched), forecast)
        }
    }

    public companion object {
        public const val VERSION: Int = 1
        public const val MAX_ENTRIES: Int = 100

        /** Lowercase hex SHA-256 of the UTF-8 (iOS `WeatherCache.hash`), as the link-preview cache names its files. */
        public fun hash(text: String): String = LinkPreviewCache.key(text)
    }

    public fun file(key: String): File = File(directory, hash(key) + ".json")

    public fun markFile(url: String): File = File(directory, "mark-" + hash(url) + ".png")

    /** The stored entry for [key], validated again (its attribution must still be Apple's), or null (:424-432). */
    public fun read(key: String): Entry? {
        val json = parse(file(key)) ?: return null
        if ((json["v"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull != VERSION) return null
        if ((json["key"] as? JsonPrimitive)?.takeIf { it.isString }?.content != key) return null
        val fetchedAt = (json["fetchedAt"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: return null
        val forecast = (json["forecast"] as? JsonObject)?.let(WeatherReply::forecast) ?: return null
        return Entry(key, fetchedAt, forecast)
    }

    /** Writes [entry] atomically, then deletes the oldest entries beyond [limit] (:434-441). */
    public fun write(
        entry: Entry,
        limit: Int = MAX_ENTRIES,
    ) {
        val json =
            buildJsonObject {
                put("v", VERSION)
                put("key", entry.key)
                put("fetchedAt", entry.fetchedAt)
                put("forecast", WeatherReply.json(entry.forecast))
            }
        if (!writeAtomically(file(entry.key), json.toString().toByteArray(Charsets.UTF_8))) return
        prune(limit)
    }

    /** Keeps the [limit] newest forecasts by `fetchedAt`; unreadable ones go first, then by name (:443-456). */
    public fun prune(limit: Int = MAX_ENTRIES) {
        val files = directory.listFiles { file -> file.extension == "json" } ?: return
        if (files.size <= limit) return
        val oldestFirst =
            files
                .map { file -> Triple(stamp(file), file.name, file) }
                .sortedWith(compareBy<Triple<Long, String, File>> { it.first }.thenBy { it.second })
        for ((_, _, file) in oldestFirst.take(files.size - limit)) file.delete()
    }

    /** A stored mark (a PNG of at most 256 KiB) and when it was written, or null (:458-465). */
    public fun readMark(url: String): Pair<ByteArray, Instant>? {
        val file = markFile(url)
        val bytes =
            try {
                file.readBytes()
            } catch (_: IOException) {
                return null
            }
        if (!WeatherMarkFetcher.isPng(bytes) || bytes.size > WeatherMarkFetcher.MAX_BYTES) return null
        return bytes to Instant.ofEpochMilli(file.lastModified())
    }

    public fun writeMark(
        bytes: ByteArray,
        url: String,
    ) {
        writeAtomically(markFile(url), bytes)
    }

    private fun writeAtomically(
        target: File,
        bytes: ByteArray,
    ): Boolean =
        try {
            directory.mkdirs()
            val temporary = File.createTempFile(target.name, ".tmp", directory)
            try {
                temporary.writeBytes(bytes)
                temporary.renameTo(target)
            } finally {
                temporary.delete()
            }
        } catch (_: IOException) {
            false
        }

    private fun parse(file: File): JsonObject? =
        try {
            SyncJson.parseToJsonElement(file.readText(Charsets.UTF_8)) as? JsonObject
        } catch (_: IOException) {
            null
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun stamp(file: File): Long =
        (parse(file)?.get("fetchedAt") as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: Long.MIN_VALUE
}

package com.mwbm.clearlist.core.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException

/**
 * Travel times kept on disk in the app's cache folder (`cacheDir/travel/travel-eta-v1.json`; iOS `TravelCache`,
 * ServicesTravelETA.swift:65-98): by cache key, 24 hours fresh, an hour for "no route", kept 7 days, at most 500, the oldest first
 * out. The system may purge it; it is never backed up or synced, and goes when the account is deleted. An entry with no
 * `seconds` is "no route". Blocking file I/O: [save] and [clear] belong off the main thread.
 */
public class TravelCache(
    private val directory: File?,
) {
    /** One answer; [storedAt] is whole seconds since 1970. */
    public data class Entry(
        val seconds: Long?,
        val meters: Long?,
        val storedAt: Long,
    )

    private val file: File? = directory?.let { File(it, FILE_NAME) }
    private val entries = LinkedHashMap<String, Entry>()

    init {
        if (file != null && file.isFile) {
            try {
                val json = Json.parseToJsonElement(file.readText()).jsonObject
                for ((key, value) in json) {
                    val row = value as? JsonObject ?: continue
                    val stored = (row["storedAt"] as? JsonPrimitive)?.longOrNull ?: continue
                    entries[key] =
                        Entry((row["seconds"] as? JsonPrimitive)?.longOrNull, (row["meters"] as? JsonPrimitive)?.longOrNull, stored)
                }
            } catch (_: Exception) {
                // A damaged file is a cold cache.
                entries.clear()
            }
        }
    }

    public fun entry(key: String): Entry? = entries[key]

    /** The newest entry with a time whose key starts with [prefix] (the same journey at another hour), for a greyed stand-in. */
    public fun latest(prefix: String): Entry? =
        entries.entries
            .filter { it.key.startsWith(prefix) && it.value.seconds != null }
            .maxByOrNull { it.value.storedAt }
            ?.value

    public fun isFresh(
        entry: Entry,
        nowSeconds: Long,
    ): Boolean = nowSeconds - entry.storedAt < if (entry.seconds == null) NO_ROUTE_FRESH_SECONDS else FRESH_SECONDS

    /** Stores an answer in memory ([seconds] null: no route), dropping what is older than 7 days and the oldest past 500. */
    public fun put(
        key: String,
        seconds: Long?,
        meters: Long?,
        nowSeconds: Long,
    ) {
        entries.remove(key)
        entries[key] = Entry(seconds, meters, nowSeconds)
        entries.values.removeAll { nowSeconds - it.storedAt >= KEEP_SECONDS }
        if (entries.size > MAX_ENTRIES) {
            val drop =
                entries.entries
                    .sortedBy { it.value.storedAt }
                    .take(entries.size - MAX_ENTRIES)
                    .map { it.key }
            for (old in drop) entries.remove(old)
        }
    }

    /** Writes the cache atomically. */
    public fun save() {
        val target = file ?: return
        val json =
            buildJsonObject {
                for ((key, entry) in entries) {
                    put(
                        key,
                        buildJsonObject {
                            entry.seconds?.let { put("seconds", it) }
                            entry.meters?.let { put("meters", it) }
                            put("storedAt", entry.storedAt)
                        },
                    )
                }
            }
        try {
            target.parentFile?.mkdirs()
            val temporary = File(target.parentFile, "$FILE_NAME.tmp")
            temporary.writeText(json.toString())
            if (!temporary.renameTo(target)) {
                target.delete()
                temporary.renameTo(target)
            }
        } catch (_: IOException) {
            // A cache: the next answer writes it again.
        }
    }

    /** Forgets everything, in memory and on disk. */
    public fun clear() {
        entries.clear()
        file?.delete()
    }

    public companion object {
        public const val FILE_NAME: String = "travel-eta-v1.json"
        public const val FRESH_SECONDS: Long = 24 * 3_600
        public const val NO_ROUTE_FRESH_SECONDS: Long = 3_600
        public const val KEEP_SECONDS: Long = 7 * 24 * 3_600
        public const val MAX_ENTRIES: Int = 500
    }
}

/**
 * The `eta` calls this device has sent in the last day, kept across process death (`cacheDir/travel/travel-eta-quota-v1.json`),
 * so the client's own limits of 100 an hour and 500 a day hold after a restart. Whole seconds, counted when sent.
 */
public class TravelQuota(
    directory: File?,
    private val perHour: Int = PER_HOUR,
    private val perDay: Int = PER_DAY,
) {
    private val file: File? = directory?.let { File(it, FILE_NAME) }
    private val sent = ArrayList<Long>()

    init {
        if (file != null && file.isFile) {
            try {
                Json.parseToJsonElement(file.readText()).jsonObject["sent"]?.let { array ->
                    (array as? kotlinx.serialization.json.JsonArray)?.forEach { (it as? JsonPrimitive)?.longOrNull?.let(sent::add) }
                }
            } catch (_: Exception) {
                sent.clear()
            }
        }
    }

    /** Milliseconds until the hour's and the day's counts both have room (0 when they do). */
    public fun waitMs(nowSeconds: Long): Long {
        sent.removeAll { it <= nowSeconds - DAY_SECONDS }
        return maxOf(wait(nowSeconds, HOUR_SECONDS, perHour), wait(nowSeconds, DAY_SECONDS, perDay)) * MILLIS
    }

    private fun wait(
        nowSeconds: Long,
        window: Long,
        limit: Int,
    ): Long {
        val recent = sent.filter { it > nowSeconds - window }.sorted()
        if (recent.size < limit) return 0
        return recent[recent.size - limit] + window - nowSeconds
    }

    public fun record(nowSeconds: Long) {
        sent.add(nowSeconds)
    }

    public fun save() {
        val target = file ?: return
        try {
            target.parentFile?.mkdirs()
            target.writeText(buildJsonObject { put("sent", kotlinx.serialization.json.JsonArray(sent.map(::JsonPrimitive))) }.toString())
        } catch (_: IOException) {
            // A count that can't be kept starts again from zero.
        }
    }

    public fun clear() {
        sent.clear()
        file?.delete()
    }

    public companion object {
        public const val FILE_NAME: String = "travel-eta-quota-v1.json"
        public const val PER_HOUR: Int = 100
        public const val PER_DAY: Int = 500
        private const val HOUR_SECONDS = 3_600L
        private const val DAY_SECONDS = 86_400L
        private const val MILLIS = 1_000L
    }
}

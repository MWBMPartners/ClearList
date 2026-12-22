package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.PlaceMatch
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.time.Instant
import java.util.UUID

/**
 * Where a photo taken with ClearList's camera was taken, until its item is written and for a month after, so a nearby place
 * can be matched to the words on it (iOS `CaptureLocationStore`). On this phone only.
 */
public class CaptureLocationStore(
    private val prefs: PreferenceStore,
    private val account: String,
) {
    @Serializable
    public data class Record(
        val captureId: String,
        /** The item the capture is proposed as, once its review has been shown. */
        val itemId: String? = null,
        val fix: PlaceMatch.Fix,
        val takenAt: Long,
        /** The words read on the photo by this phone, top to bottom. */
        val lines: List<String> = emptyList(),
    )

    private val key = KEY_PREFIX + account

    /** Never one older than [KEPT_DAYS], whether or not another photo has been taken since. */
    private fun load(now: Instant = Instant.now()): List<Record> {
        val oldest = now.epochSecond - KEPT_DAYS * 86_400L
        return prefs
            .getString(key)
            ?.let { runCatching { JSON.decodeFromString(SERIALIZER, it) }.getOrNull() }
            .orEmpty()
            .filter { it.takenAt > oldest }
    }

    private fun save(records: List<Record>) {
        if (records.isEmpty()) prefs.remove(key) else prefs.putString(key, JSON.encodeToString(SERIALIZER, records))
    }

    public fun add(
        record: Record,
        now: Instant = Instant.now(),
    ) {
        val trimmed = record.copy(lines = record.lines.take(MAX_LINES).map { it.take(MAX_LINE) })
        val kept = load(now).filter { it.captureId != record.captureId }
        save((kept + trimmed).takeLast(LIMIT))
    }

    public fun record(
        capture: String,
        now: Instant = Instant.now(),
    ): Record? = load(now).firstOrNull { it.captureId.equals(capture, ignoreCase = true) }

    public fun forItem(
        item: UUID,
        now: Instant = Instant.now(),
    ): Record? = load(now).firstOrNull { it.itemId == item.toString() }

    public fun link(
        capture: String,
        item: UUID,
        now: Instant = Instant.now(),
    ) {
        save(load(now).map { if (it.captureId.equals(capture, ignoreCase = true)) it.copy(itemId = item.toString()) else it })
    }

    public fun remove(
        capture: String,
        now: Instant = Instant.now(),
    ) {
        save(load(now).filterNot { it.captureId.equals(capture, ignoreCase = true) })
    }

    public companion object {
        /** The person's switch: off until they turn it on. */
        public const val SETTING: String = "clearlist.v2.captureLocation"
        public const val KEPT_DAYS: Int = 30
        public const val LIMIT: Int = 50
        private const val MAX_LINES = 40
        private const val MAX_LINE = 100
        private const val KEY_PREFIX = "clearlist.capturePlaces."
        private val JSON = Json { ignoreUnknownKeys = true }
        private val SERIALIZER = ListSerializer(Record.serializer())

        public fun isOn(prefs: PreferenceStore): Boolean = prefs.getString(SETTING) == "1"

        public fun setOn(
            prefs: PreferenceStore,
            on: Boolean,
        ) {
            if (on) prefs.putString(SETTING, "1") else prefs.remove(SETTING)
        }

        /** At launch: the old ones go from every account's store. */
        public fun prune(
            prefs: PreferenceStore,
            now: Instant = Instant.now(),
        ) {
            for (key in prefs.keys(KEY_PREFIX)) {
                val store = CaptureLocationStore(prefs, key.removePrefix(KEY_PREFIX))
                store.save(store.load(now))
            }
        }

        public fun forget(
            prefs: PreferenceStore,
            account: String,
        ): Unit = prefs.remove(KEY_PREFIX + account)
    }
}

/** A position read once, for a photo just taken, and places a map service knows near it. The platform implements both. */
public interface PhotoPlaces {
    /** Whether the app may read where the phone is, approximately or exactly. */
    public fun isAllowed(): Boolean

    /** One reading with its accuracy, or null. */
    public suspend fun reading(): PlaceMatch.Fix?

    /** Places called something like [name] around [near]: the name and that area go to the phone's map service. */
    public suspend fun search(
        name: String,
        near: PlaceMatch.Fix,
    ): List<NearbyPlace>
}

public data class NearbyPlace(
    val name: String,
    val address: String?,
    val lat: Double,
    val lon: Double,
)

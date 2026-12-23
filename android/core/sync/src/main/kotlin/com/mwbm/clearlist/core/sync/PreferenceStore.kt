package com.mwbm.clearlist.core.sync

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Small durable key-value storage for sync bookkeeping (iOS UserDefaults). The
 * app backs it with DataStore; tests use [InMemoryPreferenceStore]. Reads see
 * every write at once; writes may reach the disk a moment later.
 */
public interface PreferenceStore {
    public fun getString(key: String): String?

    public fun putString(
        key: String,
        value: String,
    )

    public fun remove(key: String)

    /** Every key starting with [prefix] (account deletion sweeps a scope's keys). */
    public fun keys(prefix: String): Set<String>

    /**
     * Returns once every write made so far is on disk, or throws when one
     * can't be. The engine waits for this before a request leaves the device,
     * so a journal entry is never lost to a crash after its request went out
     * (SYNC_SPEC §2.9). An in-memory store has nothing to wait for.
     */
    public suspend fun flush() {}
}

/** The JSON value at [key]; null when there's none, or it can't be read as [serializer]'s with [json]'s settings. */
public fun <T> PreferenceStore.json(
    key: String,
    serializer: KSerializer<T>,
    json: Json = Json,
): T? = getString(key)?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }

/** Keeps [value] at [key] as JSON; null removes the key. */
public fun <T> PreferenceStore.putJson(
    key: String,
    serializer: KSerializer<T>,
    value: T?,
    json: Json = Json,
) {
    if (value == null) remove(key) else putString(key, json.encodeToString(serializer, value))
}

/** A map by name in one preference, as iOS keeps it in `UserDefaults`; an empty one leaves no key. */
public class JsonMap<V>(
    private val prefs: PreferenceStore,
    private val key: String,
    value: KSerializer<V>,
    private val json: Json = Json,
    /** When set, only the newest so many stay, and the one just put is the newest. */
    private val limit: Int? = null,
) {
    private val serializer = MapSerializer(String.serializer(), value)

    public fun load(): Map<String, V> = prefs.json(key, serializer, json).orEmpty()

    public operator fun get(name: String): V? = load()[name]

    /** Keeps [value] under [name]; null takes the name out. */
    public fun put(
        name: String,
        value: V?,
    ) {
        val all = load()
        var next =
            if (value == null) {
                all - name
            } else if (limit == null) {
                all + (name to value)
            } else {
                (all - name) + (name to value)
            }
        if (limit != null) {
            next =
                next.entries
                    .toList()
                    .takeLast(limit)
                    .associate { it.toPair() }
        }
        prefs.putJson(key, serializer, next.ifEmpty { null }, json)
    }
}

public class InMemoryPreferenceStore : PreferenceStore {
    private val values = HashMap<String, String>()

    override fun getString(key: String): String? = values[key]

    override fun putString(
        key: String,
        value: String,
    ) {
        values[key] = value
    }

    override fun remove(key: String) {
        values.remove(key)
    }

    override fun keys(prefix: String): Set<String> = values.keys.filterTo(HashSet()) { it.startsWith(prefix) }
}

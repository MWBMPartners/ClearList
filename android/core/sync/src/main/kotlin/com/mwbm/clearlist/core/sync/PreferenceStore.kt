package com.mwbm.clearlist.core.sync

import kotlinx.serialization.KSerializer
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

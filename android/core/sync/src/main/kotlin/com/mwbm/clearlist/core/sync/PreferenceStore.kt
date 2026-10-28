package com.mwbm.clearlist.core.sync

/**
 * Small durable key-value storage for sync bookkeeping (iOS UserDefaults). The
 * app backs it with DataStore; tests use [InMemoryPreferenceStore].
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

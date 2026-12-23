package com.mwbm.clearlist.core.data.ask

import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.core.sync.json
import com.mwbm.clearlist.core.sync.putJson
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

/**
 * The approvals this device has applied, by the server's `key` (API_CONTRACT §17.4): one approval changes things once, however
 * often it is sent. Keys only, no words of the person's (iOS `AskAppliedLedger`, UtilitiesAskCards.swift).
 */
public class AskAppliedLedger(
    private val prefs: PreferenceStore,
    /** The account's scope. */
    private val scope: String,
) {
    private val name = KEY_PREFIX + scope.lowercase()
    private val serializer = ListSerializer(String.serializer())

    private fun keys(): List<String> = prefs.json(name, serializer).orEmpty()

    public fun contains(approval: String): Boolean = approval in keys()

    public fun record(approval: String) {
        if (contains(approval)) return
        prefs.putJson(name, serializer, (keys() + approval).takeLast(LIMIT))
    }

    /** For an approval that turned out to change nothing. */
    public fun remove(approval: String) {
        prefs.putJson(name, serializer, keys() - approval)
    }

    /** Once the keys are on disk. */
    public suspend fun flush(): Unit = prefs.flush()

    /** Account deletion: this account's keys go; another account's stay. */
    public fun forget(): Unit = prefs.remove(name)

    public companion object {
        public const val KEY_PREFIX: String = "clearlist.ask.applied."
        public const val LIMIT: Int = 200
    }
}

package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * The findings a person has dismissed, by id, on this device (iOS `InboxHeadsUpDismissals`, ViewsInboxHeadsUp.swift). A dismissed
 * heads-up never comes back for the same finding id; the oldest ids drop off past [LIMIT], so the list can't grow without end.
 */
public class InboxHeadsUpDismissals(
    private val prefs: PreferenceStore,
) {
    private val strings = ListSerializer(String.serializer())

    public fun all(): Set<String> = load().toSet()

    public fun dismiss(id: String) {
        val ids = load().filter { it != id } + id
        prefs.putString(KEY, Json.encodeToString(strings, ids.takeLast(LIMIT)))
    }

    /** [findings] without the ones dismissed. */
    public fun visible(findings: List<InboxFinding>): List<InboxFinding> {
        val hidden = all()
        return findings.filter { it.id !in hidden }
    }

    private fun load(): List<String> =
        prefs.getString(KEY)?.let { runCatching { Json.decodeFromString(strings, it) }.getOrNull() }.orEmpty()

    public companion object {
        public const val KEY: String = "inbox.headsUp.dismissed"
        public const val LIMIT: Int = 200
    }
}

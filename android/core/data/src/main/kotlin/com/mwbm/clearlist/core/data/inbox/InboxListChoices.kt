package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.util.UUID

/*
 * Which list a `list.add_items` action goes on (iOS `InboxListChoices` and `InboxListMatcher`, ServicesInboxApplierMore.swift; A-05).
 * The list the person picked is kept on this device against the action id (the row's question) and read only when the hint alone
 * can't decide.
 */

public class InboxListChoices(
    private val prefs: PreferenceStore,
) {
    private val map = MapSerializer(String.serializer(), String.serializer())

    private fun load(): Map<String, String> =
        prefs.getString(KEY)?.let { runCatching { Json.decodeFromString(map, it) }.getOrNull() } ?: emptyMap()

    private fun save(all: Map<String, String>) {
        if (all.isEmpty()) prefs.remove(KEY) else prefs.putString(KEY, Json.encodeToString(map, all))
    }

    public fun choice(action: UUID): UUID? = Ids.parse(load()[action.toString().lowercase()])

    public fun set(
        list: UUID,
        action: UUID,
    ): Unit = save(load() + (action.toString().lowercase() to list.toString().lowercase()))

    public fun clear(action: UUID): Unit = save(load() - action.toString().lowercase())

    public companion object {
        public const val KEY: String = "clearlist.inbox.listChoices"
    }
}

/** Where shopping items go: the picked list, else the one personal list the hint names, else nowhere yet. */
public object InboxListMatcher {
    public sealed interface Resolution {
        public data class Chosen(
            val list: ClearList,
        ) : Resolution

        /** No pick and no single list named: the review row asks. */
        public data object NeedsAnswer : Resolution
    }

    /** Personal everyday lists this account can add to (never a shared list, a trip, a template or another account's). */
    public fun candidates(
        lists: List<ClearList>,
        scope: String,
    ): List<ClearList> =
        lists
            .filter {
                it.isEverydayList &&
                    // A group root holds no items (D4): never a place to file into.
                    !it.isGroup &&
                    !it.isTemplate &&
                    !it.isSharedRemotely &&
                    !it.isItinerary &&
                    (it.backupAccountScope == null || it.backupAccountScope == ClearList.UNASSIGNED_SCOPE || it.backupAccountScope == scope)
            }.distinctBy { it.id }

    private fun named(
        hint: String?,
        lists: List<ClearList>,
    ): List<ClearList> {
        val words = hint?.let(InboxTripMatcher::normalizedWords)?.takeIf { it.isNotEmpty() } ?: return emptyList()
        return lists.filter { InboxTripMatcher.normalizedWords(it.name) == words }
    }

    public fun resolve(
        payload: InboxItemsPayload,
        lists: List<ClearList>,
        scope: String,
        choice: UUID?,
    ): Resolution {
        val all = candidates(lists, scope)
        if (choice != null) all.firstOrNull { it.id == choice }?.let { return Resolution.Chosen(it) }
        val matches = named(payload.listHint, all)
        return if (matches.size == 1) Resolution.Chosen(matches[0]) else Resolution.NeedsAnswer
    }

    /** The lists the question offers: the ones the hint names when several do, else every candidate, by name. */
    public fun options(
        payload: InboxItemsPayload,
        lists: List<ClearList>,
        scope: String,
    ): List<ClearList> {
        val all = candidates(lists, scope)
        val matches = named(payload.listHint, all)
        return (if (matches.size > 1) matches else all).sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    /** A name with case, accents, punctuation and spacing set aside: "Crème  fraîche" is "creme fraiche". */
    public fun folded(name: String): String = InboxTripMatcher.normalizedWords(name)
}

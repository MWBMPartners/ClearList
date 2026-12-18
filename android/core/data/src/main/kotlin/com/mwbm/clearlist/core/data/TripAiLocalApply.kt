package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.TripAiStamp
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.TripAiMode
import com.mwbm.clearlist.core.network.TripAiState
import com.mwbm.clearlist.core.network.TripAiSuggestionStatus
import com.mwbm.clearlist.core.sync.PreferenceStore
import java.time.DateTimeException
import java.time.ZoneId

/**
 * A local trip's accepted AI suggestions become plans on this device (AI trips A1; iOS `TripAILocalApply`,
 * ServicesTripAILocalApply.swift; API_CONTRACT §2.16 `accept`: "on a local trip no plan is written: a fresh item id per draft, for
 * the app to insert once"). The server never holds a local trip's plans, so the app inserts each accepted draft, through
 * [TripRepository.addAccepted], under the id the server returned.
 *
 * - ONCE. An applied ledger ([TripAiLedger]: the item ids already inserted, per account and trip) stops a plan the person deleted
 *   from coming back when the state still lists its draft as accepted (the server keeps accepted drafts 90 days), and stops a
 *   retried reply from inserting it twice.
 * - NEVER MOVES. Plans already on the trip keep their days and times; nothing is re-flowed.
 * - ONLY ACCEPTED. A draft that is suggested, discarded or superseded never becomes a plan.
 */
public class TripAiLocalApply(
    private val trips: TripRepository,
    private val store: SharedListStore,
    private val auth: AuthClient,
    private val prefs: PreferenceStore,
) {
    private val scope: String get() = auth.accountScope

    /**
     * Inserts the plan of each accepted draft of a local trip's [state] that isn't in [ledger] yet, on its stop, and adds its id
     * (lowercase) to [ledger]. Returns the plans inserted, in the state's order. A draft whose plan is already on a list of the trip
     * is only recorded; one whose stop is gone isn't (it can't be placed).
     */
    public suspend fun apply(
        state: TripAiState,
        ledger: MutableSet<String>,
    ): List<ListItem> {
        if (state.mode != TripAiMode.LOCAL) return emptyList()
        val lists = trips.tree(state.tripId)
        val stops = TripTree.index(lists)
        val held = lists.flatMap { store.items(it.id, scope) }.map { it.id }.toSet()
        val added = ArrayList<ListItem>()
        for (draft in state.suggestions) {
            if (draft.statusValue != TripAiSuggestionStatus.ACCEPTED) continue
            val itemId = draft.acceptedItemId ?: continue
            val key = TripAiStamp.lower(itemId)
            if (key in ledger) continue
            if (itemId in held) {
                ledger += key
                continue
            }
            val stop = stops[draft.listId]?.takeIf { it.isTripNode && (it.id == state.tripId || it.rootListId == state.tripId) } ?: continue
            val zone = zoneOf(draft.zone) ?: TripTree.zone(stop, lists)
            trips.addAccepted(draft, itemId, stop, zone)?.let {
                added += it
                ledger += key
            }
        }
        return added
    }

    /** [apply] with the account's ledger read from and written back to the preferences. */
    public suspend fun applyAndRecord(state: TripAiState): List<ListItem> {
        val account = scope
        if (account == ClearList.GUEST_SCOPE) return emptyList()
        val ledger = TripAiLedger.load(prefs, account, state.tripId).toMutableSet()
        val before = ledger.toSet()
        try {
            return apply(state, ledger)
        } finally {
            if (ledger != before) TripAiLedger.save(prefs, account, state.tripId, ledger)
        }
    }

    private fun zoneOf(id: String): ZoneId? =
        try {
            ZoneId.of(id)
        } catch (_: DateTimeException) {
            null
        }
}

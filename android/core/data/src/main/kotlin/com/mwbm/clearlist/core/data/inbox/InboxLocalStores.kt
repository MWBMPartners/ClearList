package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * What the applier keeps beyond lists, items and receipts (iOS `AppliedInboxOperation`, ModelsAppliedInboxOperation.swift; the
 * Room table is `applied_inbox_operations`, which the Wear toggle queue shares): which operations this device has applied, per
 * account scope. The Smart Inbox's scopes are `inbox:<account>` ([InboxApplier.markerScope]), so the companion queue's own prune,
 * which compares scopes exactly, never reaches them and an Undo still works after a relaunch (S1-M3).
 */
public interface InboxMarkers {
    public suspend fun has(
        accountScope: String,
        id: UUID,
    ): Boolean

    public suspend fun add(
        accountScope: String,
        id: UUID,
    )

    /** Every marker of [accountScope] (the account's data was removed). */
    public suspend fun removeAll(accountScope: String)
}

/** The recipes on this device, the ones the inbox makes included (iOS `Recipe` models; a recipe may belong to no list). */
public interface RecipeStore {
    public suspend fun all(): List<Recipe>

    public suspend fun recipe(id: UUID): Recipe?

    /** Stores [recipe] on no list, replacing the one with its id. */
    public suspend fun save(recipe: Recipe)

    public suspend fun delete(id: UUID)

    /**
     * Takes every recipe off its list, so deleting a list keeps its recipes: V2's library (docs/clearlist-v2/ARCHITECTURE.md
     * A6; iOS `RecipeLibrary.adopt`). For V2 only, when the app starts. One on a list [accountScope] can't see stays there:
     * away from it, nothing would say whose it is. Returns how many moved.
     */
    public suspend fun adopt(accountScope: String): Int
}

private val MAPS = MapSerializer(String.serializer(), MapSerializer(String.serializer(), String.serializer()))

/** A map by action id (lower case) in one preference, as iOS keeps it in `UserDefaults`. */
private class ActionMaps(
    private val prefs: PreferenceStore,
    private val key: String,
) {
    fun load(): Map<String, Map<String, String>> =
        prefs.getString(key)?.let { runCatching { Json.decodeFromString(MAPS, it) }.getOrNull() } ?: emptyMap()

    fun set(
        action: UUID,
        map: Map<String, String>,
    ) = prefs.putString(key, Json.encodeToString(MAPS, load() + (action.toString().lowercase() to map)))

    fun clear(action: UUID) {
        val rest = load() - action.toString().lowercase()
        if (rest.isEmpty()) prefs.remove(key) else prefs.putString(key, Json.encodeToString(MAPS, rest))
    }
}

/** What an applied action must still tell the server, per account (the apply succeeded; the ack didn't). */
public class InboxPendingAcks(
    prefs: PreferenceStore,
    public val scope: String,
) {
    private val maps = ActionMaps(prefs, key(scope))

    public fun applied(action: UUID): Map<String, String>? = maps.load()[action.toString().lowercase()]

    public fun set(
        applied: Map<String, String>,
        action: UUID,
    ): Unit = maps.set(action, applied)

    public fun clear(action: UUID): Unit = maps.clear(action)

    public companion object {
        private fun key(scope: String) = "clearlist.inbox.pendingAcks.$scope"

        public fun removeAll(
            scope: String,
            prefs: PreferenceStore,
        ): Unit = prefs.remove(key(scope))
    }
}

/**
 * The records this device itself inserted for each action, with their fingerprints, per account. Undo removes only these
 * (S1-L5): the server's `applied_ids` is a claim by another party and is only ever intersected with this. Kept after the
 * acknowledgement; dropped with the account.
 */
public class InboxAppliedLedger(
    prefs: PreferenceStore,
    public val scope: String,
) {
    private val maps = ActionMaps(prefs, key(scope))

    /** Null when this device never recorded the action (an earlier build, or applied elsewhere). */
    public fun recorded(action: UUID): Map<String, String>? = maps.load()[action.toString().lowercase()]

    public fun set(
        applied: Map<String, String>,
        action: UUID,
    ): Unit = maps.set(action, applied)

    public fun clear(action: UUID): Unit = maps.clear(action)

    public companion object {
        private fun key(scope: String) = "clearlist.inbox.appliedLedger.$scope"

        public fun removeAll(
            scope: String,
            prefs: PreferenceStore,
        ): Unit = prefs.remove(key(scope))
    }
}

/**
 * Where the person said an ambiguous booking belongs (the review sheet's question): one of this device's trips, or a new one
 * (iOS `InboxTripChoice`). Kept on this device against the action id; the applier reads it only when the trips alone can't decide.
 */
public sealed interface InboxTripChoice {
    public data class Trip(
        val id: UUID,
    ) : InboxTripChoice

    public data object NewTrip : InboxTripChoice

    public companion object {
        internal fun stored(choice: InboxTripChoice): String =
            when (choice) {
                is Trip -> choice.id.toString().lowercase()
                NewTrip -> "new"
            }

        internal fun read(stored: String): InboxTripChoice? =
            if (stored == "new") {
                NewTrip
            } else {
                com.mwbm.clearlist.core.common.Ids
                    .parse(stored)
                    ?.let(::Trip)
            }
    }
}

public class InboxTripChoices(
    private val prefs: PreferenceStore,
) {
    private fun load(): Map<String, String> =
        prefs
            .getString(
                KEY,
            )?.let { runCatching { Json.decodeFromString(MapSerializer(String.serializer(), String.serializer()), it) }.getOrNull() }
            ?: emptyMap()

    private fun save(all: Map<String, String>) {
        if (all.isEmpty()) {
            prefs.remove(KEY)
        } else {
            prefs.putString(KEY, Json.encodeToString(MapSerializer(String.serializer(), String.serializer()), all))
        }
    }

    public fun choice(action: UUID): InboxTripChoice? = load()[action.toString().lowercase()]?.let(InboxTripChoice::read)

    public fun set(
        choice: InboxTripChoice,
        action: UUID,
    ): Unit = save(load() + (action.toString().lowercase() to InboxTripChoice.stored(choice)))

    public fun clear(action: UUID): Unit = save(load() - action.toString().lowercase())

    public companion object {
        public const val KEY: String = "clearlist.inbox.tripChoices"
    }
}

package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.Pantry
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * The pantry, on this device only (ClearList V2; iOS `PantryStore`, ServicesPantryStore.swift): one JSON value for each
 * account, so it needs no server table. Signing out hides an account's entries, as it does its lists; deleting the account
 * removes them. Entries made while signed out move to the account that signs in.
 */
public class PantryStore(
    private val prefs: PreferenceStore,
    scope: String,
) {
    private val scope = scope.lowercase()
    private val name = KEY_PREFIX + this.scope

    @Serializable
    private data class Stored(
        val id: String,
        val name: String,
        val quantity: String = "",
        val day: String,
    )

    private val serializer = ListSerializer(Stored.serializer())

    private fun read(key: String): List<Pantry.Entry> =
        prefs
            .getString(key)
            ?.let { runCatching { Json.decodeFromString(serializer, it) }.getOrNull() }
            .orEmpty()
            .map { Pantry.Entry(it.id, it.name, it.quantity, it.day) }

    private fun write(entries: List<Pantry.Entry>) {
        if (entries.isEmpty()) {
            prefs.remove(name)
        } else {
            prefs.putString(name, Json.encodeToString(serializer, entries.map { Stored(it.id, it.name, it.quantity, it.day) }))
        }
    }

    public fun entries(): List<Pantry.Entry> {
        val guest = KEY_PREFIX + GUEST
        if (scope != GUEST && prefs.getString(guest) != null) {
            write(read(guest).fold(read(name)) { held, entry -> Pantry.saving(entry, held) })
            prefs.remove(guest)
        }
        return Pantry.sorted(read(name))
    }

    public fun save(entry: Pantry.Entry): Unit = write(Pantry.saving(entry, entries()))

    public fun remove(id: String): Unit = write(entries().filter { it.id != id })

    /** Account deletion: this account's entries go; another account's stay. */
    public fun forget(): Unit = prefs.remove(name)

    public companion object {
        public const val KEY_PREFIX: String = "clearlist.pantry."
        private const val GUEST = ClearList.GUEST_SCOPE
    }
}

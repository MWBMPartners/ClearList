package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.Pantry
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.core.sync.json
import com.mwbm.clearlist.core.sync.putJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.util.UUID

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
        val gone: Boolean = false,
    )

    private val serializer = ListSerializer(Stored.serializer())

    private fun read(key: String): List<Pantry.Entry> =
        prefs
            .json(key, serializer)
            .orEmpty()
            .map { Pantry.Entry(it.id, it.name, it.quantity, it.day, it.gone) }

    private fun write(entries: List<Pantry.Entry>) {
        val stored = entries.map { Stored(it.id, it.name, it.quantity, it.day, it.gone) }
        prefs.putJson(name, serializer, stored.ifEmpty { null })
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

    /** "Still have it" or "Used up", said today of something the app worked out. */
    public fun say(
        name: String,
        gone: Boolean,
        day: String,
    ): Unit = write(Pantry.saying(name, gone, day, UUID.randomUUID().toString(), entries()))

    public fun remove(id: String): Unit = write(entries().filter { it.id != id })

    /** Account deletion: this account's entries go; another account's stay. */
    public fun forget(): Unit = prefs.remove(name)

    public companion object {
        public const val KEY_PREFIX: String = "clearlist.pantry."
        private const val GUEST = ClearList.GUEST_SCOPE
    }
}

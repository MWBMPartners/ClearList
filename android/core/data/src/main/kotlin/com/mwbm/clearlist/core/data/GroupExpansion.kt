package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Which group cards are collapsed on Home, kept per device (docs/groups/DESIGN.md §5.3 1: "the state is saved per device").
 * A group is expanded until the person collapses it. The ids are kept as one comma-separated line.
 */
public class GroupExpansion(
    private val prefs: PreferenceStore = InMemoryPreferenceStore(),
) {
    private val state = MutableStateFlow(read())

    /** The groups collapsed now. */
    public val collapsed: StateFlow<Set<UUID>> get() = state.asStateFlow()

    /** Collapses [id] when it is open, opens it when it is collapsed. */
    public fun toggle(id: UUID) {
        val next = if (id in state.value) state.value - id else state.value + id
        state.value = next
        prefs.putString(KEY, next.joinToString(",") { it.toString() })
    }

    private fun read(): Set<UUID> =
        prefs
            .getString(KEY)
            .orEmpty()
            .split(',')
            .mapNotNull { runCatching { UUID.fromString(it.trim()) }.getOrNull() }
            .toSet()

    private companion object {
        const val KEY: String = "clearlist.groups.collapsed"
    }
}

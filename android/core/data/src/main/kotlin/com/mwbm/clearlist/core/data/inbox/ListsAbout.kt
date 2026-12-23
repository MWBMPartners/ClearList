package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.featureslogic.ListPurpose
import kotlinx.serialization.Serializable

/**
 * What a reading of the person's lists said each of them is for (ARCHITECTURE A12, "Reading the lists themselves"; iOS
 * `ListsAbout`, UtilitiesFilingMemory.swift). It exists only while they have that setting on, so turning it off, signing out
 * and deleting the account remove every word of it.
 */
@Serializable
public data class ListsAbout(
    val lists: Map<String, Entry> = emptyMap(),
    val stopped: Stop? = null,
) {
    @Serializable
    public data class Entry(
        /** The name it was read under: a list with another name now is read once more, and these words don't count for it. */
        val name: String,
        val words: List<String> = emptyList(),
        val reads: Int = 0,
        /** The person removed words of it: it isn't read again. */
        val isRemoved: Boolean = false,
        /** The day the server had no such list. It may be asked about again on a later one. */
        val missing: Int? = null,
    )

    /** Why the last round ended early, and the day. Nothing is asked again by itself that day. */
    @Serializable
    public data class Stop(
        val reason: String,
        val day: Int,
    )

    /** The words that count for a list, null when it wasn't read under this name. */
    public fun words(
        id: String,
        name: String,
    ): List<String>? = lists[id]?.takeIf { isSame(it.name, name) }?.words

    /** Whether a list is still to be read: once, again after a rename, and never once the person removed its words. */
    public fun wants(
        id: String,
        name: String,
        today: Int,
    ): Boolean {
        val entry = lists[id] ?: return true
        if (entry.isRemoved || entry.reads >= MAX_READS) return false
        return entry.missing?.let { it != today } ?: !isSame(entry.name, name)
    }

    /** [words]: what the reading said; null when it said nothing of the list. [missing]: the server had no such list. */
    public fun record(
        id: String,
        name: String,
        words: List<String>?,
        missing: Boolean,
        today: Int,
    ): ListsAbout {
        val entry = Entry(name, words.orEmpty().take(MAX_WORDS), (lists[id]?.reads ?: 0) + 1, missing = today.takeIf { missing })
        return copy(lists = lists + (id to entry))
    }

    public fun remove(
        word: String,
        id: String,
    ): ListsAbout = change(id) { it.copy(words = it.words - setOf(word), isRemoved = true) }

    public fun removeAll(id: String): ListsAbout = change(id) { it.copy(words = emptyList(), isRemoved = true) }

    /** Every word goes. The lists stay marked, so they aren't read again. */
    public fun cleared(): ListsAbout = copy(lists = lists.mapValues { (_, entry) -> entry.copy(words = emptyList(), isRemoved = true) })

    private fun change(
        id: String,
        body: (Entry) -> Entry,
    ): ListsAbout = lists[id]?.let { copy(lists = lists + (id to body(it))) } ?: this

    public companion object {
        public const val MAX_READS: Int = 3
        private const val MAX_WORDS = 6

        /** Capitals, accents and signs alone don't make another name. */
        private fun isSame(
            a: String,
            b: String,
        ): Boolean = a == b || ListPurpose.words(a).let { it.isNotEmpty() && it == ListPurpose.words(b) }
    }
}

package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.SwiftText

/**
 * What a person says they have at home (ClearList V2, BRIEF §2.7 and §3; iOS `Pantry`, UtilitiesPantry.swift). Every entry
 * is theirs, typed by hand, with the day they last noted it; the older that is, the less is claimed. It says nothing about
 * whether food is safe, and it never takes anything off a shopping list. The shared vectors are iOS's
 * ClearlistTests/PantryVectors.json.
 */
public object Pantry {
    public const val MAX_ENTRIES: Int = 500
    public const val MAX_NAME: Int = 200
    public const val MAX_QUANTITY: Int = 60

    public data class Entry(
        val id: String,
        val name: String,
        /** As the person wrote it ("500 g", "half a jar"); empty when they didn't. Never worked out or added up. */
        val quantity: String = "",
        /** The day they last said it was there, yyyy-MM-dd. */
        val day: String,
    )

    /** Trimmed and cut to length. Null without a name. */
    public fun entry(
        id: String,
        name: String,
        quantity: String,
        day: String,
    ): Entry? {
        fun cut(
            text: String,
            max: Int,
        ) = SwiftText.trimmed(RecipeDocument.prefix(SwiftText.trimmed(text), max))
        val kept = cut(name, MAX_NAME)
        return if (kept.isEmpty()) null else Entry(id, kept, cut(quantity, MAX_QUANTITY), day)
    }

    /** Changes the entry with that id, else adds it. A full pantry takes no more. */
    public fun saving(
        entry: Entry,
        entries: List<Entry>,
    ): List<Entry> =
        when {
            entries.any { it.id == entry.id } -> entries.map { if (it.id == entry.id) entry else it }
            entries.size < MAX_ENTRIES -> entries + entry
            else -> entries
        }

    /** By name. */
    public fun sorted(entries: List<Entry>): List<Entry> =
        entries.sortedWith(
            Comparator { a, b ->
                val x = listOf(Kitchen.key(a.name), a.name, a.id)
                val y = listOf(Kitchen.key(b.name), b.name, b.id)
                x.indices
                    .asSequence()
                    .map { utf8Order(x[it], y[it]) }
                    .firstOrNull { it != 0 } ?: 0
            },
        )

    private fun utf8Order(
        a: String,
        b: String,
    ): Int {
        val x = a.toByteArray()
        val y = b.toByteArray()
        for (i in 0 until minOf(x.size, y.size)) {
            val by = (x[i].toInt() and 0xff) - (y[i].toInt() and 0xff)
            if (by != 0) return by
        }
        return x.size - y.size
    }

    /** Days since it was noted; a day ahead of today counts as today. */
    public fun age(
        entry: Entry,
        today: String,
    ): Int = maxOf(0, HomeDays.between(entry.day, today) ?: 0)

    /** Noted long enough ago that it may well have been used. */
    public fun isOld(
        entry: Entry,
        today: String,
    ): Boolean = age(entry, today) > Kitchen.RECENT_DAYS

    /** By ingredient key, the most recently noted entry for each of [names] that has one. */
    public fun have(
        names: List<String>,
        entries: List<Entry>,
        today: String,
    ): Map<String, Entry> {
        val wanted = names.mapTo(HashSet()) { Kitchen.key(it) } - ""
        val result = LinkedHashMap<String, Entry>()
        for (entry in sorted(entries)) {
            val key = Kitchen.key(entry.name)
            if (key !in wanted) continue
            val held = result[key]
            if (held != null && age(held, today) <= age(entry, today)) continue
            result[key] = entry
        }
        return result
    }
}

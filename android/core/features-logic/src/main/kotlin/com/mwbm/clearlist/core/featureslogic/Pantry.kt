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
        /** The day they last said it was there, or that it had gone, yyyy-MM-dd. */
        val day: String,
        /** They said it was used up: kept so that what they bought before [day] isn't taken to be there. */
        val gone: Boolean = false,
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
    ): List<Entry> {
        // Back at home: that it had gone no longer holds.
        val kept = if (entry.gone) entries else entries.filterNot { it.gone && Kitchen.key(it.name) == Kitchen.key(entry.name) }
        return when {
            kept.any { it.id == entry.id } -> kept.map { if (it.id == entry.id) entry else it }
            kept.size < MAX_ENTRIES -> kept + entry
            else -> kept
        }
    }

    /** Says on [day] that something is there, or has gone, in place of anything said about it before. */
    public fun saying(
        name: String,
        gone: Boolean,
        day: String,
        id: String,
        entries: List<Entry>,
    ): List<Entry> {
        val said = entry(id, name, "", day) ?: return entries
        return saving(said.copy(gone = gone), entries.filterNot { Kitchen.key(it.name) == Kitchen.key(name) })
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

    internal fun utf8Order(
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
        for (entry in sorted(entries).filterNot { it.gone }) {
            val key = Kitchen.key(entry.name)
            if (key !in wanted) continue
            val held = result[key]
            if (held != null && age(held, today) <= age(entry, today)) continue
            result[key] = entry
        }
        return result
    }

    /** Under an entry's name, as iOS writes it; [AtHome.enough] says it. */
    public fun detail(
        entry: Entry,
        today: String,
    ): String {
        val noted = "noted " + Kitchen.age(age(entry, today)) + if (isOld(entry, today)) ", so it may be gone" else ""
        return if (entry.quantity.isEmpty()) noted.replaceFirstChar { it.uppercaseChar() } else "${entry.quantity} · $noted"
    }
}

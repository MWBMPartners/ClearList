package com.mwbm.clearlist.core.featureslogic

import kotlin.math.abs

/**
 * The trip hub's saved places (iOS `SavedPlaces`, UtilitiesSavedPlaces.swift; ClearList V2, BRIEF §2.8): the trip's ideas,
 * its plans with a place and its checklists' items with a place, each place once. Pure: cases in
 * ios/ClearlistTests/SavedPlaceVectors.json.
 */
public object SavedPlaces {
    /** How many the hub shows before "Show All". */
    public const val SHOWN: Int = 5

    /** About 100 metres, in degrees: two entries of one name this close are one place. */
    private const val NEAR = 0.001

    public data class Entry(
        val id: String,
        /** The item's own name: the title when it has no place. */
        val name: String,
        val placeName: String? = null,
        val lat: Double? = null,
        val lng: Double? = null,
        val mapsId: String? = null,
        /** The day it is planned on; null for an idea. */
        val day: String? = null,
        /** The checklist it is in; null on the trip and its stops. */
        val list: String? = null,
        val crossedOut: Boolean = false,
    )

    public data class Row(
        val id: String,
        val title: String,
        val day: String? = null,
        val list: String? = null,
    )

    private val SPACES = Regex("[\\s\\p{Z}]+")

    /**
     * One row a place, standing for it: a plan on a day before an idea before a checklist item, the earliest day first.
     * Shown: what is on no day (ideas, then lists) before what is, then by day and name. Crossed-out entries are left out.
     */
    public fun rows(entries: List<Entry>): List<Row> {
        val ranked =
            entries
                .filter { !it.crossedOut }
                .sortedWith(compareBy<Entry>({ rank(it) }, { it.day.orEmpty() }, { key(it) }, { it.id }))
        val kept = mutableListOf<Entry>()
        ranked.forEach { entry -> if (kept.none { same(it, entry) }) kept += entry }
        return kept
            .sortedWith(compareBy<Entry>({ position(it) }, { it.day.orEmpty() }, { rank(it) }, { key(it) }, { it.id }))
            .map { Row(it.id, title(it), it.day.takeIf { _ -> it.list == null }, it.list) }
    }

    private fun rank(entry: Entry): Int =
        when {
            entry.list != null -> 2
            entry.day != null -> 0
            else -> 1
        }

    private fun position(entry: Entry): Int = if (rank(entry) == 0) 1 else 0

    private fun title(entry: Entry): String = entry.placeName?.takeIf { it.isNotEmpty() } ?: entry.name

    /** The title as compared: lower case, single spaces. */
    private fun key(entry: Entry): String =
        title(entry)
            .lowercase()
            .split(SPACES)
            .filter { it.isNotEmpty() }
            .joinToString(" ")

    private fun same(
        a: Entry,
        b: Entry,
    ): Boolean {
        if (!a.mapsId.isNullOrEmpty() && a.mapsId == b.mapsId) return true
        if (key(a) != key(b)) return false
        if (a.lat == null || a.lng == null || b.lat == null || b.lng == null) return true
        return abs(a.lat - b.lat) <= NEAR && abs(a.lng - b.lng) <= NEAR
    }
}

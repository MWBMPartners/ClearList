package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.Serializable
import kotlin.math.abs

/**
 * Which place a photographed sign belongs to (ClearList V2 A12): from the words read on it, where the camera was, and what a
 * search nearby found. A place is matched only when its whole name is on the sign and it stands where the photo was just taken,
 * with nothing else close to it. Everything else is a choice for the person, or no answer. Where the camera was is never the
 * place by itself. iOS UtilitiesPlaceMatch.swift, with the same answers on ios/ClearlistTests/PlaceMatchVectors.json. Pure.
 *
 * How to call it: `PlaceMatch.match(sign, results)`, with the lines as they were read, top to bottom, and `results` from a map
 * search near the camera.
 * - matched: save that place as `checked`: two sources agree.
 * - choose: show `options`, best first, with `reason`; the person picks one, drops a pin or leaves it.
 * - unknown: say `reason`; offer the pin.
 *
 * Where the camera was goes in the place with the role `taken`, whatever the answer. Cost: O(results × lines), both bounded.
 */
public object PlaceMatch {
    /** A position less exact than this says which part of town, not which door. */
    public const val MAX_ACCURACY: Int = 100

    /** A sign is read from across the street, and the map's point is somewhere in the building. */
    public const val REACH: Int = 60

    /** Between the position and the photo. */
    public const val MAX_AGE: Int = 120

    /** Another place with the name this near means the name isn't enough. */
    public const val BRANCH_REACH: Int = 1000
    public const val MAX_OPTIONS: Int = 3
    private const val MAX_LINES = 40
    private const val MAX_RESULTS = 50

    @Serializable
    public data class Fix(
        val lat: Double,
        val lon: Double,
        /** In metres. */
        val accuracy: Double,
        /** Seconds since 1970. */
        val at: Long,
    )

    @Serializable
    public data class Sign(
        val lines: List<String>,
        /** Where the camera was, if the person lets ClearList know. */
        val fix: Fix? = null,
        /** Seconds since 1970; null when the photo doesn't say. */
        val takenAt: Long? = null,
        /** Taken with ClearList's camera, not from the library or another app. */
        val isCamera: Boolean,
        /** The words are about something at a time or place of its own: a poster on the wall of another place. */
        val isPoster: Boolean,
    )

    /** A place a map search found. */
    @Serializable
    public data class Found(
        val id: String,
        val name: String,
        val aliases: List<String> = emptyList(),
        val lat: Double,
        val lon: Double,
    )

    @Serializable
    public data class Option(
        val id: String,
        /** From the camera, in metres; null when either position is missing. */
        val meters: Long? = null,
    )

    @Serializable
    public data class Answer(
        /** matched, choose or unknown. */
        val verdict: String,
        /**
         * matched: `nameAndDistance`. unknown: `noWords`, or `noName` (nothing found has the words' name). choose, the first that
         * holds: `poster`, `imported`, `noPosition`, `oldPosition`, `poorAccuracy`, `partName` (only a part of the name is on
         * the sign), `tooFar`, `branches` (another with the same name is near) or `severalNames` (another
         * name on the sign is near too).
         */
        val reason: String,
        /** matched: that place. choose: best first, at most [MAX_OPTIONS]. */
        val options: List<Option>,
    )

    private class Candidate(
        val id: String,
        val names: List<List<String>>,
        val strength: Int,
        val meters: Long?,
    )

    public fun match(
        sign: Sign,
        results: List<Found>,
    ): Answer {
        val lines =
            sign.lines
                .asSequence()
                .map(::name)
                .filter { it.isNotEmpty() }
                .take(MAX_LINES)
                .toList()
        if (lines.none(::isTelling)) return Answer("unknown", "noWords", emptyList())
        // A name may run over two or three lines.
        val spans =
            lines.indices.flatMap { first ->
                (first until minOf(first + 3, lines.size)).map { lines.subList(first, it + 1).flatten() }
            }
        val whole = spans.toSet()
        val camera = sign.fix?.let { point(it.lat, it.lon) }
        val candidates =
            results.take(MAX_RESULTS).filter { it.id.isNotEmpty() }.distinctBy { it.id }.map { place ->
                val names = (listOf(place.name) + place.aliases).map(::name).filter(::isTelling)
                val there = point(place.lat, place.lon)
                Candidate(
                    place.id,
                    names,
                    names.maxOfOrNull { strength(it, whole, spans, lines) } ?: 0,
                    if (camera != null && there != null) TravelEstimate.meters(camera, there) else null,
                )
            }
        val ranked =
            candidates
                .filter { it.strength > 0 }
                .sortedWith(
                    compareByDescending<Candidate> { it.strength }.thenBy { it.meters ?: Long.MAX_VALUE }.thenBy(codePointOrder) { it.id },
                )
        val best = ranked.firstOrNull() ?: return Answer("unknown", "noName", emptyList())

        fun branches(): Boolean =
            candidates.any { other ->
                other.id != best.id &&
                    (other.meters ?: 0) <= BRANCH_REACH &&
                    other.names.any { theirs -> best.names.any { it in whole && theirs.containsAll(it) } }
            }
        val fix = sign.fix
        val near = best.meters
        val reason =
            when {
                sign.isPoster -> "poster"
                !sign.isCamera -> "imported"
                fix == null || near == null -> "noPosition"
                sign.takenAt == null || abs(sign.takenAt.toDouble() - fix.at.toDouble()) > MAX_AGE -> "oldPosition"
                !(fix.accuracy > 0 && fix.accuracy <= MAX_ACCURACY) -> "poorAccuracy"
                best.strength < 3 -> "partName"
                near > fix.accuracy.toInt() + REACH -> "tooFar"
                branches() -> "branches"
                ranked.drop(1).any { it.strength == 3 && (it.meters ?: 0) <= BRANCH_REACH } -> "severalNames"
                else -> null
            }
        val options = ranked.map { Option(it.id, it.meters) }
        if (reason == null) return Answer("matched", "nameAndDistance", options.take(1))
        return Answer("choose", reason, options.take(MAX_OPTIONS))
    }

    /** 3: the whole name is a line, or lines, of the sign. 2: a line has it among other words. 1: a line is how it begins. */
    private fun strength(
        name: List<String>,
        whole: Set<List<String>>,
        spans: List<List<String>>,
        lines: List<List<String>>,
    ): Int =
        when {
            name in whole -> 3
            spans.any { it.containsAll(name) } -> 2
            lines.any { isTelling(it) && name.take(it.size) == it } -> 1
            else -> 0
        }

    /**
     * The words of a name as they are written: "Boot" and "Boots" are two places. Only "the", "and" and apostrophes go, which a
     * sign often leaves out.
     */
    private fun name(text: String): List<String> =
        BookingShape.words(text.filter { it !in "'\u2018\u2019\u02BC" }).split(" ").filter { it.isNotEmpty() && it != "the" && it != "and" }

    /** More than a letter or a number: a house number or a year on a wall names nothing. */
    private fun isTelling(words: List<String>): Boolean {
        val letters =
            words
                .joinToString("")
                .codePoints()
                .filter(Character::isAlphabetic)
                .toArray()
        return letters.size >= (if (letters.all { it < 0x80 }) 3 else 2)
    }

    private fun point(
        lat: Double,
        lon: Double,
    ): TravelPoint? {
        // 0, 0 is what a missing position turns into.
        if (!(abs(lat) <= 90 && abs(lon) <= 180) || (lat == 0.0 && lon == 0.0)) return null
        return TravelPoint(lat, lon)
    }
}

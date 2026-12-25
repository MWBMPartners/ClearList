package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.Serializable

// What a person's own filing has in common, so ClearList can offer to do it for them: not "always do this" after one thing,
// which doesn't say whether it went there as a T-shirt, as clothes or as something from that shop, but an offer once several in
// a row have shown it (iOS `FilingPatterns`, UtilitiesFilingPatterns.swift; the same answers on
// supabase/tests/filing-pattern-vectors.json).
//
// A pattern is as narrow as what it was learned from: five T-shirts all from one shop say nothing of another shop's, five from
// three shops say the shop doesn't matter. Nothing is filed by a pattern the person hasn't said yes to, and one they correct is
// forgotten. Pure.

/** Something the person put somewhere themselves. */
@Serializable
public data class PlacedThing(
    /** The inbox action it was, so a move or an undo finds it. */
    val id: String,
    val thing: FiledThing,
    /** "list:<id>". Empty where ClearList filed it by itself and the person took it back: not there. */
    val place: String,
)

/** What things have in common: each part that is set must fit. */
@Serializable
public data class FilingPattern(
    val kind: String? = null,
    val group: String? = null,
    val by: String? = null,
    val who: String? = null,
    val under: String? = null,
    /** A word of their names, only where nothing else tells two lists apart. */
    val word: String? = null,
) {
    /** How much it says of a thing, the narrower the more. */
    val detail: Int
        get() =
            (if (kind == null) 0 else 3) + (if (group == null) 0 else 1) + (if (by == null) 0 else 2) +
                (if (who == null) 0 else 1) + (if (under == null) 0 else 1) + (if (word == null) 0 else 1)

    public fun fits(thing: FiledThing): Boolean =
        (kind == null || isOne(kind, thing.kind)) &&
            (group == null || group == thing.group) &&
            (who == null || who == thing.who) &&
            (by == null || has(thing.by, by)) &&
            (under == null || thing.under.any { isOne(it, under) }) &&
            (word == null || word in thing.words)

    /** "T-Shirt from Abercrombie & Fitch", for the person to say yes or no to. */
    public fun words(kinds: ThingKinds): String {
        var said = kind ?: group?.let { kinds.labels[it] } ?: "Anything"
        said +=
            when (who) {
                "men" -> " for men"
                "women" -> " for women"
                "kids" -> " for children"
                "baby" -> " for babies"
                else -> ""
            }
        if (by != null) said += " from $by"
        if (under != null) said += " about “$under”"
        if (word != null) said += " with “$word” in the name"
        return said
    }

    public companion object {
        internal fun isOne(
            a: String?,
            b: String?,
        ): Boolean = a != null && b != null && (a == b || ThingKinds.phrase(a) == ThingKinds.phrase(b))

        internal fun has(
            names: List<String>,
            name: String,
        ): Boolean {
            val key = ThingKinds.key(name)
            return names.any { ThingKinds.isSame(ThingKinds.key(it), key) }
        }
    }
}

/** A pattern the person said yes to. */
@Serializable
public data class AgreedPattern(
    val id: String,
    val pattern: FilingPattern,
    val place: String,
    /** The list was already shared then: only so may anything be put on a shared one by itself. */
    val shared: Boolean,
)

/** One the person said "Not Now" to, and how many it had then. */
@Serializable
public data class RefusedPattern(
    val pattern: FilingPattern,
    val place: String,
    val run: Int,
)

public object FilingPatterns {
    /** This many in a row, with nothing like them ever put elsewhere, before anything is offered. */
    public const val ENOUGH: Int = 5

    /** The same after some went elsewhere: they may have changed their mind. */
    public const val ENOUGH_AFTER_OTHERS: Int = 8

    /** As few as this already say what to suggest, whatever went before. */
    public const val HINT: Int = 2
    public const val MOST: Int = 300

    @Serializable
    public data class Found(
        val pattern: FilingPattern,
        val place: String,
        /** How many in a row. */
        val run: Int,
    )

    /**
     * What [thing] shares with the last things put in one place. [placed]: newest last. Null while they don't agree, or while
     * there are fewer than [needed].
     */
    public fun found(
        thing: FiledThing,
        placed: List<PlacedThing>,
        needed: Int = ENOUGH,
    ): Found? {
        if (thing.isEmpty) return null
        val newest = placed.asReversed()
        var best: Found? = null

        // The one most things showed, then the one that says more, but what it is before what it would be kept under. A word is
        // the last resort.
        val rank =
            compareBy<Found>(
                { if (it.pattern.word == null) 1 else 0 },
                { it.run },
                { if (it.pattern.under == null || (it.pattern.kind == null && it.pattern.group == null)) 1 else 0 },
                { it.pattern.detail },
            )

        // The run a pattern has, unless it is mixed or wider than what it was learned from.
        fun look(pattern: FilingPattern) {
            val alike = newest.filter { pattern.fits(it.thing) }
            val first = alike.firstOrNull()?.takeIf { it.place.isNotEmpty() } ?: return
            val run = alike.takeWhile { it.place == first.place }
            if (run.size < needed || !(run.size == alike.size || needed < ENOUGH || run.size >= ENOUGH_AFTER_OTHERS)) return
            val most = maxOf(2, run.size - 1)

            // All but one at most have it, so the pattern has to say it too.
            fun shared(value: (FiledThing) -> String?): Boolean =
                (
                    run
                        .mapNotNull { value(it.thing) }
                        .groupingBy { it }
                        .eachCount()
                        .values
                        .maxOrNull() ?: 0
                ) >= most
            if (pattern.kind == null && shared { it.kind?.let(ThingKinds::phrase) }) return
            if (pattern.kind == null && pattern.group == null && shared { it.group }) return
            if (pattern.who == null && shared { it.who }) return
            if (pattern.by == null &&
                run.take(2).flatMap { it.thing.by }.any { name -> run.count { FilingPattern.has(it.thing.by, name) } >= most }
            ) {
                return
            }
            val found = Found(pattern, first.place, run.size)
            if (best.let { it == null || rank.compare(found, it) > 0 }) best = found
        }
        val kinds =
            listOf(thing.kind to null, null to thing.group, null to null)
                .filter { it.first != null || it.second != null || it == (null to null) }
        for ((kind, group) in kinds) {
            for (by in listOf<String?>(null) + thing.by) {
                for (who in if (thing.who == null) listOf(null) else listOf(null, thing.who)) {
                    for (under in listOf<String?>(null) + thing.under) {
                        val pattern = FilingPattern(kind, group, by, who, under)
                        if (kind == null && group == null && by == null && under == null) continue
                        look(pattern)
                        if ((kind != null || group != null) && under == null) {
                            for (word in thing.words) look(pattern.copy(word = word))
                        }
                    }
                }
            }
        }
        return best
    }

    /**
     * Where a thing goes by itself: the narrowest pattern the person agreed to that fits it. Null when none does, when two as
     * narrow disagree, or when what else is known of the thing always went elsewhere.
     */
    public fun place(
        thing: FiledThing,
        agreed: List<AgreedPattern>,
        placed: List<PlacedThing>,
    ): AgreedPattern? {
        val fitting = agreed.filter { it.pattern.fits(thing) }
        val detail = fitting.maxOfOrNull { it.pattern.detail } ?: return null
        val narrowest = fitting.filter { it.pattern.detail == detail }
        val one = narrowest.first()
        if (narrowest.any { it.place != one.place }) return null
        val pattern = one.pattern
        val others = mutableListOf<FilingPattern>()
        if (pattern.kind == null && thing.kind != null) others += FilingPattern(kind = thing.kind)
        if (pattern.by == null) others += thing.by.map { FilingPattern(by = it) }
        if (pattern.who == null && thing.who != null) others += FilingPattern(group = thing.group, who = thing.who)
        for (other in others) {
            val alike = placed.filter { other.fits(it.thing) }
            if (alike.size >= HINT && alike.none { it.place == one.place }) return null
        }
        return one
    }
}

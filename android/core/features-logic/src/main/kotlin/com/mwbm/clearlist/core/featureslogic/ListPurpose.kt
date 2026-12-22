package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.Serializable

// What each of a person's lists is for, worked out on the device from its name, a purpose they may write, what is in it and
// what they chose it for; and which lists a capture of any kind fits (ClearList V2 A12). iOS UtilitiesListPurpose.swift, with
// the same answers on ios/ClearlistTests/ListPurposeVectors.json. No name of a list or kind of thing is written here: a list
// wins by its contents and past choices. Nothing is sent anywhere. Pure.
//
// How to call it:
//   ListPurpose.profile(…)            one list's profile. Keep it on the device; make it again when the list is renamed, its
//                                     purpose or items change, and drop it when the list goes. Leave out locked items
//   CaptureMeaning.of(facts, title)   what the reading understood
//   DestinationSuggest.suggest(…)     with `capture` set: where to save it, best first, with the reason and what was checked
//   MeaningLearning.record / undo / correct    after the person chooses, takes it back or moves it; keep the state per account
//   RelatedCluster.find(…)            kept items that may deserve a list of their own: one suggestion, or none
// Cost, for L lists, I items and a capture of T words: profiles O(words in I), made once and then one list at a time; each
// suggestion O(L × 80 + T), since a profile has at most MAX_TERMS words and its name and purpose; clusters O(words in I).

/** An item as far as filing cares. */
@Serializable
public data class PurposeItem(
    val title: String,
    val type: String? = null,
    val concepts: List<String> = emptyList(),
    /** The person chose this list for it, not only typed it there. */
    val chosen: Boolean = false,
)

/** What one list is about. Bounded, and only for this device. */
@Serializable
public data class ListProfile(
    /** The list's id, as in [DestinationContainer]. */
    val id: String,
    val name: List<String>,
    val purpose: List<String>,
    /** The words most items share first, at most [ListPurpose.MAX_TERMS]. */
    val terms: List<Term>,
) {
    @Serializable
    public data class Term(
        val word: String,
        /** How many items have it, and how many of those the person chose the list for. */
        val items: Int,
        val chosen: Int,
    )
}

/** What was understood of a capture. Each part is judged by itself and never averaged with another. */
@Serializable
public data class CaptureMeaning(
    val title: String? = null,
    val type: String? = null,
    val concepts: List<String> = emptyList(),
    /** The strongest way any of its details is known: an [ItemFacts.Basis] word. */
    val evidence: String = "guessed",
    /** It is booked, not only of interest: then a date in it belongs in the calendar. */
    val confirmed: Boolean = false,
) {
    /** What it is was said in enough words to go on. */
    public val isClear: Boolean get() = ListPurpose.words(type).isNotEmpty() && concepts.size >= 2

    public companion object {
        public fun of(
            facts: ItemFacts,
            title: String?,
        ): CaptureMeaning {
            val known =
                facts.fields.mapNotNull { it.basis } + facts.dates.mapNotNull { it.basis } +
                    facts.places.filter { it.role != ItemFacts.PlaceRole.TAKEN }.mapNotNull { it.basis }
            return CaptureMeaning(
                title,
                facts.type,
                facts.concepts,
                (known.maxOrNull() ?: ItemFacts.Basis.GUESSED).raw,
                facts.status?.value == ItemFacts.Status.CONFIRMED && facts.status.basis?.isFirm == true,
            )
        }
    }
}

/** Where things like this go, as the person wrote it or accepted it. */
public data class FilingRule(
    /** written or accepted. */
    val origin: String,
    /** Every one of these that is there must hold; a rule with none never does. */
    val type: String? = null,
    val concepts: List<String>? = null,
    val sender: String? = null,
    val target: Destination,
    /** "YYYY-MM-DD", the last day it holds. */
    val until: String? = null,
)

/** Everything filing by meaning goes on, beside what [DestinationInput] has. */
public data class CaptureContext(
    val meaning: CaptureMeaning,
    /** The list or trip the person was in when they began. */
    val startedIn: Destination? = null,
    val rules: List<FilingRule> = emptyList(),
    /** Where something it certainly belongs with is: the same booking reference, not a likeness. */
    val related: Destination? = null,
    val profiles: List<ListProfile> = emptyList(),
    val account: String? = null,
    val learned: MeaningLearningState? = null,
)

/** Why the first suggestion may or may not be chosen for the person. Each is its own question. */
public data class DestinationCheck(
    /** clear or thin. */
    val understanding: String,
    /** The meaning's `evidence`. */
    val evidence: String,
    /** started, rule, related, learned, strong, close (another fits as well), weak or none. */
    val match: String,
    /** none, shared (others would see it), or gone (where it was started, or a rule's own place, can't take it now). */
    val risk: String,
)

public object ListPurpose {
    public const val MAX_TERMS: Int = 64
    public const val MAX_ITEMS: Int = 500

    /** [items] with the newest first: only [MAX_ITEMS] are read. */
    public fun profile(
        id: String,
        name: String,
        purpose: String? = null,
        items: List<PurposeItem>,
    ): ListProfile {
        val counts = mutableMapOf<String, IntArray>()
        for (item in items.take(MAX_ITEMS)) {
            val seen = (words(item.title) + words(item.type)).toMutableSet()
            item.concepts.take(ItemFacts.MAX_CONCEPTS).forEach { seen += words(it) }
            for (word in seen) {
                val count = counts.getOrPut(word) { IntArray(2) }
                count[0]++
                if (item.chosen) count[1]++
            }
        }
        val terms =
            counts
                .map { (word, count) -> ListProfile.Term(word, count[0], count[1]) }
                .sortedWith(
                    compareByDescending<ListProfile.Term> { it.chosen }.thenByDescending { it.items }.thenBy(codePointOrder) { it.word },
                )
        return ListProfile(id, words(name), words(purpose), terms.take(MAX_TERMS))
    }

    /** How a list fits a capture. */
    @Serializable
    public data class Match(
        val id: String,
        /**
         * Two different words of what it is, or one that at least three of the list's items or two of the person's choices
         * have. A word that more than a third of the lists have says nothing about one of them.
         */
        val strong: Boolean,
        /** Only for putting lists in order. */
        val score: Int,
        /** What it rests on most: chosen, contents, purpose or name. */
        val from: String,
        /** How many of the list's items share the word it rests on most. */
        val items: Int,
        /** The capture's own words that fit, best first, at most three. */
        val words: List<String>,
    )

    private class Asked(
        val phrase: String,
        val order: Int,
        val isMeaning: Boolean,
    )

    private class Hit(
        val word: String,
        val from: String,
        val strength: Int,
        val items: Int,
        val chosen: Int,
    )

    /** The lists that share a word with what the capture is, best first. */
    public fun rank(
        meaning: CaptureMeaning,
        profiles: List<ListProfile>,
    ): List<Match> {
        // Each word of the capture, with the phrase it is from. What it is says more than what it is called.
        val asked = mutableMapOf<String, Asked>()
        for (phrase in meaning.concepts + listOfNotNull(meaning.type)) {
            for (word in words(phrase)) if (word !in asked) asked[word] = Asked(phrase, asked.size, true)
        }
        for (word in words(meaning.title)) if (word !in asked) asked[word] = Asked(word, asked.size, false)
        if (asked.isEmpty()) return emptyList()

        val spread = mutableMapOf<String, Int>()
        val found =
            profiles.mapNotNull { profile ->
                val hits = hits(profile, asked)
                hits.forEach { spread[it.word] = (spread[it.word] ?: 0) + 1 }
                if (hits.isEmpty()) null else profile.id to hits
            }
        val count = profiles.size

        fun weight(hit: Hit): Int {
            val rare = Int.SIZE_BITS - (count / spread.getValue(hit.word)).countLeadingZeroBits()
            return hit.strength * rare * if (asked.getValue(hit.word).isMeaning) 2 else 1
        }
        return found
            .map { (id, hits) ->
                val ranked = hits.sortedWith(compareByDescending(::weight).thenBy { asked.getValue(it.word).order })
                val telling =
                    ranked.filter { asked.getValue(it.word).isMeaning && !(count >= 6 && spread.getValue(it.word) * 3 > count) }
                val best = telling.firstOrNull() ?: ranked.first()
                Match(
                    id = id,
                    strong = telling.size >= 2 || telling.any { it.items >= 3 || it.chosen >= 2 },
                    score = ranked.sumOf(::weight),
                    from = best.from,
                    items = best.items,
                    words = ranked.map { asked.getValue(it.word).phrase }.distinctBy(ItemFacts::plain).take(3),
                )
            }.sortedWith(compareByDescending<Match> { it.strong }.thenByDescending { it.score }.thenBy(codePointOrder) { it.id })
    }

    /** The profile's words the capture has too, each as its strongest source has it. */
    private fun hits(
        profile: ListProfile,
        asked: Map<String, Asked>,
    ): Collection<Hit> {
        val hits = mutableMapOf<String, Hit>()

        fun add(
            word: String,
            from: String,
            strength: Int,
            items: Int,
            chosen: Int,
        ) {
            val old = hits[word]
            if (word in asked && (old == null || old.strength < strength)) hits[word] = Hit(word, from, strength, items, chosen)
        }
        for (term in profile.terms) {
            val byChoice = minOf(term.chosen, 3) * 2
            val byContents = minOf(term.items, 3)
            val from = if (byChoice >= byContents && term.chosen > 0) "chosen" else "contents"
            add(term.word, from, maxOf(byChoice, byContents), term.items, term.chosen)
        }
        profile.purpose.forEach { add(it, "purpose", 4, hits[it]?.items ?: 0, hits[it]?.chosen ?: 0) }
        profile.name.forEach { add(it, "name", 2, hits[it]?.items ?: 0, hits[it]?.chosen ?: 0) }
        return hits.values
    }

    /** The second fits about as well as the first: neither may be chosen for the person. */
    internal fun isClose(
        first: Match,
        second: Match,
    ): Boolean = first.strong == second.strong && second.score * 3 > first.score * 2

    /**
     * The words worth comparing, each once, in order: plain, without English plurals, short words or bare numbers. A script
     * with no spaces is cut into pairs, so a shared part of a word is found.
     */
    internal fun words(text: String?): List<String> {
        val all = DestinationSuggest.words(text).filter { it !in DestinationSuggest.FILLER }.flatMap(::pieces)
        return all
            .filter { word ->
                val points = word.codePoints().toArray()
                // "TV" alone is a word worth having; "de" among others isn't.
                points.size >= (if (all.size > 1 && points.all { it < 0x80 }) 3 else 2) && !points.all(::isNumber)
            }.distinct()
    }

    private fun pieces(word: String): List<String> {
        val points = word.codePoints().toArray()
        if (points.size <= 2 || points.none(::isUnspaced)) return listOf(word)
        return (0 until points.size - 1).map { String(points, it, 2) }
    }

    private fun isNumber(point: Int): Boolean =
        when (Character.getType(point).toByte()) {
            Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
            else -> false
        }

    /** Kana, Han, Thai, Lao, Burmese and Khmer. */
    private fun isUnspaced(point: Int): Boolean =
        point in 0x3040..0x30FF ||
            point in 0x3400..0x4DBF ||
            point in 0x4E00..0x9FFF ||
            point in 0x20000..0x3FFFF ||
            point in 0x0E00..0x0EFF ||
            point in 0x1000..0x109F ||
            point in 0x1780..0x17FF
}

// What the person usually does with things of a kind nobody listed

/** [DestinationLearningState] for one account. Another account's is never read. */
public data class MeaningLearningState(
    val account: String,
    val state: DestinationLearningState = DestinationLearningState(),
)

/**
 * The same learner as [DestinationLearning] (three in a row, forgotten after 180 days, stopped by an undo), under what the
 * thing is: its type, and each of its first concepts. One concept alone is too wide to go on.
 */
public object MeaningLearning {
    private const val MAX_CONCEPTS = 6
    private const val MAX_ENTRIES = 300

    internal fun keys(meaning: CaptureMeaning): List<String> {
        fun plain(text: String?) = ListPurpose.words(text).joinToString(" ")
        val concepts =
            meaning.concepts
                .map(::plain)
                .filter { it.isNotEmpty() }
                .distinct()
        val type = plain(meaning.type)
        return (if (type.isEmpty()) emptyList() else listOf("what:$type")) + concepts.take(MAX_CONCEPTS).map { "concept:$it" }
    }

    public fun record(
        state: MeaningLearningState?,
        account: String,
        meaning: CaptureMeaning,
        choice: Destination,
        today: Int,
    ): MeaningLearningState =
        MeaningLearningState(account, DestinationLearning.record(own(state, account), keys(meaning), choice, today, MAX_ENTRIES))

    public fun undo(
        state: MeaningLearningState?,
        account: String,
        meaning: CaptureMeaning,
        choice: Destination,
    ): MeaningLearningState = MeaningLearningState(account, DestinationLearning.undo(own(state, account), keys(meaning), choice))

    public fun correct(
        state: MeaningLearningState?,
        account: String,
        meaning: CaptureMeaning,
        from: Destination,
        to: Destination,
        today: Int,
    ): MeaningLearningState = record(undo(state, account, meaning, from), account, meaning, to, today)

    /**
     * Where things like this have gone: one rule, none, or several that disagree. The rules to list, reset and prune are
     * [DestinationLearning]'s, on `state`.
     */
    public fun rules(
        state: MeaningLearningState?,
        account: String?,
        meaning: CaptureMeaning,
        today: Int,
    ): List<DestinationRule> {
        if (account == null) return emptyList()
        val own = own(state, account)
        val found = keys(meaning).mapNotNull { DestinationLearning.rule(own, it, today) }
        return found
            .distinctBy { it.choice }
            .filter { rule -> rule.by == "what" || found.count { it.choice == rule.choice } >= 2 }
    }

    private fun own(
        state: MeaningLearningState?,
        account: String,
    ): DestinationLearningState = state?.takeIf { it.account == account }?.state ?: DestinationLearningState()
}

// A list that isn't there yet

/** One item kept with no list of its own. */
@Serializable
public data class KeptItem(
    val id: String,
    val title: String,
    val type: String? = null,
    val concepts: List<String> = emptyList(),
    /** The person said what it is, or accepted it. Others don't count. */
    val confirmed: Boolean,
)

public object RelatedCluster {
    private const val LEAST = 3
    private const val MOST = 12

    @Serializable
    public data class Suggestion(
        /** Remember it when the person says no: it isn't offered again. */
        val key: String,
        /** What the first of them have in common, in the items' own words: the reason, and a start for the list's name. */
        val shared: String,
        /** In the order given. */
        val items: List<String>,
    )

    /**
     * The largest group: items that share a concept, and those one step away that share another with at least half of them.
     * Nothing when a list the person has already fits what they share.
     */
    public fun find(
        kept: List<KeptItem>,
        profiles: List<ListProfile> = emptyList(),
        dismissed: List<String> = emptyList(),
    ): Suggestion? {
        val items = kept.filter { it.confirmed && it.id.isNotEmpty() }.distinctBy { it.id }
        if (items.size < LEAST) return null
        val phrases = mutableMapOf<String, String>()
        val holders = mutableMapOf<String, MutableList<Int>>()
        val words =
            items.mapIndexed { index, item ->
                val mine = linkedSetOf<String>()
                for (phrase in item.concepts.take(ItemFacts.MAX_CONCEPTS)) {
                    val word = ListPurpose.words(phrase).joinToString(" ")
                    if (word.isEmpty() || !mine.add(word)) continue
                    holders.getOrPut(word) { mutableListOf() }.add(index)
                    phrases.putIfAbsent(word, phrase)
                }
                mine
            }

        // With many items, what most of them share isn't what brings a few together.
        fun isTelling(word: String): Boolean = items.size < 4 * LEAST || holders.getValue(word).size * 3 <= items.size
        val refused = items.indices.filter { index -> dismissed.any { it in words[index] } }.toSet()
        val seeds =
            holders
                .filter { (word, held) -> held.size >= 2 && isTelling(word) && word !in dismissed }
                .toList()
                .sortedWith(compareByDescending<Pair<String, List<Int>>> { it.second.size }.thenBy(codePointOrder) { it.first })
        var best: Pair<String, List<Int>>? = null
        for ((key, core) in seeds.take(50)) {
            val inCore = core.toSet()
            val links = sortedMapOf<Int, MutableSet<Int>>()
            for (member in core.take(MOST)) {
                for (word in words[member]) {
                    if (word == key || !isTelling(word)) continue
                    for (other in holders.getValue(word)) if (other !in inCore) links.getOrPut(other) { mutableSetOf() }.add(member)
                }
            }
            val joined = links.filter { it.value.size * 2 >= minOf(core.size, MOST) }.keys
            val members = (core + joined).take(MOST).sorted()
            if (members.size < LEAST || members.size <= (best?.second?.size ?: 0)) continue
            // The same things under another word: that was a no already.
            if (members.count { it in refused } * 2 >= members.size) continue
            val meaning = CaptureMeaning(concepts = listOf(phrases.getValue(key)))
            if (ListPurpose.rank(meaning, profiles).firstOrNull()?.strong == true) continue
            best = key to members
        }
        return best?.let { (key, members) -> Suggestion(key, phrases.getValue(key), members.map { items[it].id }) }
    }
}

package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.Serializable

// What each of a person's lists is for, worked out on the device from its name, a purpose they may write, what is in it and
// what they chose it for, and, if they turned it on, what a reading of the list itself said (`ListAbout`); and which lists a
// capture of any kind fits (ClearList V2 A12). iOS UtilitiesListPurpose.swift, with the same answers on
// ios/ClearlistTests/ListPurposeVectors.json. No name of a list or kind of thing is written here: a list wins by its purpose,
// name, contents and past choices. Nothing is sent anywhere. Pure.
//
// How to call it:
//   ListPurpose.profile(…)            one list's profile. Keep it on the device; make it again when the list is renamed, its
//                                     purpose, kind or items change, and drop it when the list goes. Leave out locked items.
//                                     `kindWords` is the list's `type.everydayWords`
//   CaptureMeaning.of(facts, title, belongs)    what the reading understood; `belongs` is beside the facts and isn't saved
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
    /**
     * What the reading said a person would keep it under, when they chose this list for it. Kept on this device only, with the
     * list's profile: it is how a list with a name of its own ("Quacks") comes to be known for what goes in it.
     */
    val belongs: List<String> = emptyList(),
    /** [chosen]: how many things the person has placed since, in any list ([Habit.since]). 0 is their latest choice. */
    val since: Int? = null,
)

/** What one list is about. Bounded, and only for this device. */
@Serializable
public data class ListProfile(
    /** The list's id, as in [DestinationContainer]. */
    val id: String,
    val name: List<String>,
    val purpose: List<String>,
    /** The everyday words of its built-in kind. */
    val kind: List<String>,
    /** The name and the purpose with their small words, for a phrase that is made of nothing else ("days out"). */
    val said: List<String>,
    /** The words most items share first, at most [ListPurpose.MAX_TERMS]. */
    val terms: List<Term>,
    /** What a reading of the list itself said it is for, if the person let it be read ([ListAbout]). Absent: not read. */
    val about: List<String>? = null,
    /** The last things the person placed here, the newest first. Absent: none, or it isn't known in what order. */
    val placed: List<Placed>? = null,
) {
    /** One thing the person placed here, as the words a new one is compared by. */
    @Serializable
    public data class Placed(
        val type: List<String>,
        val concepts: List<List<String>>,
        val belongs: List<String>,
        /** [PurposeItem.since]. */
        val since: Int,
    )

    @Serializable
    public data class Term(
        val word: String,
        /** How many items have it, and how many of those the person chose the list for. */
        val items: Int,
        val chosen: Int,
        /**
         * How many things the person chose the list for were to be kept under it, by the reading: a word no item has in it, so
         * it brings the list up and is never what the person "usually does". Absent: none.
         */
        val kept: Int? = null,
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
    /** What a person would keep it under, likeliest first, in the phone's language (`subjects[].belongs`, API_CONTRACT §19.4). */
    val belongs: List<String>? = null,
) {
    /** What it is was said in enough words to go on. */
    public val isClear: Boolean get() = ListPurpose.words(type).isNotEmpty() && concepts.size >= 2

    public companion object {
        public fun of(
            facts: ItemFacts,
            title: String?,
            belongs: List<String>? = null,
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
                belongs,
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

/**
 * Which of the person's lists the reading said this fits, from the menu it was read with (A13). It only puts what is offered in
 * order: it never chooses a list, and what the person did with this kind of thing goes before it.
 */
public data class ReadingChoice(
    /** Null: none of them. */
    val list: String?,
    val also: List<String> = emptyList(),
    /** well, loosely or none. */
    val fit: String,
    /** Every list in the menu the phone sent, without the ones that are private now. A choice of any other is dropped. */
    val menu: List<String>,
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
    /** Absent: the lists weren't shown to the reading, and everything is as without it. */
    val choice: ReadingChoice? = null,
    /**
     * Lists whose words mean about the same as the capture's, by a model on the phone. Only used when nothing else finds a list, and
     * only ever offered. The iPhone fills it with Apple's word vectors (`WordMeaning`); nothing does here yet.
     */
    val alike: List<ListAlike> = emptyList(),
)

/** How near in meaning a list's words are to a capture's, 0 to 1. */
public data class ListAlike(
    val id: String,
    val score: Double,
) {
    internal companion object {
        /** The least that is offered, and how near the second must come to the first to be offered beside it. */
        const val FLOOR = 0.7
        const val NEAR = 0.05
    }
}

/** Why the first suggestion may or may not be chosen for the person. Each is its own question. */
public data class DestinationCheck(
    /** clear or thin. */
    val understanding: String,
    /** The meaning's `evidence`. */
    val evidence: String,
    /** started, rule, related, learned, strong, close (another fits as well), fits (the reading says so), weak or none. */
    val match: String,
    /** none, shared (others would see it), or gone (where it was started, or a rule's own place, can't take it now). */
    val risk: String,
)

public object ListPurpose {
    public const val MAX_TERMS: Int = 64
    public const val MAX_ITEMS: Int = 500
    internal const val MAX_BELONGS: Int = 6

    /** [items] with the newest first: only [MAX_ITEMS] are read. */
    public fun profile(
        id: String,
        name: String,
        purpose: String? = null,
        items: List<PurposeItem>,
        kindWords: String = "",
        about: List<String>? = null,
    ): ListProfile {
        val counts = mutableMapOf<String, IntArray>()
        for (item in items.take(MAX_ITEMS)) {
            val seen = (words(item.title) + words(item.type)).toMutableSet()
            item.concepts.take(ItemFacts.MAX_CONCEPTS).forEach { seen += words(it) }
            for (word in seen) {
                val count = counts.getOrPut(word) { IntArray(3) }
                count[0]++
                if (item.chosen) count[1]++
            }
            if (!item.chosen) continue
            val under = item.belongs.take(MAX_BELONGS).flatMapTo(mutableSetOf()) { words(it) }
            for (word in under) counts.getOrPut(word) { IntArray(3) }[2]++
        }
        val terms =
            counts
                .map { (word, count) -> ListProfile.Term(word, count[0], count[1], count[2].takeIf { it > 0 }) }
                .sortedWith(
                    compareByDescending<ListProfile.Term> { maxOf(it.chosen, it.kept ?: 0) }
                        .thenByDescending { it.items }
                        .thenBy(codePointOrder) { it.word },
                )
        return ListProfile(
            id = id,
            name = words(name),
            purpose = words(purpose),
            kind = words(kindWords),
            said = listOf(name, purpose).map(::whole),
            terms = terms.take(MAX_TERMS),
            about = about?.take(MAX_BELONGS),
            placed = Habit.placed(items.take(MAX_ITEMS)),
        )
    }

    /** How a list fits a capture. */
    @Serializable
    public data class Match(
        val id: String,
        /**
         * Enough to be chosen for the person when nothing else comes near: a word that at least three of the list's items have,
         * or two words that fit, one of them in this list's name or purpose and no other's.
         */
        val strong: Boolean,
        /** Only for putting lists in order. */
        val score: Int,
        /** What it rests on most: chosen, contents, purpose, name, kind or about; fits when only the reading's choice brings it up. */
        val from: String,
        /** How many of the list's items share the word it rests on most. */
        val items: Int,
        /** The capture's own words that fit, best first, at most three. */
        val words: List<String>,
    )

    private class Asked(
        val phrase: String,
        val word: String,
        val order: Int,
        val worth: Int,
        /** 0: what to keep it under; 1: what it is; 2: what it is called. */
        val said: Int,
    )

    /** [said]: the person's own words for the list have it, its name or its purpose, whatever else does. */
    private class Hit(
        val form: String,
        val from: String,
        val strength: Int,
        val items: Int,
        val chosen: Int,
        val said: Boolean = false,
    )

    /**
     * The lists that fit what the capture is, best first. A list is left out when all it shares is a word of one of its items,
     * part of a longer phrase, or words that more than a third of the lists have; and when another fits far better.
     */
    public fun rank(
        meaning: CaptureMeaning,
        profiles: List<ListProfile>,
    ): List<Match> {
        val phrases = mutableMapOf<String, Asked>()
        val asked = asked(meaning, profiles, phrases)
        if (asked.isEmpty() && phrases.isEmpty()) return emptyList()
        // The words of what it would be kept under: only these, in a list's own name or purpose, may decide for the person.
        val kept =
            meaning.belongs
                .orEmpty()
                .take(MAX_BELONGS)
                .flatMap { words(it).map(::form) }
                .toSet() + phrases.keys

        // How many lists the person has filed something under each of those words in.
        val taught = mutableMapOf<String, Int>()
        if (kept.isNotEmpty()) {
            for (profile in profiles) learned(profile, kept).forEach { taught[it] = (taught[it] ?: 0) + 1 }
        }

        val spread = mutableMapOf<String, Int>()
        // The same with what the lists were read to be for.
        val spreadRead = mutableMapOf<String, Int>()
        // How many lists have each word in their own name or purpose.
        val owned = mutableMapOf<String, Int>()
        val found =
            profiles.mapNotNull { profile ->
                val hits = hits(profile, asked, phrases, kept, taught)
                val read = read(profile, asked, phrases, kept, taught, hits.mapTo(mutableSetOf()) { it.form })
                (hits + read).forEach { spreadRead[it.form] = (spreadRead[it.form] ?: 0) + 1 }
                hits.forEach {
                    spread[it.form] = (spread[it.form] ?: 0) + 1
                    if (it.said) owned[it.form] = (owned[it.form] ?: 0) + 1
                }
                if (hits.isEmpty() && read.isEmpty()) null else Found(profile.id, hits, read)
            }
        asked += phrases
        val count = profiles.size

        // How many lists have it: what the lists were read to be for counts only against itself.
        fun among(hit: Hit) = (if (hit.from == ABOUT) spreadRead else spread).getValue(hit.form)

        fun isCommon(hit: Hit) = count >= 6 && among(hit) * 3 > count

        fun fit(hit: Hit) = hit.strength * asked.getValue(hit.form).worth

        fun weight(hit: Hit) = fit(hit) * (Int.SIZE_BITS - (count / among(hit)).countLeadingZeroBits())
        val ranked =
            found.mapNotNull { (id, hits, read) ->
                val best = (hits + read).sortedWith(compareByDescending(::weight).thenBy { asked.getValue(it.form).order })
                val telling = best.filterNot(::isCommon)
                val own = telling.filter { it.from != ABOUT }
                if (telling.sumOf(::fit) < FLOOR) return@mapNotNull null
                val isOffered = own.sumOf(::fit) >= FLOOR
                val lead = if (isOffered) own.first() else telling.first()
                // A kind of list is shared by many of them: it helps a list along and never decides. Nor does a reading of
                // the list.
                val sure = own.filter { it.from != "kind" }
                // What may be chosen for the person rests on a word that three of the list's items have, or on two
                // words, one of them in the person's own words for this list and no other, where the reading says to keep
                // the thing under that (with no such words from the reading, what it is has to do). One thing filed there
                // before brings the list up and never decides, nor does a word people use of everything.
                val narrow = sure.filter { asked.getValue(it.form).word !in WIDE }
                val isUsual = narrow.any { it.items >= 3 }
                val isOwn = narrow.any { it.said && owned[it.form] == 1 && (kept.isEmpty() || it.form in kept) }
                val strong = (isUsual || (sure.size >= 2 && isOwn)) && sure.sumOf(::fit) >= FIRM
                Ranked(
                    Match(
                        id = id,
                        strong = strong,
                        score = best.sumOf(::weight),
                        from = lead.from,
                        items = lead.items,
                        words = best.map { asked.getValue(it.form).phrase }.distinctBy(ItemFacts::plain).take(3),
                    ),
                    own = if (isOffered) hits.sumOf(::weight) else 0,
                    isSettled = strong || (isOffered && own.any { it.from == "chosen" && it.form in kept }),
                )
            }
        return ordered(ranked)
    }

    private data class Found(
        val id: String,
        val hits: Collection<Hit>,
        /** What only the reading of the list itself has. */
        val read: Collection<Hit>,
    )

    private class Ranked(
        val match: Match,
        /** Its score without the reading of the list, 0 when that isn't enough to offer it. */
        val own: Int,
        /** The list may be chosen, or the person has filed something under one of these words in it. */
        val isSettled: Boolean,
    )

    /** A reading of the lists orders only those that nothing better speaks for, and takes away nothing offered without it. */
    private fun ordered(ranked: List<Ranked>): List<Match> {
        if (ranked.isEmpty()) return emptyList()
        val limit = ranked.filter { it.isSettled }.maxOfOrNull { it.own - 1 } ?: Int.MAX_VALUE
        val first = ranked.maxOf { it.own }
        val placed =
            ranked
                .map {
                    val score = if (it.isSettled) it.own else maxOf(it.own, minOf(it.match.score, limit))
                    it.match.copy(score = score) to it.own
                }.sortedWith(compareByDescending<Pair<Match, Int>> { it.first.score }.thenBy(codePointOrder) { it.first.id })
        val top = placed.first().first.score
        return placed.filter { (match, own) -> match.score * 4 >= top || (own > 0 && own * 4 >= first) }.map { it.first }
    }

    /**
     * What a reading of the list said it is for, where nothing the person has or did says it ([had]). A word they file under
     * somewhere else, and not here, counts for nothing: they have shown where it goes.
     */
    private fun read(
        profile: ListProfile,
        asked: Map<String, Asked>,
        phrases: Map<String, Asked>,
        kept: Set<String>,
        taught: Map<String, Int>,
        had: Set<String>,
    ): Collection<Hit> {
        val about = profile.about ?: return emptyList()
        val mine = learned(profile, kept)
        val read = mutableMapOf<String, Hit>()
        for (phrase in about) {
            val all = words(phrase).filter { it !in VAGUE }
            val isAll = all.all { form(it) in asked }
            for (word in all) {
                val key = form(word)
                val known = asked[key]
                if (known == null || key in had || key !in kept || ((taught[key] ?: 0) > 0 && key !in mine)) continue
                // Half as much for a part of a phrase, and little for a word people use of everything, unless it is all.
                val whole = TOLD * (if (known.word == word) 12 else 9) / (if (isAll) 1 else 2)
                val strength = whole / (if (word in WIDE && all.size > 1) 3 else 1)
                if (strength > (read[key]?.strength ?: 0)) read[key] = Hit(key, ABOUT, strength, 0, 0)
            }
            val text = whole(phrase)
            for (key in phrases.keys) if (key !in had && " $key " in " $text ") read[key] = Hit(key, ABOUT, TOLD * 12, 0, 0)
        }
        return read.values
    }

    /**
     * Each word of the capture, by its form, with the phrase it is from. What a person would keep it under says most, likeliest
     * first, then what it is, then what it is called; and a word alone says more than one of several: "food" isn't "food
     * processor". Phrases of nothing but small words go in [phrases].
     */
    private fun asked(
        meaning: CaptureMeaning,
        profiles: List<ListProfile>,
        phrases: MutableMap<String, Asked>,
    ): MutableMap<String, Asked> {
        val asked = mutableMapOf<String, Asked>()

        fun ask(
            phrase: String,
            whole: Int,
            said: Int,
        ) {
            val all = words(phrase).filter { it !in VAGUE }
            // Two pairs of a script with no spaces make a word.
            val isPairs = all.any { word -> word.codePointCount(0, word.length) == 2 && word.codePoints().anyMatch(::isUnspaced) }
            val worth = whole / (if (isPairs) minOf(all.size, 2) else all.size).coerceAtLeast(1)
            for (word in all) {
                val key = form(word)
                val old = asked[key]
                val shown = if (said == 2) word else phrase
                when {
                    old == null -> asked[key] = Asked(shown, word, asked.size, worth, said)
                    // What it is and what to keep it under agree.
                    old.said != said -> asked[key] = Asked(old.phrase, old.word, old.order, old.worth + worth, said)
                    old.worth < worth -> asked[key] = Asked(shown, word, old.order, worth, said)
                }
            }
        }
        meaning.belongs.orEmpty().take(MAX_BELONGS).forEachIndexed { index, phrase ->
            val worth = if (index < 2) 48 else 36
            val key = whole(phrase)
            // "Things to do" has no word that tells anything, but a list called so is the one.
            val isSmall = words(phrase).all { it in VAGUE || it in WIDE }
            if (isSmall && ' ' in key && key !in phrases) phrases[key] = Asked(phrase, phrase, index - MAX_BELONGS, worth, 0)
            ask(phrase, worth, 0)
        }
        // When no list has a word of that, or the server doesn't say it, what it is has to do.
        val isHeard =
            profiles.any { profile ->
                (profile.name + profile.purpose + profile.kind + profile.terms.map { it.word }).any { it !in WIDE && form(it) in asked }
            }
        val known = if (isHeard) 24 else 36
        (meaning.concepts + listOfNotNull(meaning.type)).forEach { ask(it, known, 1) }
        meaning.title?.let { ask(it, 12, 2) }
        return asked
    }

    /** The profile's words the capture has too, each as its strongest source has it. */
    private fun hits(
        profile: ListProfile,
        asked: Map<String, Asked>,
        phrases: Map<String, Asked>,
        kept: Set<String>,
        taught: Map<String, Int>,
    ): Collection<Hit> {
        val hits = mutableMapOf<String, Hit>()

        fun add(
            word: String,
            from: String,
            strength: Int,
            term: ListProfile.Term? = null,
            isWhole: Boolean = false,
        ) {
            val key = form(word)
            val known = asked[key] ?: return
            val old = hits[key]
            val said = old?.said == true || from == "name" || from == "purpose"
            // The same word says a little more than another form of it, and a word used for everything says little.
            val worth = strength * (if (known.word == word) 12 else 9) / (if (word in WIDE && !isWhole) 3 else 1)
            if (old != null && old.strength >= worth) {
                if (said != old.said) hits[key] = Hit(key, old.from, old.strength, old.items, old.chosen, said)
                return
            }
            hits[key] = Hit(key, from, worth, term?.items ?: old?.items ?: 0, term?.chosen ?: old?.chosen ?: 0, said)
        }
        for (term in profile.terms) {
            val times = maxOf(term.chosen, term.kept ?: 0)
            val byChoice = if (times > 0) minOf(times, 3) * 2 + 2 else 0
            val byContents = if (term.items > 0) minOf(term.items, 3) + 1 else 0
            add(term.word, if (byChoice >= byContents) "chosen" else "contents", maxOf(byChoice, byContents), term)
        }
        profile.kind.forEach { add(it, "kind", 3) }
        val isWhole = profile.name.all { form(it) in asked }
        // The reading would keep it under all the person called the list, or all they said it is for: it names the list,
        // which says more than a word another list picked up from what was filed there. Not when the person files things
        // of that word somewhere else: then what they do says more.
        val mine by lazy { learned(profile, kept) }

        fun isNamed(said: List<String>): Boolean {
            val all = said.filter { it !in VAGUE }.map(::form)
            return all.isNotEmpty() && all.all { it in kept && (taught[it] ?: 0) == (if (it in mine) 1 else 0) }
        }
        profile.name.forEach { add(it, "name", if (isNamed(profile.name)) NAME * 2 else NAME, isWhole = isWhole) }
        profile.purpose.forEach { add(it, "purpose", if (isNamed(profile.purpose)) PURPOSE * 2 else PURPOSE) }
        for (key in phrases.keys) {
            profile.said.zip(listOf("name" to NAME, "purpose" to PURPOSE)).forEach { (text, source) ->
                if (" $key " in " $text ") hits[key] = Hit(key, source.first, source.second * 12, 0, 0, said = true)
            }
        }
        return hits.values
    }

    /** The words of [kept] that something the person filed in the list has, or was to be kept under. */
    private fun learned(
        profile: ListProfile,
        kept: Set<String>,
    ): Set<String> =
        profile.terms.mapNotNullTo(mutableSetOf()) { term ->
            form(term.word).takeIf {
                (term.chosen > 0 || (term.kept ?: 0) > 0) &&
                    it in kept
            }
        }

    private const val NAME = 5
    private const val PURPOSE = 6

    /** How much a word of the reading of a list says: less than the person's own name for it or purpose. */
    private const val TOLD = 4
    private const val ABOUT = "about"

    /**
     * The least worth offering, and the least that may be chosen for the person, as a word's strength in the list times its
     * worth in the capture: one item with one of the likeliest words is not enough, two are.
     */
    private const val FLOOR = 1200
    private const val FIRM = 1600

    /** The second fits about as well as the first: neither may be chosen for the person. */
    internal fun isClose(
        first: Match,
        second: Match,
    ): Boolean = second.score * 2 > first.score

    /**
     * The second list fits by what the person themselves called it or said it is for, on two of the capture's phrases: it
     * is a place for this too, however much better the first fits, so the person says which.
     */
    private fun fitsToo(second: Match): Boolean = (second.from == "purpose" || second.from == "name") && second.words.size >= 2

    /**
     * Whether another list may be meant as well as the first. One brought up by a reading of the lists can only add a doubt:
     * it never hides the one that raised it before.
     */
    internal fun isDoubted(ranked: List<Match>): Boolean =
        ranked.size > 1 &&
            (isClose(ranked[0], ranked[1]) || ranked.drop(1).firstOrNull { it.from != ABOUT }?.let(::fitsToo) == true)

    private fun whole(text: String?): String = DestinationSuggest.words(text).joinToString(" ")

    /** Words that say nothing of what a list is for. English, the app's own language; in another the lists' own spread tells. */
    internal val VAGUE =
        setOf(
            "thing",
            "stuff",
            "item",
            "idea",
            "every",
            "everything",
            "anything",
            "something",
            "other",
            "with",
            "from",
            "that",
            "thi",
            "this",
            "these",
            "those",
            "when",
            "there",
            "what",
            "where",
            "which",
            "who",
            "how",
            "about",
            "into",
            "out",
            "off",
            "over",
            "after",
            "before",
            "not",
            "all",
            "any",
            "some",
            "more",
            "per",
            "are",
            "was",
            "will",
            "can",
            "might",
            "you",
            "your",
            "her",
            "his",
            "their",
            "its",
            "need",
            "want",
            "have",
            "get",
            "got",
            "make",
            "take",
            "use",
            "find",
            "see",
            "look",
            "add",
            "buy",
            "check",
            "keep",
            "put",
        )

    /** Words people use of everything: they say a third of what another word does, unless they are a list's whole name. */
    internal val WIDE =
        setOf(
            "time",
            "year",
            "month",
            "week",
            "weekend",
            "today",
            "day",
            "night",
            "morning",
            "evening",
            "hour",
            "minute",
            "way",
            "part",
            "place",
            "point",
            "number",
            "group",
            "kind",
            "type",
            "side",
            "line",
            "end",
            "level",
            "name",
            "word",
            "area",
            "room",
            "home",
            "house",
            "work",
            "job",
            "service",
            "order",
            "booking",
            "ticket",
            "table",
            "note",
            "card",
            "set",
            "size",
            "colour",
            "color",
            "people",
            "person",
            "family",
            "friend",
            "old",
            "new",
            "good",
            "big",
            "small",
            "little",
            "long",
            "great",
            "last",
            "first",
            "next",
            "free",
            "open",
            "back",
            "visit",
            "online",
            "detail",
            "info",
            "information",
            "shopping",
            "shop",
            "store",
            "purchase",
            "appointment",
            "event",
            "hobby",
            "plan",
        )

    /** Two words that only look like forms of one. */
    private val OWN_WORDS = setOf("booking", "booked", "parking", "parked", "training")

    /** One word for the forms of a word: cook, cooking and cooked; bike and biking. Only for comparing. */
    internal fun form(word: String): String {
        if (word.length <= 3 || word.any { it.code >= 0x80 } || word in OWN_WORDS) return word

        fun isVowel(letter: Char) = letter in "aeiou"

        fun isWord(rest: String) = rest.length >= 3 && rest.any { isVowel(it) || it == 'y' }
        var out = word
        if (out.endsWith("ing") && isWord(out.dropLast(3))) {
            out = out.dropLast(3)
        } else if (out.endsWith("ed") && !out.endsWith("eed") && isWord(out.dropLast(2))) {
            out = out.dropLast(2)
        }
        // Biking is bike, not bik; and care isn't car, nor tape tap.
        if (out.length == 3 && !isVowel(out[0]) && isVowel(out[1]) && !isVowel(out[2]) && out[2] !in "wxy") out += "e"
        if (out.length > 4 && out.endsWith("e")) out = out.dropLast(1)
        if (out.length > 3 && out[out.length - 1] == out[out.length - 2]) out = out.dropLast(1)
        return out
    }

    /**
     * The words worth comparing, each once, in order: plain, without English plurals, short words or bare numbers. A script
     * with no spaces is cut into pairs, so a shared part of a word is found.
     */
    public fun words(text: String?): List<String> {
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

/**
 * The person's own choices, one by one: each thing they placed speaks for its list by how much a new one is like it, and less for
 * every choice about something like it that they made since. So one choice counts at once, two settle a change of mind, one odd one
 * doesn't, and a few things just like this one say more than many that only belong to the same part of life.
 */
public object Habit {
    private const val MAX_PLACED = 60

    /** The least likeness that counts, the likeness of the same kind of thing, and the most things that count. */
    private const val LEAST = 4
    private const val ALIKE = 32
    private const val MOST = 100

    internal data class Vote(
        val id: String,
        val score: Int,
        /** How many things here are of the same kind, or like it. */
        val alike: Int,
        val like: Int,
        /** The capture's own words they share, best first. */
        val words: List<String>,
        /**
         * How many of their last choices about things like this were this list, one after another. 0 when the very last one that had
         * any word of it wasn't.
         */
        val run: Int,
    )

    /** [PurposeItem.since] of each of the things the person placed themselves, given in the order they did, the oldest first. */
    public fun since(chosen: Collection<String>): Map<String, Int> =
        chosen.withIndex().associate { (index, id) -> id to chosen.size - 1 - index }

    internal fun placed(items: List<PurposeItem>): List<ListProfile.Placed>? =
        items
            .filter { it.chosen && it.since != null }
            .sortedBy { it.since }
            .take(MAX_PLACED)
            .map { item ->
                ListProfile.Placed(
                    telling(item.type),
                    item.concepts
                        .take(ItemFacts.MAX_CONCEPTS)
                        .map(::telling)
                        .filter { it.isNotEmpty() },
                    item.belongs.take(ListPurpose.MAX_BELONGS).flatMap(::telling),
                    item.since!!,
                )
            }.ifEmpty { null }

    /** The forms of a phrase's words, without those people use of everything. */
    private fun telling(text: String?): List<String> =
        ListPurpose.words(text).filter { it !in ListPurpose.VAGUE && it !in ListPurpose.WIDE }.map(ListPurpose::form)

    /** A thing as it is compared: its type's words, each concept's, all of those, and what it is to be kept under. */
    private class Thing(
        val type: Set<String>,
        val concepts: Set<Set<String>>,
        val belongs: Set<String>,
    ) {
        val all: Set<String> = type + concepts.flatten()

        /** How far this is the same kind of thing as [other]: 0 to 5. */
        fun kind(other: Thing): Int {
            val isSame = type.isNotEmpty() && type == other.type
            val same = concepts intersect other.concepts
            val counted = same.flatten().toSet() + if (isSame) type else emptySet()
            val byType = if (isSame) 4 else if (type.any { it in other.type }) 2 else 0
            val rest = all.count { it in other.all && it !in counted }
            return minOf(byType + minOf(same.size, 3) * 2 + minOf(rest, 3), 5)
        }

        /** The same with what it is kept under, which says much less: the same part of life, not the same kind of thing. */
        fun likeness(other: Thing): Int {
            val kind = kind(other)
            val under = minOf(belongs.count { it in other.belongs }, 3)
            return kind * kind * 2 + under * under
        }
    }

    private class Found(
        val id: String,
        val since: Int,
        val thing: Thing,
        var points: Int,
    )

    /** The lists where things like this were put, best first. [corrected]: the list they last moved such a thing to. */
    internal fun votes(
        meaning: CaptureMeaning,
        profiles: List<ListProfile>,
        corrected: String? = null,
    ): List<Vote> {
        val used = profiles.filter { !it.placed.isNullOrEmpty() }

        /** How many lists hold something with each of those words: one that most of them have says nothing. */
        val spread = mutableMapOf<String, Int>()
        for (profile in used) {
            profile.placed
                .orEmpty()
                .flatMap { it.belongs }
                .toSet()
                .forEach { spread[it] = (spread[it] ?: 0) + 1 }
        }

        fun thing(
            type: List<String>,
            concepts: List<List<String>>,
            belongs: List<String>,
        ) = Thing(
            type.toSet(),
            concepts.map { it.toSet() }.filter { it.isNotEmpty() }.toSet(),
            belongs.filter { word -> (spread[word] ?: 0).let { it < 3 || it * 3 <= used.size } }.toSet(),
        )
        val own =
            thing(
                telling(meaning.type),
                meaning.concepts.map(::telling),
                meaning.belongs
                    .orEmpty()
                    .take(ListPurpose.MAX_BELONGS)
                    .flatMap(::telling),
            )
        val touched =
            used
                .flatMap { profile ->
                    profile.placed.orEmpty().map {
                        val thing = thing(it.type, it.concepts, it.belongs)
                        Found(profile.id, it.since, thing, own.likeness(thing))
                    }
                }.filter { it.points > 0 }
                .sortedBy { it.since }
        val found = touched.filter { it.points >= LEAST }.take(MOST)
        if (found.isEmpty()) return emptyList()
        follow(found)
        // Their last choice about anything with a word of this: when that went elsewhere, nothing is sure.
        val run = found.takeWhile { it.id == found[0].id }.size
        val isSure = touched[0].id == found[0].id
        val scores = LinkedHashMap<String, Int>()
        found.forEachIndexed { index, one ->
            // What they did since with things like it counts for more.
            val later = (0 until index).count { found[it].points * 3 >= one.points }
            var weight = 1000 * one.points
            repeat(minOf(later, 24)) { weight = weight * 70 / 100 }
            if (index == 0) {
                // Moving a thing to a list says more than putting it there; and one that goes where the two before it didn't may be
                // an odd one.
                if (one.id == corrected) {
                    weight *= 3
                } else if (run == 1 && found.size > 2 && found[1].id == found[2].id) {
                    weight = weight * 80 / 100
                }
            }
            scores[one.id] = (scores[one.id] ?: 0) + weight / 100
        }
        val byId = profiles.associateBy { it.id }
        return scores
            .map { (id, score) ->
                val here = found.filter { it.id == id }
                Vote(
                    id,
                    score,
                    here.count { it.points >= ALIKE },
                    here.size,
                    shared(meaning, byId.getValue(id)),
                    if (id == found[0].id && isSure) run else 0,
                )
            }.sortedWith(compareByDescending<Vote> { it.score }.thenBy(codePointOrder) { it.id })
    }

    /** They used to put other things too where things like the new one went, and now put two of them here: the new one follows. */
    private fun follow(found: List<Found>) {
        val best = found.groupBy { it.id }.mapValues { (_, all) -> all.maxOf { it.points } }
        val gone = mutableMapOf<String, MutableList<Pair<Found, Int>>>()
        found.forEachIndexed { index, one ->
            val left = found.drop(index + 1).filter { it.id != one.id && one.thing.kind(it.thing) >= 4 }
            left.maxOfOrNull { best.getValue(it.id) }?.let { gone.getOrPut(one.id) { mutableListOf() } += one to it }
        }
        for (moved in gone.values) if (moved.size >= 2) for ((one, points) in moved) one.points = maxOf(one.points, points)
    }

    private fun shared(
        meaning: CaptureMeaning,
        profile: ListProfile,
    ): List<String> {
        val all = profile.placed.orEmpty().flatMap { it.type + it.concepts.flatten() + it.belongs }.toSet()
        val phrases = meaning.belongs.orEmpty().take(ListPurpose.MAX_BELONGS) + meaning.concepts + listOfNotNull(meaning.type)
        return phrases.filter { phrase -> telling(phrase).any { it in all } }.distinctBy { ItemFacts.plain(it) }.take(3)
    }

    /**
     * [ranked] with what the person did and what the reading chose taken in: their own choices count for most, then the reading's,
     * then what the lists are called and hold besides. Empty when there is neither. [choice]: with only lists that may come first by it.
     */
    internal fun lead(
        votes: List<Vote>,
        ranked: List<ListPurpose.Match>,
        meaning: CaptureMeaning,
        profiles: List<ListProfile>,
        choice: ReadingChoice? = null,
    ): List<ListPurpose.Match> {
        if (votes.isEmpty() && choice == null) return emptyList()
        val given = ListPurpose.rank(meaning, profiles.map(::besides))
        val top = maxOf(1, given.firstOrNull()?.score ?: 1)
        val said = given.associate { it.id to it.score }
        val did = votes.associate { it.id to it.score }
        // Once they put anything like this somewhere, the reading only settles what is about even.
        val isTaught = votes.isNotEmpty()

        fun chosen(id: String): Int =
            when {
                choice == null -> 0
                choice.list == id && choice.fit == "well" -> if (isTaught) 60 else 300
                choice.list == id -> if (isTaught) 30 else 60
                id in choice.also -> if (isTaught) 20 else 40
                else -> 0
            }
        val brought =
            ranked + given +
                votes.filter { it.score >= 90 }.map { ListPurpose.Match(it.id, false, 0, "chosen", it.like, it.words) } +
                (listOfNotNull(choice?.list) + choice?.also.orEmpty()).map { ListPurpose.Match(it, false, 0, FITS, 0, emptyList()) }
        return brought
            .distinctBy { it.id }
            .map { it.copy(score = (said[it.id] ?: 0) * 80 / top + (did[it.id] ?: 0) + chosen(it.id)) }
            .sortedWith(compareByDescending<ListPurpose.Match> { it.score }.thenBy(codePointOrder) { it.id })
    }

    internal const val FITS = "fits"

    /** The list without what the person placed there themselves. */
    private fun besides(profile: ListProfile): ListProfile =
        profile.copy(terms = profile.terms.filter { it.items > it.chosen }.map { ListProfile.Term(it.word, it.items - it.chosen, 0) })
}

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

    /** Where the person's last choice about such a thing went, if it came after they took one back or moved it from elsewhere. */
    internal fun corrected(
        state: MeaningLearningState?,
        account: String?,
        meaning: CaptureMeaning,
        today: Int,
    ): String? {
        if (account == null) return null
        val entries = own(state, account).entries.associateBy { it.key }
        return keys(meaning).firstNotNullOfOrNull { key ->
            val events = entries[key]?.events.orEmpty().takeLast(2)
            val last = events.lastOrNull()?.takeIf { events.size == 2 && events[0].choice == null }
            last?.takeIf { it.day >= today - DestinationLearning.WINDOW_DAYS }?.choice?.id
        }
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
            val meaning = CaptureMeaning(concepts = listOf(phrases.getValue(key)), belongs = listOf(phrases.getValue(key)))
            if (ListPurpose.rank(meaning, profiles).firstOrNull()?.strong == true) continue
            best = key to members
        }
        return best?.let { (key, members) -> Suggestion(key, phrases.getValue(key), members.map { items[it].id }) }
    }
}

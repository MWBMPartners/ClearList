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
) {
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
    private const val MAX_BELONGS = 6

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
        /** What it rests on most: chosen, contents, purpose, name, kind or about. */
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

    /**
     * Where the person has put things like this lately, [DestinationLearning.THRESHOLD] days running and nowhere else since: what the
     * lists are called and hold can't say that they changed their mind, or that this one kind of thing has a place of its own.
     * [before]: where such things went before that.
     */
    internal data class Latest(
        val id: String,
        val before: Set<String>,
    )

    /**
     * [alike]: things of the same type, or with the same concept; else those that share a word with it. Words people use of
     * everything don't count.
     */
    internal fun latest(
        state: MeaningLearningState?,
        account: String?,
        meaning: CaptureMeaning,
        alike: Boolean,
        today: Int,
    ): Latest? {
        if (account == null) return null

        fun telling(key: String): Set<String> =
            ListPurpose
                .words(key.substringAfter(':'))
                .filter { it !in ListPurpose.WIDE && it !in ListPurpose.VAGUE }
                .map(ListPurpose::form)
                .toSet()
        val same = keys(meaning).toSet()
        val words = same.flatMap(::telling).toSet()
        val days = sortedMapOf<Int, MutableSet<Destination>>(reverseOrder())
        for (entry in own(state, account).entries) {
            val shares = telling(entry.key).any { it in words }
            if (!shares || alike && entry.key !in same) continue
            for (event in entry.events) {
                val choice = event.choice ?: continue
                if (event.day >= today - DestinationLearning.WINDOW_DAYS) days.getOrPut(event.day) { mutableSetOf() } += choice
            }
        }
        val latest = days.values.toList()
        val choice = latest.firstOrNull()?.first() ?: return null
        val id = choice.id ?: return null
        val run = latest.takeWhile { it == setOf(choice) }.size
        if (run < DestinationLearning.THRESHOLD) return null
        return Latest(id, latest.drop(run).flatMap { day -> day.mapNotNull { it.id } }.toSet() - id)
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

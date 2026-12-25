package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.UnicodeRegex
import kotlinx.serialization.Serializable
import java.net.URLDecoder
import java.util.Locale

// What a thing is, as far as filing it goes: its kind (T-shirt), the wider kind (clothes), who makes or sells it, whom it is
// for and what it would be kept under. From a reading where there is one, else from a page's title, address and shop, on the
// phone (iOS `ThingKinds`, UtilitiesThingKinds.swift).
//
// kinds.txt has one wider kind a line: `id|Label|pictures|words|shops`. Pictures are names in item-icons.txt ("A..B" is from
// A to B in that file's order), words are what people and pages say for the whole kind, shops sell one kind of thing. The line
// `-` has the words that say too little ("card", "bar"). Both phones read the same file and check themselves against
// supabase/tests/filing-pattern-vectors.json.

/** A thing as the person's filing is learned from it. Every field may be missing: nothing is guessed to fill one. */
@Serializable
public data class FiledThing(
    /** "T-Shirt", as a picture is named or a reading says. */
    val kind: String? = null,
    /** The wider kind, an id in kinds.txt: "clothes". */
    val group: String? = null,
    /** Who makes it, sells it or runs it, as it is written: "Abercrombie & Fitch". */
    val by: List<String> = emptyList(),
    /** "men", "women", "kids" or "baby". */
    val who: String? = null,
    /** What a reading says it would be kept under. */
    val under: List<String> = emptyList(),
    /** The rest of its name, for telling two lists apart when nothing above does. */
    val words: List<String> = emptyList(),
) {
    /** Too little is known to learn anything. */
    val isEmpty: Boolean get() = kind == null && group == null && by.isEmpty() && under.isEmpty()

    /** A reading of a page, with what the page itself says: who sells a thing is often only in the address. */
    public fun joined(page: FiledThing): FiledThing =
        copy(
            kind = kind ?: page.kind,
            group = group ?: page.group,
            who = who ?: page.who,
            by = by + page.by.filterNot { FilingPattern.has(by, it) },
            words = words.ifEmpty { page.words },
        )
}

public class ThingKinds(
    text: String,
    private val icons: ItemIconLibrary,
) {
    private val named = HashMap<String, String>()

    /** By wider kind id. */
    public val labels: Map<String, String> get() = named

    /** Pictures' places in their file, and the words and shops, by wider kind. */
    private val pictures = HashMap<Int, String>()
    private val said = HashMap<String, String>()
    private val shops = HashMap<String, String>()
    private var vague = emptySet<String>()

    init {
        for (line in text.lineSequence()) {
            val fields = line.split('|')
            if (fields.size != 5) continue
            val (id, label, shown, spoken, sellers) = fields
            val phrases = spoken.split(',').filter { it.isNotEmpty() }.map(::phrase)
            if (id == "-") {
                vague = phrases.toSet()
                continue
            }
            named[id] = label
            for (range in shown.split(',').filter { it.isNotEmpty() }) {
                val ends = range.split("..")
                val first = icons.placeOf(ends.first()) ?: continue
                val last = icons.placeOf(ends.last()) ?: continue
                for (place in first..last) pictures[place] = id
            }
            for (word in phrases) said[word] = id
            for (shop in sellers.split(',').filter { it.isNotEmpty() }) shops[phrase(shop)] = id
        }
    }

    // MARK: From a reading

    /** [fields]: its details as label to value. [provider]: who a booking is with. */
    public fun thing(
        title: String?,
        type: String?,
        concepts: List<String>,
        belongs: List<String>,
        fields: List<Pair<String, String>> = emptyList(),
        provider: String? = null,
    ): FiledThing {
        val votes = HashMap<String, Double>()
        BELONGS_WEIGHTS.zip(belongs).forEach { (weight, name) -> vote(votes, name, weight) }
        vote(votes, type.orEmpty(), 2.5)
        for (concept in concepts.take(8)) vote(votes, concept, 0.5)
        voteTitle(votes, title.orEmpty(), 0.6)
        val by = fields.filter { phrase(it.first) in BY_LABELS }.map { it.second } + listOfNotNull(provider)
        val own = type?.takeIf { it.isNotEmpty() }?.let { icons.match(it)?.name ?: it }
        return finish(
            FiledThing(kind = own ?: title?.let { icons.match(it)?.name }, group = top(votes), by = by, under = belongs),
            listOfNotNull(title, type) + belongs,
            title,
        )
    }

    // MARK: From a page

    public fun thing(
        title: String?,
        url: String?,
    ): FiledThing {
        val address = url?.let { ADDRESS.find(it) }
        val host = nameOfHost(hostOf(address?.groupValues?.get(1).orEmpty()))
        val parts = parts(title.orEmpty())
        val path = decoded(address?.groupValues?.get(2).orEmpty()).replace(NOT_LETTERS, " ")
        // A page's title often starts or ends with the shop's name, beside the thing's own, which may start with it too.
        val shop =
            parts
                .filter { (host.isNotEmpty() && isSame(key(it), key(host))) || phrase(it) in shops }
                .minByOrNull { it.length }
        val own = if (parts.size > 1) parts.filter { it != shop } else parts
        val votes = HashMap<String, Double>()
        voteTitle(votes, title.orEmpty(), 2.0)
        vote(votes, path, 1.0)
        val sold =
            (listOf(host.replace("-", " ")) + parts).mapNotNull { part -> hits(tokens(part), shops::get).maxByOrNull { it.length } }
        sold.maxByOrNull { it.length }?.let { votes[it.group] = (votes[it.group] ?: 0.0) + 1.6 }
        // "Nike Sportswear T-Shirt | JD Sports" is by one and sold by the other.
        val makers =
            own.flatMap { part ->
                val tokens = tokens(part)
                hits(tokens, shops::get).map { capitalized(tokens.subList(it.start, it.start + it.length).joinToString(" ")) }
            }
        val seller = shop.takeIf { parts.size > 1 }
        return finish(
            FiledThing(
                kind = icons.match(own.joinToString(", "))?.name,
                group = top(votes),
                by = listOfNotNull(seller ?: host.takeIf { it.isNotEmpty() }?.let(::capitalized)) + makers,
            ),
            listOf(title.orEmpty(), path),
            own.joinToString(" "),
        )
    }

    /** Several things for one list, such as a shopping list: only what most of them are. */
    public fun thing(names: List<String>): FiledThing {
        val most =
            names
                .mapNotNull { thing(it, null).group }
                .groupingBy { it }
                .eachCount()
                .entries
                .sortedWith(compareBy({ -it.value }, { it.key }))
                .firstOrNull()
        return FiledThing(group = most?.takeIf { it.value * 5 >= names.size * 3 }?.key)
    }

    // MARK: Parts

    private fun finish(
        thing: FiledThing,
        spoken: List<String>,
        title: String?,
    ): FiledThing {
        val seen = mutableListOf<String>()
        val by =
            thing.by.filter { name ->
                val key = key(name)
                (key.length in 2..39 && seen.none { isSame(it, key) }).also { if (it) seen += key }
            }
        val all = spoken.flatMap(::tokens).toSet()
        val who = PEOPLE.keys.sorted().firstOrNull { group -> PEOPLE.getValue(group).any { it in all } }
        // The wider kind says those already.
        val under = thing.under.take(5).filter { phrase(it).isNotEmpty() && phrase(it) !in said }
        val known = (tokens(thing.kind.orEmpty()) + by.flatMap(::tokens) + PEOPLE.values.flatten()).toSet()
        val rest =
            tokens(title.orEmpty())
                .filter { word -> word.length > 2 && word.any { it.isLetter() } && word !in known && word !in CUTS }
                .distinct()
        return thing.copy(by = by, who = who, under = under, words = rest.take(8))
    }

    private class Hit(
        val start: Int,
        val length: Int,
        val group: String,
    )

    /** The longest phrases of [tokens] that [group] knows, from the left. */
    private fun hits(
        tokens: List<String>,
        group: (String) -> String?,
    ): List<Hit> {
        val found = mutableListOf<Hit>()
        var at = 0
        while (at < tokens.size) {
            val hit =
                (minOf(LONGEST, tokens.size - at) downTo 1).firstNotNullOfOrNull { length ->
                    group(tokens.subList(at, at + length).joinToString(" "))?.let { Hit(at, length, it) }
                }
            if (hit != null) found += hit
            at += hit?.length ?: 1
        }
        return found
    }

    /** The wider kind of a phrase. */
    private fun group(phrase: String): String? =
        said[phrase] ?: phrase.takeIf { it.length > 2 && it !in vague }?.let { icons.placeCalled(it) }?.let { pictures[it] }

    private fun vote(
        votes: MutableMap<String, Double>,
        text: String,
        weight: Double,
    ) {
        val tokens = tokens(text)
        val found = hits(tokens, ::group)
        found.forEachIndexed { index, hit ->
            val isWide = tokens.subList(hit.start, hit.start + hit.length).joinToString(" ") in said
            votes[hit.group] =
                (votes[hit.group] ?: 0.0) + weight * (if (index == found.lastIndex) 1.0 else 0.4) * (if (isWide) 1.0 else 0.35)
        }
    }

    /** In a title the last thing named before "with", "for" and the like is what it is. */
    private fun voteTitle(
        votes: MutableMap<String, Double>,
        title: String,
        weight: Double,
    ) {
        for (part in parts(title)) {
            val tokens = tokens(part)
            val cut = tokens.indexOfFirst { it in CUTS }.takeIf { it >= 0 } ?: tokens.size
            val found = hits(tokens, ::group)
            val head = found.lastOrNull { it.start < cut }?.start
            for (hit in found) {
                votes[hit.group] =
                    (votes[hit.group] ?: 0.0) + weight * (if (hit.start == head) 1.0 else 0.3) * (if (hit.length > 1) 1.3 else 1.0)
            }
        }
    }

    public companion object {
        private const val LONGEST = 4
        private val BELONGS_WEIGHTS = listOf(3.0, 2.5, 2.0, 1.2, 1.0, 1.0)

        /** The rest of a name after one of these says something about the thing, not what it is. */
        private val CUTS = "with for in of by from on at to and or plus inside featuring".split(' ').toSet()
        private val PEOPLE =
            mapOf(
                "men" to listOf("men", "man"),
                "women" to listOf("women", "woman", "lady"),
                "baby" to listOf("baby", "toddler", "newborn", "infant"),
                "kids" to listOf("kid", "child", "children", "boy", "girl", "junior", "youth"),
            )

        /** What a detail that names a business is called, stemmed. "By" and "from" are as often a person. */
        private val BY_LABELS =
            (
                "brand,maker,make,made by,manufacturer,designer,seller,sold by,shop,store,retailer," +
                    "merchant,busines,run by,organiser,publisher,marca,marque,vendeur,tienda,boutique,loja"
            ).split(',').toSet()
        private val PARTS = UnicodeRegex.compile("\\s[-–—:/]\\s|[|•·()\\[\\]]|:\\s|,\\s")

        /** An address's authority and path, however badly it is written (iOS `URLComponents`). */
        private val ADDRESS = Regex("^(?:[A-Za-z][A-Za-z0-9+.-]*:)?(?://([^/?#]*))?([^?#]*)")
        private val NOT_LETTERS = Regex("[^A-Za-z]+")

        private fun hostOf(authority: String): String =
            authority
                .substringAfterLast('@')
                .substringBefore(':')
                .lowercase(Locale.ROOT)

        private fun decoded(path: String): String = runCatching { URLDecoder.decode(path, "UTF-8") }.getOrDefault(path)

        /** "jd-sports" as "Jd-Sports", as Foundation's `capitalized` writes it. */
        private fun capitalized(text: String): String {
            val out = StringBuilder(text.lowercase(Locale.ROOT))
            for (i in out.indices) if (i == 0 || !out[i - 1].isLetter()) out.setCharAt(i, out[i].uppercaseChar())
            return out.toString()
        }

        /** The clear winner, null when two are close. */
        private fun top(votes: Map<String, Double>): String? {
            val order = votes.entries.sortedWith(compareBy({ -it.value }, { it.key }))
            val first = order.firstOrNull() ?: return null
            return first.key.takeIf { first.value >= 1 && (order.size == 1 || order[1].value < 0.85 * first.value) }
        }

        private fun parts(title: String): List<String> = title.split(PARTS).map { it.trim() }.filter { it.isNotEmpty() }

        private fun tokens(text: String): List<String> = ItemIconLibrary.words(text)

        internal fun phrase(text: String): String = tokens(text).joinToString(" ")

        internal fun key(text: String): String = tokens(text).joinToString("")

        /** "Abercrombie" and "Abercrombie & Fitch" are one; "Next" and "Nextbase" aren't. */
        internal fun isSame(
            a: String,
            b: String,
        ): Boolean {
            val (short, long) = if (a.length < b.length) a to b else b to a
            return a == b || (short.length > 4 && long.startsWith(short))
        }

        /** "abercrombie" of "eu.abercrombie.com", "next" of "www.next.co.uk". */
        internal fun nameOfHost(host: String): String {
            val labels = host.split('.').filter { it.isNotEmpty() }.toMutableList()
            if (labels.size <= 1) return ""
            labels.removeAt(labels.lastIndex)
            if (labels.size > 1 && labels.last() in listOf("co", "com", "org", "net", "gov", "ac")) labels.removeAt(labels.lastIndex)
            return labels.last()
        }
    }
}

package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.UnicodeRegex
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListType
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * The pictures by the words people write for them (iOS `ItemIconLibrary`, ServicesItemIcons.swift). [text] is
 * item-icons.txt, one picture a line: `Name|what people call it|` and the drawing. What they call it is ready to look up,
 * as [words] leaves it;
 * one that ends in * is how a job begins, one in ? a beginning that says less than the thing does. Both phones check themselves against
 * supabase/tests/item-icon-vectors.json.
 */
public class ItemIconLibrary(
    text: String,
) {
    /** [drawing] is `body|solid part|lines on it|lines around it`, each an SVG path. */
    public data class Picture(
        val name: String,
        val drawing: String,
    )

    private val rows = mutableListOf<Picture>()

    /** Rows by phrase, each word cut to its stem. */
    private val phrases = HashMap<String, Picture>()

    /** Rows by what a job begins with: "Call Sam about the cake" is a phone. */
    private val jobs = HashMap<String, Picture>()

    /** The same for beginnings that say less than the thing: "Order a cake" is a cake, "Order the usual" an order. */
    private val openings = HashMap<String, Picture>()
    private val byName = HashMap<String, Picture>()

    /** Where each name is in the file. */
    private val places = HashMap<String, Int>()

    /** The most words in a phrase. */
    private var longest = 1
    private val shown = ConcurrentHashMap<String, String>()

    init {
        for (line in text.lineSequence()) {
            val fields = line.split('|', limit = 3)
            if (fields.size != 3) continue
            val picture = Picture(fields[0], fields[2])
            byName[picture.name] = picture
            places[picture.name] = rows.size
            // A stand-in for a whole aisle has no phrases: it is never an item's own picture.
            for (phrase in fields[1].split(',').filter { it.isNotEmpty() }) {
                when (phrase.last()) {
                    '*' -> jobs[phrase.dropLast(1)] = picture
                    '?' -> openings[phrase.dropLast(1)] = picture
                    else -> phrases[phrase] = picture
                }
                longest = maxOf(longest, phrase.count { it == ' ' } + 1)
            }
            rows += picture
        }
    }

    /** Where a name is in the file, and what the thing called exactly [phrase] (as [words] leaves it) is: for [ThingKinds]. */
    internal fun placeOf(name: String): Int? = places[name]

    internal fun placeCalled(phrase: String): Int? = phrases[phrase]?.let { places[it.name] }

    /**
     * An item's drawing on a list of [type]: its name's, else its aisle's on a list of things to buy, pack or give, and a
     * checklist on any other.
     */
    public fun drawing(
        name: String,
        aisle: AisleCategory,
        type: ListType,
    ): String? {
        val things = type == ListType.GROCERY || type == ListType.PACKING || type == ListType.GIFT
        return shown
            .getOrPut("${if (things) aisle.raw else "-"}|$name") {
                (match(name, job = !things) ?: byName[if (things) standIn(aisle) else "To-Do List"])?.drawing.orEmpty()
            }.ifEmpty { null }
    }

    /**
     * The picture for an item called [name]: the longest phrase in it that has one, and of those the last ("chicken soup"
     * is soup). [job]: on a list of things to do, how the name begins comes first ("Clean the oven", "Call Sam about the
     * cake"), unless the whole of it is one thing.
     */
    public fun match(
        name: String,
        job: Boolean = false,
    ): Picture? {
        val all = words(name)
        if (job) {
            val words = all.filter { word -> word !in SKIPPED && word.none { it.isDigit() } }
            val picture = phrases[words.joinToString(" ")] ?: beginning(words, jobs)?.first
            if (picture != null) return picture
            beginning(words, openings)?.let { (opening, rest) -> return thing(rest) ?: opening }
        }
        // "Tomatoes (cherry)", "Milk, semi skimmed" and "Cheese - mature" start with the thing.
        val head = words(HEAD_END.find(name)?.let { name.substring(0, it.range.first) } ?: name)
        return thing(head) ?: find(all)
    }

    /** The longest beginning of a job that has a picture, and what follows it. */
    private fun beginning(
        words: List<String>,
        beginnings: Map<String, Picture>,
    ): Pair<Picture, List<String>>? =
        (minOf(longest, words.size) downTo 1).firstNotNullOfOrNull { count ->
            beginnings[words.take(count).joinToString(" ")]?.let { it to words.drop(count) }
        }

    private fun thing(words: List<String>): Picture? {
        val cut = (1 until words.size).firstOrNull { words[it] in CUTS } ?: words.size
        return find(words.subList(0, cut)) ?: find(words)
    }

    private fun find(words: List<String>): Picture? {
        var fallback: Picture? = null
        for (length in minOf(longest, words.size) downTo 1) {
            for (start in words.size - length downTo 0) {
                val picture = phrases[words.subList(start, start + length).joinToString(" ")] ?: continue
                if (length > 1 || words[start] !in WEAK) return picture
                fallback = fallback ?: picture
            }
        }
        return fallback
    }

    /** The drawing that stands in for a thing in [aisle] without one of its own. */
    private fun standIn(aisle: AisleCategory): String =
        when (aisle) {
            AisleCategory.PRODUCE -> "Produce Aisle"
            AisleCategory.MEAT_SEAFOOD -> "Meat and Fish Aisle"
            AisleCategory.DAIRY -> "Dairy Aisle"
            AisleCategory.BAKERY -> "Bakery Aisle"
            AisleCategory.CANNED_PANTRY -> "Pantry Aisle"
            AisleCategory.FROZEN -> "Frozen Aisle"
            AisleCategory.BEVERAGES -> "Drinks Aisle"
            AisleCategory.SNACKS -> "Snacks Aisle"
            AisleCategory.SPICES_CONDIMENTS -> "Spices Aisle"
            AisleCategory.HOUSEHOLD -> "Household Aisle"
            AisleCategory.CLEANING -> "Cleaning Aisle"
            AisleCategory.HEALTH_PHARMACY -> "Pharmacy Aisle"
            AisleCategory.OTHER -> "Anything"
        }

    internal companion object {
        /** The rest of a name after one of these describes the thing: "beans in tomato sauce", "card for Sam". */
        val CUTS = setOf("in", "with", "for", "from", "without")

        /** Words that usually say how a thing comes ("a bag of carrots"): they count only where nothing else does. */
        val WEAK =
            (
                "bag box pack packet tin can jar bottle tub tube carton roll piece " +
                    "slice set pair kit case bar block bunch stick cup glass bowl spray mix " +
                    "tray tower star king queen family child kid"
            ).split(' ').toSet()

        /** Left out of a job before it is looked up: "Buy some milk" is milk. */
        val SKIPPED = setOf("a", "an", "the", "some", "of", "x", "buy", "get", "more", "new", "extra")

        val HEAD_END = UnicodeRegex.compile("[(,;]|\\s[-–—]\\s")
        val MARKS = Regex("\\p{Mn}+")
        val APOSTROPHES = Regex("['’]")
        val BETWEEN_WORDS = Regex("[^a-z0-9]+")
        val ENDINGS = listOf("ies" to "y", "ie" to "y", "oes" to "o", "oe" to "o", "ves" to "f", "ve" to "f", "fe" to "f")

        /** Lowercased, without accents or apostrophes, split at anything else, each word cut to its stem. */
        fun words(text: String): List<String> =
            Normalizer
                .normalize(text, Normalizer.Form.NFD)
                .replace(MARKS, "")
                .lowercase(Locale.ROOT)
                .replace(APOSTROPHES, "")
                .split(BETWEEN_WORDS)
                .filter { it.isNotEmpty() }
                .map(::stem)

        /** One form for a word and its plural ("tomatoes" and "tomato", "knives" and "knife"); not always a real word. */
        fun stem(word: String): String {
            for ((end, stem) in ENDINGS) {
                if (word.length > end.length && word.endsWith(end)) return word.dropLast(end.length) + stem
            }
            return when {
                word.length <= 3 || !word.endsWith('s') -> word
                listOf("sses", "shes", "ches", "xes", "zzes").any(word::endsWith) -> word.dropLast(2)
                listOf("ss", "us", "is").any(word::endsWith) -> word
                else -> word.dropLast(1)
            }
        }
    }
}

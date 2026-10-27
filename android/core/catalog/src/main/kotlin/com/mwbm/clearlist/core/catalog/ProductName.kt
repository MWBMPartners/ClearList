package com.mwbm.clearlist.core.catalog

import java.text.Normalizer
import java.util.regex.Pattern

/**
 * Cross-store product keys (iOS `ProductName`, `ServicesProductNaming.swift`).
 * Receipt lines (AI and on-device), list items and analytics queries are all
 * keyed through [canonical], so "TESCO PERFECTLY RIPE MANGO", "Sainsbury's
 * Mango Each" and "ASDA Mango" compare as "mango". Keys are stored and compared
 * across devices, so the rules must match iOS word for word.
 *
 * Rules, in order:
 * 1. Lowercase, fold accents, expand receipt shorthand ("S/S MILK" → "semi skimmed milk").
 * 2. Remove multi-buys, sizes, pack counts and prices.
 * 3. Drop punctuation that isn't part of a word ("50/50", "2%" and "1.5" survive; "&" reads "and").
 * 4. Remove [noise] wherever it appears, except inside kept phrases and multi-word catalog names.
 * 5. Drop bare numbers, and joining words left at either end.
 * 6. An ending that names a catalog item, singular or plural, takes the catalog's spelling.
 *
 * Never empty for a non-blank name; idempotent, so a stored key can be passed through again.
 * Regexes run with Unicode character classes, like ICU's on iOS.
 */
public object ProductName {
    /** Generic, lowercased product key for a raw receipt or list name. */
    public fun canonical(raw: String): String {
        val cleaned = words(applying(quantities, applying(shorthand, folded(raw))))
        val product = trimmingJoiners(withoutNoise(cleaned, protectedPhrases).filter { !isBareNumber(it) })
        if (product.isNotEmpty()) return catalogSpelling(product).joinToString(" ")
        if (cleaned.isNotEmpty()) return cleaned.joinToString(" ")
        return splitOnWhitespace(raw.lowercase()).joinToString(" ")
    }

    // Word lists

    /** Removed wherever they appear: they say where or how a product is sold, not what it is. */
    private val noise: List<List<String>> =
        phrases(
            listOf(
                // Stores
                "tesco",
                "tescos",
                "sainsburys",
                "sainsbury",
                "js",
                "asda",
                "morrisons",
                "morrison",
                "waitrose",
                "aldi",
                "lidl",
                "co op",
                "coop",
                "co operative",
                "m and s",
                "marks and spencer",
                "marks and spencers",
                "marks spencer",
                "iceland",
                "ocado",
                "spar",
                "booths",
                "budgens",
                "costco",
                "amazon",
                "whole foods",
                // Own-brand ranges
                "finest",
                "taste the difference",
                "ttd",
                "by sainsburys",
                "extra special",
                "essential",
                "essentials",
                "just essentials",
                "everyday essentials",
                "everyday",
                "value",
                "smart price",
                "simply",
                "basics",
                "savers",
                "m savers",
                "the best",
                "specially selected",
                "deluxe",
                "cook",
                "gastro",
                "gastropub",
                "collection",
                "no 1",
                "irresistible",
                "duchy",
                "kirkland",
                // Own-label farm brands printed on fresh food
                "redmere farms",
                "rosedene farms",
                "suntrail farms",
                "willow farms",
                "boswell farms",
                "woodside farms",
                "nightingale farms",
                "creamfields",
                "stockwell and co",
                "hearty food co",
                "natures pick",
                "cowbelle",
                "ashfield farm",
                "oaklands",
                "milbona",
                // Marketing, grading and packaging words
                "perfectly",
                "ripe",
                "ripened",
                "ripe and ready",
                "ready to eat",
                "fresh",
                "freshly",
                "freshly squeezed",
                "loose",
                "large",
                "small",
                "medium",
                "jumbo",
                "giant",
                "premium",
                "classic",
                "original",
                "traditional",
                "british",
                "scottish",
                "imported",
                "selected",
                "sweet",
                "juicy",
                "crunchy",
                "smooth",
                "tasty",
                "delicious",
                "succulent",
                "luxury",
                "pure",
                "100%",
                "fairtrade",
                "fair trade",
                "seasonal",
                "class 1",
                "class i",
                "style",
                "fillet",
                "fillets",
                "punnet",
                "each",
                "ea",
                "approx",
                "value pack",
                "multipack",
                "multi pack",
                "family pack",
                "twin pack",
                "big pack",
                "sharing pack",
                "sharing bag",
                // Promotions
                "clubcard price",
                "clubcard",
                "cc price",
                "nectar price",
                "nectar",
                "price",
                "price match",
                "offer",
                "special offer",
                "promo",
                "promotion",
                "multibuy",
                "meal deal",
                "reduced to clear",
                "saving",
                "savings",
                "save",
                "discount",
                "half price",
                "bogof",
                "rollback",
                "was",
                "now",
            ),
        )

    /** Products whose name contains a noise word. */
    private val keptPhrases: List<List<String>> =
        phrases(listOf("sweet chilli", "sweet and sour", "sweet pepper", "fresh pasta", "fillet steak", "cook in sauce"))

    private val joiners = setOf("and", "or", "with", "in", "of", "the", "by", "a", "for", "per", "at")

    private val shorthand: List<Pair<Regex, String>> =
        rewrites(
            listOf(
                """\bs/s(?= milk\b)""" to "semi skimmed",
                """\bs/skim(?:med)?\b""" to "semi skimmed",
                """\bsemi skim\b""" to "semi skimmed",
                """\bw/s(?= milk\b)""" to "whole",
                """\bsk(?= milk\b)""" to "skimmed",
                """\bchkn""" to "chicken",
                """\bbrst\b""" to "breast",
                """\borg\b""" to "organic",
                """\bf/r(?:ange)?\b""" to "free range",
                """\byoghurt""" to "yogurt",
            ),
        )

    /** Multi-buys, sizes, pack counts, prices and per-unit rates, in that order. */
    private val quantities: List<Pair<Regex, String>> =
        rewrites(
            listOf(
                """\b(?:any\s+)?\d+\s*for\s*£?\s*\d+(?:\.\d+)?p?\b""",
                """\b\d+\s*[x×]\s*\d+(?:\.\d+)?\s*(?:kg|g|ml|cl|l|oz)?\b""",
                """\b\d+(?:\.\d+)?\s*(?:kgs?|kilos?|grams?|gms?|gr|g|mg|mcg|ug|µg|iu|ml|cl|ltrs?|litres?|liters?|lt|l|pints?|pts?|oz|lbs?)\b""",
                """\b\d+\s*(?:pks?|packs?|pcs?|pieces?|ct|count)\b""",
                """\b\d+s\b""",
                """\bpack\s+of\s+\d+\b""",
                """(?<![\p{L}\p{N}])[x×]\s*\d+\b""",
                """\b\d+\s*[x×](?!\S)""",
                """-?\s*£\s*-?\d+(?:\.\d{1,2})?""",
                """\b\d+(?:\.\d+)?p\b""",
                """-?\b\d+\.\d{2}\b""",
                """/\s*(?:100g|kg|g|l|ltr|litre|ea|each)\b""",
                """\bper\s+(?:100g|kg|g|l|ltr|litre|ea|each)\b""",
            ).map { it to " " },
        )

    /** In-word punctuation only: apostrophes join, "/" stays between letters or digits, "." between digits, "%" after a digit. */
    private val punctuation: List<Pair<Regex, String>> =
        rewrites(
            listOf(
                """[’‘`']""" to "",
                """&""" to " and ",
                """(?<![0-9])\.|\.(?![0-9])""" to " ",
                """(?<![\p{L}\p{N}])/|/(?![\p{L}\p{N}])""" to " ",
                """(?<![0-9])%""" to " ",
                """[^\p{L}\p{N}./%\s]""" to " ",
            ),
        )

    /** Catalog names as words, grouped by word count, in catalog order. */
    private val catalog: Map<Int, List<List<String>>> by lazy {
        ItemCatalog.itemNames
            .map { words(folded(it)) }
            .filter { it.isNotEmpty() }
            .groupBy { it.size }
    }

    /** [keptPhrases] plus the multi-word catalog names that noise removal would change; longest first. */
    private val protectedPhrases: List<List<String>> by lazy {
        val changed = catalog.values.flatten().filter { it.size > 1 && withoutNoise(it, keptPhrases) != it }
        (keptPhrases + changed).sortedWith(
            compareByDescending<List<String>> { it.size }.thenByDescending { it.joinToString(" ") },
        )
    }

    // Steps

    private fun phrases(list: List<String>): List<List<String>> = list.map { it.split(" ") }.sortedByDescending { it.size }

    private fun rewrites(rules: List<Pair<String, String>>): List<Pair<Regex, String>> =
        rules.map { (pattern, template) -> Pattern.compile(pattern, Pattern.UNICODE_CHARACTER_CLASS).toRegex() to template }

    private fun applying(
        rules: List<Pair<Regex, String>>,
        text: String,
    ): String = rules.fold(text) { acc, (regex, template) -> regex.replace(acc, Regex.escapeReplacement(template)) }

    /** Lowercased with accents removed (Swift `folding(.diacriticInsensitive)`). */
    private fun folded(text: String): String = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(combiningMarks, "")

    private val combiningMarks = Regex("""\p{Mn}+""")

    private fun words(text: String): List<String> = splitOnWhitespace(applying(punctuation, text))

    private fun splitOnWhitespace(text: String): List<String> = text.splitWhere { it.isWhitespace() }

    private fun String.splitWhere(isSeparator: (Char) -> Boolean): List<String> {
        val result = mutableListOf<String>()
        val word = StringBuilder()
        for (char in this) {
            if (isSeparator(char)) {
                if (word.isNotEmpty()) result += word.toString()
                word.clear()
            } else {
                word.append(char)
            }
        }
        if (word.isNotEmpty()) result += word.toString()
        return result
    }

    private fun withoutNoise(
        words: List<String>,
        kept: List<List<String>>,
    ): List<String> {
        val result = mutableListOf<String>()
        var index = 0
        while (index < words.size) {
            val rest = words.subList(index, words.size)
            val keptPhrase = kept.firstOrNull { startsWithItem(rest, it) }
            if (keptPhrase != null) {
                result += rest.take(keptPhrase.size)
                index += keptPhrase.size
                continue
            }
            val noisePhrase = noise.firstOrNull { rest.size >= it.size && rest.subList(0, it.size) == it }
            if (noisePhrase != null) {
                index += noisePhrase.size
            } else {
                result += words[index]
                index += 1
            }
        }
        return result
    }

    private fun isBareNumber(word: String): Boolean = word.all { it in '0'..'9' || it == '.' }

    private fun trimmingJoiners(words: List<String>): List<String> = words.dropWhile { it in joiners }.dropLastWhile { it in joiners }

    /** The longest ending that names a catalog item, respelled as the catalog does. */
    private fun catalogSpelling(words: List<String>): List<String> {
        for (length in words.size downTo 1) {
            val tail = words.takeLast(length)
            val names = catalog[length].orEmpty().filter { startsWithItem(tail, it) }
            val name = names.firstOrNull { it == tail } ?: names.firstOrNull() ?: continue
            return words.dropLast(length) + name
        }
        return words
    }

    /** Whether [words] starts with [item], its last word singular or plural. */
    private fun startsWithItem(
        words: List<String>,
        item: List<String>,
    ): Boolean {
        val last = item.lastOrNull() ?: return false
        if (words.size < item.size) return false
        val candidate = words.subList(0, item.size)
        return candidate.dropLast(1) == item.dropLast(1) && isInflection(candidate.last(), last)
    }

    private fun isInflection(
        a: String,
        b: String,
    ): Boolean {
        fun isPlural(
            plural: String,
            singular: String,
        ) = plural == singular + "s" || plural == singular + "es" || (singular.endsWith("y") && plural == singular.dropLast(1) + "ies")
        return a == b || isPlural(a, b) || isPlural(b, a)
    }
}

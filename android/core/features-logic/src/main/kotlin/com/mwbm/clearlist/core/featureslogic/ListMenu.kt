package com.mwbm.clearlist.core.featureslogic

// The few general words that say what a list is for, when the person lets the AI see their lists (A13): what is sent of a list
// beside its name. iOS `ListMenu` in UtilitiesListDescription.swift, with the same answers on
// ios/ClearlistTests/ListMenuVectors.json. Pure; nothing is sent from here.

public object ListMenu {
    public const val MAX_WORDS: Int = 6
    private const val MAX_LENGTH = 40
    private val breaks = Regex("""[,;.:()\n\r\t/&+]+""")

    /**
     * What the menu says a list is for, best first: the person's own purpose, then its description, then what at least two of the
     * things they placed there ([PurposeItem.chosen]) were to be kept under, by the reading. A phrase with a word of anything on the
     * list, a name, a number or a sensitive word is left out. [language]: the phone's, "en".
     */
    public fun words(
        name: String,
        purpose: String?,
        about: List<String>,
        items: List<PurposeItem>,
        language: String,
    ): List<String> {
        if (SensitiveWords.isHeld((listOf(name, purpose.orEmpty()) + items.map { it.title }).joinToString("\n"))) return emptyList()
        val read = items.take(ListPurpose.MAX_ITEMS)
        val own = forms(name) + forms(purpose)
        val names = names(name) + names(purpose.orEmpty())
        val things = read.flatMap { ListPurpose.words(it.title) }.filter { it !in ListPurpose.WIDE && it !in ListPurpose.VAGUE }
        val specific = things.map(ListPurpose::form).toSet() - own + names
        val counts = LinkedHashMap<Set<String>, Pair<String, Int>>()
        for (item in read.filter { it.chosen }) {
            val seen = mutableSetOf<Set<String>>()
            for (phrase in item.belongs.take(ListPurpose.MAX_BELONGS)) {
                val key = forms(phrase)
                if (key.isEmpty() || !seen.add(key)) continue
                val old = counts[key]
                counts[key] = (old?.first ?: phrase) to (old?.second ?: 0) + 1
            }
        }
        val under =
            counts.values
                .filter { it.second >= 2 }
                .sortedByDescending { it.second }
                .map { it.first }
        val out = mutableListOf<String>()
        for (raw in purpose.orEmpty().split(breaks) + about + under) {
            val phrase = raw.trim().split(Regex("\\s+")).joinToString(" ")
            val said = forms(phrase)
            val isGeneral =
                phrase.codePointCount(0, phrase.length) <= MAX_LENGTH &&
                    isPlain(phrase) &&
                    !ListPurpose.words(phrase).all { it in ListPurpose.VAGUE } &&
                    said.none { it in specific } &&
                    (language in NOUNS || !hasCapitalInside(phrase)) &&
                    !SensitiveWords.mentions(phrase)
            if (out.size < MAX_WORDS && isGeneral && out.none { forms(it) == said }) out += phrase
        }
        return out
    }

    /** Languages that write every noun with a capital. */
    private val NOUNS = setOf("de", "lb")

    private fun forms(text: String?): Set<String> = ListPurpose.words(text).map(ListPurpose::form).toSet()

    /** Letters only, as the server asks of these words: so no number, amount, link or markup. */
    private fun isPlain(text: String): Boolean {
        val points = text.codePoints().toArray()
        if (points.isEmpty() || !Character.isLetter(points[0])) return false
        return points.all {
            Character.isLetter(it) ||
                it < 0x80 &&
                it.toChar() in " '-" ||
                it == 0x2019 ||
                Character.getType(it).toByte() in
                setOf(Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK)
        }
    }

    private fun startsUpper(word: String): Boolean = word.isNotEmpty() && Character.isUpperCase(word.codePointAt(0))

    /** "gifts for Hannah", but not "DIY jobs" or "Garden". */
    private fun hasCapitalInside(text: String): Boolean =
        text.split(' ').drop(1).any { word -> startsUpper(word) && word.any(Char::isLowerCase) }

    /** The words of what the person wrote that a capital in the middle of a sentence, or "Sam's", says are a name. */
    private fun names(text: String): Set<String> {
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val isSentence = words.any { it.codePointCount(0, it.length) > 3 && Character.isLowerCase(it.codePointAt(0)) }
        return words
            .flatMapIndexed { index, word ->
                if (!startsUpper(word)) return@flatMapIndexed emptyList()
                val own = word.indexOfFirst { it == '\'' || it == '\u2019' }
                listOfNotNull(word.take(own.coerceAtLeast(0)).ifEmpty { null }, word.takeIf { isSentence && index > 0 })
            }.flatMap(::forms)
            .toSet()
    }
}

package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ListType

/**
 * An amount typed with the item's name (F3, docs/plans/designs/F3-fewer-taps-everywhere.md §1; iOS `TypedAmount`,
 * UtilitiesTypedAmount.swift): "2 milk", "500g mince" or "milk x2" adds the item with its quantity in the one submit,
 * instead of three more taps in Item Details. Written without regular expressions or locale rules, so the JVM and ART
 * read it alike.
 */
public object TypedAmount {
    public data class Typed(
        val name: String,
        val quantity: Double,
        /** An item unit's raw value ([com.mwbm.clearlist.core.model.ItemUnit.raw]). */
        val unit: String,
    )

    /**
     * Whether the add bar reads amounts on a list of this kind: not on to-do lists, where "2 loads of washing" is a
     * job's name, not two of something.
     */
    public fun applies(type: ListType): Boolean = type != ListType.TODO

    /**
     * The name and amount typed, or null when the text holds no amount (the whole text is then the name):
     * - a count first: "2 milk", "2x milk", "2 x milk" (whole numbers 1–99);
     * - a weight, volume or pack first, joined or spaced, with an optional "of": "500g mince", "1.5 kg potatoes",
     *   "2 bunches of coriander" (up to 9999, at most two decimals, a point or a comma);
     * - a count last after an x: "milk x2", "milk x 2".
     *
     * Nothing else counts: "2% milk", "7up", "1st aid kit", "10:30 dentist", "Toy Story 2" and "2 kg" stay names.
     * The name keeps its words and case, single-spaced.
     */
    public fun parse(text: String): Typed? {
        val words = splitWords(text)
        if (words.size < 2) return null
        return if (isDigit(words[0][0])) leading(words) else trailing(words)
    }

    private fun leading(words: List<String>): Typed? {
        val (value, suffix) = numberAtStartOf(words[0]) ?: return null
        val unit: String
        var start = 1
        if (suffix.isEmpty()) {
            val spaced = unitWord(words[1])
            when {
                spaced != null -> {
                    if (words.size < 3) return null // "2 kg": no name
                    unit = spaced
                    start = 2
                }
                isTimes(words[1]) -> {
                    if (words.size < 3) return null // "2 x": no name
                    unit = EACH
                    start = 2
                }
                else -> unit = EACH
            }
        } else if (isTimes(suffix)) {
            unit = EACH
        } else {
            unit = unitWord(suffix) ?: return null // "2%", "7up", "1st", "10:30"
        }
        if (words[start].lowercase() == "of") {
            if (words.size <= start + 1) return null
            start += 1
        }
        if (!fits(value, unit)) return null
        return named(words.subList(start, words.size), value, unit)
    }

    private fun trailing(words: List<String>): Typed? {
        val last = words.last()
        if (isTimes(last.take(1))) {
            wholeCount(last.drop(1))?.let { return named(words.subList(0, words.size - 1), it.toDouble(), EACH) }
        }
        if (words.size >= 3 && isTimes(words[words.size - 2])) {
            wholeCount(last)?.let { return named(words.subList(0, words.size - 2), it.toDouble(), EACH) }
        }
        return null
    }

    private fun named(
        words: List<String>,
        quantity: Double,
        unit: String,
    ): Typed? {
        val name = words.joinToString(" ")
        // Code points, so a letter outside the Basic Multilingual Plane counts as Swift's Character.isLetter does.
        if (name.codePoints().noneMatch(Character::isLetter)) return null
        return Typed(name, quantity, unit)
    }

    /**
     * The number a word starts with (1–4 digits, then optionally a point or comma and 1–2 digits) and what follows it;
     * null when the word doesn't start with one ("1,000g" and "12345" don't).
     */
    private fun numberAtStartOf(word: String): Pair<Double, String>? {
        var i = 0
        while (i < word.length && isDigit(word[i])) i++
        if (i !in 1..4) return null
        var text = word.substring(0, i)
        if (i < word.length && (word[i] == '.' || word[i] == ',')) {
            var j = i + 1
            while (j < word.length && isDigit(word[j])) j++
            if (j - i - 1 !in 1..2) return null
            text += "." + word.substring(i + 1, j)
            i = j
        }
        val value = text.toDoubleOrNull() ?: return null
        return value to word.substring(i)
    }

    /** A count after an x: 1–99, written with 1–2 digits. */
    private fun wholeCount(text: String): Int? {
        if (text.length !in 1..2 || !text.all(::isDigit)) return null
        return text.toInt().takeIf { it >= 1 }
    }

    /** Counts, packs, bunches and dozens are whole, 1–99; weights and volumes are above 0 and up to 9999. */
    private fun fits(
        value: Double,
        unit: String,
    ): Boolean {
        if (value <= 0) return false
        return when (unit) {
            EACH, "pack", "bunch", "dozen" -> value == Math.rint(value) && value <= 99
            else -> value <= 9999
        }
    }

    /** The words of [text], split at Unicode white space (Swift's `Character.isWhitespace`). */
    private fun splitWords(text: String): List<String> {
        val words = mutableListOf<String>()
        val word = StringBuilder()
        for (c in text) {
            if (isSpace(c)) {
                if (word.isNotEmpty()) words += word.toString()
                word.clear()
            } else {
                word.append(c)
            }
        }
        if (word.isNotEmpty()) words += word.toString()
        return words
    }

    /**
     * Unicode's White_Space characters, listed: Kotlin's `isWhitespace` also takes U+001C–U+001F and leaves out U+0085,
     * so it isn't Swift's set.
     */
    private fun isSpace(c: Char): Boolean =
        c in '\u0009'..'\u000D' ||
            c == ' ' ||
            c == '\u0085' ||
            c == '\u00A0' ||
            c == '\u1680' ||
            c in '\u2000'..'\u200A' ||
            c == '\u2028' ||
            c == '\u2029' ||
            c == '\u202F' ||
            c == '\u205F' ||
            c == '\u3000'

    private fun isTimes(word: String): Boolean = word == "x" || word == "X" || word == "×"

    private fun isDigit(c: Char): Boolean = c in '0'..'9'

    /** The item unit (raw value) a word names, any case. */
    private fun unitWord(word: String): String? = UNITS[word.lowercase()]

    private const val EACH = "each"

    private val UNITS: Map<String, String> =
        buildMap {
            listOf(
                "kg" to listOf("kg", "kgs", "kilo", "kilos", "kilogram", "kilograms"),
                "g" to listOf("g", "gram", "grams"),
                "lb" to listOf("lb", "lbs", "pound", "pounds"),
                "oz" to listOf("oz"),
                "L" to listOf("l", "litre", "litres", "liter", "liters"),
                "ml" to listOf("ml", "millilitre", "millilitres", "milliliter", "milliliters"),
                "pack" to listOf("pack", "packs"),
                "bunch" to listOf("bunch", "bunches"),
                "dozen" to listOf("dozen"),
            ).forEach { (unit, names) -> names.forEach { put(it, unit) } }
        }
}

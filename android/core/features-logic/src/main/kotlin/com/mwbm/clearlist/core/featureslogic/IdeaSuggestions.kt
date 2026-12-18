package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ListItem
import java.text.Normalizer
import java.util.Locale

/**
 * The ideas offered above a day's add bar (F2 §3, docs/plans/designs/F2-fewer-taps-itineraries.md; iOS `IdeaSuggestions`,
 * UtilitiesIdeaSuggestions.swift): one tap puts an idea on the day being looked at.
 */
public object IdeaSuggestions {
    /** At most this many chips show. */
    public const val LIMIT: Int = 3

    /** What's typed in the add bar, read for the chips: the text to search for, and the time a picked idea takes. */
    public data class Typed(
        val query: String,
        val startMinute: Int?,
    )

    /**
     * The add bar's text as [PlanTextParser] reads it: "10:30 colos" searches for "colos" and puts a picked idea at 10:30.
     * Nothing typed searches for nothing (the first ideas show). A time alone ("10:30", on its way to "10:30 Colosseum")
     * also searches for nothing and keeps its time: the parser reads a lone time as a name, so it's read again with a
     * word after it, and is a time when that word is all the name there is.
     */
    public fun typed(
        text: String,
        locale: Locale = Locale.getDefault(),
    ): Typed {
        val draft = PlanTextParser.parse(text, locale) ?: return Typed("", null)
        if (draft.startMinute != null) return Typed(draft.name, draft.startMinute)
        val probe = PlanTextParser.parse("$text x", locale)
        if (probe?.startMinute != null && probe.name == "x") return Typed("", probe.startMinute)
        return Typed(draft.name, null)
    }

    /**
     * Up to [limit] of [ideas] for [query], in [ideas]' order within each group. Crossed-out ideas never show. An empty
     * query takes the first ones. Otherwise names are folded ([fold]): a name with a word that starts with the query comes
     * first, then a name that merely contains it; others don't show.
     */
    public fun <T> pick(
        query: String,
        ideas: List<T>,
        name: (T) -> String,
        crossedOut: (T) -> Boolean,
        limit: Int = LIMIT,
    ): List<T> {
        if (limit <= 0) return emptyList()
        val live = ideas.filterNot(crossedOut)
        val needle = fold(query.trim())
        if (needle.isEmpty()) return live.take(limit)
        val starts = mutableListOf<T>()
        val contains = mutableListOf<T>()
        for (idea in live) {
            val haystack = fold(name(idea))
            when {
                startsAWord(haystack, needle) -> starts += idea
                haystack.contains(needle) -> contains += idea
            }
        }
        return (starts + contains).take(limit)
    }

    /** [pick] over plans: their names, and [ListItem.isCrossedOut]. */
    public fun pick(
        query: String,
        ideas: List<ListItem>,
        limit: Int = LIMIT,
    ): List<ListItem> = pick(query, ideas, { it.name }, { it.isCrossedOut }, limit)

    /**
     * Canonical decomposition, combining marks (nonspacing, Mn) dropped, then lowercased without a locale's rules: "Café"
     * and "CAFE" both fold to "cafe".
     */
    public fun fold(text: String): String {
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
        val kept = StringBuilder(decomposed.length)
        var i = 0
        while (i < decomposed.length) {
            val cp = decomposed.codePointAt(i)
            if (Character.getType(cp) != Character.NON_SPACING_MARK.toInt()) kept.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return kept.toString().lowercase(Locale.ROOT)
    }

    /** Whether [needle] starts somewhere in [haystack] that isn't preceded by a letter or a digit. */
    internal fun startsAWord(
        haystack: String,
        needle: String,
    ): Boolean {
        var from = 0
        while (true) {
            val at = haystack.indexOf(needle, from)
            if (at < 0) return false
            if (at == 0 || !isWordScalar(haystack.codePointBefore(at))) return true
            from = at + 1
        }
    }

    /** Letters (any L category) and decimal digits (Nd): the scalars a word is made of. Same set as iOS. */
    internal fun isWordScalar(cp: Int): Boolean =
        when (Character.getType(cp)) {
            Character.UPPERCASE_LETTER.toInt(),
            Character.LOWERCASE_LETTER.toInt(),
            Character.TITLECASE_LETTER.toInt(),
            Character.MODIFIER_LETTER.toInt(),
            Character.OTHER_LETTER.toInt(),
            Character.DECIMAL_DIGIT_NUMBER.toInt(),
            -> true
            else -> false
        }
}

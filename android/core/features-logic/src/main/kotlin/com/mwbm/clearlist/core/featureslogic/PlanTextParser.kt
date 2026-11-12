package com.mwbm.clearlist.core.featureslogic

import java.text.DateFormatSymbols
import java.util.Locale

/**
 * What the add bar understood: the plan's [name], its start as minutes after local midnight, its length in minutes and
 * the text to look up as its place (iOS `PlanDraft`, UtilitiesPlanParser.swift).
 */
public data class PlanDraft(
    val name: String,
    val startMinute: Int? = null,
    val durationMinutes: Int? = null,
    val placeQuery: String? = null,
)

/** What an interpreter may use: the day the plan is going on (null for Ideas), the stop's zone and place name. */
public data class PlanContext(
    val day: String?,
    val timeZoneId: String,
    val nearPlaceName: String? = null,
)

public interface PlanTextInterpreting {
    public suspend fun interpret(
        text: String,
        context: PlanContext,
    ): PlanDraft?
}

/** The only interpreter: the on-device parser. */
public class OnDevicePlanInterpreter(
    private val locale: Locale = Locale.getDefault(),
) : PlanTextInterpreting {
    override suspend fun interpret(
        text: String,
        context: PlanContext,
    ): PlanDraft? = PlanTextParser.parse(text, locale)
}

public object PlanParsing {
    /** An AI interpreter isn't built: the owner hasn't enabled it. A constant, not a setting. */
    public const val AI_ENABLED: Boolean = false
}

/**
 * The trip add bar's parser (docs/plans/designs/M5-trips.md §6.6), a port of iOS's `PlanTextParser`
 * (UtilitiesPlanParser.swift): a hand-written scanner over code points, no regular expressions (so no `\d`/`\s` question
 * on ART), with character classes pinned here: Unicode decimal digits (Nd) by `Character.getType`, white space by an
 * explicit list, letters folded in ASCII only.
 */
public object PlanTextParser {
    private enum class Meridiem { AM, PM }

    private class Clock(
        val hour: Int,
        val minute: Int,
        val end: Int,
        val meridiem: Meridiem? = null,
        /** A bare number: only a time next to a range's other side that has am/pm. */
        val bare: Boolean = false,
        /** "10h30", "10 Uhr": always 24-hour. */
        val fixed24: Boolean = false,
    )

    private class Time(
        val start: Int,
        val duration: Int?,
        val end: Int,
    )

    public fun parse(
        text: String,
        locale: Locale,
    ): PlanDraft? {
        val s = trimmed(text.codePoints().toArray().toList()).map(::asciiDigit).toIntArray()
        if (s.isEmpty()) return null
        val symbols = meridiemSymbols(locale)

        var time: Time? = null
        if (s.size > 2 && lower(s[0]) == 'a'.code && lower(s[1]) == 't'.code && isSpace(s[2])) {
            time = clockTime(s, skipSpaces(s, 3), symbols)
        }
        if (time == null) time = clockTime(s, 0, symbols)

        var rest = s.toList()
        var hasTime = false
        if (time != null && time.end < s.size && isSpace(s[time.end])) {
            val restStart = skipSpaces(s, time.end)
            if (restStart < s.size) {
                rest = s.toList().subList(restStart, s.size)
                hasTime = true
            }
        }
        var name = rest
        var place: List<Int>? = null
        for (index in rest.indices.reversed()) {
            if (rest[index] != '@'.code) continue
            if (!((index == 0 && hasTime) || (index > 0 && isSpace(rest[index - 1])))) continue
            val query = trimmed(rest.subList(index + 1, rest.size))
            if (query.isEmpty()) continue
            name = trimmed(rest.subList(0, index)).ifEmpty { query }
            place = query
            break
        }
        if (name.isEmpty()) return null
        return PlanDraft(string(name), if (hasTime) time?.start else null, if (hasTime) time?.duration else null, place?.let(::string))
    }

    // Times

    /** A time or a range at [from]: its start minute, its length (null for a single time or an empty range) and the index after it. */
    private fun clockTime(
        s: IntArray,
        from: Int,
        symbols: List<Pair<String, Meridiem>>,
    ): Time? {
        val a = clock(s, from, symbols) ?: return null
        val q = skipSpaces(s, a.end)
        var operatorEnd: Int? = null
        if (q < s.size && isDash(s[q])) {
            operatorEnd = q + 1
        } else if (q + 2 < s.size && lower(s[q]) == 't'.code && lower(s[q + 1]) == 'o'.code && (isSpace(s[q + 2]) || isDigit(s[q + 2]))) {
            operatorEnd = q + 2
        }
        if (operatorEnd != null) {
            val b = clock(s, skipSpaces(s, operatorEnd), symbols)
            val first = b?.let { minute(a, it) }
            val second = b?.let { minute(it, a) }
            if (b != null && first != null && second != null) {
                val length = Math.floorMod(second - first, 1_440)
                return Time(first, if (length == 0) null else length, b.end)
            }
        }
        val single = minute(a, null) ?: return null
        return Time(single, null, a.end)
    }

    /** The minute of day of [clock], taking am/pm from [other] when it has none; null for a bare number without one. */
    private fun minute(
        clock: Clock,
        other: Clock?,
    ): Int? {
        var meridiem = clock.meridiem
        if (meridiem == null && !clock.fixed24 && clock.hour in 1..12) meridiem = other?.meridiem
        if (meridiem != null) {
            if (clock.hour !in 1..12) return null
            return ((clock.hour % 12) + (if (meridiem == Meridiem.PM) 12 else 0)) * 60 + clock.minute
        }
        if (clock.bare || clock.hour > 23) return null
        return clock.hour * 60 + clock.minute
    }

    private fun clock(
        s: IntArray,
        p: Int,
        symbols: List<Pair<String, Meridiem>>,
    ): Clock? {
        var i = p
        var hour = 0
        var digits = 0
        while (i < s.size && isDigit(s[i]) && digits < 2) {
            hour = hour * 10 + (s[i] - '0'.code)
            i++
            digits++
        }
        if (digits == 0 || (i < s.size && isDigit(s[i]))) return null

        val m = if (i < s.size && (s[i] == ':'.code || s[i] == '.'.code)) twoDigits(s, i + 1) else null
        if (m != null) {
            if (m.first > 59) return null
            val mer = meridiem(s, m.second, symbols)
            if (mer != null) return if (hour in 1..12) Clock(hour, m.first, mer.second, mer.first) else null
            if (hour > 23) return null
            val end = uhr(s, m.second)
            return Clock(hour, m.first, end ?: m.second, fixed24 = end != null)
        }
        if (i < s.size && lower(s[i]) == 'h'.code) {
            val hm = twoDigits(s, i + 1)
            if (hm != null) {
                return if (hour <= 23 && hm.first <= 59) Clock(hour, hm.first, hm.second, fixed24 = true) else null
            }
            if (i + 1 == s.size || isBoundary(s[i + 1])) {
                return if (hour <= 23) Clock(hour, 0, i + 1, fixed24 = true) else null
            }
        }
        val uhrEnd = uhr(s, i)
        if (uhrEnd != null) return if (hour <= 23) Clock(hour, 0, uhrEnd, fixed24 = true) else null
        val mer = meridiem(s, i, symbols)
        if (mer != null) return if (hour in 1..12) Clock(hour, 0, mer.second, mer.first) else null
        return Clock(hour, 0, i, bare = true)
    }

    /** Exactly two digits at [i], not followed by a third: their value and the index after them. */
    private fun twoDigits(
        s: IntArray,
        i: Int,
    ): Pair<Int, Int>? {
        if (i + 1 >= s.size || !isDigit(s[i]) || !isDigit(s[i + 1]) || (i + 2 < s.size && isDigit(s[i + 2]))) return null
        return (s[i] - '0'.code) * 10 + (s[i + 1] - '0'.code) to i + 2
    }

    /** An optional single space, then "Uhr" ending at a word boundary; the index after it. */
    private fun uhr(
        s: IntArray,
        i: Int,
    ): Int? {
        val k = if (i < s.size && isSpace(s[i])) i + 1 else i
        return if (word(s, k, "uhr")) k + 3 else null
    }

    /** An optional single space, then am/pm (`am`, `pm`, `a.m.`, `p.m.`, the locale's symbols) ending at a boundary. */
    private fun meridiem(
        s: IntArray,
        i: Int,
        symbols: List<Pair<String, Meridiem>>,
    ): Pair<Meridiem, Int>? {
        val k = if (i < s.size && isSpace(s[i])) i + 1 else i
        for ((token, meridiem) in symbols) {
            if (word(s, k, token)) return meridiem to k + token.codePointCount(0, token.length)
        }
        return null
    }

    /** Whether [token] (lowercase) is at [i] in any case and followed by the end, a space or a range's dash. */
    private fun word(
        s: IntArray,
        i: Int,
        token: String,
    ): Boolean {
        val length = token.codePointCount(0, token.length)
        if (length == 0 || i + length > s.size || (i + length != s.size && !isBoundary(s[i + length]))) return false
        return String(s, i, length).lowercase(Locale.ROOT) == token
    }

    /** `a.m.` and `p.m.` first, then `am`, `pm`, then the locale's own. */
    private fun meridiemSymbols(locale: Locale): List<Pair<String, Meridiem>> {
        val symbols = mutableListOf("a.m." to Meridiem.AM, "p.m." to Meridiem.PM, "am" to Meridiem.AM, "pm" to Meridiem.PM)
        val local = DateFormatSymbols.getInstance(locale).amPmStrings
        for ((symbol, meridiem) in listOf(local[0] to Meridiem.AM, local[1] to Meridiem.PM)) {
            val token = symbol.lowercase(Locale.ROOT)
            if (token.isNotEmpty() && symbols.none { it.first == token }) symbols.add(token to meridiem)
        }
        return symbols
    }

    // Characters

    /** Unicode White_Space. */
    private fun isSpace(c: Int): Boolean =
        c in 0x09..0x0D ||
            c == 0x20 ||
            c == 0x85 ||
            c == 0xA0 ||
            c == 0x1680 ||
            c in 0x2000..0x200A ||
            c == 0x2028 ||
            c == 0x2029 ||
            c == 0x202F ||
            c == 0x205F ||
            c == 0x3000

    private fun isDash(c: Int): Boolean = c == '-'.code || c == 0x2013 || c == 0x2014

    private fun isBoundary(c: Int): Boolean = isSpace(c) || isDash(c)

    private fun isDigit(c: Int): Boolean = c in '0'.code..'9'.code

    private fun lower(c: Int): Int = if (c in 'A'.code..'Z'.code) c + 32 else c

    /** Every Unicode decimal digit (Nd) as its ASCII digit. */
    private fun asciiDigit(c: Int): Int {
        if (Character.getType(c) != Character.DECIMAL_DIGIT_NUMBER.toInt()) return c
        val value = Character.digit(c, 10)
        return if (value in 0..9) '0'.code + value else c
    }

    private fun skipSpaces(
        s: IntArray,
        from: Int,
    ): Int {
        var i = from
        while (i < s.size && isSpace(s[i])) i++
        return i
    }

    private fun trimmed(s: List<Int>): List<Int> = s.dropWhile(::isSpace).dropLastWhile(::isSpace)

    private fun string(s: List<Int>): String = String(s.toIntArray(), 0, s.size)
}

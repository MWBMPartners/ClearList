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
        /** "12.50", "2h": a time at the start, but likely money or a length at the end (F5 §4). */
        val loose: Boolean = false,
    )

    private class Tail(
        val nameEnd: Int,
        val start: Int,
        val duration: Int?,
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
        var start: Int? = null
        var duration: Int? = null
        if (time != null && time.end < s.size && isSpace(s[time.end])) {
            val restStart = skipSpaces(s, time.end)
            if (restStart < s.size) {
                rest = s.toList().subList(restStart, s.size)
                hasTime = true
                start = time.start
                duration = time.duration
            }
        }
        // F5 §4 (docs/plans/designs/F5-trip-setup.md): else a time that ends the text, "Lunch @ V&A Waterfront at 12:30".
        if (!hasTime) {
            trailingTime(s, symbols)?.let { tail ->
                rest = s.toList().subList(0, tail.nameEnd)
                hasTime = true
                start = tail.start
                duration = tail.duration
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
        // F5 §4: or a time that ends the name, before its place: "Lunch 12:30 @ V&A Waterfront".
        if (!hasTime && place != null) {
            trailingTime(name.toIntArray(), symbols)?.let { tail ->
                name = name.subList(0, tail.nameEnd)
                start = tail.start
                duration = tail.duration
            }
        }
        if (name.isEmpty()) return null
        return PlanDraft(string(name), start, duration, place?.let(::string))
    }

    /**
     * A time or range that ends [s] (F5 §4): after a space, with an optional "at" before it that goes with it, and written as a
     * time ("19:30", "7pm", "10h30", "10 Uhr", "9-11:30", never "12.50" or "2h"). [Tail.nameEnd] is where the text before it
     * ends; null when no text would be left, or the text before ends in "@" (the place is the time).
     */
    private fun trailingTime(
        s: IntArray,
        symbols: List<Pair<String, Meridiem>>,
    ): Tail? {
        for (k in 1 until s.size) {
            if (!isSpace(s[k - 1]) || !isDigit(s[k])) continue
            val found = clockTime(s, k, symbols, strict = true)
            if (found == null || found.end != s.size) continue
            var nameEnd = trimmedEnd(s, k)
            if (nameEnd >= 2 &&
                lower(s[nameEnd - 2]) == 'a'.code &&
                lower(s[nameEnd - 1]) == 't'.code &&
                (nameEnd == 2 || isSpace(s[nameEnd - 3]))
            ) {
                nameEnd = trimmedEnd(s, nameEnd - 2)
            }
            if (nameEnd == 0 || s[nameEnd - 1] == '@'.code) return null
            return Tail(nameEnd, found.start, found.duration)
        }
        return null
    }

    /** The index after the last non-space before [index]. */
    private fun trimmedEnd(
        s: IntArray,
        index: Int,
    ): Int {
        var end = index
        while (end > 0 && isSpace(s[end - 1])) end--
        return end
    }

    // Times

    /**
     * A time or a range at [from]: its start minute, its length (null for a single time or an empty range) and the index after
     * it. [strict] (a time at the end) refuses "12.50" and "2h".
     */
    private fun clockTime(
        s: IntArray,
        from: Int,
        symbols: List<Pair<String, Meridiem>>,
        strict: Boolean = false,
    ): Time? {
        val a = clock(s, from, symbols) ?: return null
        if (strict && a.loose) return null
        val q = skipSpaces(s, a.end)
        var operatorEnd: Int? = null
        if (q < s.size && isDash(s[q])) {
            operatorEnd = q + 1
        } else if (q + 2 < s.size && lower(s[q]) == 't'.code && lower(s[q + 1]) == 'o'.code && (isSpace(s[q + 2]) || isDigit(s[q + 2]))) {
            operatorEnd = q + 2
        }
        if (operatorEnd != null) {
            val b = clock(s, skipSpaces(s, operatorEnd), symbols)
            val read = if (b != null && !(strict && b.loose)) range(a, b) else null
            if (b != null && read != null) return Time(read.first, read.second, b.end)
        }
        val single = minute(a, null) ?: return null
        return Time(single, null, a.end)
    }

    /**
     * A range's start and length (null when empty), or null when it can't be read. A side without am/pm takes the other's, and
     * flips when that would run the range backwards: "11-1pm" is 11:00–13:00 (F5 §4). A bare hour next to a side with minutes is
     * a 24-hour time ("9-11:30"), unless the range would then run past midnight ("11:30-1").
     */
    private fun range(
        a: Clock,
        b: Clock,
    ): Pair<Int, Int?>? {
        var from = minute(a, b) ?: return null
        var to = minute(b, a) ?: return null
        if (to < from) {
            if (inherits(a, b)) {
                from = (from + 720) % 1_440
            } else if (inherits(b, a)) {
                to = (to + 720) % 1_440
            }
        }
        val bare24 = (a.bare && !inherits(a, b)) || (b.bare && !inherits(b, a))
        if (bare24 && to <= from) return null
        val length = Math.floorMod(to - from, 1_440)
        return from to (if (length == 0) null else length)
    }

    /** Whether [clock] takes its am/pm from [other]. */
    private fun inherits(
        clock: Clock,
        other: Clock,
    ): Boolean = clock.meridiem == null && other.meridiem != null && !clock.fixed24 && clock.hour in 1..12

    /**
     * The minute of day of [clock], taking am/pm from [other] when it has none; null for a bare number without one, unless
     * [other] is a time with minutes (F5 §4).
     */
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
        if ((clock.bare && other?.bare != false) || clock.hour > 23) return null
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
            return Clock(hour, m.first, end ?: m.second, fixed24 = end != null, loose = s[i] == '.'.code && end == null)
        }
        if (i < s.size && lower(s[i]) == 'h'.code) {
            val hm = twoDigits(s, i + 1)
            if (hm != null) {
                return if (hour <= 23 && hm.first <= 59) Clock(hour, hm.first, hm.second, fixed24 = true) else null
            }
            if (i + 1 == s.size || isBoundary(s[i + 1])) {
                return if (hour <= 23) Clock(hour, 0, i + 1, fixed24 = true, loose = true) else null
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

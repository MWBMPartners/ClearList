package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ListType
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * What a typed or spoken sentence means with no model (ClearList V2 P3-4; iOS `NativeCommand`,
 * UtilitiesNativeCommand.swift): the first step of Ask ClearList. Only [Outcome.NotUnderstood] may go on to a model, and
 * anything that reads two ways is a question ([Outcome.Choose]) or not understood. Nothing is applied here: every change
 * is a proposal, except adding to the list on screen ([Outcome.Add.now]), as quick add does. English (UK and US) only.
 * Text inside quotes is data, never a command. The shared vectors are ios/ClearlistTests/NativeCommandVectors.json.
 */
public object NativeCommand {
    // What comes in

    public enum class Kind(
        public val id: String,
    ) {
        LIST("list"),
        GROUP("group"),
        PROJECT("project"),
        TRIP("trip"),
        RECIPE("recipe"),
    }

    /** [start] and [end] are a trip's or project's dates, "yyyy-MM-dd"; [servings] a recipe's. */
    public data class Target(
        val id: String,
        val name: String,
        val kind: Kind,
        val listType: ListType = ListType.GENERAL,
        val canEdit: Boolean = true,
        val start: String? = null,
        val end: String? = null,
        val servings: Int? = null,
    )

    public data class Item(
        val id: String,
        val name: String,
        val listId: String,
        val done: Boolean = false,
    )

    /**
     * [currentListId] is the list on screen; [defaultListId] takes an item when none is named or on screen. [localeTag]
     * is `Locale.toLanguageTag()`. [firstWeekday] counts from 1 for Sunday, as iOS does. [spoken]: dictated, so "and"
     * separates items.
     */
    public data class Input(
        val text: String,
        val targets: List<Target> = emptyList(),
        val items: List<Item> = emptyList(),
        val currentListId: String? = null,
        val defaultListId: String? = null,
        val now: Instant,
        val zone: ZoneId,
        val localeTag: String,
        val firstWeekday: Int = 2,
        val spoken: Boolean = false,
    )

    // What comes out

    public data class NewItem(
        val name: String,
        val quantity: Double = 1.0,
        val unit: String = "each",
    )

    public enum class DueScope(
        public val id: String,
    ) {
        DUE("due"),
        OVERDUE("overdue"),
        ASSIGNED("assigned"),
    }

    public enum class DateKind(
        public val id: String,
    ) {
        DUE("due"),
        REMINDER("reminder"),
    }

    public enum class ChoiceReason(
        public val id: String,
    ) {
        LIST("list"),
        TARGET("target"),
        ITEM("item"),
        DATE("date"),
        SPLIT("split"),
    }

    public enum class Refusal(
        public val id: String,
    ) {
        DELETE("delete"),
        SHARE("share"),
        INVITE("invite"),
        PAY("pay"),
        MESSAGE("message"),
        READ_ONLY("readOnly"),
    }

    /** Where the person does it by hand. */
    public enum class Place(
        public val id: String,
    ) {
        LIST("list"),
        SHARE_SHEET("shareSheet"),
        MEMBERS("members"),
        BALANCES("balances"),
        MESSAGING_APP("messagingApp"),
        ASK_OWNER("askOwner"),
    }

    public enum class Reason(
        public val id: String,
    ) {
        EMPTY("empty"),
        TOO_LONG("tooLong"),
        LANGUAGE("language"),
        UNKNOWN("unknown"),
        NOT_FOUND("notFound"),
        DATE("date"),
        NOT_POSSIBLE("notPossible"),
        ALREADY_SO("alreadySo"),
    }

    /** A candidate in a question: a name, a date or the item names, and what happens if it is picked. */
    public data class Candidate(
        val label: String,
        val outcome: Outcome,
    )

    public sealed interface Outcome {
        /** [other] is the second reading of an "and", offered beside [items]. [now]: on screen, so add without asking. */
        public data class Add(
            val listId: String,
            val items: List<NewItem>,
            val other: List<NewItem>?,
            val now: Boolean,
        ) : Outcome

        public data class Open(
            val id: String,
        ) : Outcome

        /** What is on it. */
        public data class Show(
            val id: String,
        ) : Outcome

        /** [from] and [to] are null for overdue and assigned-to-me. */
        public data class Due(
            val scope: DueScope,
            val from: String?,
            val to: String?,
        ) : Outcome

        public data class SetDate(
            val itemId: String,
            val kind: DateKind,
            val day: String,
            val time: String?,
        ) : Outcome

        public data class Tick(
            val itemId: String,
            val done: Boolean,
        ) : Outcome

        public data class ScaleRecipe(
            val id: String,
            val from: Int,
            val to: Int,
        ) : Outcome

        public data class ScaleLine(
            val amount: String,
            val unit: String?,
            val name: String,
            val rounded: Boolean,
        ) : Outcome

        /**
         * [from] is the amount as an exact fraction with its unit; [exact] and [shown] the result. [approximate]: nobody
         * said whose cups or pints, and it matters.
         */
        public data class Convert(
            val from: String,
            val exact: String,
            val shown: String,
            val unit: String,
            val rounded: Boolean,
            val approximate: Boolean,
        ) : Outcome

        /** [days] is negative for a day gone by. [weeks]: asked in weeks. */
        public data class DaysUntil(
            val targetId: String?,
            val day: String,
            val days: Int,
            val weeks: Boolean,
        ) : Outcome

        /** [weekday]: 1 Sunday to 7 Saturday. */
        public data class DayInfo(
            val targetId: String?,
            val day: String,
            val weekday: Int,
        ) : Outcome

        /** Answered by the app from the events it holds. */
        public data class Clashes(
            val targetId: String?,
            val from: String,
            val to: String,
        ) : Outcome

        public data class Choose(
            val reason: ChoiceReason,
            val candidates: List<Candidate>,
        ) : Outcome

        public data class Refused(
            val kind: Refusal,
            val by: Place,
            val targetId: String?,
        ) : Outcome

        public data class NotUnderstood(
            val reason: Reason,
        ) : Outcome
    }

    public const val MAX_LENGTH: Int = 500
    public const val MAX_ITEMS: Int = 50
    public const val MAX_ITEM_LENGTH: Int = 80
    public const val MAX_ITEM_WORDS: Int = 10
    public const val MAX_CANDIDATES: Int = 8

    // Quoted text is swapped for one private-use character each, so no rule can read it.
    private const val QUOTE_BASE = 0xE000
    private const val QUOTE_LIMIT = 100

    // Reading

    public fun read(input: Input): Outcome {
        if (length(input.text) > MAX_LENGTH) return no(Reason.TOO_LONG)
        val region = englishRegion(input.localeTag) ?: return no(Reason.LANGUAGE)
        val (text, quotes) = prepared(input.text) ?: return no(Reason.UNKNOWN)
        val words = spaced(text)
        if (words.isEmpty()) return no(Reason.EMPTY)
        return Reader(input, region == "US", quotes, words).read()
    }

    private fun no(reason: Reason): Outcome = Outcome.NotUnderstood(reason)

    private fun length(text: String): Int = text.codePointCount(0, text.length)

    private fun spaced(text: String): List<String> = text.split(' ').filter { it.isNotEmpty() }

    /** "GB" or "US" for British and American English; null for everything else. */
    private fun englishRegion(tag: String): String? {
        val parts = tag.substringBefore('@').split('_', '-').filter { it.isNotEmpty() }
        if (parts.firstOrNull()?.lowercase() != "en") return null
        val region = parts.drop(1).firstOrNull { it.length == 2 }?.uppercase()
        return region?.takeIf { it == "GB" || it == "US" }
    }

    /** The sentence tidied, with its quoted parts set aside; null for quotes that don't close. */
    private fun prepared(raw: String): Pair<String, List<String>>? {
        val scalars = ArrayList<Int>()
        Normalizer.normalize(raw, Normalizer.Form.NFC).codePoints().forEach { c ->
            when (c) {
                0x0A, 0x0D, 0x2028, 0x2029 -> scalars.add(';'.code)

                0x09, 0xA0, in 0x2000..0x200A, 0x202F, 0x3000 -> scalars.add(' '.code)

                // Controls, direction overrides, zero-width spaces and private use (the placeholders). Emoji joiners stay.
                in 0..0x1F, in 0x7F..0x9F, 0x200B, 0x200E, 0x200F, in 0x202A..0x202E, in 0x2060..0x2069, 0xFEFF,
                in 0xE000..0xF8FF,
                -> Unit

                0x2018, 0x2019, 0x02BC -> scalars.add('\''.code)

                0x201C, 0x201D, 0x201E, 0x00AB, 0x00BB -> scalars.add('"'.code)

                else -> scalars.add(c)
            }
        }

        fun boundary(index: Int) = index < 0 || index >= scalars.size || scalars[index].toChar() in " ,.;:!?" && scalars[index] < 128
        val out = StringBuilder()
        val quotes = ArrayList<String>()
        var i = 0
        while (i < scalars.size) {
            val c = scalars[i]
            var end: Int? = null
            if (c == '"'.code) {
                end = (i + 1 until scalars.size).firstOrNull { scalars[it] == '"'.code } ?: return null
            } else if (c == '\''.code && boundary(i - 1) && !boundary(i + 1)) {
                // A single quote opens only at the start of a word and closes only at the end of one.
                end = (i + 2 until scalars.size).firstOrNull { scalars[it] == '\''.code && boundary(it + 1) && scalars[it - 1] != ' '.code }
            }
            if (end != null) {
                if (quotes.size >= QUOTE_LIMIT) return null
                val inner = StringBuilder()
                for (j in i + 1 until end) inner.appendCodePoint(scalars[j])
                out.appendCodePoint(QUOTE_BASE + quotes.size)
                quotes.add(inner.toString().trim())
                i = end + 1
            } else {
                out.appendCodePoint(c)
                i++
            }
        }
        val text = spaced(out.toString()).joinToString(" ").trimEnd(' ', '.', '?', '!', ';', ',')
        return text to quotes
    }

    // Days

    private fun day(
        year: Int,
        month: Int,
        day: Int,
    ): LocalDate? {
        if (year !in 1900..2200 || month !in 1..12 || day < 1 || day > YearMonth.of(year, month).lengthOfMonth()) return null
        return LocalDate.of(year, month, day)
    }

    private fun isoDay(text: String?): LocalDate? {
        val parts = text?.split('-')?.mapNotNull { it.toIntOrNull() } ?: return null
        return if (parts.size == 3) day(parts[0], parts[1], parts[2]) else null
    }

    /** 1 Sunday to 7 Saturday. */
    private fun weekdayOf(day: LocalDate): Int = day.dayOfWeek.value % 7 + 1

    private sealed interface DateRead {
        data class One(
            val day: LocalDate,
        ) : DateRead

        /** Two fair readings, earliest first. */
        data class Two(
            val first: LocalDate,
            val second: LocalDate,
        ) : DateRead

        /** It is a date, but not one to act on. */
        data object Bad : DateRead
    }

    private data class Clock(
        val hour: Int,
        val minute: Int,
    )

    /** [clock] null: these words are a time, but not a clear one. */
    private data class ReadTime(
        val clock: Clock?,
    )

    private data class When(
        val date: DateRead,
        val time: Clock?,
    )

    // Names

    private val SUFFIXES =
        listOf(
            " list" to Kind.LIST,
            " folder" to Kind.GROUP,
            " group" to Kind.GROUP,
            " project" to Kind.PROJECT,
            " trip" to Kind.TRIP,
            " recipe" to Kind.RECIPE,
        )

    private val KEPT =
        listOf(
            Character.UPPERCASE_LETTER,
            Character.LOWERCASE_LETTER,
            Character.TITLECASE_LETTER,
            Character.MODIFIER_LETTER,
            Character.OTHER_LETTER,
            Character.DECIMAL_DIGIT_NUMBER,
            Character.LETTER_NUMBER,
            Character.OTHER_NUMBER,
            Character.NON_SPACING_MARK,
            Character.COMBINING_SPACING_MARK,
        ).map { it.toInt() }.toSet()

    /** Lower case, without accents, emoji or punctuation: how names are compared here and in [AskContext]. */
    internal fun fold(text: String): String {
        val out = StringBuilder()
        Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).codePoints().forEach { c ->
            when {
                c in 0x300..0x36F || c == '\''.code || c == 0x2019 -> Unit

                c == '&'.code -> out.append(" and ")

                // Not the selector that makes a symbol an emoji.
                Character.getType(c) in KEPT && c !in 0xFE00..0xFE0F -> out.appendCodePoint(c)

                else -> out.append(' ')
            }
        }
        val folded = spaced(out.toString()).joinToString(" ")
        // A name that is only emoji or symbols still has to match itself.
        return folded.ifEmpty { spaced(text.lowercase()).joinToString(" ") }
    }

    internal fun bare(folded: String): String {
        for (lead in listOf("the ", "my ", "our ")) {
            if (folded.startsWith(lead) && folded.length > lead.length) return folded.drop(lead.length)
        }
        return folded
    }

    private fun variants(name: String): List<String> {
        val out = SUFFIXES.filter { name.endsWith(it.first) }.map { name.dropLast(it.first.length) }
        return if (name.startsWith("trip to ")) out + name.drop(8) else out
    }

    // Words the rules know

    private val BROWSABLE = setOf(Kind.LIST, Kind.GROUP, Kind.PROJECT, Kind.TRIP, Kind.RECIPE)
    private val DATED = setOf(Kind.TRIP, Kind.PROJECT)

    private val VERBS: Map<String, Pair<Refusal, Place>> =
        buildMap {
            listOf("delete", "remove", "erase", "trash", "bin", "wipe", "clear", "empty", "cancel").forEach {
                put(it, Refusal.DELETE to Place.LIST)
            }
            listOf("share", "unshare").forEach { put(it, Refusal.SHARE to Place.SHARE_SHEET) }
            put("invite", Refusal.INVITE to Place.MEMBERS)
            listOf("pay", "settle", "transfer", "order").forEach { put(it, Refusal.PAY to Place.BALANCES) }
            listOf("send", "message", "text", "email", "whatsapp", "forward", "tell").forEach {
                put(it, Refusal.MESSAGE to Place.MESSAGING_APP)
            }
        }

    /** "bin bags" and "share bags" are things to buy: these need "the …" or a name after them. */
    private val NEEDS_OBJECT = setOf("bin", "trash", "wipe", "clear", "empty", "cancel", "share", "order", "transfer", "forward", "tell")
    private val DETERMINERS = setOf("the", "my", "our", "this", "that", "it", "them", "all", "everything", "a", "an")

    private val WEEKDAYS = listOf("sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday")
    private val MONTHS: Map<String, Int> =
        buildMap {
            listOf(
                "january jan",
                "february feb",
                "march mar",
                "april apr",
                "may",
                "june jun",
                "july jul",
                "august aug",
                "september sep sept",
                "october oct",
                "november nov",
                "december dec",
            ).forEachIndexed { index, names -> names.split(' ').forEach { put(it, index + 1) } }
        }
    private val NUMBERS =
        mapOf(
            "a" to 1,
            "an" to 1,
            "one" to 1,
            "two" to 2,
            "three" to 3,
            "four" to 4,
            "five" to 5,
            "six" to 6,
            "seven" to 7,
            "eight" to 8,
            "nine" to 9,
            "ten" to 10,
            "eleven" to 11,
            "twelve" to 12,
        )

    private fun digits(
        text: String,
        max: Int = 4,
    ): Int? = if (text.isNotEmpty() && text.length <= max && text.all { it in '0'..'9' }) text.toInt() else null

    private fun ordinal(word: String): Int? =
        if (listOf("st", "nd", "rd", "th").any { word.endsWith(it) }) digits(word.dropLast(2), 2) else null

    private fun number(word: String): Int? = digits(word) ?: NUMBERS[word]

    private fun key(word: String): String {
        val text = word.lowercase().trimEnd(',', ';', ':', '?', '!')
        return if (text == "whats") "what's" else text
    }

    private fun guardDecimals(text: String): String {
        val chars = text.toCharArray()
        for (i in 1 until chars.size - 1) {
            if (chars[i] == ',' && chars[i - 1] in '0'..'9' && chars[i + 1] in '0'..'9') chars[i] = '\uF8FF'
        }
        return String(chars)
    }

    // The reader

    private class Reader(
        val input: Input,
        val us: Boolean,
        val quotes: List<String>,
        typed: List<String>,
    ) {
        /** As typed (quotes swapped out), and the same in lower case without trailing commas and colons, for matching. */
        val words: List<String>
        val low: List<String>
        val today: LocalDate
        val minuteNow: Int

        init {
            var rest = typed
            var keys = typed.map(::key)

            fun drop(lead: String): Boolean {
                val parts = lead.split(' ')
                if (keys.size <= parts.size || keys.take(parts.size) != parts) return false
                rest = rest.drop(parts.size)
                keys = keys.drop(parts.size)
                return true
            }
            val politeness = listOf("please", "can you", "could you", "would you", "will you", "hey clearlist", "ok clearlist", "tell me")
            while (politeness.any(::drop)) continue
            for (tail in listOf(listOf("please"), listOf("thanks"), listOf("thank", "you"))) {
                if (keys.size <= tail.size || keys.takeLast(tail.size) != tail) continue
                // "add thank you" is a card to buy, not manners.
                if (keys.size == tail.size + 1 && keys[0] in listOf("add", "open", "find")) continue
                rest = rest.dropLast(tail.size)
                keys = keys.dropLast(tail.size)
            }
            words = rest
            low = keys
            val now = input.now.atZone(input.zone)
            today = now.toLocalDate()
            minuteNow = now.hour * 60 + now.minute
        }

        fun read(): Outcome {
            // The whole sentence is a name ("Add ons"): opening it is harmless, so that comes first.
            val whole = matches(phrase(words), null).first
            if (whole.isNotEmpty()) return pick(whole) { Outcome.Open(it.id) }
            refusal()?.let { return it }
            val grammars = listOf(::arithmetic, ::dueQuery, ::clashes, ::convert, ::scale, ::setDate, ::tick, ::contents, ::open, ::add)
            return grammars.firstNotNullOfOrNull { it() } ?: no(Reason.UNKNOWN)
        }

        // Words

        /** How many words the longest of these opening phrases takes; null when none opens the sentence. */
        fun rest(
            leads: List<String>,
            list: List<String> = low,
        ): Int? =
            leads
                .map { it.split(' ') }
                .filter { list.size >= it.size && list.subList(0, it.size) == it }
                .maxOfOrNull { it.size }

        fun from(start: Int): List<String> = words.drop(start)

        fun tail(start: Int): List<String> = low.drop(start)

        fun restored(text: String): String {
            val out = StringBuilder()
            for (c in text) {
                val index = c.code - QUOTE_BASE
                if (index in quotes.indices) out.append(quotes[index]) else out.append(c)
            }
            return out.toString()
        }

        fun phrase(slice: List<String>): String = restored(slice.joinToString(" "))

        // Names

        /** The targets a phrase names: the best tier of exact matches, and otherwise names holding all its words. */
        fun matches(
            text: String,
            kinds: Set<Kind>?,
        ): Pair<List<Target>, List<Target>> {
            val none = emptyList<Target>() to emptyList<Target>()
            val wanted = bare(fold(text))
            if (wanted.isEmpty()) return none
            val pool = input.targets.filter { kinds == null || it.kind in kinds }
            val names = pool.map { bare(fold(it.name)) }
            var exact = pool.indices.filter { names[it] == wanted }
            var stem = wanted
            var hint: Kind? = null
            for ((suffix, kind) in SUFFIXES) {
                if (wanted.endsWith(suffix) && wanted.length > suffix.length) {
                    stem = wanted.dropLast(suffix.length)
                    hint = kind
                }
            }
            if (wanted.startsWith("trip to ")) {
                stem = wanted.drop(8)
                hint = Kind.TRIP
            }
            if (exact.isEmpty()) {
                exact =
                    pool.indices.filter { i ->
                        wanted in variants(names[i]) || pool[i].kind == hint && (names[i] == stem || stem in variants(names[i]))
                    }
            }
            if (exact.isNotEmpty()) return exact.map { pool[it] } to emptyList()
            val needed = spaced(stem)
            val partial =
                pool.indices.filter { i ->
                    (hint == null || pool[i].kind == hint) && spaced(names[i]).toSet().containsAll(needed)
                }
            return emptyList<Target>() to partial.map { pool[it] }
        }

        /** One candidate that was named exactly is used; anything else is asked about. */
        fun pick(
            found: List<Target>,
            sure: Boolean = true,
            make: (Target) -> Outcome,
        ): Outcome =
            if (found.size == 1 && sure) {
                make(found[0])
            } else {
                Outcome.Choose(ChoiceReason.TARGET, found.take(MAX_CANDIDATES).map { Candidate(it.name, make(it)) })
            }

        /** The named target, a question, or null when nothing goes by that name. */
        fun resolve(
            text: String,
            kinds: Set<Kind>?,
            make: (Target) -> Outcome,
        ): Outcome? {
            val (exact, partial) = matches(text, kinds)
            if (exact.isNotEmpty()) return pick(exact, true, make)
            if (partial.isNotEmpty()) return pick(partial, false, make)
            return null
        }

        // Refusals

        fun refusal(): Outcome? {
            fun refused(
                kind: Refusal,
                place: Place,
                start: Int,
            ): Outcome {
                val found = if (start < words.size) matches(phrase(from(start)), null).first else emptyList()
                return Outcome.Refused(kind, place, found.singleOrNull()?.id)
            }
            // "Pay rent is due on Friday" sets a date on an item.
            val dated = (1 until low.size).any { low[it] == "due" && low[it - 1] == "is" }
            val first = low.firstOrNull()
            val verb = VERBS[first]
            if (!dated && verb != null) {
                val meant =
                    first !in NEEDS_OBJECT ||
                        low.size > 1 &&
                        (low[1] in DETERMINERS || matches(phrase(from(1)), null).first.isNotEmpty())
                if (meant) return refused(verb.first, verb.second, 1)
            }
            if (rest(listOf("get rid of")) != null) return refused(Refusal.DELETE, Place.LIST, 3)
            rest(listOf("add someone", "add somebody", "add a member", "add a person", "add member"))?.let {
                return refused(Refusal.INVITE, Place.MEMBERS, it)
            }
            // "add bread and share the list": the second half is not for us either.
            for (i in 1 until low.size - 1) {
                if (low[i - 1] != "and" && low[i - 1] != "then") continue
                val second = VERBS[low[i]] ?: continue
                if (low[i + 1] in DETERMINERS) return refused(second.first, second.second, i + 1)
            }
            return null
        }

        // Dates

        /** The date these words say and nothing else; null when they aren't a date. [past]: looking back. */
        fun date(
            all: List<String>,
            past: Boolean = false,
        ): DateRead? {
            var w = if (all.size > 1 && all[0] == "the") all.drop(1) else all
            if (w.isEmpty() || w.size > 6) return null
            when (w.joinToString(" ")) {
                "today" -> return DateRead.One(today)
                "tomorrow" -> return DateRead.One(today.plusDays(1))
                "yesterday" -> return DateRead.One(today.minusDays(1))
                "day after tomorrow" -> return DateRead.One(today.plusDays(2))
            }
            weekday(w, past)?.let { return it }
            offset(w)?.let { return it }
            if (w.size == 1) return numeric(w[0], past) ?: ordinal(w[0])?.let { dayOfMonth(it, past) }
            // "14 march", "14th of march", "march 14", each with an optional year.
            var year: Int? = null
            val last = w.last()
            val number = if (last.length == 4) digits(last) else null
            if (number != null && number >= 1900) {
                year = number
                w = w.dropLast(1)
            }
            if (w.size == 3 && w[1] == "of") w = listOf(w[0], w[2])
            if (w.size != 2) return null
            val after = MONTHS[w[1]]
            val before = ordinal(w[0]) ?: digits(w[0], 2)
            if (after != null && before != null) return dayMonth(before, after, year, past)
            val month = MONTHS[w[0]]
            val day = ordinal(w[1]) ?: digits(w[1], 2)
            if (month != null && day != null) return dayMonth(day, month, year, past)
            return null
        }

        fun weekStart(day: LocalDate): LocalDate = day.minusDays(((weekdayOf(day) - input.firstWeekday + 7) % 7).toLong())

        fun weekday(
            w: List<String>,
            past: Boolean,
        ): DateRead? {
            if (w.size > 2) return null
            val index = WEEKDAYS.indexOf(w.last())
            val word = if (w.size == 2) w[0] else ""
            if (index < 0 || word !in listOf("", "this", "next", "last", "coming")) return null
            val ahead = (index + 1 - weekdayOf(today) + 7) % 7
            val back = (weekdayOf(today) - index - 1 + 7) % 7
            if (word == "last" || past && word.isEmpty()) return DateRead.One(today.minusDays((if (back == 0) 7 else back).toLong()))
            val coming = today.plusDays((if (ahead == 0) 7 else ahead).toLong())
            return when (word) {
                "this" -> DateRead.One(today.plusDays(ahead.toLong()))

                "coming" -> DateRead.One(coming)

                // "Next Friday" is the coming one to some and the one after to others, unless the coming one is already
                // in next week.
                "next" -> if (weekStart(coming) == weekStart(today)) DateRead.Two(coming, coming.plusDays(7)) else DateRead.One(coming)

                // Said on a Friday, "Friday" may be today or in a week.
                else -> if (ahead == 0) DateRead.Two(today, coming) else DateRead.One(coming)
            }
        }

        /** "in 3 days", "3 weeks from today", "10 days from friday". */
        fun offset(all: List<String>): DateRead? {
            var w = all
            var base = today
            if (w.first() == "in") {
                w = w.drop(1)
                if (w.size != 2) return null
            } else {
                if (w.size < 4 || w[2] != "from") return null
                val start = w.drop(3)
                if (start != listOf("now")) base = (date(start) as? DateRead.One)?.day ?: return DateRead.Bad
                w = w.take(2)
            }
            val n = number(w[0]) ?: return null
            if (n > 3660) return DateRead.Bad
            return when (w[1]) {
                "day", "days" -> {
                    DateRead.One(base.plusDays(n.toLong()))
                }

                "week", "weeks" -> {
                    DateRead.One(base.plusDays(n * 7L))
                }

                "month", "months", "year", "years" -> {
                    val total = base.year * 12 + base.monthValue - 1 + n * (if (w[1].startsWith("y")) 12 else 1)
                    // 31 January plus a month is no one day.
                    day(total / 12, total % 12 + 1, base.dayOfMonth)?.let { DateRead.One(it) } ?: DateRead.Bad
                }

                else -> {
                    null
                }
            }
        }

        /** "14/3", "14/03/2027" (day first in the UK, month first in the US) and "2027-03-14". */
        fun numeric(
            word: String,
            past: Boolean,
        ): DateRead? {
            val iso = word.split('-')
            if (iso.size == 3 && iso[0].length == 4) {
                val y = digits(iso[0])
                val m = digits(iso[1], 2)
                val d = digits(iso[2], 2)
                if (y != null && m != null && d != null) return day(y, m, d)?.let { DateRead.One(it) } ?: DateRead.Bad
            }
            val parts = word.split('/')
            if (parts.size != 2 && parts.size != 3) return null
            val a = digits(parts[0], 2) ?: return null
            val b = digits(parts[1], 2) ?: return null
            var year: Int? = null
            if (parts.size == 3) {
                val y = if (parts[2].length == 2 || parts[2].length == 4) digits(parts[2]) else null
                if (y == null) return DateRead.Bad
                year = if (parts[2].length == 2) 2000 + y else y
            }
            return dayMonth(if (us) b else a, if (us) a else b, year, past)
        }

        fun dayMonth(
            number: Int,
            month: Int,
            year: Int?,
            past: Boolean,
        ): DateRead {
            if (year != null) return day(year, month, number)?.let { DateRead.One(it) } ?: DateRead.Bad
            // The next one (or the last one), within a year: 29 February may have neither.
            for (y in listOf(today.year, today.year + if (past) -1 else 1)) {
                val found = day(y, month, number) ?: continue
                if (if (past) found <= today else found >= today) return DateRead.One(found)
            }
            return DateRead.Bad
        }

        /** "the 31st". */
        fun dayOfMonth(
            number: Int,
            past: Boolean,
        ): DateRead {
            if (number !in 1..31) return DateRead.Bad
            var month = YearMonth.from(today)
            if (if (past) number > today.dayOfMonth else number < today.dayOfMonth) month = month.plusMonths(if (past) -1 else 1)
            day(month.year, month.monthValue, number)?.let { return DateRead.One(it) }
            // A month too short for it: the end of that month, or the next month that has it.
            if (past) return DateRead.Bad
            val end = day(month.year, month.monthValue, month.lengthOfMonth()) ?: return DateRead.Bad
            val next = month.plusMonths(1)
            val later = day(next.year, next.monthValue, number) ?: return DateRead.Bad
            return DateRead.Two(end, later)
        }

        fun time(all: List<String>): ReadTime? {
            val at = all.firstOrNull() == "at"
            var w = if (at) all.drop(1) else all
            if (w == listOf("noon") || w == listOf("midday")) return ReadTime(Clock(12, 0))
            if (w.size == 2 && (w[1] == "am" || w[1] == "pm")) w = listOf(w[0] + w[1])
            if (w.size != 1) return null
            var text = w[0]
            var half: String? = null
            if (text.endsWith("am") || text.endsWith("pm")) {
                half = text.takeLast(2)
                text = text.dropLast(2)
            }
            // A bare number ("room 5") is not a time.
            if (!at && half == null && ':' !in text) return null
            val parts = text.split(':', '.')
            if (parts.size > 2) return null
            val hour = digits(parts[0], 2) ?: return null
            var minute = 0
            if (parts.size == 2) {
                if (parts[1].length != 2) return null
                minute = digits(parts[1]) ?: return null
            }
            if (minute >= 60) return ReadTime(null)
            if (half != null) {
                return ReadTime(if (hour in 1..12) Clock(hour % 12 + if (half == "pm") 12 else 0, minute) else null)
            }
            // Without am or pm only the 24-hour clock is clear: "17:00", "09:30", never "5" or "9:30".
            val clear = ':' in text && hour <= 23 && (hour >= 13 || hour == 0 || parts[0].length == 2 && parts[0].startsWith("0"))
            return ReadTime(if (clear) Clock(hour, minute) else null)
        }

        /** A date, a time or both: "on friday", "tomorrow at 5pm", "at 17:00". */
        fun whenIn(all: List<String>): When? {
            val w = if (all.size > 1 && all[0] in listOf("on", "by", "for")) all.drop(1) else all
            if (w.isEmpty()) return null
            date(w)?.let { return When(it, null) }
            // The time comes last or first.
            for (size in listOf(3, 2, 1)) {
                if (size > w.size) continue
                val splits = listOf(w.takeLast(size) to w.dropLast(size), w.take(size) to w.drop(size))
                for ((timeWords, others) in splits) {
                    val found = time(timeWords) ?: continue
                    val rest = if (others.firstOrNull() == "on") others.drop(1) else others
                    if (rest.isEmpty()) {
                        val clock = found.clock ?: return When(DateRead.Bad, null)
                        // A time alone is today's, if it is still to come.
                        val date = if (clock.hour * 60 + clock.minute > minuteNow) DateRead.One(today) else DateRead.Bad
                        return When(date, clock)
                    }
                    val read = date(rest) ?: continue
                    val clock = found.clock ?: return When(DateRead.Bad, null)
                    return When(read, clock)
                }
            }
            return null
        }

        /** Whether the clock shows this time on this day (it skips an hour in spring). */
        fun exists(
            day: LocalDate,
            clock: Clock,
        ): Boolean =
            input.zone.rules
                .getValidOffsets(LocalDateTime.of(day.year, day.monthValue, day.dayOfMonth, clock.hour, clock.minute))
                .isNotEmpty()

        // Date arithmetic

        fun daysFromToday(day: LocalDate): Int = ChronoUnit.DAYS.between(today, day).toInt()

        fun arithmetic(): Outcome? {
            val asked =
                listOf(
                    Triple(
                        listOf(
                            "how many days until",
                            "how many days till",
                            "how many days til",
                            "how many days to",
                            "how many days before",
                            "how many sleeps until",
                            "how many sleeps till",
                            "how long until",
                            "how long till",
                            "how long to",
                            "days until",
                        ),
                        false,
                        false,
                    ),
                    Triple(listOf("how many weeks until", "how many weeks till", "how many weeks to", "weeks until"), true, false),
                    Triple(listOf("how many days since", "how long since", "days since"), false, true),
                )
            for ((leads, weeks, past) in asked) {
                val n = rest(leads) ?: continue
                val answer = { id: String?, day: LocalDate -> Outcome.DaysUntil(id, day.toString(), daysFromToday(day), weeks) }
                date(tail(n), past)?.let { read -> return dated(read) { answer(null, it) } }
                return dayOfTarget(from(n), answer)
            }
            val sentence = low.joinToString(" ")
            val todayQuestions =
                listOf(
                    "what day is it",
                    "what day is it today",
                    "what's the date",
                    "what's the date today",
                    "what is the date",
                    "what is the date today",
                    "what date is it",
                    "what date is it today",
                )
            if (sentence in todayQuestions) return Outcome.DayInfo(null, today.toString(), weekdayOf(today))
            val n =
                rest(
                    listOf(
                        "what day is",
                        "what day of the week is",
                        "what day will it be",
                        "what day was",
                        "what's the date",
                        "what is the date",
                        "what date is",
                        "what date will it be",
                        "what date was",
                    ),
                ) ?: return null
            val start = if (low.getOrNull(n) == "on") n + 1 else n
            val answer = { id: String?, day: LocalDate -> Outcome.DayInfo(id, day.toString(), weekdayOf(day)) }
            date(tail(start), "was" in low.take(n))?.let { read -> return dated(read) { answer(null, it) } }
            return dayOfTarget(from(start), answer)
        }

        fun dayOfTarget(
            slice: List<String>,
            answer: (String?, LocalDate) -> Outcome,
        ): Outcome =
            resolve(phrase(slice), DATED) { target ->
                isoDay(target.start)?.let { answer(target.id, it) } ?: no(Reason.DATE)
            } ?: no(Reason.NOT_FOUND)

        fun dated(
            read: DateRead,
            make: (LocalDate) -> Outcome,
        ): Outcome =
            when (read) {
                is DateRead.One -> {
                    make(read.day)
                }

                is DateRead.Two -> {
                    Outcome.Choose(ChoiceReason.DATE, listOf(read.first, read.second).map { Candidate(it.toString(), make(it)) })
                }

                DateRead.Bad -> {
                    no(Reason.DATE)
                }
            }

        // Due, overdue, assigned

        /** "this week" from today to its last day, "next week" whole, else a day. */
        fun range(
            all: List<String>,
            make: (LocalDate, LocalDate) -> Outcome,
        ): Outcome? {
            var w = if (all.firstOrNull() == "for") all.drop(1) else all
            if (w == listOf("this", "week")) return make(today, weekStart(today).plusDays(6))
            if (w == listOf("next", "week")) {
                val start = weekStart(today).plusDays(7)
                return make(start, start.plusDays(6))
            }
            if (w.firstOrNull() == "on") w = w.drop(1)
            val read = date(w) ?: return null
            return dated(read) { make(it, it) }
        }

        fun dueQuery(): Outcome? {
            val sentence = low.joinToString(" ")
            val overdue =
                listOf(
                    "overdue",
                    "what's overdue",
                    "what is overdue",
                    "show overdue",
                    "show me overdue",
                    "show what's overdue",
                    "show me what's overdue",
                    "show my overdue tasks",
                    "show my overdue items",
                    "overdue tasks",
                    "overdue items",
                    "anything overdue",
                    "is anything overdue",
                    "what have i got overdue",
                    "what do i have overdue",
                )
            if (sentence in overdue) return Outcome.Due(DueScope.OVERDUE, null, null)
            val assigned =
                listOf(
                    "assigned to me",
                    "what's assigned to me",
                    "what is assigned to me",
                    "show what's assigned to me",
                    "show me what's assigned to me",
                    "what's been assigned to me",
                    "show my assignments",
                    "my assignments",
                    "what am i assigned",
                    "what am i assigned to",
                    "show items assigned to me",
                    "show tasks assigned to me",
                )
            if (sentence in assigned) return Outcome.Due(DueScope.ASSIGNED, null, null)
            val n =
                rest(
                    listOf(
                        "what's due",
                        "what is due",
                        "show what's due",
                        "show me what's due",
                        "show me what is due",
                        "what do i have due",
                        "what have i got due",
                        "is anything due",
                        "anything due",
                        "due",
                    ),
                ) ?: return null
            return range(tail(n)) { first, last -> Outcome.Due(DueScope.DUE, first.toString(), last.toString()) } ?: no(Reason.UNKNOWN)
        }

        // Clashes

        fun clashes(): Outcome? {
            val asking =
                setOf(
                    "any",
                    "are",
                    "there",
                    "do",
                    "i",
                    "have",
                    "is",
                    "anything",
                    "what",
                    "check",
                    "my",
                    "calendar",
                    "for",
                    "show",
                    "me",
                    "the",
                )
            val at = low.indexOfFirst { it in listOf("clash", "clashes", "clashing", "conflict", "conflicts") }
            if (at < 0 || !low.take(at).all { it in asking }) return null
            val start = if (low.getOrNull(at + 1) in listOf("for", "with", "during", "in")) at + 2 else at + 1
            val tail = tail(start)
            range(tail) { first, last -> Outcome.Clashes(null, first.toString(), last.toString()) }?.let { return it }
            if (tail.isEmpty()) return no(Reason.DATE)
            return resolve(phrase(from(start)), DATED) { target ->
                val first = isoDay(target.start)
                if (first == null) {
                    no(Reason.DATE)
                } else {
                    val last = maxOf(first, isoDay(target.end) ?: first)
                    Outcome.Clashes(target.id, first.toString(), last.toString())
                }
            } ?: no(Reason.NOT_FOUND)
        }

        // Units and recipes

        /** "2 cups", "1 1/2 lb", "a pint": an amount and a unit and nothing else, read as `RecipeMath` reads a line. */
        fun measure(w: List<String>): Pair<RecipeMath.Amount, RecipeMath.Unit>? {
            if (w.isEmpty() || w.size > 5) return null
            val read = RecipeMath.parse(w.joinToString(" ") + " zz")
            if (read.name != "zz" || read.note != null || read.pack != null || read.optional) return null
            return (read.amount ?: return null) to (read.unit ?: return null)
        }

        fun unit(all: List<String>): RecipeMath.Unit? {
            val w = if (all.firstOrNull() == "a" || all.firstOrNull() == "an") all.drop(1) else all
            return if (w.isEmpty()) null else measure(listOf("1") + w)?.second
        }

        fun convert(): Outcome? {
            val w = low.toMutableList()
            var stated: RecipeMath.Convention? = null
            val whose =
                listOf(
                    "us" to RecipeMath.Convention.US,
                    "american" to RecipeMath.Convention.US,
                    "uk" to RecipeMath.Convention.UK,
                    "british" to RecipeMath.Convention.UK,
                    "imperial" to RecipeMath.Convention.UK,
                    "metric" to RecipeMath.Convention.METRIC,
                )
            for ((word, convention) in whose) {
                if (w.remove(word)) stated = convention
            }
            val start: List<String>
            var end: List<String>
            if (w.size >= 2 && w[0] == "how" && (w[1] == "many" || w[1] == "much")) {
                // "how many grams are in 2 lb"
                val i = w.indexOf("in")
                if (i <= 2) return null
                end = w.subList(2, i)
                if (end.lastOrNull() == "are" || end.lastOrNull() == "is") end = end.dropLast(1)
                start = w.drop(i + 1)
            } else {
                val rest = w.drop(rest(listOf("convert", "what's", "what is"), w) ?: 0)
                val i = rest.indexOfLast { it in listOf("to", "in", "into", "as") }
                if (i < 0) return null
                start = rest.take(i)
                end = rest.drop(i + 1)
            }
            val target = unit(end)
            val source = measure(start)
            if (target == null || source == null) return if (low.firstOrNull() == "convert") no(Reason.NOT_POSSIBLE) else null
            val (amount, from) = source
            val assumed = if (us) RecipeMath.Convention.US else RecipeMath.Convention.UK
            val result = RecipeMath.convert(amount, from, target, stated, assumed) ?: return no(Reason.NOT_POSSIBLE)
            val shown = RecipeMath.show(result.amount, target)
            return Outcome.Convert(
                "${amount.text} ${from.id}",
                result.amount.text,
                shown.text,
                target.id,
                shown.rounded,
                result.approximate,
            )
        }

        fun scale(): Outcome? {
            if (low.firstOrNull() != "scale") return null
            var w = low.drop(1)
            if (w.lastOrNull() in listOf("servings", "serving", "people", "portions", "persons")) w = w.dropLast(1)
            val to = (if (w.size >= 3) number(w.last()) else null) ?: return no(Reason.UNKNOWN)
            if (w[w.size - 2] != "to" && w[w.size - 2] != "for") return no(Reason.UNKNOWN)
            w = w.dropLast(2)
            var from: Int? = null
            if (w.size >= 3 && w[w.size - 2] == "from") {
                number(w.last())?.let {
                    from = it
                    w = w.dropLast(2)
                }
            }
            if (to !in 1..RecipeMath.MAX_SERVINGS) return no(Reason.NOT_POSSIBLE)
            val subject = phrase(words.subList(1, 1 + w.size))
            val stated = from
            resolve(subject, setOf(Kind.RECIPE)) { recipe ->
                val base = stated ?: recipe.servings
                if (base == null ||
                    base !in 1..RecipeMath.MAX_SERVINGS
                ) {
                    no(Reason.NOT_POSSIBLE)
                } else {
                    Outcome.ScaleRecipe(recipe.id, base, to)
                }
            }?.let { return it }
            // One ingredient line, when both servings are given.
            if (stated == null) return no(Reason.NOT_FOUND)
            val line = RecipeMath.parse(subject)
            val scaled = if (line.amount != null) RecipeMath.scale(line, stated.toLong(), to.toLong()) else null
            val amount = scaled?.amount ?: return no(Reason.NOT_POSSIBLE)
            val shown = RecipeMath.show(amount, scaled.unit)
            return Outcome.ScaleLine(shown.text, scaled.unit?.id, scaled.name, shown.rounded)
        }

        // Items on lists

        fun list(id: String?): Target? = input.targets.firstOrNull { it.kind == Kind.LIST && it.id == id }

        fun editable(item: Item): Boolean = list(item.listId)?.canEdit == true

        /** The item these words name, a question, a refusal or "not found". [done]: the tick wanted. */
        fun item(
            slice: List<String>,
            done: Boolean? = null,
            make: (Item) -> Outcome,
        ): Outcome {
            val wanted = bare(fold(phrase(slice)))
            var found = input.items.filter { bare(fold(it.name)) == wanted }
            var sure = true
            if (found.isEmpty()) {
                // "milk on the weekly shop"
                val keys = slice.map(::key)
                for (i in 1 until keys.size - 1) {
                    if (keys[i] !in listOf("on", "from", "in")) continue
                    val lists = matches(phrase(slice.drop(i + 1)), setOf(Kind.LIST)).first.map { it.id }
                    if (lists.isEmpty()) continue
                    val name = bare(fold(phrase(slice.take(i))))
                    found = input.items.filter { it.listId in lists && bare(fold(it.name)) == name }
                    break
                }
            }
            if (found.isEmpty() && wanted.isNotEmpty()) {
                val needed = spaced(wanted)
                found = input.items.filter { spaced(fold(it.name)).toSet().containsAll(needed) }
                sure = false
            }
            val first = found.firstOrNull() ?: return no(Reason.NOT_FOUND)
            found = found.filter(::editable)
            if (found.isEmpty()) return Outcome.Refused(Refusal.READ_ONLY, Place.ASK_OWNER, first.listId)
            if (done != null) {
                found = found.filter { it.done != done }
                if (found.isEmpty()) return no(Reason.ALREADY_SO)
            }
            // The one on screen is the better match; two equally good ones are asked about.
            val onScreen = found.filter { it.listId == input.currentListId }
            if (onScreen.isNotEmpty()) found = onScreen
            if (found.size == 1 && sure) return make(found[0])
            return Outcome.Choose(
                ChoiceReason.ITEM,
                found.take(MAX_CANDIDATES).map { Candidate("${it.name} (${list(it.listId)?.name.orEmpty()})", make(it)) },
            )
        }

        // Due dates and reminders

        fun dateProposal(
            slice: List<String>,
            kind: DateKind,
            found: When,
        ): Outcome {
            if (slice.isEmpty()) return no(Reason.UNKNOWN)
            val time = found.time

            fun propose(
                entry: Item,
                day: LocalDate,
            ): Outcome {
                if (day < today) return no(Reason.DATE)
                if (time != null) {
                    if (day == today && time.hour * 60 + time.minute <= minuteNow) return no(Reason.DATE)
                    if (!exists(day, time)) return no(Reason.DATE)
                }
                val clock = time?.let { "${it.hour.toString().padStart(2, '0')}:${it.minute.toString().padStart(2, '0')}" }
                return Outcome.SetDate(entry.id, kind, day.toString(), clock)
            }
            return item(slice) { entry ->
                var read = found.date
                // "Due 15 December" said a week after it may mean the one just gone: ask.
                if (read is DateRead.One && daysFromToday(read.day) > 350) {
                    val gone = day(read.day.year - 1, read.day.monthValue, read.day.dayOfMonth)
                    if (gone != null && ChronoUnit.DAYS.between(gone, today) <= 14) read = DateRead.Two(gone, read.day)
                }
                dated(read) { propose(entry, it) }
            }
        }

        /** The item and when, with the date at the end: the longest ending that reads as one. */
        fun itemThenWhen(
            start: Int,
            kind: DateKind,
        ): Outcome {
            for (i in start + 1 until low.size) {
                val found = whenIn(tail(i)) ?: continue
                var end = i
                if (low[end - 1] in listOf("due", "to", "as")) end--
                if (end > start + 1 && low[end - 1] in listOf("is", "be")) end--
                if (end > start + 1 && low[end - 1] == "to") end--
                return dateProposal(words.subList(start, end), kind, found)
            }
            return no(Reason.DATE)
        }

        fun setDate(): Outcome? {
            rest(listOf("remind me"))?.let { n ->
                if (low.getOrNull(n) == "to" || low.getOrNull(n) == "about") return itemThenWhen(n + 1, DateKind.REMINDER)
                // "remind me tomorrow to call mum"
                for (i in n + 1 until low.size) {
                    if (low[i] != "to" && low[i] != "about") continue
                    val found = whenIn(low.subList(n, i)) ?: continue
                    return dateProposal(from(i + 1), DateKind.REMINDER, found)
                }
                return no(Reason.UNKNOWN)
            }
            rest(
                listOf(
                    "set a reminder for",
                    "set a reminder on",
                    "set a reminder to",
                    "set a reminder about",
                    "set reminder for",
                    "add a reminder for",
                    "add a reminder to",
                    "add a reminder about",
                ),
            )?.let { return itemThenWhen(it, DateKind.REMINDER) }
            rest(
                listOf(
                    "set a due date for",
                    "set a due date on",
                    "set the due date for",
                    "set the due date of",
                    "set due date for",
                    "add a due date to",
                    "change the due date of",
                    "change the due date for",
                ),
            )?.let { return itemThenWhen(it, DateKind.DUE) }
            val due = low.lastIndexOf("due")
            val set = rest(listOf("set", "make"))
            if (set != null && due >= 0) return itemThenWhen(set, DateKind.DUE)
            // "rent is due on friday"
            if (due > 1 && low[due - 1] == "is" && low[0] != "what" && low[0] != "what's") {
                val found = whenIn(tail(due + 1))
                if (found != null) return dateProposal(words.subList(0, due - 1), DateKind.DUE, found)
            }
            return null
        }

        // Ticks

        fun tick(): Outcome? {
            var start: Int
            var end = low.size
            var done = true
            val off = rest(listOf("tick off", "check off"))
            val first = low.firstOrNull()
            if (off != null) {
                start = off
            } else if (first == "tick") {
                start = 1
                if (end > 2 && low[end - 1] == "off") end--
            } else if (first == "check" && low.size > 2 && low.last() == "off") {
                start = 1
                end--
            } else if (first == "untick" || first == "uncheck") {
                start = 1
                done = false
            } else if (first == "mark") {
                start = 1
                val states =
                    listOf(
                        "as not done" to false,
                        "not done" to false,
                        "as not bought" to false,
                        "as undone" to false,
                        "as unticked" to false,
                        "not complete" to false,
                        "not completed" to false,
                        "not bought" to false,
                        "not ticked" to false,
                        "as done" to true,
                        "as complete" to true,
                        "as completed" to true,
                        "as bought" to true,
                        "as ticked" to true,
                        "done" to true,
                        "complete" to true,
                        "bought" to true,
                    )
                val state =
                    states.firstOrNull { (words, _) ->
                        val parts = words.split(' ')
                        low.size > parts.size + 1 && low.takeLast(parts.size) == parts
                    } ?: return no(Reason.UNKNOWN)
                done = state.second
                end -= state.first.split(' ').size
            } else {
                return null
            }
            if (start >= end) return no(Reason.UNKNOWN)
            val wanted = done
            return item(words.subList(start, end), wanted) { Outcome.Tick(it.id, wanted) }
        }

        // Open and show

        fun contents(): Outcome? {
            val n =
                rest(
                    listOf(
                        "what's on",
                        "what is on",
                        "show what's on",
                        "show me what's on",
                        "show me what is on",
                        "show what is on",
                        "what's in",
                        "what is in",
                        "show what's in",
                        "show me what's in",
                        "read me",
                        "read out",
                        "read",
                    ),
                ) ?: return null
            val (exact, partial) = matches(phrase(from(n)), BROWSABLE)
            val dated = range(tail(n)) { first, last -> Outcome.Due(DueScope.DUE, first.toString(), last.toString()) }
            // A list called "Friday" makes "what's on Friday" two questions.
            if (dated != null) return if (exact.isEmpty()) dated else no(Reason.UNKNOWN)
            if (exact.isNotEmpty()) return pick(exact) { Outcome.Show(it.id) }
            if (partial.isNotEmpty()) return pick(partial, false) { Outcome.Show(it.id) }
            return no(Reason.NOT_FOUND)
        }

        fun open(): Outcome? {
            val n = rest(listOf("open", "open up", "go to", "take me to", "show", "show me", "find", "view", "bring up")) ?: return null
            return resolve(phrase(from(n)), BROWSABLE) { Outcome.Open(it.id) } ?: no(Reason.NOT_FOUND)
        }

        // Adding

        fun add(): Outcome? {
            val verb = low.firstOrNull()
            if (verb !in listOf("add", "put", "pop") || words.size <= 1) return null
            val creating =
                listOf(
                    "add a reminder",
                    "add reminder",
                    "add a due date",
                    "add an event",
                    "add a new list",
                    "add a list",
                    "add a new trip",
                    "add a trip",
                    "add a new project",
                    "add a project",
                    "add a new group",
                    "add a group",
                    "add a new folder",
                    "add a folder",
                )
            if (rest(creating) != null) return no(Reason.UNKNOWN)
            val separators = (2 until low.size - 1).filter { low[it] in listOf("to", "on", "onto", "into", "in") }
            // The first place a list can be read wins, so the longest list name does ("to my to do list").
            for (i in separators) {
                destination(i + 1, 1, i)?.let { return it }
            }
            for (i in separators) {
                val tail = tail(i + 1)
                val listLike = tail[0] in listOf("the", "my", "our") || tail.last() in listOf("list", "folder", "group")
                val moving = low[i] == "to" || low[i] == "onto" || low[i] == "into"
                val partial = matches(phrase(from(i + 1)), setOf(Kind.LIST)).second
                if (partial.isNotEmpty() && (moving || listLike)) return chooseList(partial, 1, i)
                if (tail.last() == "list") return chooseList(allLists(), 1, i)
                if (moving || date(tail) != null) return no(Reason.NOT_FOUND)
            }
            if (verb != "add") return no(Reason.UNKNOWN)
            // "add essay due friday" is asking for a date, which quick add would not set.
            for (i in 2 until low.size) {
                if (low[i] in listOf("due", "by", "on") && date(tail(i + 1)) != null) return no(Reason.UNKNOWN)
            }
            return addHere(1, words.size)
        }

        /** Adding words [first] until [last] to the list named from [start]; null when the words there name nothing. */
        fun destination(
            start: Int,
            first: Int,
            last: Int,
        ): Outcome? {
            val text = phrase(from(start))
            val wanted = bare(fold(text))
            val found = matches(text, null).first
            val lists = found.filter { it.kind == Kind.LIST }
            if (lists.isNotEmpty()) {
                val mine = lists.filter { it.canEdit }
                if (mine.isEmpty()) return Outcome.Refused(Refusal.READ_ONLY, Place.ASK_OWNER, lists[0].id)
                return if (mine.size == 1) added(mine[0], first, last) else chooseList(mine, first, last)
            }
            // A trip or project takes no items here.
            if (found.isNotEmpty()) return no(Reason.UNKNOWN)
            val tail = tail(start).joinToString(" ")
            if (tail in listOf("it", "this", "this list", "here", "there", "the current list")) {
                val current = list(input.currentListId) ?: return chooseList(allLists(), first, last)
                return if (current.canEdit) {
                    added(current, first, last)
                } else {
                    Outcome.Refused(Refusal.READ_ONLY, Place.ASK_OWNER, current.id)
                }
            }
            if (tail in listOf("list", "the list", "my list")) return addHere(first, last)
            val type =
                when (wanted) {
                    "shopping list", "shopping", "grocery list", "groceries list", "groceries", "grocery shopping" -> ListType.GROCERY
                    "to do list", "todo list", "to dos", "todos" -> ListType.TODO
                    "packing list", "packing" -> ListType.PACKING
                    else -> return null
                }
            val ofType = allLists().filter { it.canEdit && it.listType == type }
            val chosen =
                ofType.firstOrNull { it.id == input.currentListId }
                    ?: ofType.firstOrNull { it.id == input.defaultListId }
                    ?: ofType.singleOrNull()
            if (chosen != null) return added(chosen, first, last)
            return chooseList(ofType.ifEmpty { allLists() }, first, last)
        }

        /** Every list; [chooseList] offers only those the person can change. */
        fun allLists(): List<Target> = input.targets.filter { it.kind == Kind.LIST }

        /** No list was named: the one on screen, else the default, else the only one. */
        fun addHere(
            first: Int,
            last: Int,
        ): Outcome {
            val current = list(input.currentListId)
            if (current != null) return if (current.canEdit) added(current, first, last) else chooseList(allLists(), first, last)
            val usual = list(input.defaultListId)
            if (usual != null && usual.canEdit) return added(usual, first, last)
            val only = allLists().singleOrNull { it.canEdit }
            return if (only != null) added(only, first, last) else chooseList(allLists(), first, last)
        }

        fun chooseList(
            lists: List<Target>,
            first: Int,
            last: Int,
        ): Outcome {
            val mine = lists.filter { it.canEdit }
            if (mine.isEmpty()) {
                val locked = lists.firstOrNull() ?: return no(Reason.NOT_FOUND)
                return Outcome.Refused(Refusal.READ_ONLY, Place.ASK_OWNER, locked.id)
            }
            val candidates =
                mine.take(MAX_CANDIDATES).map { target ->
                    val outcome = added(target, first, last)
                    if (outcome is Outcome.NotUnderstood) return outcome
                    Candidate(target.name, outcome)
                }
            return Outcome.Choose(ChoiceReason.LIST, candidates)
        }

        /**
         * The words as items for this list. Typed text is one item, as in quick add, unless commas or an amount after
         * "and" show a list; dictated text splits as dictation does.
         */
        fun added(
            target: Target,
            first: Int,
            last: Int,
        ): Outcome {
            val raw = words.subList(first, last).joinToString(" ")
            val amounts = TypedAmount.applies(target.listType)
            // A decimal comma ("1,5 kg") is not a separator.
            val guarded = guardDecimals(raw)
            val split = ItemNameSplitting.names(guarded).map { it.replace('\uF8FF', ',') }
            val commas =
                guarded
                    .split(',', ';')
                    .map { it.trim().replace('\uF8FF', ',') }
                    .filter { it.isNotEmpty() }
            val whole = if (commas.size == 1) commas else listOf(raw)

            fun leading(part: String) = amounts && part.firstOrNull() in '0'..'9' && TypedAmount.parse(part) != null
            val measured = amounts && split.any { TypedAmount.parse(it) != null }
            var parts = split
            var other: List<String>? = null
            if (split.size > 1) {
                // Commas, or an amount after "and", make it plainly a list.
                val listed = commas.size > 1 || split.drop(1).any(::leading)
                if (!listed && measured) {
                    // "2 kg potatoes and milk" is two things or one, and the amount goes differently: ask.
                    val candidates =
                        listOf(split, whole).map { reading ->
                            val made = made(reading, amounts) ?: return no(Reason.UNKNOWN)
                            Candidate(made.joinToString(", ") { it.name }, proposal(target, made, null))
                        }
                    return Outcome.Choose(ChoiceReason.SPLIT, candidates)
                } else if (!listed && input.spoken) {
                    other = whole
                } else if (!listed) {
                    parts = whole
                    other = split
                }
            }
            val made = made(parts, amounts) ?: return no(Reason.UNKNOWN)
            return proposal(target, made, other?.let { made(it, amounts) })
        }

        fun proposal(
            target: Target,
            items: List<NewItem>,
            other: List<NewItem>?,
        ): Outcome = Outcome.Add(target.id, items, other, target.id == input.currentListId)

        /** Null when any part is not a plain item: empty, too long, or asking for something to be worked out. */
        fun made(
            parts: List<String>,
            amounts: Boolean,
        ): List<NewItem>? {
            if (parts.isEmpty() || parts.size > MAX_ITEMS) return null
            return parts.map { part ->
                val quoted = part.any { it.code - QUOTE_BASE in 0 until QUOTE_LIMIT }
                if (!quoted && !plain(part)) return null
                val typed = if (amounts) TypedAmount.parse(part) else null
                val name = restored(typed?.name ?: part).trim()
                // Something to show: a letter, a digit or an emoji.
                val shows =
                    name.codePoints().anyMatch {
                        Character.isAlphabetic(it) ||
                            Character.isDigit(it) ||
                            Character.getType(it) == Character.OTHER_NUMBER.toInt() ||
                            Character.getType(it) == Character.OTHER_SYMBOL.toInt()
                    }
                if (!shows || length(name) > MAX_LENGTH) return null
                NewItem(name, typed?.quantity ?: 1.0, typed?.unit ?: "each")
            }
        }

        fun plain(part: String): Boolean {
            val keys = spaced(part).map(::key)
            val text = " " + keys.joinToString(" ") + " "
            val worked =
                listOf(
                    " everything ",
                    " ingredients for ",
                    " things for ",
                    " stuff for ",
                    " what i need ",
                    " what we need ",
                    " then ",
                    " the usual ",
                )
            return worked.none { it in text } &&
                keys.firstOrNull() !in listOf("to", "up", "and") &&
                !text.startsWith(" all the ") &&
                !text.startsWith(" all my ") &&
                keys.size <= MAX_ITEM_WORDS &&
                length(part) <= MAX_ITEM_LENGTH
        }
    }
}

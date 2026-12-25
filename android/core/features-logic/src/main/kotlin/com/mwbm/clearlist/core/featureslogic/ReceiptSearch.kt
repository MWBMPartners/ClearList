package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.CurrencyFormat
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs

/**
 * Finding a receipt by what it says (the owner, 25 December 2026; iOS UtilitiesReceiptSearch.swift): the Receipts
 * page's search, and what is typed or said in "Add or ask anything" about receipts, their shops and their prices. All
 * on this device, with no model: "Tesco receipts", "receipts for milk in November", "how much did I spend at Boots last
 * month", "what did I buy at Lidl", "when did I last buy batteries", "how much was the coffee". English only, as
 * [NativeCommand]. Plain values only; the caller passes the day. The shared cases are ClearlistTests/ReceiptSearchVectors.json.
 */
public object ReceiptSearch {
    public data class Line(
        val name: String,
        val quantity: Int = 1,
        val total: Double,
    ) {
        val each: Double get() = total / maxOf(quantity, 1)
    }

    public data class Record(
        val id: String,
        val store: String,
        val address: String? = null,
        val payment: String? = null,
        val notes: String? = null,
        /** "yyyy-MM-dd". */
        val day: String,
        val total: Double,
        val lines: List<Line> = emptyList(),
    )

    /** The days a question is about, and how it is said back: "in November 2026". */
    public data class Span(
        val from: String,
        val to: String,
        val words: String,
    )

    // The page's search

    /** Everything a receipt can be found by, folded once and kept: a search looks at it on every key. */
    public fun text(record: Record): String {
        val day = isoDay(record.day)?.let(::said).orEmpty()
        val total = String.format(Locale.ROOT, "%.2f", record.total)
        val said =
            listOf(record.store, record.address.orEmpty(), record.payment.orEmpty(), record.notes.orEmpty(), day, total) +
                record.lines.map { it.name }
        return NativeCommand.fold(said.joinToString(" "))
    }

    /** Every word typed is in it somewhere, one item or many. */
    public fun matches(
        typed: String,
        text: String,
    ): Boolean = split(typed).all { text.contains(it) || text.contains(stem(it)) }

    // What was asked

    public data class Question(
        val kind: Kind,
        /** What it has to hold: a shop, an item, or either where the words don't say which. */
        val any: List<String> = emptyList(),
        val store: List<String> = emptyList(),
        val item: List<String> = emptyList(),
        val span: Span? = null,
        /** Only the newest that fits. */
        val latest: Boolean = false,
        /** It says "receipt": with nothing to show, that is the answer. */
        val saysReceipt: Boolean = false,
    ) {
        public enum class Kind { FIND, SPENT, BOUGHT, LAST_BOUGHT, LAST_VISIT, PRICE }

        val words: List<String> get() = any + item + store
    }

    /** Null when it isn't about receipts. [firstWeekday] is 1 Sunday to 7 Saturday. */
    public fun read(
        typed: String,
        today: LocalDate,
        firstWeekday: Int,
    ): Question? {
        if (typed.codePointCount(0, typed.length) > NativeCommand.MAX_LENGTH) return null
        val words = split(typed).toMutableList()
        while (true) {
            val lead = polite.firstOrNull { starts(words, it) } ?: break
            repeat(lead.size) { words.removeAt(0) }
        }
        while (words.lastOrNull() == "please" || words.lastOrNull() == "thanks") words.removeAt(words.lastIndex)
        if (words.isEmpty()) return null

        val saysReceipt = words.any { it == "receipt" || it == "receipts" }
        val kind: Question.Kind
        var asked = false
        if (saysReceipt) {
            kind = Question.Kind.FIND
            finds.firstOrNull { starts(words, it) }?.let { lead ->
                asked = true
                repeat(lead.size) { words.removeAt(0) }
            }
        } else {
            val found =
                questions.firstOrNull { (_, lead, tail) -> words.take(lead.size) == lead && (tail == null || words.last() == tail) }
                    ?: return null
            kind = found.kind
            repeat(found.lead.size) { words.removeAt(0) }
            if (found.tail != null) words.removeAt(words.lastIndex)
        }

        val span = span(words, today, firstWeekday)
        var latest = false
        val newest =
            words.indices.firstOrNull {
                words[it] in NEWEST || (words[it] == "recent" && it > 0 && words[it - 1] == "most")
            }
        if (newest != null) {
            latest = true
            words.removeAt(newest)
        }
        // "Receipts for milk" is a search. "Keep the receipt for Tom" and "receipt book" aren't, unless a receipt has all of it.
        val looksUp =
            asked ||
                latest ||
                span != null ||
                words.firstOrNull()?.startsWith("receipt") == true &&
                (words.size == 1 || words[1] in NARROWS)
        var any = mutableListOf<String>()
        var store = mutableListOf<String>()
        var item = mutableListOf<String>()
        var into = any
        val isFind = kind == Question.Kind.FIND
        for (word in words) {
            when {
                (word == "at" || word == "from") && !isFind -> into = store
                word == "in" && (kind == Question.Kind.SPENT || kind == Question.Kind.BOUGHT) -> into = store
                (word == "on" || word == "for") && !isFind -> into = item
                word in fillers -> continue
                latest && word in VISITS -> continue
                (isFind || kind == Question.Kind.SPENT) && word in generic -> continue
                else -> into.add(word)
            }
        }

        // "On my last Tesco shop": the shop, not something bought.
        if (latest && (kind == Question.Kind.SPENT || kind == Question.Kind.BOUGHT)) {
            any = (any + item).toMutableList()
            item = mutableListOf()
        }
        if (kind == Question.Kind.LAST_BOUGHT || kind == Question.Kind.PRICE) {
            item = (item + any).toMutableList()
            any = mutableListOf()
        }
        if (kind == Question.Kind.LAST_VISIT) {
            store = (store + any).toMutableList()
            any = mutableListOf()
        }
        val question = Question(kind, any, store, item, span, latest, saysReceipt)
        return when (kind) {
            Question.Kind.LAST_BOUGHT, Question.Kind.PRICE -> question.takeIf { item.isNotEmpty() }
            Question.Kind.LAST_VISIT -> question.takeIf { store.isNotEmpty() }
            // "What did I buy for dinner?" is no receipt's to answer.
            Question.Kind.BOUGHT -> question.takeIf { item.isEmpty() }
            Question.Kind.FIND -> if (looksUp) question else question.copy(saysReceipt = false)
            Question.Kind.SPENT -> question
        }
    }

    // The answer

    public sealed interface Answer {
        /** The Receipts page itself. */
        public data object Page : Answer

        /** Newest first, never empty. */
        public data class Found(
            val ids: List<String>,
        ) : Answer

        /** [known]: the shop or the item is on some receipt, only not on those days. */
        public data class Nothing(
            val known: Boolean,
        ) : Answer

        /** [items]: what was counted, when only the lines that name it were ("milk" is also in "Milk chocolate", so it is shown). */
        public data class Spent(
            val total: Double,
            val from: List<String>,
            val items: List<Line>,
        ) : Answer

        public data class Bought(
            val lines: List<Line>,
            val from: List<String>,
        ) : Answer

        /** The newest line that names it. */
        public data class Named(
            val line: Line,
            val on: String,
        ) : Answer
    }

    /** Null: nothing here answers it, and it may well be about something else. */
    public fun answer(
        question: Question,
        records: List<Record>,
    ): Answer? {
        // Newest first; receipts of one day stay as they came.
        val all = records.sortedByDescending { it.day }.map(::Keyed)
        val span = question.span
        val days = all.filter { span == null || it.record.day in span.from..span.to }

        fun ids(found: List<Keyed>) = found.map { it.record.id }

        fun found(found: List<Keyed>) = Answer.Found(if (question.latest) listOf(found[0].record.id) else ids(found))

        var store = question.store
        var item = question.item
        when (question.kind) {
            Question.Kind.FIND -> {
                if (question.any.isEmpty() && span == null && !question.latest) return Answer.Page
                val wanted = keys(question.any)
                val some = days.filter { it.everything.containsAll(wanted) }
                if (some.isNotEmpty()) return found(some)
                return if (question.saysReceipt) Answer.Nothing(all.any { it.everything.containsAll(wanted) }) else null
            }

            Question.Kind.SPENT, Question.Kind.BOUGHT -> {
                if (question.any.isNotEmpty()) {
                    // A shop by that name, else something bought.
                    if (question.kind == Question.Kind.BOUGHT || all.any { it.store.containsAll(keys(question.any)) }) {
                        store = question.any + store
                    } else {
                        item = question.any + item
                    }
                }
                if (question.kind == Question.Kind.BOUGHT && store.isEmpty() && span == null && !question.latest) return Answer.Page
            }

            Question.Kind.LAST_BOUGHT, Question.Kind.LAST_VISIT, Question.Kind.PRICE -> Unit
        }

        val wantedStore = keys(store)
        val shops = days.filter { it.store.containsAll(wantedStore) }
        val isKnown = all.any { it.store.containsAll(wantedStore) && (item.isEmpty() || it.line(item) != null) }
        return when (question.kind) {
            Question.Kind.FIND -> null
            Question.Kind.LAST_VISIT -> shops.firstOrNull()?.let { Answer.Found(listOf(it.record.id)) }
            Question.Kind.LAST_BOUGHT, Question.Kind.PRICE -> {
                for (receipt in shops) receipt.line(item)?.let { return Answer.Named(it, receipt.record.id) }
                if (question.kind == Question.Kind.PRICE) null else Answer.Nothing(isKnown)
            }
            Question.Kind.SPENT, Question.Kind.BOUGHT ->
                if (item.isNotEmpty()) {
                    val lines = shops.map { it.record.id to it.lines(item) }.filter { it.second.isNotEmpty() }
                    if (lines.isEmpty()) {
                        Answer.Nothing(isKnown)
                    } else {
                        val counted = lines.flatMap { it.second }
                        Answer.Spent(sum(counted.map { it.total }), lines.map { it.first }, merged(counted))
                    }
                } else if (shops.isEmpty()) {
                    Answer.Nothing(isKnown)
                } else if (question.latest) {
                    found(shops)
                } else if (question.kind == Question.Kind.SPENT) {
                    Answer.Spent(sum(shops.map { it.record.total }), ids(shops), emptyList())
                } else if (shops.size == 1) {
                    found(shops)
                } else {
                    Answer.Bought(merged(shops.flatMap { it.record.lines }), ids(shops))
                }
        }
    }

    /** Added in pennies, so 0.1 and 0.2 make 0.3. */
    public fun sum(amounts: List<Double>): Double = CurrencyFormat.sum(amounts.filter { it.isFinite() && abs(it) < ReceiptAmount.LIMIT })

    /** Each thing once, with all of it added up. */
    private fun merged(all: List<Line>): List<Line> {
        val lines = LinkedHashMap<String, Line>()
        for (line in all) {
            if (!(line.total > 0)) continue
            val key = NativeCommand.fold(line.name)
            val earlier = lines[key]
            lines[key] =
                earlier?.copy(quantity = earlier.quantity + line.quantity, total = sum(listOf(earlier.total, line.total))) ?: line
        }
        return lines.values.toList()
    }

    /** A receipt with its words ready to compare. */
    private class Keyed(
        val record: Record,
    ) {
        // "Co-op" is also "coop".
        val store: Set<String> = keys(split(record.store)) + stem(split(record.store).joinToString(""))
        private val lines: List<Set<String>> = record.lines.map { keys(split(it.name)) }
        val everything: Set<String> =
            lines.fold(store + keys(split(listOfNotNull(record.address, record.payment, record.notes).joinToString(" ")))) { all, line ->
                all + line
            }

        fun lines(words: List<String>): List<Line> {
            val wanted = keys(words)
            return record.lines.filterIndexed { index, line -> lines[index].containsAll(wanted) && line.total > 0 }
        }

        /** "Milk" before "Milk chocolate". */
        fun line(words: List<String>): Line? = lines(words).minByOrNull { split(it.name).size }
    }

    // Words

    private fun split(text: String): List<String> = NativeCommand.fold(text).split(' ').filter { it.isNotEmpty() }

    private fun keys(words: List<String>): Set<String> = words.filter { it !in fillers }.map(::stem).toSet()

    /** One of a thing and many of it are the same word. */
    public fun stem(word: String): String {
        if (word.codePointCount(0, word.length) <= 3) return word
        if (word.endsWith("ies")) return word.dropLast(3) + "y"
        if (PLURAL_ES.any(word::endsWith)) return word.dropLast(2)
        return if (word.endsWith("s") && !word.endsWith("ss")) word.dropLast(1) else word
    }

    private fun starts(
        words: List<String>,
        lead: List<String>,
    ): Boolean = words.size > lead.size && words.take(lead.size) == lead

    private fun phrases(all: List<String>): List<List<String>> = all.map { it.split(' ') }.sortedByDescending { it.size }

    private fun wordSet(words: String): Set<String> = words.split(' ').toSet()

    private val PLURAL_ES = listOf("oes", "ches", "shes", "xes", "sses")
    private val NEWEST = wordSet("last latest newest")
    private val NARROWS = wordSet("for from at with in on of")
    private val VISITS = wordSet("shop shops time visit")

    private val polite = phrases(listOf("please", "can you", "could you", "hey clearlist", "ok clearlist", "tell me", "do you know"))

    private val finds =
        phrases(
            listOf(
                "show me",
                "show",
                "find me",
                "find",
                "open up",
                "open",
                "look up",
                "look for",
                "search for",
                "search",
                "bring up",
                "pull up",
                "go to",
                "take me to",
                "get me",
                "see",
                "view",
                "list",
                "where is",
                "wheres",
                "where are",
                "what is",
                "whats",
                "what was",
                "do i have",
                "do we have",
                "have i got",
                "have we got",
                "is there",
                "are there",
                "how many",
                "how much was",
                "how much is",
                "what is on",
                "whats on",
                "what was on",
                "what did i buy on",
                "what did i get on",
                "how much did i spend on",
            ),
        )

    private data class Lead(
        val kind: Question.Kind,
        val lead: List<String>,
        /** The word it has to end with. */
        val tail: String?,
    )

    /** How each question starts, the longest first; "I" is also "we". */
    private val questions: List<Lead> =
        run {
            fun leads(
                kind: Question.Kind,
                tail: String?,
                vararg texts: String,
            ): List<Lead> = (texts.toList() + texts.map { it.replace(" i ", " we ") }).map { Lead(kind, it.split(' '), tail) }
            (
                leads(
                    Question.Kind.SPENT,
                    null,
                    "how much did i spend",
                    "how much have i spent",
                    "how much i spent",
                    "how much i have spent",
                    "how much do i spend",
                    "how much money did i spend",
                    "how much money have i spent",
                    "what did i spend",
                    "what have i spent",
                    "what do i spend",
                    "how much was spent",
                    "total spent",
                    "total spend",
                ) +
                    leads(
                        Question.Kind.BOUGHT,
                        null,
                        "what did i buy",
                        "what have i bought",
                        "what did i purchase",
                        "what i bought",
                        "show me what i bought",
                        "show what i bought",
                    ) +
                    leads(
                        Question.Kind.LAST_BOUGHT,
                        null,
                        "when did i last buy",
                        "when did i last purchase",
                        "when did i last get",
                        "when did i buy",
                        "when did i purchase",
                        "when was the last time i bought",
                        "when was the last time i got",
                        "last time i bought",
                        "where did i last buy",
                        "where did i buy",
                        "where did i purchase",
                        "where have i bought",
                        "have i bought",
                        "did i buy",
                    ) +
                    leads(
                        Question.Kind.LAST_VISIT,
                        null,
                        "when did i last go to",
                        "when did i last shop at",
                        "when did i last shop in",
                        "when did i last visit",
                        "when was i last at",
                        "when was i last in",
                        "when was the last time i went to",
                        "when was the last time i shopped at",
                        "last time i went to",
                    ) +
                    leads(Question.Kind.PRICE, null, "how much did i pay for", "what did i pay for", "how much have i paid for") +
                    leads(Question.Kind.PRICE, "cost", "how much did", "how much do", "how much does", "what did", "what do", "what does") +
                    leads(
                        Question.Kind.PRICE,
                        null,
                        "how much was",
                        "how much were",
                        "how much is",
                        "how much are",
                        "what was the price of",
                        "what is the price of",
                        "whats the price of",
                        "what was the cost of",
                        "what is the cost of",
                        "price of",
                        "cost of",
                    )
            ).sortedByDescending { it.lead.size }
        }

    private val fillers =
        wordSet(
            "receipt receipts my the our all any a an some and of for from with at in on i we do did have has got that it me paid by " +
                "using containing including recent most ever old far so total altogether",
        )

    /** Said of any shop, so they narrow nothing. */
    private val generic =
        wordSet("shopping grocery groceries food shop shops store stores supermarket supermarkets everything stuff things")

    // Days

    private val months =
        "January February March April May June July August September October November December".split(' ')
    private val weekdays = "sunday monday tuesday wednesday thursday friday saturday".split(' ')
    private val numbers = "one two three four five six seven eight nine ten eleven twelve".split(' ')
    private val LAST = wordSet("last past previous")
    private val LEADS_IN = wordSet("in on during for from since over within the of")
    private val MAY_BE_WORDS = wordSet("may march mar")
    private val BEFORE_A_MONTH = wordSet("in during since from for")

    private fun day(
        year: Int,
        month: Int,
        day: Int,
    ): LocalDate? {
        if (year !in 1900..2200 || month !in 1..12 || day < 1 || day > YearMonth.of(year, month).lengthOfMonth()) return null
        return LocalDate.of(year, month, day)
    }

    private fun isoDay(text: String): LocalDate? {
        val parts = text.split('-').mapNotNull { it.toIntOrNull() }
        return if (parts.size == 3) day(parts[0], parts[1], parts[2]) else null
    }

    private fun said(day: LocalDate): String = "${day.dayOfMonth} ${months[day.monthValue - 1]} ${day.year}"

    /** 1 Sunday to 7 Saturday. */
    private fun weekday(day: LocalDate): Int = day.dayOfWeek.value % 7 + 1

    private data class Days(
        /** How many words said it. */
        val length: Int,
        val from: LocalDate,
        val to: LocalDate,
        val name: String,
        val lead: String,
    )

    /** Takes the days out of the words. Always the past: the newest that has begun. */
    private fun span(
        words: MutableList<String>,
        today: LocalDate,
        firstWeekday: Int,
    ): Span? {
        for (start in words.indices) {
            val days =
                days(words.subList(start, words.size).toList(), words.getOrNull(start - 1), today, firstWeekday) ?: continue
            repeat(days.length) { words.removeAt(start) }
            var before = start
            var isSince = false
            while (before > 0 && words[before - 1] in LEADS_IN) {
                before--
                isSince = isSince || words[before] == "since"
                words.removeAt(before)
            }
            return if (isSince) {
                Span(days.from.toString(), today.toString(), "since ${days.name}")
            } else {
                Span(days.from.toString(), days.to.toString(), if (days.lead.isEmpty()) days.name else "${days.lead} ${days.name}")
            }
        }
        return null
    }

    private fun days(
        words: List<String>,
        before: String?,
        today: LocalDate,
        firstWeekday: Int,
    ): Days? {
        fun month(
            number: Int,
            year: Int,
        ): Pair<LocalDate, LocalDate>? {
            val from = day(year, number, 1) ?: return null
            return from to from.withDayOfMonth(from.lengthOfMonth())
        }
        // "Yesterday's", "last week's", "November's".
        val first = if (words[0] == "todays" || words[0] == "yesterdays") stem(words[0]) else words[0]
        val second = if (words.size > 1) stem(words[1]) else ""

        if (first == "today") return Days(1, today, today, "today", "")
        if (first == "yesterday") return Days(1, today.minusDays(1), today.minusDays(1), "yesterday", "")
        if (first == "this" || first in LAST) {
            val back = if (first == "this") 0 else 1
            val name = "${if (back == 0) "this" else "last"} $second"
            when (second) {
                "week" -> {
                    val from = today.minusDays(((weekday(today) - firstWeekday + 7) % 7 + 7 * back).toLong())
                    return Days(2, from, from.plusDays(6), name, "")
                }
                "month" -> {
                    val total = today.year * 12 + today.monthValue - 1 - back
                    return month(total % 12 + 1, total / 12)?.let { Days(2, it.first, it.second, name, "") }
                }
                "year" -> {
                    val from = day(today.year - back, 1, 1) ?: return null
                    val to = day(today.year - back, 12, 31) ?: return null
                    return Days(2, from, to, name, "")
                }
            }
            // "The last three months", up to today.
            if (back == 1 && words.size > 2) {
                val count = words[1].toIntOrNull() ?: numbers.indexOf(words[1]).takeIf { it >= 0 }?.plus(1)
                if (count != null && count in 1..366) {
                    val unit = stem(words[2])
                    val said = "the last $count $unit${if (count == 1) "" else "s"}"
                    when (unit) {
                        "day" -> return Days(3, today.minusDays(count - 1L), today, said, "in")
                        "week" -> return Days(3, today.minusDays(7L * count - 1), today, said, "in")
                        "month", "year" -> {
                            val total = today.year * 12 + today.monthValue - 1 - count * (if (unit == "year") 12 else 1)
                            val year = total / 12
                            val number = total % 12 + 1
                            val length = YearMonth.of(year, number).lengthOfMonth()
                            return day(year, number, minOf(today.dayOfMonth, length))?.let { Days(3, it.plusDays(1), today, said, "in") }
                        }
                    }
                }
            }
        }
        val isLast = first in LAST
        val skipped = if (isLast) 1 else 0
        val rest = words.drop(skipped)
        val word = rest.firstOrNull() ?: return null
        val weekday = weekdays.indexOf(word)
        if (weekday >= 0) {
            // With its date after it ("Saturday 19 December"), the date says it.
            val dated = days(rest.drop(1) + "", "on", today, firstWeekday)
            if (dated != null && dated.lead == "on" && dated.length > 1) {
                return Days(skipped + 1 + dated.length, dated.from, dated.to, dated.name, "on")
            }
            var ago = (weekday(today) - 1 - weekday + 7) % 7
            if (ago == 0 && isLast) ago = 7
            val day = today.minusDays(ago.toLong())
            return Days(skipped + 1, day, day, said(day), "on")
        }

        fun number(text: String?): Int? {
            var bare = text ?: return null
            for (ending in listOf("st", "nd", "rd", "th")) if (bare.endsWith(ending)) bare = bare.dropLast(2)
            return if (bare.length <= 2) bare.toIntOrNull() else null
        }

        fun monthNumber(text: String?): Int? {
            if (text == null || text.length < 3) return null
            val index =
                months.indexOfFirst {
                    val name = it.lowercase(Locale.ROOT)
                    name == text || name + "s" == text || (text.length == 3 || text == "sept") && name.startsWith(text)
                }
            return if (index < 0) null else index + 1
        }

        fun year(text: String?): Int? = text?.takeIf { it.length == 4 }?.toIntOrNull()?.takeIf { it in 2000..2100 }

        // "3 November", "3rd of November", "November 3", each with or without its year.
        val asDay = number(word)
        val date: Triple<Int, Int, Int>? =
            when {
                asDay != null && monthNumber(rest.getOrNull(1)) != null -> Triple(asDay, monthNumber(rest.getOrNull(1))!!, 2)
                asDay != null && rest.getOrNull(1) == "of" && monthNumber(rest.getOrNull(2)) != null ->
                    Triple(asDay, monthNumber(rest.getOrNull(2))!!, 3)
                else -> {
                    val month = monthNumber(word)
                    val after = number(rest.getOrNull(1))
                    if (month != null && after != null) Triple(after, month, 2) else null
                }
            }
        if (date != null) {
            val (dayOfMonth, monthOfYear, length) = date
            val given = year(rest.getOrNull(length))
            val day =
                if (given != null) {
                    day(given, monthOfYear, dayOfMonth)
                } else {
                    listOf(today.year, today.year - 1).firstNotNullOfOrNull { y -> day(y, monthOfYear, dayOfMonth)?.takeIf { it <= today } }
                } ?: return null
            return Days(skipped + length + (if (given == null) 0 else 1), day, day, said(day), "on")
        }
        val named = monthNumber(word)
        if (named != null) {
            val given = year(rest.getOrNull(1))
            // "May" and "march" are words too.
            if (word in MAY_BE_WORDS && given == null && !isLast && before !in BEFORE_A_MONTH) return null
            val found =
                given ?: if (named < today.monthValue || named == today.monthValue && !isLast) today.year else today.year - 1
            return month(named, found)?.let {
                Days(skipped + (if (given == null) 1 else 2), it.first, it.second, "${months[named - 1]} $found", "in")
            }
        }
        val found = year(word)
        if (!isLast && found != null && before in BEFORE_A_MONTH) {
            val from = day(found, 1, 1) ?: return null
            val to = day(found, 12, 31) ?: return null
            return Days(1, from, to, "$found", "in")
        }
        return null
    }
}

/** As the receipt's page lists its lines: shelf by shelf, then by name (iOS `Receipt.orderedItems`). */
public val Receipt.orderedItems: List<ReceiptItem> get() = ReceiptDetail.sections(this).flatMap { it.items }

/** What it says, for [ReceiptSearch] (iOS `Receipt.record`). */
public fun Receipt.record(zone: ZoneId = ZoneId.systemDefault()): ReceiptSearch.Record =
    ReceiptSearch.Record(
        id = id.toString(),
        store = storeName,
        address = storeAddress,
        payment = paymentMethod,
        notes = notes,
        day = TripTime.localDate(receiptDate, zone),
        total = ReceiptAmount.sanitized(total) ?: 0.0,
        lines = orderedItems.map { ReceiptSearch.Line(it.name, it.safeQuantity, ReceiptAmount.sanitized(it.totalPrice) ?: 0.0) },
    )

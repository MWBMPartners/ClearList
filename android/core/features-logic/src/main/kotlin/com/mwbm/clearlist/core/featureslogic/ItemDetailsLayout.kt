package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * How the page of any item makes room for what it has (ClearList V2 A12): which details to show, in what order and how wide;
 * names to offer for a new one; what a typed value is; where a detail belongs; what a new photo adds; and the details a list's
 * rows share. Nothing here says which details a kind of thing should have. iOS UtilitiesItemDetailsLayout.swift, with the same
 * answers on ios/ClearlistTests/ItemDetailsVectors.json. Pure.
 *
 * How to call it:
 * - [layout]: the Details section. No sections: show nothing. The facts' own `type` and `summary` are not rows; the page may
 *   show them as the section's heading.
 * - [suggestedLabels]: names for Add Detail; the person can always type their own.
 * - [guessKind]: what they typed, as a value to keep; the person can change the kind.
 * - [place]: whether it goes to something the app already has, or to `setField`.
 * - [offer]: Add from Photo or File, line by line. Write the lines with a `slot` to the item itself, then
 *   `existing.merge(new, choosing)` with the other parts chosen.
 * - [rowDetails], [order], [choices]: a list's rows, sorted or filtered by one detail.
 */
public object ItemDetailsLayout {
    /** Shown before "Show all". */
    public const val MAX_SHOWN: Int = 8
    public const val MAX_LABELS: Int = 12
    public const val MAX_ROW_DETAILS: Int = 2

    /** The longest value, in letters, that shares a line with another. */
    private const val MAX_HALF = 18

    /** A place the app has of its own for a detail. */
    @Serializable
    public enum class Slot(
        public val raw: String,
    ) {
        @SerialName("price")
        PRICE("price"),

        @SerialName("link")
        LINK("link"),

        @SerialName("date")
        DATE("date"),

        @SerialName("place")
        PLACE("place"),

        @SerialName("notes")
        NOTES("notes"),
    }

    /** One the item can have. Leave out those it can't. */
    public data class BuiltIn(
        val slot: Slot,
        /** The app's own name for it, in the person's language. */
        val label: String,
        /** price: money. link: link. date: a date. place: place. notes: text. Null when the item has none. */
        val value: ItemFacts.Value? = null,
    )

    // The item's page

    @Serializable
    public data class Row(
        /** The part's name in [ItemFacts], or "source": the original, for a view that still has it. */
        val part: String,
        /** Two of these stand side by side; one is never left alone. */
        val isHalf: Boolean,
        /** Under "Show all". */
        val isFolded: Boolean = false,
        /** Days from today to a date: 0 during it, less than 0 since its end. Null for anything else, or a date with no day. */
        val days: Int? = null,
    )

    @Serializable
    public data class Section(
        /** next, details or links. */
        val name: String,
        val rows: List<Row>,
    )

    /**
     * What matters next first (coming dates, a status, a place), then the details in their own order, then links and the
     * original. What the page already shows in a built-in place isn't shown twice. [today] is a [CivilDate] day.
     */
    public fun layout(
        facts: ItemFacts,
        builtIn: List<BuiltIn>,
        today: Int,
        largeText: Boolean,
    ): List<Section> {
        fun row(
            part: String,
            half: Boolean,
            date: ItemFacts.When? = null,
        ) = Row(part, half && !largeText, days = date?.let { days(it, today) })

        fun isShown(detail: Detail?): Boolean = detail == null || home(detail, builtIn).has != "same"

        val dates = facts.dates.filter { isShown(Detail.of(it)) }
        // A date may lead only when it is known well enough to act on, and is still to come.
        val coming =
            dates
                .filter { it.role?.isAhead == true && it.basis?.isFirm == true && (it.date.days?.last ?: Int.MIN_VALUE) >= today }
                .sortedBy { it.date.days!!.first }
        val next = coming.map { row("dates:${it.id}", isShort(it.date), it.date) }.toMutableList()
        // Every item is saved: that says nothing.
        val status = facts.status?.value?.takeIf { it != ItemFacts.Status.SAVED }
        if (status != null) next.add(if (status == ItemFacts.Status.CANCELLED) 0 else next.size, row("status", true))
        val places = facts.places.filter { it.role != ItemFacts.PlaceRole.TAKEN && isShown(Detail.of(it)) }
        places.firstOrNull()?.let { next.add(row("places:${it.id}", false)) }

        val ahead = coming.map { it.id }.toSet()
        val details =
            facts.fields
                .filter { ItemFacts.shown(it) != null && isShown(Detail.of(it)) }
                .map { row("fields:${it.id}", isShort(it), (it.value as? ItemFacts.Value.Date)?.date) } +
                dates.filter { it.id !in ahead }.map { row("dates:${it.id}", isShort(it.date), it.date) } +
                places.drop(1).map { row("places:${it.id}", false) }
        val links =
            facts.links.filter { isShown(Detail.of(it)) }.map { row("links:${it.id}", false) } +
                facts.places.filter { it.role == ItemFacts.PlaceRole.TAKEN }.map { row("places:${it.id}", false) } +
                (if (facts.source != null) listOf(row("source", false)) else emptyList())

        var room = MAX_SHOWN
        return listOf("next" to next, "details" to details, "links" to links).filter { it.second.isNotEmpty() }.map { (name, rows) ->
            val shown = rows.take(room)
            room -= shown.size
            Section(name, paired(shown) + paired(rows.drop(shown.size).map { it.copy(isFolded = true) }))
        }
    }

    /** A half with no other half after it takes the full width. */
    private fun paired(rows: List<Row>): List<Row> {
        val out = rows.toMutableList()
        var index = 0
        while (index < out.size) {
            if (out[index].isHalf && index + 1 < out.size && out[index + 1].isHalf) {
                index += 2
            } else {
                out[index] = out[index].copy(isHalf = false)
                index += 1
            }
        }
        return out
    }

    private fun days(
        date: ItemFacts.When,
        today: Int,
    ): Int? {
        val span = date.days ?: return null
        if (date.first?.exact != ItemFacts.Exact.DAY && date.first?.exact != ItemFacts.Exact.MINUTE) return null
        return if (today in span) {
            0
        } else if (today < span.first) {
            span.first - today
        } else {
            span.last - today
        }
    }

    private fun isShort(date: ItemFacts.When): Boolean =
        (date.end == null || date.end == date.start) && date.endTime == null && date.repeats == null

    private fun isShort(field: ItemFacts.Field): Boolean =
        width(field.label) <= MAX_HALF &&
            when (val value = field.value) {
                is ItemFacts.Value.Flag -> true
                is ItemFacts.Value.Date -> isShort(value.date)
                is ItemFacts.Value.Money -> width(value.per.orEmpty()) <= MAX_HALF / 2
                is ItemFacts.Value.Number -> width(value.number) + width(value.unit.orEmpty()) <= MAX_HALF
                is ItemFacts.Value.Text -> width(value.text) <= MAX_HALF
                is ItemFacts.Value.Choice -> width(value.text) <= MAX_HALF
                null -> width(field.said.orEmpty()) <= MAX_HALF
                // A map or an address to open needs the room.
                is ItemFacts.Value.Place, is ItemFacts.Value.Link -> false
            }

    /** About how many letters wide: marks take no room, and Chinese, Japanese, Korean and emoji take two. */
    private fun width(text: String): Int =
        text.codePoints().toArray().sumOf { point ->
            when (Character.getType(point).toByte()) {
                Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.FORMAT -> 0
                else ->
                    when (point) {
                        in 0x1100..0x115F, in 0x2E80..0xA4CF, in 0xAC00..0xD7A3, in 0xF900..0xFAFF, in 0xFF00..0xFF60,
                        in 0x1F300..0x1FAFF, in 0x20000..0x3FFFF,
                        -> 2
                        else -> 1
                    }
            }
        }

    private val ItemFacts.DateRole.isAhead: Boolean
        get() =
            this != ItemFacts.DateRole.ISSUED &&
                this != ItemFacts.DateRole.MADE &&
                this != ItemFacts.DateRole.PAST &&
                this != ItemFacts.DateRole.UNKNOWN

    // Where a detail belongs

    @Serializable
    public data class Placement(
        /** The app's own place for it; null: it stays in the item's details. */
        val slot: Slot? = null,
        /** What is in that place now: nothing, same (keep no second copy) or differs (show both, and let the person choose). */
        val has: String,
    )

    /**
     * By the kind of value and the app's own name for the place, never by a guess: a deposit isn't the price. An address, a
     * place or a note that is already there is the same under any name.
     */
    public fun placedAs(
        field: ItemFacts.Field,
        builtIn: List<BuiltIn>,
    ): Placement = Detail.of(field)?.let { home(it, builtIn) } ?: Placement(has = "nothing")

    /** Any part, seen as a value that may have a place of its own. */
    private class Detail(
        val value: ItemFacts.Value,
        /** Null when its role says what it is: the start, where it happens, its address. */
        val label: String? = null,
    ) {
        companion object {
            // A guessed date never goes to the item's own date, which reminds: the person says which day it is first.
            fun of(field: ItemFacts.Field): Detail? =
                field.value
                    ?.takeUnless { it is ItemFacts.Value.Date && field.basis == ItemFacts.Basis.GUESSED }
                    ?.let { Detail(it, ItemFacts.plain(field.label)) }

            fun of(date: ItemFacts.DateFact): Detail? =
                if (date.role == ItemFacts.DateRole.STARTS && date.basis != ItemFacts.Basis.GUESSED) {
                    Detail(ItemFacts.Value.Date(date.date))
                } else {
                    null
                }

            fun of(place: ItemFacts.Place): Detail? =
                (place.name ?: place.address)
                    ?.takeIf { place.role == ItemFacts.PlaceRole.EVENT || place.role == ItemFacts.PlaceRole.SHOWS }
                    ?.let { Detail(ItemFacts.Value.Place(it)) }

            fun of(link: ItemFacts.Link): Detail = Detail(ItemFacts.Value.Link(link.url))
        }
    }

    private fun home(
        detail: Detail,
        builtIn: List<BuiltIn>,
        taken: Set<Slot> = emptySet(),
    ): Placement {
        for (place in builtIn) {
            if (!fits(detail.value, place.slot)) continue
            val isNamed = detail.label == null || detail.label == ItemFacts.plain(place.label)
            // "Doors" on the item's own date says more than the date.
            val anyName = place.slot == Slot.NOTES || (place.slot != Slot.DATE && detail.value.kind == place.slot.raw)
            if (place.value != null && isSame(detail.value, place.value) && (isNamed || anyName)) return Placement(place.slot, "same")
            if (!isNamed || place.slot in taken) continue
            if (place.value == null) return Placement(place.slot, "nothing")
            // An item may have many addresses: another one is one more, not a change.
            if (place.slot == Slot.LINK && detail.label == null) continue
            return Placement(place.slot, "differs")
        }
        return Placement(has = "nothing")
    }

    private fun fits(
        value: ItemFacts.Value,
        slot: Slot,
    ): Boolean =
        when (slot) {
            Slot.PRICE -> value is ItemFacts.Value.Money && value.per == null
            Slot.LINK -> value is ItemFacts.Value.Link
            Slot.PLACE -> value is ItemFacts.Value.Place || value is ItemFacts.Value.Text
            Slot.NOTES -> value is ItemFacts.Value.Text
            Slot.DATE ->
                value is ItemFacts.Value.Date &&
                    isShort(value.date) &&
                    (value.date.first?.exact == ItemFacts.Exact.DAY || value.date.first?.exact == ItemFacts.Exact.MINUTE)
        }

    private fun isSame(
        a: ItemFacts.Value,
        b: ItemFacts.Value,
    ): Boolean {
        fun words(value: ItemFacts.Value): String? =
            when (value) {
                is ItemFacts.Value.Text -> ItemFacts.plain(value.text)
                is ItemFacts.Value.Place -> ItemFacts.plain(value.text)
                else -> null
            }
        return when {
            a is ItemFacts.Value.Money && b is ItemFacts.Value.Money -> a.minor == b.minor && a.currency == b.currency
            a is ItemFacts.Value.Date && b is ItemFacts.Value.Date ->
                a.date.start == b.date.start && (a.date.zone == null || b.date.zone == null || a.date.zone == b.date.zone)
            a is ItemFacts.Value.Link && b is ItemFacts.Value.Link -> a.url == b.url
            else -> words(a) != null && words(a) == words(b)
        }
    }

    // Names for Add Detail

    @Serializable
    public data class Label(
        val label: String,
        /** The kind of value it most often has; null when only the capture asked for it. */
        val kind: String? = null,
        /** How many of the list's other items have it. */
        val items: Int,
    )

    /** From the other items of the list, the most common first, then what the capture said was missing. Never one the item has. */
    public fun suggestedLabels(
        item: ItemFacts,
        others: List<ItemFacts>,
        missing: List<String>,
        builtIn: List<BuiltIn> = emptyList(),
    ): List<Label> {
        val has = (item.fields.map { it.label } + builtIn.filter { it.value != null }.map { it.label }).map(ItemFacts::plain).toSet()
        val uses =
            others
                .flatMap { other ->
                    other.fields
                        .filter { it.value != null }
                        .map { ItemFacts.plain(it.label) to it }
                        .distinctBy { it.first }
                }.filter { it.first !in has }
                .groupBy({ it.first }, { it.second })

        /** The most common; of two as common, the first in byte order. */
        fun top(words: List<String>): String =
            words
                .groupingBy { it }
                .eachCount()
                .entries
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy(codePointOrder) { it.key })
                .first()
                .key
        val common =
            uses.values.sortedByDescending { it.size }.map { all ->
                Label(top(all.map { it.label }), top(all.map { it.value!!.kind }), all.size)
            }
        val asked =
            missing
                .mapNotNull { ItemFacts.line(it, 40) }
                .distinctBy(ItemFacts::plain)
                .filter { ItemFacts.plain(it) !in has && ItemFacts.plain(it) !in uses }
                .map { Label(it, items = 0) }
        return (common + asked).take(MAX_LABELS)
    }

    // What a typed value is

    /** How the person writes. Each platform fills it from its own settings and the app's words. */
    @Serializable
    public data class Writing(
        /** The characters between whole and part, and between thousands ("" for none). */
        val decimal: String,
        val group: String,
        /** The person's own currency: whose "$" it is. */
        val currency: String? = null,
        val currencies: List<Currency>,
        /** dmy, mdy or ymd. */
        val dateOrder: String,
        /** January to December, each with every form it is written in. */
        val months: List<List<String>>,
        /** Words inside a date that say nothing: "de", "of". */
        val joins: List<String>,
        val yes: List<String>,
        val no: List<String>,
        /** What follows a number and is no unit: "th", "pm". */
        val notUnits: List<String>,
    ) {
        @Serializable
        public data class Currency(
            val code: String,
            val symbols: List<String>,
            /** Decimals: 2 for GBP, 0 for JPY. */
            val digits: Int,
        )
    }

    /** Only what can't be read another way: anything else is text, just as typed. Null when nothing was typed. */
    public fun guessKind(
        text: String,
        writing: Writing,
    ): ItemFacts.Value? {
        val typed = ItemFacts.line(text, 500) ?: return null
        val plain = ItemFacts.plain(typed)
        if (writing.yes.any { ItemFacts.plain(it) == plain }) return ItemFacts.Value.Flag(true)
        if (writing.no.any { ItemFacts.plain(it) == plain }) return ItemFacts.Value.Flag(false)
        if (ItemFacts.host(typed) != null) return ItemFacts.Value.Link(typed)
        if (typed.lowercase().startsWith("www.") && typed.count { it == '.' } >= 2 && ItemFacts.host("https://$typed") != null) {
            return ItemFacts.Value.Link("https://$typed")
        }
        // Digits of any script as 0 to 9, and every kind of space as one.
        val points =
            typed
                .codePoints()
                .map { point ->
                    when {
                        Character.getType(point) == Character.DECIMAL_DIGIT_NUMBER.toInt() -> '0'.code + Character.digit(point, 10)
                        point == 0x2212 -> '-'.code
                        isSpace(point) -> ' '.code
                        else -> point
                    }
                }.toArray()
        return date(String(points, 0, points.size), writing)?.let(ItemFacts.Value::Date) ?: amount(points, writing)
            ?: ItemFacts.Value.Text(typed)
    }

    private fun isSpace(point: Int): Boolean = point == 0x20 || point == 0xA0 || point == 0x2007 || point == 0x2009 || point == 0x202F

    private fun isDigit(point: Int): Boolean = point in '0'.code..'9'.code

    private fun isNumber(
        text: String,
        length: IntRange,
    ): Boolean = text.length in length && text.all { it in '0'..'9' }

    /** A whole date with its year, a month and its year, or a day and its month. "3/4" and "03/04/27" could be several. */
    private fun date(
        line: String,
        writing: Writing,
    ): ItemFacts.When? {
        fun whenOf(text: String): ItemFacts.When? = ItemFacts.When(text).takeIf { it.isValid }
        if (line.length >= 7 && line[0] != '-') whenOf(line)?.let { return it }
        var tokens = line.split(' ', ',').filter { it.isNotEmpty() }
        var time = ""
        val last = tokens.lastOrNull()
        if (tokens.size > 1 && last != null && ':' in last) {
            val padded = if (last.length == 4) "0$last" else last
            if (CivilDate.minutes(padded) == null) return null
            time = "T$padded"
            tokens = tokens.dropLast(1)
        }

        fun whole(
            year: String,
            month: String,
            day: String,
        ): ItemFacts.When? {
            if (!isNumber(year, 4..4) || !isNumber(month, 1..2) || !isNumber(day, 1..2)) return null
            return whenOf("$year-${month.padStart(2, '0')}-${day.padStart(2, '0')}$time")
        }

        // 4/5/2027, 4. 5. 2027, 2027年5月4日
        val joined = tokens.joinToString("")
        val marks = joined.filter { it !in '0'..'9' }
        val numbers = joined.split(Regex("[^0-9]+")).filter { it.isNotEmpty() }
        if (numbers.size == 3 && tokens.all { token -> token.any { it in '0'..'9' } }) {
            val isPlain = marks == "//" || marks == ".." || marks == "--"
            val isNamed = marks == "年月日" || marks == "년월일"
            // "4 5 2027" and "2027. 5. 4." are read as nothing.
            if (!isPlain && !isNamed || tokens.size > 1 && (marks[0] == '-' || marks[0] == '/')) return null
            return when {
                numbers[0].length == 4 -> whole(numbers[0], numbers[1], numbers[2])
                writing.dateOrder == "dmy" -> whole(numbers[2], numbers[1], numbers[0])
                writing.dateOrder == "mdy" -> whole(numbers[2], numbers[0], numbers[1])
                else -> null
            }
        }

        // 4 May 2027, May 4, May 2027
        val joins = writing.joins.map(ItemFacts::plain).toSet()
        val words = BookingShape.words(tokens.joinToString(" ")).split(' ').filter { it.isNotEmpty() && it !in joins }
        if (words.size !in 2..3) return null
        val named =
            words.mapIndexedNotNull { index, word ->
                val month = writing.months.indexOfFirst { names -> names.any { ItemFacts.plain(it) == word } }
                if (month < 0) null else index to (month + 1).toString()
            }
        val (index, month) = named.singleOrNull() ?: return null
        val rest = words.filterIndexed { i, _ -> i != index }
        val year = rest.firstOrNull { isNumber(it, 4..4) }
        val day = rest.firstOrNull { isNumber(it, 1..2) }
        if (rest.size == 2) return if (year != null && day != null) whole(year, month, day) else null
        if (day != null) {
            val start = "--${month.padStart(2, '0')}-${day.padStart(2, '0')}"
            return ItemFacts.When(start, time = time.drop(1).ifEmpty { null }).takeIf { it.isValid }
        }
        return if (year != null && time.isEmpty()) whenOf("$year-${month.padStart(2, '0')}") else null
    }

    /** An amount of money, or a number with or without its unit. */
    private fun amount(
        line: IntArray,
        writing: Writing,
    ): ItemFacts.Value? {
        fun text(points: List<Int>): String = points.joinToString("") { String(Character.toChars(it)) }.trim(' ')
        val first = line.indexOfFirst(::isDigit)
        if (first < 0) return null
        val decimal = writing.decimal.firstOrNull()?.code
        val group =
            writing.group
                .firstOrNull()
                ?.code
                ?.let { if (isSpace(it)) ' '.code else it }
        var end = first
        while (end < line.size) {
            val isMark = line[end] == decimal || line[end] == group
            if (!isDigit(line[end]) && !(isMark && end + 1 < line.size && isDigit(line[end + 1]))) break
            end++
        }
        val number = number(text(line.slice(first until end)), decimal?.toChar(), group?.toChar()) ?: return null
        var before = text(line.take(first))
        var after = text(line.drop(end))
        val isNegative = before.startsWith("-") || before.endsWith("-")
        if (isNegative) before = (if (before.startsWith("-")) before.drop(1) else before.dropLast(1)).trim(' ')
        val sign = if (isNegative) "-" else ""

        // Money, with its currency on one side only.
        var per: String? = null
        if (before.isNotEmpty() && after.startsWith("/")) {
            per = after.drop(1).trim(' ')
            after = ""
            if (!isUnit(per, writing)) return null
        }
        if (before.isNotEmpty() || isCurrency(after, writing)) {
            if (before.isNotEmpty() && after.isNotEmpty()) return null
            val currency = currency(before.ifEmpty { after }, writing) ?: return null
            if (number.part.length > currency.digits || currency.digits > 9) return null
            val digits = number.whole + number.part.padEnd(currency.digits, '0')
            if (digits.length > 15) return null
            return ItemFacts.Value.Money("$sign$digits".toLong(), currency.code, per)
        }
        // "12A" is a seat, and "12 A" isn't how it was typed.
        val isJoined = after.length == 1 && after[0].code < 0x80 && end < line.size && Character.isUpperCase(line[end])
        if (after.isNotEmpty() && (isJoined || !isUnit(after, writing))) return null
        // "1924" is as likely a year.
        val isPlain = after.isEmpty() && number.part.isEmpty() && !isNegative && !number.isGrouped
        if (isPlain && number.whole.length == 4 && number.whole in "1000".."2999") return null
        return ItemFacts.Value.Number(
            sign + number.whole + (if (number.part.isEmpty()) "" else ".${number.part}"),
            after.ifEmpty { null },
        )
    }

    private class Digits(
        val whole: String,
        val part: String,
        val isGrouped: Boolean,
    )

    /** The whole and the decimal digits. Null when it is written as no number is: "007", "1,23", "1.2.3". */
    private fun number(
        text: String,
        decimal: Char?,
        group: Char?,
    ): Digits? {
        if (decimal == group && group != null) return null
        val sides = if (decimal == null) listOf(text) else text.split(decimal)
        if (sides.size > 2) return null
        val groups = if (group == null) listOf(sides[0]) else sides[0].split(group)
        val part = sides.getOrElse(1) { "" }
        // Thousands, or as in India: the last three, then by twos.
        if (groups.size > 1) {
            val middle = groups.drop(1).dropLast(1)
            if (groups.last().length != 3 || groups[0].length !in 1..3) return null
            if (!middle.all { it.length == 3 } && !(groups[0].length <= 2 && middle.all { it.length == 2 })) return null
        }
        val whole = groups.joinToString("")
        if (whole.length !in 1..15 || (whole.length > 1 && whole[0] == '0') || part.length > 9 || part.any { it !in '0'..'9' }) return null
        return Digits(whole, part, groups.size > 1)
    }

    private fun isCurrency(
        text: String,
        writing: Writing,
    ): Boolean = writing.currencies.any { it.code == text || text in it.symbols }

    /** The one it can only be: by its code, or by a symbol that is the person's own currency's or no other's. */
    private fun currency(
        text: String,
        writing: Writing,
    ): Writing.Currency? {
        writing.currencies.firstOrNull { it.code == text }?.let { return it }
        val found = writing.currencies.filter { text in it.symbols }
        return found.firstOrNull { it.code == writing.currency } ?: found.singleOrNull()
    }

    /** One short word or sign: "kg", "m²", "km/h", "%", "°C". A digit only as a power: "m2", not "x4" or "e5". */
    private fun isUnit(
        text: String,
        writing: Writing,
    ): Boolean {
        val signs = "%‰°′″'\""
        var points = text.codePoints().toArray().toList()
        if (points.size > 12 || writing.notUnits.any { ItemFacts.plain(it) == ItemFacts.plain(text) }) return false
        if (points.size > 1 &&
            (points.last() == '2'.code || points.last() == '3'.code) &&
            points[0] != 'x'.code
        ) {
            points = points.dropLast(1)
        }
        val first = points.firstOrNull() ?: return false
        if (!Character.isAlphabetic(first) && signs.none { it.code == first }) return false
        return points.all { point ->
            val type = Character.getType(point).toByte()
            type == Character.NON_SPACING_MARK ||
                type == Character.COMBINING_SPACING_MARK ||
                Character.isAlphabetic(point) ||
                "$signs/²³·".any { it.code == point }
        }
    }

    // Add from Photo or File

    /** One detail a new reading has. */
    @Serializable
    public data class Offer(
        /** Its name in the new reading. */
        val part: String,
        /** add, same (nothing to do), differs (show both, with the item's own chosen) or full (no room). */
        val what: String,
        /** differs: the item's own part. */
        val with: String? = null,
        /** It goes to, or is already in, this place of the app's own. */
        val slot: Slot? = null,
        /** differs: the person set the item's value, or it is in the app's own place. */
        val isYours: Boolean = false,
    )

    /**
     * What [new] has that the item may take, line by line. Nothing is changed, and what differs is never chosen beforehand.
     * Where the new photo was taken isn't offered: it says nothing of the item.
     */
    public fun offer(
        new: ItemFacts,
        existing: ItemFacts,
        builtIn: List<BuiltIn>,
    ): List<Offer> {
        val slots = mutableMapOf<String, Placement>()
        val taken = mutableSetOf<Slot>()

        fun isElsewhere(
            part: String,
            detail: Detail?,
        ): Boolean {
            val home = detail?.let { home(it, builtIn, taken) }
            if (home?.slot == null) return false
            if (home.has != "same") taken.add(home.slot)
            slots[part] = home
            return true
        }
        val places = new.places.filter { it.role != ItemFacts.PlaceRole.TAKEN }
        // What the item is and its summary are only filled in.
        val parts =
            listOfNotNull(
                "type".takeIf { new.type != null && existing.type == null },
                "summary".takeIf { new.summary != null && existing.summary == null },
                "status".takeIf { new.status != null },
            ) + new.dates.map { "dates:${it.id}" } + places.map { "places:${it.id}" } + new.fields.map { "fields:${it.id}" } +
                new.links.map { "links:${it.id}" } +
                listOfNotNull("concepts".takeIf { new.concepts.isNotEmpty() && existing.concepts.isEmpty() })
        val reading =
            new.copy(
                dates = new.dates.filterNot { isElsewhere("dates:${it.id}", Detail.of(it)) },
                places = places.filterNot { isElsewhere("places:${it.id}", Detail.of(it)) },
                fields = new.fields.filterNot { isElsewhere("fields:${it.id}", Detail.of(it)) },
                links = new.links.filterNot { isElsewhere("links:${it.id}", Detail.of(it)) },
            )
        val changes = existing.merge(reading).changes
        val isFull = changes.firstOrNull()?.part == "all"
        return parts.map { part ->
            val home = slots[part]
            val change = changes.firstOrNull { it.from == part }
            when {
                home != null ->
                    Offer(
                        part,
                        if (home.has ==
                            "nothing"
                        ) {
                            "add"
                        } else {
                            home.has
                        },
                        slot = home.slot,
                        isYours = home.has == "differs",
                    )
                change == null -> Offer(part, if (isFull) "full" else "same")
                change.what == "added" -> Offer(part, "add")
                change.what == "leftOut" -> Offer(part, "full")
                else -> Offer(part, "differs", change.part, isYours = basis(existing, change.part) == ItemFacts.Basis.YOU)
            }
        }
    }

    private fun basis(
        facts: ItemFacts,
        part: String,
    ): ItemFacts.Basis? =
        if (part == "status") {
            facts.status?.basis
        } else {
            facts.fields.firstOrNull { "fields:${it.id}" == part }?.basis ?: facts.dates.firstOrNull { "dates:${it.id}" == part }?.basis
                ?: facts.places.firstOrNull { "places:${it.id}" == part }?.basis
        }

    // A list's rows

    /**
     * For each item, the details chosen for the list ([MAX_ROW_DETAILS] at most, by name), each in its own column: null where the
     * item has none.
     */
    public fun rowDetails(
        items: List<ItemFacts>,
        chosen: List<String>,
    ): List<List<ItemFacts.Shown?>> {
        val labels = chosen.map(ItemFacts::plain).distinct().take(MAX_ROW_DETAILS)
        return items.map { item -> labels.map { label -> field(item, label)?.let(ItemFacts::shown) } }
    }

    /** Items whose values can be compared with each other. */
    @Serializable
    public data class Run(
        /** The kind of value; null for the last run: the items that lack it, or have one with no place in an order. */
        val kind: String? = null,
        /** The unit or currency they share, for a heading when there is more than one run, and what the amount is for. */
        val unit: String? = null,
        val per: String? = null,
        /** Places in the list given, in order. */
        val items: List<Int>,
    )

    /**
     * The items by one detail. Different units or currencies are never put in one order: each has its own run, the largest first.
     * Equal values keep the order given.
     */
    public fun order(
        items: List<ItemFacts>,
        label: String,
        descending: Boolean,
    ): List<Run> {
        val (runs, without) = runs(items, label)
        val byKey = compareBy<Pair<String, Int>, String>(codePointOrder) { it.first }
        val ordered =
            runs.map { run ->
                Run(run.kind, run.unit, run.per, run.rows.sortedWith(if (descending) byKey.reversed() else byKey).map { it.second })
            }
        return if (without.isEmpty()) ordered else ordered + Run(items = without)
    }

    /** The values of one detail with the items that have each, to filter by: in the same order, without the items that lack it. */
    public fun choices(
        items: List<ItemFacts>,
        label: String,
    ): List<List<Int>> =
        runs(items, label).first.flatMap { run ->
            run.rows
                .groupBy({ it.first }, { it.second })
                .toSortedMap(codePointOrder)
                .values
        }

    private fun field(
        item: ItemFacts,
        label: String,
    ): ItemFacts.Field? = item.fields.firstOrNull { ItemFacts.plain(it.label) == label }

    private class Rows(
        val kind: String,
        val unit: String?,
        val per: String?,
        val rows: MutableList<Pair<String, Int>> = mutableListOf(),
    )

    private fun runs(
        items: List<ItemFacts>,
        label: String,
    ): Pair<List<Rows>, List<Int>> {
        val name = ItemFacts.plain(label)
        val runs = linkedMapOf<List<String>, Rows>()
        val without = mutableListOf<Int>()
        items.forEachIndexed { index, item ->
            val field = field(item, name)
            val key = field?.let(ItemFacts::sortKey)
            if (key == null) {
                without.add(index)
                return@forEachIndexed
            }
            val value = field.value
            // Words are compared with words, whatever they are called.
            val kind = value?.kind?.takeIf { it == "number" || it == "money" || it == "flag" || it == "date" } ?: "text"
            val unit = (value as? ItemFacts.Value.Number)?.unit ?: (value as? ItemFacts.Value.Money)?.currency
            val per = (value as? ItemFacts.Value.Money)?.per
            val id = listOf(kind, unit?.let(ItemFacts::plain).orEmpty(), per?.let(ItemFacts::plain).orEmpty())
            runs.getOrPut(id) { Rows(kind, unit, per) }.rows.add(key to index)
        }
        return runs.values.sortedByDescending { it.rows.size } to without
    }
}

package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.text.Normalizer

// What an item is, of any kind: its `facts` value, version 1 (ClearList V2 A12; android/docs/API_CONTRACT.md §19). iOS
// UtilitiesItemFacts.swift, with the same bytes and answers on ios/ClearlistTests/ItemFactsVectors.json. Open words and
// typed values, never a list of kinds: a new kind of thing needs no code here. Pure.
//
// How to call it:
//   ItemFacts.read(item.facts)            what is stored; show `Newer` as "Details from a newer version", never write it
//   facts.setField(…), setDate(…), …      what the person did: the new value, marked `you`; null when it can't be kept
//   facts.merge(reading, choosing)        a new reading of the same thing. Offer it with `ItemDetailsLayout.offer`, then merge the
//                                         parts the person chose; don't apply it unseen
//   ItemFacts.shown(field), shown(when)   which kind and which parts to show. The words and formats are the view's
//   facts.searchText, ItemFacts.matches   search; facts.sortKey(…), facts.fits(filter) for sorting and filtering
//   facts.sharedCopy(keep)                for a shared list: only the parts the person kept (`shareableParts`)
//   facts.stored                          the text to store; null when it is over the limit, so nothing is written
// A part is named "type", "look", "concepts", "summary", "status", or its list and id: "fields:f1", "dates:d1".

public data class ItemFacts(
    val type: String? = null,
    val look: Look? = null,
    val concepts: List<String> = emptyList(),
    val summary: String? = null,
    val fields: List<Field> = emptyList(),
    val dates: List<DateFact> = emptyList(),
    val places: List<Place> = emptyList(),
    val links: List<Link> = emptyList(),
    val status: StatusFact? = null,
    /** Which capture it came from. Kept, never shown. */
    val source: RecipeJson.Obj? = null,
    val extra: RecipeJson.Obj = RecipeJson.Obj(),
    /** Rows that can't be read, by list, written back after the others. */
    val unread: Map<String, List<RecipeJson>> = emptyMap(),
) {
    /** A word of the stored value. */
    public interface Word {
        public val raw: String
    }

    /** Which icon to show, and nothing else. */
    public enum class Look(
        override val raw: String,
    ) : Word {
        PLACE("place"),
        EVENT("event"),
        PRODUCT("product"),
        DOCUMENT("document"),
        PLANT("plant"),
        VEHICLE("vehicle"),
        HOME("home"),
        FOOD("food"),
        MEDIA("media"),
        NOTE("note"),
        OTHER("other"),
    }

    /** How a value is known, weakest first. */
    public enum class Basis(
        override val raw: String,
    ) : Word {
        GUESSED("guessed"),
        SEEN("seen"),
        PRINTED("printed"),
        CHECKED("checked"),
        YOU("you"),
        ;

        /** Enough to act on: a reminder, or saying that something has passed. */
        public val isFirm: Boolean get() = this >= PRINTED
    }

    public enum class Status(
        override val raw: String,
    ) : Word {
        SAVED("saved"),
        TODO("todo"),
        CONFIRMED("confirmed"),
        DONE("done"),
        CANCELLED("cancelled"),
    }

    /** In the order they are read. The first eight can cause a reminder. */
    public enum class DateRole(
        override val raw: String,
    ) : Word {
        STARTS("starts"),
        ENDS("ends"),
        BOOK_BY("bookBy"),
        CANCEL_BY("cancelBy"),
        EXPIRES("expires"),
        DELIVERY("delivery"),
        RENEWS("renews"),
        SERVICE_DUE("serviceDue"),
        ISSUED("issued"),
        MADE("made"),
        PAST("past"),
        UNKNOWN("unknown"),
    }

    public enum class PlaceRole(
        override val raw: String,
    ) : Word {
        /** Where the camera was. Never what the photo shows. */
        TAKEN("taken"),
        SHOWS("shows"),
        EVENT("event"),
    }

    public enum class LinkOrigin(
        override val raw: String,
    ) : Word {
        PRINTED("printed"),
        CODE("code"),
        SHARED("shared"),
        YOU("you"),
    }

    @Serializable
    public enum class Exact(
        override val raw: String,
    ) : Word {
        @SerialName("year")
        YEAR("year"),

        @SerialName("month")
        MONTH("month"),

        @SerialName("day")
        DAY("day"),

        @SerialName("minute")
        MINUTE("minute"),

        @SerialName("dayNoYear")
        DAY_NO_YEAR("dayNoYear"),
    }

    /** One end of a date, as numbers. What isn't known is absent. */
    @Serializable
    public data class Moment(
        val year: Int? = null,
        val month: Int? = null,
        val day: Int? = null,
        /** Minutes after midnight. */
        val minute: Int? = null,
        val exact: Exact,
    )

    @Serializable
    public data class Repeats(
        /** 1 to 999. */
        val every: Int,
        /** day, week, month or year. */
        val unit: String,
    ) {
        internal val usable: Repeats? get() = takeIf { every in 1..999 && unit in setOf("day", "week", "month", "year") }
    }

    /** A date or a range, both ends equally exact. */
    public data class When(
        /** "2026", "2026-12", "2026-12-20", "2026-12-20T19:30" or, with no year known, "--12-20". */
        val start: String,
        val end: String? = null,
        /** An IANA name, or null when the source named none. */
        val zone: String? = null,
        val repeats: Repeats? = null,
        /** "HH:MM", printed with a date that has no year: [start] has no room for it. [endTime] only beside [time]. */
        val time: String? = null,
        val endTime: String? = null,
    ) {
        public val first: Moment? get() = moment(start, time)
        public val last: Moment? get() = moment(end ?: start, if (end == null) endTime ?: time else endTime)

        /** Both ends are real, equally exact and in order. With no year known, an end before the start is in the next year. */
        public val isValid: Boolean
            get() {
                val from = first ?: return false
                if (repeats != null && repeats.usable == null) return false
                if (zone != null && BookingShape.zone(zone) == null) return false
                if ((time != null && from.exact != Exact.DAY_NO_YEAR) || (endTime != null && time == null)) return false
                if (listOfNotNull(time, endTime).any { it.length != 5 || CivilDate.minutes(it) == null }) return false
                if (end == null) return true
                return moment(end)?.exact == from.exact && (from.exact == Exact.DAY_NO_YEAR || end >= start)
            }

        /** The first and last day it touches ([CivilDate]), null with no year. */
        public val days: IntRange?
            get() {
                val from = first?.let { day(it, last = false) } ?: return null
                val to = last?.let { day(it, last = true) } ?: return null
                return if (from <= to) from..to else null
            }

        internal val pairs: List<Pair<String, RecipeJson?>>
            get() =
                listOf(
                    "start" to RecipeJson.Str(start),
                    "end" to RecipeJson.string(end),
                    "exact" to word(first?.exact),
                    "time" to RecipeJson.string(time),
                    "endTime" to RecipeJson.string(endTime),
                    "zone" to RecipeJson.string(zone),
                    "repeats" to
                        repeats?.let { RecipeJson.obj("every" to RecipeJson.int(it.every), "unit" to RecipeJson.Str(it.unit)) },
                )

        public companion object {
            private val DATE = Regex("([0-9]{4})(?:-([0-9]{2})(?:-([0-9]{2})(?:T([0-9]{2}:[0-9]{2}))?)?)?")
            private val NO_YEAR = Regex("--([0-9]{2})-([0-9]{2})")

            /** The day of a moment, or the first or last day of its month or year. */
            public fun day(
                m: Moment,
                last: Boolean,
            ): Int? {
                val year = m.year ?: return null
                val month = m.month ?: if (last) 12 else 1
                return CivilDate.day(year, month, m.day ?: if (last) CivilDate.length(month, year) else 1)
            }

            /** [text], with the [time] that stands beside it. */
            private fun moment(
                text: String,
                time: String?,
            ): Moment? = moment(text)?.let { if (time == null) it else it.copy(minute = CivilDate.minutes(time)) }

            public fun moment(text: String): Moment? {
                NO_YEAR.matchEntire(text)?.destructured?.let { (month, day) ->
                    // 29 February is a real day of some year.
                    if (CivilDate.day(2000, month.toInt(), day.toInt()) == null) return null
                    return Moment(month = month.toInt(), day = day.toInt(), exact = Exact.DAY_NO_YEAR)
                }
                val groups = DATE.matchEntire(text)?.groupValues ?: return null
                val year = groups[1].toInt()
                if (year == 0) return null
                if (groups[2].isEmpty()) return Moment(year, exact = Exact.YEAR)
                val month = groups[2].toInt()
                if (month !in 1..12) return null
                if (groups[3].isEmpty()) return Moment(year, month, exact = Exact.MONTH)
                val day = groups[3].toInt()
                if (CivilDate.day(year, month, day) == null) return null
                if (groups[4].isEmpty()) return Moment(year, month, day, exact = Exact.DAY)
                val minute = CivilDate.minutes(groups[4]) ?: return null
                return Moment(year, month, day, minute, Exact.MINUTE)
            }
        }
    }

    public sealed class Value(
        public val kind: String,
    ) {
        public data class Text(
            val text: String,
        ) : Value("text")

        /** The number as decimal text: "12.5". */
        public data class Number(
            val number: String,
            val unit: String? = null,
        ) : Value("number")

        /** In the currency's minor units. */
        public data class Money(
            val minor: Long,
            val currency: String,
            val per: String? = null,
        ) : Value("money")

        public data class Flag(
            val flag: Boolean,
        ) : Value("flag")

        public data class Date(
            val date: When,
        ) : Value("date")

        public data class Link(
            val url: String,
        ) : Value("link")

        public data class Place(
            val text: String,
        ) : Value("place")

        public data class Choice(
            val text: String,
        ) : Value("choice")
    }

    // In each part, `extra` holds the keys this version doesn't know or can't read, written back as they were, and a null
    // word (role, basis) is one it doesn't know.

    /** What merging and editing need of a row. */
    internal interface Row<T : Row<T>> {
        val id: String
        val basis: Basis?
        val json: RecipeJson.Obj

        /** Rows that say the same kind of thing; null never takes another's place. */
        val group: String?

        fun with(
            id: String = this.id,
            basis: Basis? = this.basis,
        ): T

        /** The same thing as [other] says. */
        fun says(other: T): Boolean

        /** One day of the range [other] is. */
        fun isInside(other: T): Boolean = false

        /** Read back, nothing the person gave as [original] was dropped. */
        fun isWhole(original: T): Boolean

        /** As a reading may say it. */
        fun asReading(): T = with(basis = asRead(basis))
    }

    @ConsistentCopyVisibility
    public data class Field internal constructor(
        override val id: String,
        val label: String,
        val kind: String,
        /** Null for a kind or a value this version can't read: shown by [said], and not editable. */
        val value: Value?,
        override val basis: Basis? = null,
        /** The source's own words. */
        val said: String? = null,
        val extra: RecipeJson.Obj = RecipeJson.Obj(),
    ) : Row<Field> {
        override val json: RecipeJson.Obj
            get() {
                val pairs =
                    when (value) {
                        is Value.Text -> listOf("text" to RecipeJson.Str(value.text))
                        is Value.Place -> listOf("text" to RecipeJson.Str(value.text))
                        is Value.Choice -> listOf("text" to RecipeJson.Str(value.text))
                        is Value.Number -> listOf("number" to RecipeJson.Str(value.number), "unit" to RecipeJson.string(value.unit))
                        is Value.Money ->
                            listOf(
                                "minor" to RecipeJson.Num(value.minor.toString()),
                                "currency" to RecipeJson.Str(value.currency),
                                "per" to RecipeJson.string(value.per),
                            )
                        is Value.Flag -> listOf("flag" to RecipeJson.Bool(value.flag))
                        is Value.Date -> value.date.pairs
                        is Value.Link -> listOf("url" to RecipeJson.Str(value.url))
                        null -> emptyList()
                    }
                return obj(
                    extra,
                    listOf(
                        "id" to RecipeJson.Str(id),
                        "label" to RecipeJson.Str(label),
                        "kind" to RecipeJson.Str(kind),
                        "basis" to word(basis),
                        "said" to RecipeJson.string(said),
                    ) + pairs,
                )
            }

        override val group: String get() = plain(label)

        override fun with(
            id: String,
            basis: Basis?,
        ): Field = copy(id = id, basis = basis)

        override fun says(other: Field): Boolean {
            if (group != other.group) return false
            val a = value
            val b = other.value
            return when {
                a is Value.Text && b is Value.Text -> plain(a.text) == plain(b.text)
                a is Value.Place && b is Value.Place -> plain(a.text) == plain(b.text)
                a is Value.Choice && b is Value.Choice -> plain(a.text) == plain(b.text)
                a is Value.Number && b is Value.Number -> a.number == b.number && plain(a.unit.orEmpty()) == plain(b.unit.orEmpty())
                a is Value.Money && b is Value.Money ->
                    a.minor == b.minor && a.currency == b.currency && plain(a.per.orEmpty()) == plain(b.per.orEmpty())
                a == null && b == null -> kind == other.kind && plain(said.orEmpty()) == plain(other.said.orEmpty())
                else -> a == b
            }
        }

        override fun isWhole(original: Field): Boolean = if (original.value is Value.Date) value == original.value else value != null
    }

    @ConsistentCopyVisibility
    public data class DateFact internal constructor(
        override val id: String,
        val role: DateRole?,
        val date: When,
        override val basis: Basis? = null,
        val said: String? = null,
        val extra: RecipeJson.Obj = RecipeJson.Obj(),
    ) : Row<DateFact> {
        /**
         * The reader wasn't sure the item can be acted on (a date that holds only if something else happens): no reminder
         * is made for it by itself. The person saying the date is right ends it. Swift: `DateFact.isAsk`.
         */
        val isAsk: Boolean get() = basis != Basis.YOU && (extra["ask"] as? RecipeJson.Bool)?.value == true

        override val json: RecipeJson.Obj
            get() =
                obj(
                    extra,
                    listOf(
                        "id" to RecipeJson.Str(id),
                        "role" to word(role),
                        "basis" to word(basis),
                        "said" to RecipeJson.string(said),
                    ) + date.pairs,
                )

        override val group: String? get() = role?.takeIf { it != DateRole.UNKNOWN }?.raw

        override fun with(
            id: String,
            basis: Basis?,
        ): DateFact = copy(id = id, basis = basis)

        override fun says(other: DateFact): Boolean = role == other.role && date == other.date

        override fun isInside(other: DateFact): Boolean {
            val mine = date.days ?: return false
            val theirs = other.date.days ?: return false
            return mine.last - mine.first < theirs.last - theirs.first && mine.first in theirs && mine.last in theirs
        }

        override fun isWhole(original: DateFact): Boolean = date == original.date
    }

    public data class Place(
        override val id: String = "",
        val role: PlaceRole?,
        val name: String? = null,
        val address: String? = null,
        /** Decimal degrees and metres, as written. Both of [lat] and [lon], or neither. */
        val lat: String? = null,
        val lon: String? = null,
        val accuracy: String? = null,
        /** When the position was taken. */
        val at: String? = null,
        /** The map provider's own id for the place. */
        val maps: String? = null,
        override val basis: Basis? = null,
        val said: String? = null,
        val extra: RecipeJson.Obj = RecipeJson.Obj(),
    ) : Row<Place> {
        override val json: RecipeJson.Obj
            get() =
                obj(
                    extra,
                    listOf(
                        "id" to RecipeJson.Str(id),
                        "role" to word(role),
                        "name" to RecipeJson.string(name),
                        "address" to RecipeJson.string(address),
                        "lat" to lat?.let(RecipeJson::Num),
                        "lon" to lon?.let(RecipeJson::Num),
                        "accuracy" to accuracy?.let(RecipeJson::Num),
                        "at" to RecipeJson.string(at),
                        "maps" to RecipeJson.string(maps),
                        "basis" to word(basis),
                        "said" to RecipeJson.string(said),
                    ),
                )

        override val group: String? get() = role?.raw

        override fun with(
            id: String,
            basis: Basis?,
        ): Place = copy(id = id, basis = basis)

        override fun says(other: Place): Boolean =
            role == other.role &&
                name?.let(::plain) == other.name?.let(::plain) &&
                address?.let(::plain) == other.address?.let(::plain) &&
                lat == other.lat &&
                lon == other.lon

        override fun isWhole(original: Place): Boolean = lat == original.lat && lon == original.lon
    }

    @ConsistentCopyVisibility
    public data class Link internal constructor(
        override val id: String,
        /** http or https. Never opened by itself. */
        val url: String,
        val from: LinkOrigin?,
        val extra: RecipeJson.Obj = RecipeJson.Obj(),
    ) : Row<Link> {
        override val basis: Basis? get() = null

        override val json: RecipeJson.Obj
            get() = obj(extra, listOf("id" to RecipeJson.Str(id), "url" to RecipeJson.Str(url), "from" to word(from)))

        /** One address never stands for another. */
        override val group: String? get() = null

        override fun with(
            id: String,
            basis: Basis?,
        ): Link = copy(id = id)

        override fun says(other: Link): Boolean = url == other.url

        override fun isWhole(original: Link): Boolean = true

        override fun asReading(): Link = if (from == LinkOrigin.YOU) copy(from = LinkOrigin.SHARED) else this
    }

    public data class StatusFact(
        val value: Status,
        val basis: Basis? = null,
        val extra: RecipeJson.Obj = RecipeJson.Obj(),
    )

    public val isEmpty: Boolean get() = this == ItemFacts()

    // Reading

    public sealed interface Reading {
        public data object None : Reading

        public data class Facts(
            val facts: ItemFacts,
        ) : Reading

        /** Another version: show "Details from a newer version" and never write over it. */
        public data object Newer : Reading

        /** Not details. It may be replaced. */
        public data object Damaged : Reading
    }

    /** An object being read: a key taken is one that was understood, and what is left is kept as it was. */
    internal class Reader(
        obj: RecipeJson.Obj,
    ) {
        val rest: MutableMap<String, RecipeJson> = obj.members.toMutableMap()

        val left: RecipeJson.Obj get() = RecipeJson.Obj(rest.toMap())

        fun <T : Any> take(
            key: String,
            read: (RecipeJson) -> T?,
        ): T? = rest[key]?.let(read)?.also { rest.remove(key) }

        fun line(
            key: String,
            limit: Int,
        ): String? = take(key) { ItemFacts.line(string(it), limit) }

        fun <T : Word> word(
            key: String,
            words: List<T>,
        ): T? = take(key) { json -> words.firstOrNull { it.raw == string(json) } }

        /** A number's text, when it is no further from 0 than [limit]. It stays in the object. */
        fun number(
            key: String,
            limit: Double,
        ): String? = (rest[key] as? RecipeJson.Num)?.literal?.takeIf { it.toDouble() in -limit..limit }

        fun date(): When? {
            val start = string(rest["start"]) ?: return null
            val end = string(rest["end"])
            val repeats =
                (rest["repeats"] as? RecipeJson.Obj)?.let { json ->
                    val every = whole(json["every"])?.takeIf { it in 1..999 }?.toInt()
                    val unit = string(json["unit"])
                    if (every == null || unit == null) null else Repeats(every, unit).usable
                }
            val zone = string(rest["zone"])?.takeIf { BookingShape.zone(it) != null }
            var date = When(start, end, zone, repeats)
            // An end that isn't text, or words that disagree with the date, make it unreadable, not shorter.
            if ((end == null && rest["end"] != null) || !date.isValid) return null
            if (rest["exact"] != null && string(rest["exact"]) != date.first?.exact?.raw) return null
            // A time that can't be read, or that isn't needed, stays as it was.
            date.copy(time = string(rest["time"])).takeIf { it.time != null && it.isValid }?.let {
                date = it
                rest.remove("time")
            }
            date.copy(endTime = string(rest["endTime"])).takeIf { it.endTime != null && it.isValid }?.let {
                date = it
                rest.remove("endTime")
            }
            listOf("start", "end", "exact").forEach(rest::remove)
            if (repeats != null) rest.remove("repeats")
            if (zone != null) rest.remove("zone")
            return date
        }
    }

    /** How a list's rows are read: its key, what new ids start with, and how many there may be. */
    internal class Rows<T : Row<T>>(
        val list: String,
        val prefix: String,
        val limit: Int,
        /** Null when it can't be read. What was understood is taken out of the row. */
        val make: (id: String, row: Reader) -> T?,
    ) {
        /** The rows that can be read, each with an id of its own; the rest go to [unread]. */
        fun read(
            row: Reader,
            unread: MutableMap<String, List<RecipeJson>>,
        ): List<T> {
            val items = row.take(list) { (it as? RecipeJson.Arr)?.items } ?: return emptyList()
            val taken = items.mapNotNull { string((it as? RecipeJson.Obj)?.get("id"))?.takeIf(ID::matches) }.toMutableSet()
            val seen = mutableSetOf<String>()
            val out = mutableListOf<T>()
            for (item in items) {
                val made =
                    if (out.size < limit && item is RecipeJson.Obj) {
                        val fields = Reader(item)
                        var id = string(fields.rest.remove("id"))?.takeIf(ID::matches)
                        if (id == null || !seen.add(id)) {
                            id = free(prefix, taken)
                            taken.add(id)
                            seen.add(id)
                        }
                        make(id, fields)
                    } else {
                        null
                    }
                if (made != null) out.add(made) else unread[list] = unread[list].orEmpty() + item
            }
            return out
        }
    }

    // Writing

    private val json: RecipeJson.Obj
        get() {
            val state =
                status?.let { obj(it.extra, listOf("value" to RecipeJson.Str(it.value.raw), "basis" to word(it.basis))) }

            fun rows(
                key: String,
                rows: List<RecipeJson>,
            ): Pair<String, RecipeJson?> = key to (rows + unread[key].orEmpty()).takeIf { it.isNotEmpty() }?.let(RecipeJson::Arr)
            return obj(
                extra,
                listOf(
                    "v" to RecipeJson.int(VERSION),
                    "type" to RecipeJson.string(type),
                    "look" to word(look),
                    "concepts" to concepts.takeIf { it.isNotEmpty() }?.let { list -> RecipeJson.Arr(list.map(RecipeJson::Str)) },
                    "summary" to RecipeJson.string(summary),
                    "source" to source,
                    "status" to state,
                    rows("fields", fields.map { it.json }),
                    rows("dates", dates.map { it.json }),
                    rows("places", places.map { it.json }),
                    rows("links", links.map { it.json }),
                ),
            )
        }

    /** The text to store, the same on every device; null when it is over [MAX_BYTES] as the server counts it. */
    public val stored: String?
        get() {
            val json = json
            val text = json.text
            return text.takeIf { it.toByteArray(Charsets.UTF_8).size + separators(json) <= MAX_BYTES }
        }

    // What the person did

    /**
     * Adds a field, or changes the one with [id]. Null when it can't be read back, there is no room, or the old value is of a
     * kind this version doesn't know.
     */
    public fun setField(
        label: String,
        value: Value,
        id: String? = null,
    ): ItemFacts? {
        val old = fields.firstOrNull { it.id == id }
        if (id != null && old?.value == null) return null
        // The person's value: nothing is left to ask about it.
        val field = Field("", label, value.kind, value, Basis.YOU, old?.said, old?.extra?.without("or", "amount") ?: RecipeJson.Obj())
        return put(fields, field, id, FIELDS)?.let { copy(fields = it) }
    }

    public fun setDate(
        role: DateRole,
        date: When,
        id: String? = null,
    ): ItemFacts? {
        val old = dates.firstOrNull { it.id == id }
        val row = DateFact("", role, date, Basis.YOU, old?.said, old?.extra?.without("or", "ask") ?: RecipeJson.Obj())
        return put(dates, row, id, DATES)?.let { copy(dates = it) }
    }

    /** [place]'s own id and basis are ignored. */
    public fun setPlace(
        place: Place,
        id: String? = null,
    ): ItemFacts? = put(places, place.copy(basis = Basis.YOU), id, PLACES)?.let { copy(places = it) }

    public fun addLink(url: String): ItemFacts? = put(links, Link("", url, LinkOrigin.YOU), null, LINKS)?.let { copy(links = it) }

    /** Null or blank clears it. */
    public fun setType(text: String?): ItemFacts = copy(type = line(text, 60))

    public fun setSummary(text: String?): ItemFacts = copy(summary = line(text, 280))

    public fun setConcepts(list: List<String>): ItemFacts = copy(concepts = concepts(list))

    public fun setLook(look: Look?): ItemFacts = copy(look = look)

    public fun setStatus(value: Status): ItemFacts = copy(status = StatusFact(value, Basis.YOU, status?.extra ?: RecipeJson.Obj()))

    /** The person says a value is right as it stands. */
    public fun confirm(part: String): ItemFacts =
        copy(
            fields = fields.map { if ("fields:${it.id}" == part) it.copy(basis = Basis.YOU, extra = it.extra.without("or")) else it },
            dates = dates.map { if ("dates:${it.id}" == part) it.copy(basis = Basis.YOU, extra = it.extra.without("or", "ask")) else it },
            places = places.map { if ("places:${it.id}" == part) it.copy(basis = Basis.YOU) else it },
            status = if (part == "status") status?.copy(basis = Basis.YOU) else status,
        )

    /** The person's answer to a date that can be read two ways: the first reading, or the [other]. Null: there is no such part. */
    public fun choose(
        part: String,
        other: Boolean,
    ): ItemFacts? {
        if (!other) return confirm(part)
        dates.firstOrNull { "dates:${it.id}" == part }?.let { date ->
            return other(date)?.let { setDate(date.role ?: DateRole.UNKNOWN, it, date.id) }
        }
        val field = fields.firstOrNull { "fields:${it.id}" == part } ?: return null
        return other(field)?.let { setField(field.label, Value.Date(it), field.id) }
    }

    /** A detail ("fields:…") moved [by] places among the others; null when it can't go there. */
    public fun move(
        part: String,
        by: Int,
    ): ItemFacts? {
        val from = fields.indexOfFirst { "fields:${it.id}" == part }
        val to = from + by
        if (from < 0 || to !in fields.indices) return null
        return copy(fields = fields.toMutableList().apply { add(to, removeAt(from)) })
    }

    public fun remove(part: String): ItemFacts =
        when (part) {
            "type" -> copy(type = null)
            "look" -> copy(look = null)
            "concepts" -> copy(concepts = emptyList())
            "summary" -> copy(summary = null)
            "status" -> copy(status = null)
            else ->
                copy(
                    fields = fields.filter { "fields:${it.id}" != part },
                    dates = dates.filter { "dates:${it.id}" != part },
                    places = places.filter { "places:${it.id}" != part },
                    links = links.filter { "links:${it.id}" != part },
                )
        }

    /** [row], checked by writing it and reading it back, so a person's value obeys the same rules as a source's. */
    private fun <T : Row<T>> put(
        rows: List<T>,
        row: T,
        id: String?,
        kind: Rows<T>,
    ): List<T>? {
        if (id != null && rows.none { it.id == id }) return null
        if (id == null && rows.size + unread[kind.list].orEmpty().size >= kind.limit) return null
        val json = Reader(row.json)
        json.rest.remove("id")
        val checked = kind.make(id ?: free(kind.prefix, rows.map { it.id }.toSet()), json) ?: return null
        if (!checked.isWhole(row)) return null
        return if (id == null) rows + checked else rows.map { if (it.id == id) checked else it }
    }

    // A new reading of the same thing

    @Serializable
    public data class Change(
        /** The part's name in the merged value; for `leftOut`, in the reading. */
        val part: String,
        /** added, replaced, kept (the item's own value stands: the person set it, or it is better known) or leftOut (no room). */
        val what: String,
        /** The part's name in the reading. */
        val from: String,
    )

    public data class Merge(
        val facts: ItemFacts,
        val changes: List<Change>,
    )

    /**
     * The item with what [reading] adds. A value the person set is never replaced, nor one by a weaker one. One value takes
     * another's place only when it is plain which: the same label or role, once on each side. A date inside a range the item
     * has (one evening of a run) is added beside it. What the item is, its summary and its concepts are only filled in.
     * With [choosing], only those of the reading's parts are taken, each in place of the item's own value if there is one: the
     * person chose them ([ItemDetailsLayout.offer]).
     */
    public fun merge(
        reading: ItemFacts,
        choosing: Set<String>? = null,
    ): Merge {
        val changes = mutableListOf<Change>()

        fun <V : Any> fill(
            part: String,
            mine: V?,
            theirs: V?,
        ): V? {
            if (mine != null || theirs == null || (choosing != null && part !in choosing)) return mine
            changes.add(Change(part, "added", part))
            return theirs
        }
        val newType = fill("type", type, reading.type)
        val newLook = fill("look", look, reading.look)
        val newSummary = fill("summary", summary, reading.summary)
        val newConcepts = fill("concepts", concepts.ifEmpty { null }, reading.concepts.ifEmpty { null }).orEmpty()
        val out =
            copy(
                type = newType,
                look = newLook,
                summary = newSummary,
                concepts = newConcepts,
                status = mergeStatus(reading.status, choosing, changes),
                fields = mergeRows(fields, reading.fields, FIELDS, choosing, changes),
                dates = mergeRows(dates, reading.dates, DATES, choosing, changes),
                places = mergeRows(places, reading.places, PLACES, choosing, changes),
                links = mergeRows(links, reading.links, LINKS, choosing, changes),
                source = source ?: reading.source,
                extra = RecipeJson.Obj(reading.extra.members + extra.members),
            )
        // Too much for one item: it stays as it was.
        return if (out.stored == null) Merge(this, listOf(Change("all", "leftOut", "all"))) else Merge(out, changes)
    }

    private fun mergeStatus(
        theirs: StatusFact?,
        choosing: Set<String>?,
        changes: MutableList<Change>,
    ): StatusFact? {
        val mine = status
        if (theirs == null) return mine
        val new = theirs.copy(basis = asRead(theirs.basis))
        if (mine == null) {
            if (choosing != null && "status" !in choosing) return null
            changes.add(Change("status", "added", "status"))
            return new
        }
        val wins = wins(new.basis, mine.basis)
        if (mine.value == new.value) return if (wins) mine.copy(basis = new.basis) else mine
        val replaces = choosing?.contains("status") ?: wins
        changes.add(Change("status", if (replaces) "replaced" else "kept", "status"))
        return if (replaces) new.copy(basis = if (mine.basis == Basis.YOU) Basis.YOU else new.basis) else mine
    }

    private fun <T : Row<T>> mergeRows(
        old: List<T>,
        reading: List<T>,
        kind: Rows<T>,
        choosing: Set<String>?,
        changes: MutableList<Change>,
    ): List<T> {
        val limit = kind.limit - unread[kind.list].orEmpty().size
        val mine = old.toMutableList()
        val free = old.indices.toMutableSet()
        val waiting = mutableListOf<T>()
        for (row in reading.map { it.asReading() }) {
            // The same value again: at most it is better known now.
            val same = old.indices.firstOrNull { it in free && mine[it].says(row) }
            if (same == null) {
                waiting.add(row)
                continue
            }
            free.remove(same)
            if (wins(row.basis, mine[same].basis)) mine[same] = mine[same].with(basis = row.basis)
        }
        for (row in waiting) {
            val from = "${kind.list}:${row.id}"
            val chosen = choosing?.contains(from)
            val rivals = waiting.count { it.group == row.group }
            val index = free.filter { mine[it].group == row.group }.singleOrNull()
            if (rivals == 1 && index != null && row.group != null && !row.isInside(mine[index])) {
                free.remove(index)
                val id = mine[index].id
                val basis = mine[index].basis
                val replaces = chosen ?: wins(row.basis, basis)
                // What the person set, they changed: it is still theirs.
                if (replaces) mine[index] = row.with(id = id, basis = if (basis == Basis.YOU) basis else row.basis)
                changes.add(Change("${kind.list}:$id", if (replaces) "replaced" else "kept", from))
            } else if (chosen == false) {
                continue
            } else if (mine.size < limit) {
                val new = row.with(id = free(kind.prefix, mine.map { it.id }.toSet()))
                mine.add(new)
                changes.add(Change("${kind.list}:${new.id}", "added", from))
            } else {
                changes.add(Change(from, "leftOut", from))
            }
        }
        return mine
    }

    // What to show

    /** Which kind of value it is and its parts. The view chooses the words, the formats and the direction. */
    @Serializable
    public data class Shown(
        val id: String,
        val label: String,
        /**
         * text, number, money, flag, date, link, place, choice, or `said`: the source's own words, for a value that can't be
         * read. That one can't be edited.
         */
        val kind: String,
        val text: String? = null,
        val number: String? = null,
        val unit: String? = null,
        /** For `MinorUnits`. */
        val minor: Long? = null,
        val currency: String? = null,
        val per: String? = null,
        val flag: Boolean? = null,
        @SerialName("when") val date: ShownWhen? = null,
        val url: String? = null,
        /** Shown for a link, so the person sees where it goes. */
        val host: String? = null,
        /** sure, seen (in the picture, not printed) or guess. */
        val known: String,
        val editable: Boolean,
    )

    @Serializable
    public data class ShownWhen(
        val start: Moment,
        val end: Moment? = null,
        /** The largest part the two ends don't share: year, month, day or minute. A view can write "17–20 December 2026". */
        val differs: String? = null,
        val zone: String? = null,
        val repeats: Repeats? = null,
    )

    // Search, sorting and filters

    /** Everything a search can find, as plain words. Slow enough to keep beside the item; [matches] reads it. */
    public val searchText: String
        get() {
            val parts = mutableListOf(type, summary)
            parts += concepts
            for (field in fields) {
                parts += listOf(field.label, field.said)
                parts +=
                    when (val value = field.value) {
                        is Value.Text -> listOf(value.text)
                        is Value.Place -> listOf(value.text)
                        is Value.Choice -> listOf(value.text)
                        is Value.Number -> listOf(value.number, value.unit)
                        is Value.Money -> listOf(value.currency, value.per)
                        is Value.Link -> listOf(host(value.url))
                        is Value.Date -> listOf(value.date.start, value.date.end)
                        is Value.Flag, null -> emptyList()
                    }
            }
            for (date in dates) parts += listOf(date.said, date.date.start, date.date.end)
            for (place in places) parts += listOf(place.name, place.address, place.said)
            for (link in links) parts += host(link.url)
            return parts.mapNotNull { text -> text?.let { BookingShape.words(it, 500) }?.ifEmpty { null } }.joinToString(" ")
        }

    public sealed interface SortBy {
        public data object Type : SortBy

        public data object Status : SortBy

        public data object Date : SortBy

        public data class Field(
            val label: String,
        ) : SortBy
    }

    /**
     * Text to sort by, lowest first in code point order; null has nothing to sort by and goes last either way. Amounts sort
     * within a currency, and numbers within a unit.
     */
    public fun sortKey(by: SortBy): String? =
        when (by) {
            SortBy.Type -> type?.let(::plain)
            SortBy.Status -> (status?.value ?: Status.SAVED).ordinal.toString()
            SortBy.Date ->
                dates.filter { it.role != null && it.role != DateRole.UNKNOWN }.mapNotNull { sortKey(it.date) }.minOrNull()
            is SortBy.Field -> {
                val label = plain(by.label)
                fields.firstOrNull { plain(it.label) == label }?.let(::sortKey)
            }
        }

    /** Everything asked for must hold; an absent part asks for nothing. */
    @Serializable
    public data class Filter(
        /** Any of these, as a concept or as what the item is. */
        val concepts: List<String>? = null,
        /** Has a field with this label… */
        val field: String? = null,
        /** …holding these words. */
        val value: String? = null,
        /** Any of these. An item with no status counts as saved. */
        val statuses: List<String>? = null,
        /** Any date of these roles (all but unknown when absent) touching these days, "YYYY-MM-DD", both included. */
        val roles: List<String>? = null,
        val from: String? = null,
        val to: String? = null,
    )

    public fun fits(filter: Filter): Boolean {
        if (filter.concepts != null) {
            val mine = (concepts + listOfNotNull(type)).map(::plain).toSet()
            if (filter.concepts.none { plain(it) in mine }) return false
        }
        if (filter.field != null) {
            val label = plain(filter.field)
            val found =
                fields.any { field ->
                    plain(field.label) == label &&
                        (filter.value == null || matches(filter.value, ItemFacts(fields = listOf(field)).searchText))
                }
            if (!found) return false
        }
        if (filter.statuses != null && (status?.value ?: Status.SAVED).raw !in filter.statuses) return false
        return (filter.roles == null && filter.from == null && filter.to == null) || hasDate(filter)
    }

    private fun hasDate(filter: Filter): Boolean {
        // A day that isn't one finds nothing, not everything.
        val from = if (filter.from == null) Int.MIN_VALUE else CivilDate.day(filter.from) ?: return false
        val to = if (filter.to == null) Int.MAX_VALUE else CivilDate.day(filter.to) ?: return false
        return dates.any { date ->
            val days = date.date.days
            date.role != null &&
                date.role != DateRole.UNKNOWN &&
                filter.roles?.contains(date.role.raw) != false &&
                days != null &&
                days.last >= from &&
                days.first <= to
        }
    }

    // Sharing

    /** The parts that may go to a shared list, for the person to choose from: never where the photo was taken. */
    public val shareableParts: List<String>
        get() =
            listOfNotNull(
                type?.let { "type" },
                look?.let { "look" },
                concepts.ifEmpty { null }?.let { "concepts" },
                summary?.let { "summary" },
            ) + fields.filter { shown(it) != null }.map { "fields:${it.id}" } +
                dates.map { "dates:${it.id}" } +
                places.filter { it.role == PlaceRole.SHOWS || it.role == PlaceRole.EVENT }.map { "places:${it.id}" } +
                links.map { "links:${it.id}" } + listOfNotNull(status?.let { "status" })

    /**
     * Only the parts in [keep], and in them only what a preview shows: no source, no quotes, no key this version doesn't know,
     * and nothing of the camera's position.
     */
    public fun sharedCopy(keep: Set<String>): ItemFacts {
        val kept = shareableParts.filter { it in keep }.toSet()
        return ItemFacts(
            type = type.takeIf { "type" in kept },
            look = look.takeIf { "look" in kept },
            concepts = if ("concepts" in kept) concepts else emptyList(),
            summary = summary.takeIf { "summary" in kept },
            status = if ("status" in kept) status?.copy(extra = RecipeJson.Obj()) else null,
            fields =
                fields.filter { "fields:${it.id}" in kept }.map {
                    // A value that can't be read is seen as its own words, so those are what is shared.
                    Field(it.id, it.label, if (it.value == null) "text" else it.kind, it.value ?: it.said?.let(Value::Text), it.basis)
                },
            dates = dates.filter { "dates:${it.id}" in kept }.map { DateFact(it.id, it.role ?: DateRole.UNKNOWN, it.date, it.basis) },
            places =
                places.filter { "places:${it.id}" in kept }.map {
                    it.copy(accuracy = null, at = null, said = null, extra = RecipeJson.Obj())
                },
            links = links.filter { "links:${it.id}" in kept }.map { it.copy(extra = RecipeJson.Obj()) },
        )
    }

    public companion object {
        public const val VERSION: Int = 1
        public const val MAX_BYTES: Int = 16_384
        public const val MAX_FIELDS: Int = 24
        public const val MAX_DATES: Int = 8
        public const val MAX_PLACES: Int = 4
        public const val MAX_LINKS: Int = 5
        public const val MAX_CONCEPTS: Int = 12
        private const val MAX_WHOLE = 9_007_199_254_740_991L

        private val FIELDS = Rows("fields", "f", MAX_FIELDS, ::field)
        private val DATES = Rows("dates", "d", MAX_DATES, ::dateFact)
        private val PLACES = Rows("places", "p", MAX_PLACES, ::place)
        private val LINKS = Rows("links", "l", MAX_LINKS, ::link)

        public fun read(text: String?): Reading {
            if (text.isNullOrEmpty()) return Reading.None
            // Room for the spaces and escapes another writer may add.
            val json = RecipeJson.parse(text, MAX_BYTES * 4) ?: return Reading.Damaged
            if (json == RecipeJson.Null) return Reading.None
            val version = (json as? RecipeJson.Obj)?.get("v") as? RecipeJson.Num ?: return Reading.Damaged
            if (whole(version) != VERSION.toLong()) return Reading.Newer
            return Reading.Facts(read(json))
        }

        private fun read(obj: RecipeJson.Obj): ItemFacts {
            val row = Reader(obj)
            row.rest.remove("v")
            val unread = mutableMapOf<String, List<RecipeJson>>()
            val status =
                row.take("status") { json ->
                    (json as? RecipeJson.Obj)?.let(::Reader)?.let { state ->
                        state.word("value", Status.entries)?.let { StatusFact(it, state.word("basis", Basis.entries), state.left) }
                    }
                }
            return ItemFacts(
                type = row.line("type", 60),
                look = row.word("look", Look.entries),
                concepts =
                    row.take("concepts") { json -> (json as? RecipeJson.Arr)?.let { concepts(it.items.mapNotNull(::string)) } }.orEmpty(),
                summary = row.line("summary", 280),
                source = row.take("source") { it as? RecipeJson.Obj },
                status = status,
                fields = FIELDS.read(row, unread),
                dates = DATES.read(row, unread),
                places = PLACES.read(row, unread),
                links = LINKS.read(row, unread),
                extra = row.left,
                unread = unread,
            )
        }

        private fun field(
            id: String,
            row: Reader,
        ): Field? {
            val label = row.line("label", 40) ?: return null
            val kind = row.line("kind", 24) ?: return null
            val value = value(kind, row)
            return Field(id, label, kind, value, row.word("basis", Basis.entries), row.line("said", 200), row.left)
        }

        private fun value(
            kind: String,
            row: Reader,
        ): Value? =
            when (kind) {
                "text" -> row.line("text", 500)?.let(Value::Text)
                "place" -> row.line("text", 500)?.let(Value::Place)
                "choice" -> row.line("text", 500)?.let(Value::Choice)
                "number" -> row.take("number") { string(it)?.takeIf(::isDecimal) }?.let { Value.Number(it, row.line("unit", 40)) }
                "money" -> money(row)
                "flag" -> row.take("flag") { (it as? RecipeJson.Bool)?.value }?.let(Value::Flag)
                "date" -> row.date()?.let(Value::Date)
                "link" -> row.take("url", ::url)?.let(Value::Link)
                else -> null
            }

        private fun money(row: Reader): Value? {
            val minor = whole(row.rest["minor"]) ?: return null
            val currency = string(row.rest["currency"])?.takeIf(::isCurrency) ?: return null
            if (minor !in -MAX_WHOLE..MAX_WHOLE) return null
            row.rest.remove("minor")
            row.rest.remove("currency")
            return Value.Money(minor, currency, row.line("per", 40))
        }

        private fun dateFact(
            id: String,
            row: Reader,
        ): DateFact? {
            val date = row.date() ?: return null
            val role = row.word("role", DateRole.entries)
            return DateFact(id, role, date, row.word("basis", Basis.entries), row.line("said", 200), row.left)
        }

        private fun place(
            id: String,
            row: Reader,
        ): Place? {
            val lat = row.number("lat", 90.0)
            val lon = row.number("lon", 180.0)
            if (lat != null && lon != null) {
                row.rest.remove("lat")
                row.rest.remove("lon")
            }
            val accuracy = row.number("accuracy", 1e8)?.takeIf { it.toDouble() >= 0 }
            if (accuracy != null) row.rest.remove("accuracy")
            val place =
                Place(
                    id = id,
                    role = row.word("role", PlaceRole.entries),
                    name = row.line("name", 200),
                    address = row.line("address", 300),
                    lat = lat.takeIf { lon != null },
                    lon = lon.takeIf { lat != null },
                    accuracy = accuracy,
                    at = row.line("at", 40),
                    maps = row.line("maps", 200),
                    basis = row.word("basis", Basis.entries),
                    said = row.line("said", 200),
                    extra = row.left,
                )
            // A place with nothing to say where it is isn't one.
            return place.takeIf { it.name != null || it.address != null || it.lat != null || it.maps != null }
        }

        private fun link(
            id: String,
            row: Reader,
        ): Link? {
            val url = row.take("url", ::url) ?: return null
            val from = row.word("from", LinkOrigin.entries)
            return Link(id, url, from, row.left)
        }

        /** Null when there is nothing that can be shown. */
        public fun shown(field: Field): Shown? {
            val out = Shown(field.id, field.label, field.value?.kind ?: "said", known = known(field.basis), editable = field.value != null)
            return when (val value = field.value) {
                is Value.Text -> out.copy(text = value.text)
                is Value.Place -> out.copy(text = value.text)
                is Value.Choice -> out.copy(text = value.text)
                is Value.Number -> out.copy(number = value.number, unit = value.unit)
                is Value.Money -> out.copy(minor = value.minor, currency = value.currency, per = value.per)
                is Value.Flag -> out.copy(flag = value.flag)
                is Value.Date -> out.copy(date = shown(value.date))
                is Value.Link -> out.copy(url = value.url, host = host(value.url))
                null -> field.said?.let { out.copy(text = it) }
            }
        }

        /**
         * What the printed words of a date can also mean ("03/04/2027"), while it is only a guess: ask which. The person's answer
         * is [confirm] or [setDate], and nothing acts on the date before that.
         */
        public fun other(date: DateFact): When? = other(date.date, date.basis, date.extra)

        public fun other(field: Field): When? = (field.value as? Value.Date)?.let { other(it.date, field.basis, field.extra) }

        private fun other(
            date: When,
            basis: Basis?,
            extra: RecipeJson.Obj,
        ): When? {
            val or = (extra["or"] as? RecipeJson.Obj)?.takeIf { basis == Basis.GUESSED } ?: return null
            val start = string(or["start"]) ?: return null
            val isBare = When.moment(start)?.exact == Exact.DAY_NO_YEAR
            return date
                .copy(
                    start = start,
                    end = string(or["end"]),
                    time = date.time.takeIf { isBare },
                    endTime = date.endTime.takeIf { isBare },
                ).takeIf { it.isValid && it != date }
        }

        /** A guessed date with no second reading: its weekday isn't that day's, so the person is asked to look. */
        public fun isDoubtful(date: DateFact): Boolean = date.basis == Basis.GUESSED && other(date) == null

        public fun isDoubtful(field: Field): Boolean = field.value is Value.Date && field.basis == Basis.GUESSED && other(field) == null

        public fun shown(date: When): ShownWhen? {
            val start = date.first ?: return null
            val end = if ((date.end ?: date.start) == date.start && date.endTime == null) null else date.last
            val differs =
                when {
                    end == null -> null
                    start.year != end.year -> "year"
                    start.month != end.month -> "month"
                    start.day != end.day -> "day"
                    else -> "minute"
                }
            return ShownWhen(start, end, differs, date.zone, date.repeats)
        }

        public fun known(basis: Basis?): String =
            when (basis ?: Basis.GUESSED) {
                Basis.PRINTED, Basis.CHECKED, Basis.YOU -> "sure"
                Basis.SEEN -> "seen"
                Basis.GUESSED -> "guess"
            }

        /** Every word of the query is in the text, anywhere: some languages put no spaces between words. */
        public fun matches(
            query: String,
            searchText: String,
        ): Boolean {
            val words = BookingShape.words(query).split(' ').filter { it.isNotEmpty() }
            return words.isNotEmpty() && words.all { it in searchText }
        }

        /** One line of plain text ([BookingShape.clean]), at most [limit] characters (code points). */
        internal fun line(
            text: String?,
            limit: Int,
        ): String? = BookingShape.clean(text, limit)

        /** Each concept once, compared without case or accents. */
        internal fun concepts(list: List<String>): List<String> = list.mapNotNull { line(it, 40) }.distinctBy(::plain).take(MAX_CONCEPTS)

        /** For comparing labels, concepts and values: [BookingShape.words], or the text itself when it has no letters. */
        public fun plain(text: String): String = BookingShape.words(text, 500).ifEmpty { Normalizer.normalize(text, Normalizer.Form.NFD) }

        private val ID = Regex("[A-Za-z0-9_-]{1,24}")

        internal fun free(
            prefix: String,
            taken: Set<String>,
        ): String = generateSequence(1) { it + 1 }.map { "$prefix$it" }.first { it !in taken }

        private val DECIMAL = Regex("-?[0-9]{1,15}(\\.[0-9]{1,9})?")

        /** "-12.50": up to 15 digits, then up to 9 decimals. */
        internal fun isDecimal(text: String): Boolean = DECIMAL.matches(text)

        private val CURRENCY = Regex("[A-Z]{3}")

        internal fun isCurrency(text: String): Boolean = CURRENCY.matches(text)

        /**
         * The address's own site, lower case. Null for anything but a plain http or https address: nothing that hides where
         * it goes, such as a name before an "@".
         */
        public fun host(url: String): String? {
            val lower = url.lowercase()
            val scheme = listOf("https://", "http://").firstOrNull { lower.startsWith(it) } ?: return null
            if (url.codePointCount(0, url.length) > 2000 || !url.all(::isPlain)) return null
            val authority = lower.drop(scheme.length).takeWhile { it !in "/?#" }
            if ('@' in authority || '%' in authority) return null
            return authority.substringBefore(':').takeIf { it.isNotEmpty() && !it.startsWith(".") }
        }

        private fun isPlain(c: Char): Boolean {
            val v = c.code
            return v > 0x20 &&
                v !in 0x7F..0xA0 &&
                v !in 0x2000..0x200F &&
                v !in 0x2028..0x202F &&
                v !in 0x2060..0x206F &&
                v != 0x3000 &&
                v != 0xFEFF &&
                c !in "\\\"<>"
        }

        private fun url(json: RecipeJson): String? = string(json)?.takeIf { host(it) != null }

        internal fun string(json: RecipeJson?): String? = (json as? RecipeJson.Str)?.value

        internal fun whole(json: RecipeJson?): Long? = (json as? RecipeJson.Num)?.literal?.toLongOrNull()

        internal fun word(value: Word?): RecipeJson? = value?.let { RecipeJson.Str(it.raw) }

        internal fun obj(
            extra: RecipeJson.Obj,
            pairs: List<Pair<String, RecipeJson?>>,
        ): RecipeJson.Obj {
            val members = extra.members.toMutableMap()
            for ((key, value) in pairs) if (value != null) members[key] = value
            return RecipeJson.Obj(members)
        }

        /** Postgres writes `jsonb` with a space after each comma and colon, and counts them. */
        private fun separators(json: RecipeJson): Int =
            when (json) {
                is RecipeJson.Arr -> maxOf(0, json.items.size - 1) + json.items.sumOf(::separators)
                is RecipeJson.Obj -> maxOf(0, json.members.size * 2 - 1) + json.members.values.sumOf(::separators)
                else -> 0
            }

        /** Only the person can say `you`, and a reading isn't the person. */
        internal fun asRead(basis: Basis?): Basis? = if (basis == Basis.YOU) Basis.GUESSED else basis

        internal fun wins(
            new: Basis?,
            old: Basis?,
        ): Boolean = old != Basis.YOU && (new ?: Basis.GUESSED) >= (old ?: Basis.GUESSED)

        internal fun sortKey(field: Field): String? =
            when (val value = field.value) {
                is Value.Number -> "0 ${value.unit?.let(::plain).orEmpty()} ${sortKey(value.number)}"
                is Value.Money -> "1 ${value.currency} ${sortKey(value.minor.toString())}"
                is Value.Date -> sortKey(value.date)?.let { "2 $it" }
                is Value.Flag -> if (value.flag) "3 0" else "3 1"
                is Value.Text -> "4 ${plain(value.text)}"
                is Value.Place -> "4 ${plain(value.text)}"
                is Value.Choice -> "4 ${plain(value.text)}"
                is Value.Link -> "4 ${host(value.url).orEmpty()}"
                null -> field.said?.let { "4 ${plain(it)}" }
            }

        /** Digits padded to one length, so text order is number order; a negative number's digits are turned round. */
        private fun sortKey(decimal: String): String {
            val parts = decimal.removePrefix("-").split('.')
            val digits = parts[0].padStart(19, '0') + parts.getOrElse(1) { "" }.padEnd(9, '0')
            if (!decimal.startsWith("-") || digits.all { it == '0' }) return "1$digits"
            return "0" + digits.map { '0' + ('9' - it) }.joinToString("")
        }

        /** The written date sorts as it stands; one with no year has no place in time. */
        private fun sortKey(date: When): String? = if (date.first?.exact == Exact.DAY_NO_YEAR) null else date.start
    }
}

private fun RecipeJson.Obj.without(vararg keys: String): RecipeJson.Obj = RecipeJson.Obj(members - keys.toSet())

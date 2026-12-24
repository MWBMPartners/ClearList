package com.mwbm.clearlist.core.featureslogic

/**
 * Which of the person's records go with a question to Ask ClearList, and the words that show them before anything is sent
 * (ClearList V2 P5-1; iOS `AskContext`, UtilitiesAskContext.swift). Only what was named, picked or is on screen goes.
 * Something that is merely similar never does: it is offered as a question ([Outcome.Which]), and so is a shared list that
 * is only on screen, because its words are other people's too. Notes, booking references, prices, addresses and who has
 * what go only when the question is about them; attachments and links never do.
 *
 * A record's lines are "Milk", "Milk [done; due 2026-06-01]", or "[starts 2026-06-01]" for its own details. The server reads
 * them the same way (supabase/functions/assistant/records.ts) and writes a shared list's again from the database. The
 * shared vectors are ios/ClearlistTests/AskContextVectors.json. English only, as [NativeCommand].
 */
public object AskContext {
    // What comes in

    public enum class Kind(
        public val id: String,
        internal val letter: String,
    ) {
        LIST("list", "L"),
        GROUP("group", "G"),
        PROJECT("project", "J"),
        TRIP("trip", "T"),
        RECIPE("recipe", "R"),
    }

    /**
     * Days are "yyyy-MM-dd" and times "HH:mm", as the screen shows them. [price] is decimal text with its currency, if it
     * has one: "3.50", "12.00 GBP".
     */
    public data class Item(
        val id: String,
        val name: String,
        val revision: String = "1",
        val done: Boolean = false,
        val due: String? = null,
        val day: String? = null,
        val time: String? = null,
        val assignee: String? = null,
        val note: String? = null,
        val price: String? = null,
        val bookingRef: String? = null,
        val address: String? = null,
    )

    public data class Person(
        val id: String,
        val name: String,
    )

    /**
     * A list, group, project, trip (or a stop of one, with its trip as [parentId]) or recipe, whose items are its
     * ingredients. [shared]: somebody else can see it; [people] is then everyone on it.
     */
    public data class Place(
        val id: String,
        val kind: Kind,
        val name: String,
        val revision: String = "1",
        val shared: Boolean = false,
        /** The person keeps it from the AI (A13): it goes only when they pick it. */
        val isPrivate: Boolean = false,
        /** The account's locks couldn't be read here: its name alone doesn't send it. */
        val unread: Boolean = false,
        val parentId: String? = null,
        val start: String? = null,
        val end: String? = null,
        val destination: String? = null,
        val items: List<Item> = emptyList(),
        val people: List<Person> = emptyList(),
    )

    /**
     * [places] are in the app's own order: never one the person can't see, a template or a deleted one. [openId] is what is on
     * screen. [pickedIds] is what the person chose when asked, or added themselves.
     */
    public data class Input(
        val question: String,
        val places: List<Place> = emptyList(),
        val openId: String? = null,
        val pickedIds: List<String> = emptyList(),
    )

    // What comes out

    /** A record in the request's own shape (API_CONTRACT §17). */
    public data class Record(
        val ref: String,
        val type: String,
        val id: String,
        val revision: String,
        val shared: Boolean,
        val title: String,
        val lines: List<String>,
    )

    /**
     * [records] are most relevant first. [picked] are the shared ones among them the person chose: the request's `picked`.
     * [shows] is what will be sent, a line each, to show before it is; the records' titles and lines are the exact words.
     * [leftOut] counts the items and whole records there was no room for.
     */
    public data class Plan(
        val records: List<Record>,
        val picked: List<String>,
        val shows: List<String>,
        val leftOut: Int,
    )

    /**
     * Why the app has to ask: more than one has that name; something like it, or an item of that name, is there; what is on
     * screen is shared; or the question is about something of theirs and doesn't say what.
     */
    public enum class Ask(
        public val id: String,
    ) {
        SAME("same"),
        UNSURE("unsure"),
        SHARED("shared"),
        NONE("none"),

        /** It is a private list: only the person's pick sends it. */
        PRIVATE_LIST("privateList"),
    }

    public enum class Refusal(
        public val id: String,
    ) {
        EMPTY("empty"),
        TOO_LONG("tooLong"),
    }

    public sealed interface Outcome {
        public data class Send(
            val plan: Plan,
        ) : Outcome

        /** Ask which is meant. [options] are places, best first, and may be empty: then the app offers them all. */
        public data class Which(
            val ask: Ask,
            val options: List<String>,
        ) : Outcome

        public data class No(
            val refusal: Refusal,
        ) : Outcome
    }

    // Well inside the server's REQUEST_LIMITS and its 24,000 characters, which placeholders also have to fit.
    private const val MAX_RECORDS = 30
    private const val MAX_LINES = 100
    private const val MAX_LINE = 300
    internal const val MAX_QUESTION = 2_000
    private const val MAX_CHARACTERS = 16_000
    private const val MAX_ITEMS = 10
    private const val MAX_PEOPLE = 5
    private const val MAX_OPTIONS = 6

    // Choosing

    public fun pick(input: Input): Outcome {
        val question = input.question.trim()
        if (question.isEmpty()) return Outcome.No(Refusal.EMPTY)
        if (question.length > MAX_QUESTION) return Outcome.No(Refusal.TOO_LONG)
        val words = split(NativeCommand.fold(question))

        val chosen = input.places.filter { it.id in input.pickedIds }.toMutableList()
        val names = named(input.places, words)
        if (input.pickedIds.isEmpty()) {
            if (names.same.isNotEmpty()) return Outcome.Which(Ask.SAME, options(names.same))
            if (names.unsure.isNotEmpty() && names.sure.isEmpty() && names.unsure.none { it.id == input.openId }) {
                return Outcome.Which(Ask.UNSURE, options(names.unsure))
            }
        }
        chosen += names.sure.filter { place -> chosen.none { it.id == place.id } }

        val open = input.places.firstOrNull { it.id == input.openId }
        if (open != null && chosen.none { it.id == open.id } && input.pickedIds.isEmpty()) {
            if (if (chosen.isEmpty()) !makesNew(words) else words.any { it in HERE }) {
                if (open.shared) return Outcome.Which(Ask.SHARED, listOf(open.id))
                chosen += open
            }
        }
        if (chosen.isEmpty() && !makesNew(words)) {
            val near = similar(input.places, words)
            if (near.isNotEmpty()) return Outcome.Which(Ask.UNSURE, options(near))
            if (words.any { it in THEIRS }) return Outcome.Which(Ask.NONE, emptyList())
        }

        // What is held back goes only when the person picks it. A stop is held as its trip is, and goes with a picked trip.
        fun waiting(held: (Place) -> Boolean) =
            chosen.filter { place ->
                place.id !in input.pickedIds && chain(place, input.places).any { held(it) && it.id !in input.pickedIds }
            }
        val unpicked = waiting { it.isPrivate }
        if (unpicked.isNotEmpty()) return Outcome.Which(Ask.PRIVATE_LIST, options(unpicked))
        // Where the locks aren't known, nothing is taken for free: the person says it is the one meant.
        val unknown = waiting { it.unread }
        if (unknown.isNotEmpty()) return Outcome.Which(Ask.UNSURE, options(unknown))
        return Outcome.Send(plan(chosen, input, words))
    }

    /** The place, then what it is a stop of. */
    private fun chain(
        place: Place,
        all: List<Place>,
    ): List<Place> {
        val out = mutableListOf(place)
        while (true) {
            val id = out.last().parentId ?: return out
            val next = all.firstOrNull { it.id == id } ?: return out
            if (out.any { it.id == id }) return out
            out += next
        }
    }

    private val KIND_WORDS = setOf("list", "lists", "folder", "group", "project", "trip", "recipe")
    private val HERE = setOf("this", "these", "here")
    private val THEIRS = KIND_WORDS + HERE + setOf("my", "our", "it", "left")

    /** A word before a one-word name that says it is a name: "on Groceries", but not "at home". */
    private val LEADS = setOf("on", "in", "from", "my", "our", "the", "to", "for", "this")
    private val MAKING = setOf("make", "create", "write", "plan", "suggest", "draft", "start", "give")

    /** Too common to make a name similar. */
    private val SMALL =
        KIND_WORDS + HERE + LEADS +
            (
                "a an and at is are of with what whats when who how do does i we me us " +
                    "it all any s be have need get by or new add left still there much many"
            ).split(" ")

    private fun split(text: String): List<String> = text.split(' ').filter { it.isNotEmpty() }

    /** "Make a packing list for a beach holiday": about nothing they have yet. */
    private fun makesNew(words: List<String>): Boolean =
        words.firstOrNull { it !in setOf("please", "can", "you") } in MAKING && words.none { it == "my" || it == "our" || it in HERE }

    /** Where [name] stands in [words], whole words only. */
    private fun runs(
        name: List<String>,
        words: List<String>,
    ): List<IntRange> =
        if (name.isEmpty() || name.size > words.size) {
            emptyList()
        } else {
            (0..words.size - name.size).filter { words.subList(it, it + name.size) == name }.map { it until it + name.size }
        }

    private fun names(
        name: String,
        words: List<String>,
    ): Boolean = runs(split(NativeCommand.fold(name)), words).isNotEmpty()

    private class Named(
        val sure: List<Place>,
        val same: List<Place>,
        val unsure: List<Place>,
    )

    private class Found(
        val at: Int,
        val places: List<Place>,
        val sure: Boolean,
    )

    /**
     * The places the question names in full, in the order it names them. The longest name takes its words, so "Party" isn't
     * named by "Party food". A stop with its trip's name is the trip.
     */
    private fun named(
        places: List<Place>,
        words: List<String>,
    ): Named {
        val byName = places.groupBy { NativeCommand.bare(NativeCommand.fold(it.name)) }
        val taken = mutableSetOf<Int>()
        val found = mutableListOf<Found>()
        for ((name, all) in byName.entries.sortedWith(compareBy({ -split(it.key).size }, { it.key }))) {
            val free = runs(split(name), words).filter { run -> run.none { it in taken } }
            if (free.isEmpty()) continue
            free.forEach { taken += it }
            val ids = all.map { it.id }
            val sure = split(name).size > 1 || free.any { pointedAt(it, words) }
            found += Found(free.first().first, all.filter { it.parentId == null || it.parentId !in ids }, sure)
        }
        found.sortBy { it.at }
        return Named(
            found.filter { it.sure && it.places.size == 1 }.flatMap { it.places },
            found.firstOrNull { it.sure && it.places.size > 1 }?.places.orEmpty(),
            found.filter { !it.sure }.flatMap { it.places },
        )
    }

    private fun pointedAt(
        run: IntRange,
        words: List<String>,
    ): Boolean {
        val before = words.getOrNull(run.first - 1)
        return before in LEADS || before in KIND_WORDS || words.getOrNull(run.last + 1) in KIND_WORDS
    }

    /** Places that share a word with the question, or hold an item it names: enough to ask about, never to send. */
    private fun similar(
        places: List<Place>,
        words: List<String>,
    ): List<Place> {
        val said = words.toSet() - SMALL
        return places
            .map { place ->
                val shared = split(NativeCommand.fold(place.name)).toSet().count { it in said }
                place to shared * 2 + if (place.items.any { names(it.name, words) }) 1 else 0
            }.filter { it.second > 0 }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    private fun options(places: List<Place>): List<String> = places.take(MAX_OPTIONS).map { it.id }

    // Writing

    private val NOTE = setOf("note", "notes", "noted")
    private val REF =
        setOf("booking", "bookings", "booked", "reference", "references", "ref", "confirmation", "reservation", "reservations")
    private val PRICE =
        (
            "price prices priced cost costs spend spent spending budget total cheap cheaper cheapest expensive afford"
        ).split(" ").toSet()
    private val AT = setOf("address", "addresses", "where", "wheres", "map", "directions", "postcode")
    private val FOR = setOf("who", "whos", "whose", "assigned", "assign", "assignee", "everyone", "everybody")
    private val HOW_MUCH = setOf("is", "are", "was", "were", "did", "does", "do", "will", "would", "have")

    /** What the question is about, so what an item's line may hold. */
    private fun topics(words: List<String>): Set<String> {
        val out = mutableSetOf("done", "due", "day", "time")
        for ((kind, about) in listOf("note" to NOTE, "ref" to REF, "price" to PRICE, "at" to AT, "for" to FOR)) {
            if (words.any { it in about }) out += kind
        }
        if (words.windowed(3).any { (a, b, c) -> a == "how" && b == "much" && c in HOW_MUCH }) out += "price"
        return out
    }

    private class Line(
        val text: String,
        val kinds: List<String>,
    )

    private fun plan(
        chosen: List<Place>,
        input: Input,
        words: List<String>,
    ): Plan {
        // A trip goes with its stops: its plans are on them.
        val places = chosen.flatMap { place -> listOf(place) + input.places.filter { it.parentId == place.id } }.distinctBy { it.id }
        val people =
            places
                .filter { it.shared }
                .flatMap { it.people }
                .distinctBy { it.id }
                .filter { person -> names(person.name, words) || split(NativeCommand.fold(person.name)).firstOrNull() in words }
                .take(MAX_PEOPLE)
        val topics = topics(words) + if (people.isEmpty()) emptySet() else setOf("for")
        val namedItems = places.map { place -> place.items.filter { names(it.name, words) } }
        val items = places.zip(namedItems).flatMap { (place, named) -> named.map { place to it } }.take(MAX_ITEMS)

        val records = mutableListOf<Record>()
        val shows = mutableListOf("Your question")
        val counts = mutableMapOf<String, Int>()
        var left = MAX_CHARACTERS
        var leftOut = 0

        fun ref(letter: String): String = letter + counts.merge(letter, 1, Int::plus)
        for ((place, named) in places.zip(namedItems)) {
            val title = title(place.name)
            val cost = title.length + 40
            if (records.size + items.size + people.size >= MAX_RECORDS || cost > left) {
                leftOut += 1 + place.items.size
                continue
            }
            left -= cost
            val lines = mutableListOf<String>()
            val kinds = mutableSetOf<String>()

            fun add(line: Line): Boolean {
                if (line.text.isEmpty() || lines.size >= MAX_LINES || line.text.length + 3 > left) return false
                left -= line.text.length + 3
                lines += line.text
                kinds += line.kinds
                return true
            }
            if (place.kind != Kind.RECIPE) add(ownLine(place, topics))
            // The ones the question names, then what is left to do, then what is done.
            val first = named.map { it.id }.toSet()
            val (done, open) = place.items.filter { it.id !in first }.partition { it.done }
            val order = named + open + done
            val sent = order.count { add(write(name(it.name), details(it), topics)) }
            leftOut += order.size - sent
            records += Record(ref(place.kind.letter), place.kind.id, place.id, place.revision, place.shared, title, lines)
            shows += show(place, title, sent, kinds)
        }
        for ((place, item) in items) {
            if (records.none { it.id == place.id }) continue
            val line = write("", details(item), topics).text
            records +=
                Record(ref("I"), "item", item.id, item.revision, place.shared, title(item.name), listOf(line).filter { it.isNotEmpty() })
        }
        for (person in people) records += Record(ref("P"), "person", person.id, "member", true, title(person.name), emptyList())
        if (people.isNotEmpty()) shows += "Names: ${people.joinToString(", ") { title(it.name) }}"
        val picked = places.filter { place -> place.shared && records.any { it.id == place.id } }.map { it.id }
        return Plan(records, picked, shows, leftOut)
    }

    private fun ownLine(
        place: Place,
        topics: Set<String>,
    ): Line {
        val details = listOf("starts" to place.start, "ends" to place.end, "place" to place.destination?.let { value(it, 100) })
        val withPlace = place.kind == Kind.TRIP || "at" in topics
        return write("", details, if (withPlace) setOf("starts", "ends", "place") else setOf("starts", "ends"))
    }

    private val SHOWN =
        listOf(
            "dates" to setOf("due", "day", "time", "starts", "ends"),
            "the place" to setOf("place"),
            "what is done" to setOf("done"),
            "who has what" to setOf("for"),
            "booking references" to setOf("ref"),
            "prices" to setOf("price"),
            "addresses" to setOf("at"),
            "notes" to setOf("note"),
        )

    /** "Groceries, a shared list: 12 items, with dates and notes". */
    private fun show(
        place: Place,
        title: String,
        count: Int,
        kinds: Set<String>,
    ): String {
        val one = if (place.kind == Kind.RECIPE) "ingredient" else "item"
        val words = SHOWN.filter { (_, any) -> any.any { it in kinds } }.map { it.first }
        val list = if (words.size < 2) words.joinToString() else words.dropLast(1).joinToString(", ") + " and " + words.last()
        val with = if (list.isEmpty()) "" else ", with $list"
        return "$title, a ${if (place.shared) "shared " else ""}${place.kind.id}: $count $one${if (count == 1) "" else "s"}$with"
    }

    private fun details(item: Item): List<Pair<String, String?>> =
        listOf(
            "done" to if (item.done) "" else null,
            "due" to item.due,
            "for" to item.assignee?.let { value(it, 60) },
            "day" to item.day,
            "time" to item.time,
            "ref" to item.bookingRef?.let { value(it, 60) },
            "price" to item.price,
            "at" to item.address?.let { value(it, 100) },
            "note" to item.note?.let { value(it, 120) },
        )

    /** [name] with its details of the kinds asked for, while the line has room. */
    private fun write(
        name: String,
        details: List<Pair<String, String?>>,
        topics: Set<String>,
    ): Line {
        fun line(shown: List<String>): String =
            listOf(name, if (shown.isEmpty()) "" else "[${shown.joinToString("; ")}]").filter { it.isNotEmpty() }.joinToString(" ")
        var shown = emptyList<String>()
        val kinds = mutableListOf<String>()
        for ((kind, text) in details) {
            if (text == null || kind !in topics || (kind != "done" && text.isEmpty())) continue
            val next = shown + if (text.isEmpty()) kind else "$kind $text"
            if (line(next).length <= MAX_LINE) {
                shown = next
                kinds += kind
            }
        }
        return Line(line(shown), kinds)
    }

    /** An item's name on a line: square brackets, which mark the details, become round (the server compares it so). */
    internal fun name(text: String): String = cut(spaced(text.replace('[', '(').replace(']', ')')), 120)

    private fun value(
        text: String,
        max: Int,
    ): String = cut(spaced(text.replace('[', '(').replace(']', ')').replace(';', ',')), max)

    /** The server refuses a record with no title. */
    private fun title(text: String): String = cut(spaced(text), 100).ifEmpty { "Untitled" }

    private fun cut(
        text: String,
        max: Int,
    ): String = if (text.codePointCount(0, text.length) <= max) text else spaced(text.substring(0, text.offsetByCodePoints(0, max)))

    /** White space made single, none at the ends. */
    private fun spaced(text: String): String =
        text.split(' ', '\t', '\n', '\u000B', '\u000C', '\r').filter { it.isNotEmpty() }.joinToString(" ")
}

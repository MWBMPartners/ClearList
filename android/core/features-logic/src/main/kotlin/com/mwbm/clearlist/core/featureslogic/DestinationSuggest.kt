package com.mwbm.clearlist.core.featureslogic

// Where a captured item could be saved (V2 brief §2.6, §5): iOS UtilitiesDestinationSuggest.swift, with the same
// answers on ios/ClearlistTests/DestinationVectors.json. Everything here is a suggestion with a reason the screen
// words; nothing is filed. Names are matched on the device and never sent anywhere. Pure.

/** A list, group, project or trip the person has. */
public data class DestinationContainer(
    val id: String,
    val name: String,
    /** list, group, project or trip; anything else is never suggested. */
    val kind: String,
    val groupId: String? = null,
    val editable: Boolean = true,
    val archived: Boolean = false,
    /** Other people can see it: suggested, never preselected. */
    val shared: Boolean = false,
    /** Seconds since 1970. */
    val lastUsed: Long? = null,
)

/** What a suggestion files to: the calendar, a container, or both. */
public data class Destination(
    val calendar: Boolean,
    /** list, group, project, trip, or newTrip (no id); null for the calendar alone. */
    val kind: String? = null,
    val id: String? = null,
)

public data class DestinationSuggestion(
    val calendar: Boolean,
    val kind: String? = null,
    val id: String? = null,
    /** learned, datesInTrip, newTrip, dated, nameMatch, groupMatch, typeMatch, tripNearby or recent. */
    val reason: String,
    /** `learned`: how many times in a row. */
    val count: Int? = null,
    /** `learned`: sender or type. */
    val by: String? = null,
    /** `nameMatch`: sender, title or place. */
    val field: String? = null,
) {
    public val destination: Destination get() = Destination(calendar, kind, id)
}

public data class DestinationInput(
    /** A [DestinationItemType] word; anything else is read as `notSure`. */
    val type: String,
    val title: String? = null,
    val place: String? = null,
    /** The sender or provider. */
    val sender: String? = null,
    /** "YYYY-MM-DD". */
    val startDate: String? = null,
    /** [BookingShape]'s answer, when the item was classified. */
    val shape: ShapeResult? = null,
    val containers: List<DestinationContainer> = emptyList(),
    val learning: DestinationLearningState? = null,
    /** "YYYY-MM-DD", for the learned choices' expiry. */
    val today: String,
)

public data class DestinationResult(
    /** Best first, at most [DestinationSuggest.MAX_SUGGESTIONS]. */
    val suggestions: List<DestinationSuggestion>,
    /** Whether the screen may preselect the first one. The person still confirms. */
    val preselect: Boolean,
)

public enum class DestinationItemType(
    public val raw: String,
    /** Names (stemmed) that say a list is for this type. */
    internal val nameHints: Set<String>,
) {
    TRAVEL("travel", setOf("travel", "trip", "holiday")),
    EVENT("event", setOf("event")),
    APPOINTMENT("appointment", setOf("appointment")),
    SHOPPING("shopping", setOf("shopping", "shop", "grocery")),
    RECEIPT("receipt", setOf("receipt", "expense")),
    RECIPE("recipe", setOf("recipe")),
    LINK("link", setOf("link", "reading")),
    DOCUMENT("document", setOf("document")),
    NOT_SURE("notSure", emptySet()),
    ;

    /** A receipt's or recipe's date is not something that is going to happen. */
    public val goesInCalendar: Boolean get() = this != RECEIPT && this != RECIPE

    /** A dated one of these is surely for the calendar. */
    public val isCalendarFirst: Boolean get() = this == TRAVEL || this == EVENT || this == APPOINTMENT

    public companion object {
        public fun of(raw: String): DestinationItemType = entries.firstOrNull { it.raw == raw } ?: NOT_SURE
    }
}

public object DestinationSuggest {
    public const val MAX_SUGGESTIONS: Int = 4
    private const val MAX_CONTAINERS = 2000
    private val FILLER = setOf("the", "a", "an", "my", "our", "of", "and", "for", "to", "list", "new")
    private val KINDS = setOf("list", "group", "project", "trip")

    /** The containers that may be suggested: editable, not archived (nor in an archived group), each id once. */
    public fun eligible(containers: List<DestinationContainer>): List<DestinationContainer> {
        val archived = containers.filter { it.kind == "group" && it.archived }.map { it.id }.toSet()
        val seen = mutableSetOf<String>()
        return containers.take(MAX_CONTAINERS).filter {
            it.editable &&
                !it.archived &&
                it.id.isNotEmpty() &&
                it.kind in KINDS &&
                !(it.groupId != null && it.groupId in archived) &&
                seen.add(it.id)
        }
    }

    public fun suggest(input: DestinationInput): DestinationResult {
        val type = DestinationItemType.of(input.type)
        val containers = eligible(input.containers)
        val byId = containers.associateBy { it.id }
        val shape = input.shape
        val dated = shape?.calendar != null || input.startDate?.let(CivilDate::day) != null
        val calendar = dated && type.goesInCalendar

        fun trip(id: String?): String? = id?.takeIf { byId[it]?.kind == "trip" }
        val joined = if (shape?.decision == "joinTrip") trip(shape.tripId) else null
        val nearby =
            shape
                ?.choices
                .orEmpty()
                .filter { it.kind == "joinTrip" }
                .mapNotNull { trip(it.tripId) }
        val named = matches(input, type, containers)

        val out = mutableListOf<DestinationSuggestion>()
        val seen = mutableSetOf<Destination>()

        fun add(suggestion: DestinationSuggestion) {
            if (seen.add(suggestion.destination)) out.add(suggestion)
        }

        fun offer(
            reason: String,
            kind: String?,
            id: String?,
            field: String? = null,
        ) = add(DestinationSuggestion(calendar, kind, id, reason, field = field))

        fun offer(match: Match) = offer(match.reason, match.container.kind, match.container.id, match.field)

        learned(input, type, byId, dated, listOfNotNull(joined) + nearby)?.let(::add)
        if (joined != null) offer("datesInTrip", "trip", joined)
        if (calendar && shape?.decision == "newTrip") offer("newTrip", "newTrip", null)
        if (calendar) offer("dated", null, null)
        named.take(2).forEach(::offer)
        nearby.take(2).forEach { offer("tripNearby", "trip", it) }
        if (type == DestinationItemType.TRAVEL && shape?.choices.orEmpty().any { it.kind == "newTrip" }) {
            offer("newTrip", "newTrip", null)
        }
        named.drop(2).take(MAX_SUGGESTIONS).forEach(::offer)
        if (!calendar) {
            containers
                .filter { it.kind == "list" && it.lastUsed != null }
                .sortedWith { a, b ->
                    val used = b.lastUsed!!.compareTo(a.lastUsed!!)
                    if (used != 0) used else compareCodePoints(a.id, b.id)
                }.take(MAX_SUGGESTIONS)
                .forEach { offer("recent", "list", it.id) }
        }

        val top = out.take(MAX_SUGGESTIONS)
        return DestinationResult(top, preselect(top.firstOrNull(), type, shape, byId, named))
    }

    private fun preselect(
        first: DestinationSuggestion?,
        type: DestinationItemType,
        shape: ShapeResult?,
        byId: Map<String, DestinationContainer>,
        named: List<Match>,
    ): Boolean {
        if (first == null) return false
        // Saving to something shared shows it to other people: that is always asked.
        if (first.id != null && byId[first.id]?.shared == true) return false
        return when (first.reason) {
            "learned" -> true
            "datesInTrip" -> shape?.reason == "daysAndPlace"
            "dated" -> type.isCalendarFirst
            "nameMatch" -> {
                // Only a whole name, and clearly better than any other.
                val best = named.firstOrNull()
                val next = named.getOrNull(1)
                best != null && best.tier == WHOLE && (next == null || next.tier < best.tier || next.words < best.words)
            }
            else -> false
        }
    }

    private fun learned(
        input: DestinationInput,
        type: DestinationItemType,
        byId: Map<String, DestinationContainer>,
        dated: Boolean,
        trips: List<String>,
    ): DestinationSuggestion? {
        val state = input.learning ?: return null
        val today = CivilDate.day(input.today) ?: return null
        for (key in DestinationLearning.keys(type.raw, input.sender)) {
            val rule = DestinationLearning.rule(state, key, today) ?: continue
            val choice = rule.choice.copy(calendar = rule.choice.calendar && dated)
            if (choice.kind != null) {
                val id = choice.id
                if (id == null || byId[id]?.kind != choice.kind) continue
                // A trip has its own days: a dated item goes there only when the dates say it could.
                if (choice.kind == "trip" && dated && id !in trips) continue
            } else if (!choice.calendar) {
                continue
            }
            return DestinationSuggestion(choice.calendar, choice.kind, choice.id, "learned", count = rule.count, by = rule.by)
        }
        return null
    }

    // Names

    private const val WHOLE = 3
    private const val PART = 2
    private const val GROUP = 1
    private const val HINT = 0

    private data class Match(
        val container: DestinationContainer,
        val tier: Int,
        val words: Int,
        /** sender 3, title 2, place 1. */
        val rank: Int,
        val name: String,
        val field: String? = null,
    ) {
        val reason: String get() =
            if (tier == GROUP) {
                "groupMatch"
            } else if (tier == HINT) {
                "typeMatch"
            } else {
                "nameMatch"
            }
    }

    private data class Field(
        val name: String,
        val rank: Int,
        val words: Set<String>,
    )

    /** The containers whose names fit the item, best first. */
    private fun matches(
        input: DestinationInput,
        type: DestinationItemType,
        containers: List<DestinationContainer>,
    ): List<Match> {
        val fields =
            listOf(
                Field("sender", 3, words(input.sender).toSet()),
                Field("title", 2, words(input.title ?: input.shape?.calendar?.title).toSet()),
                Field("place", 1, words(input.place ?: input.shape?.calendar?.place).toSet()),
            )
        val names = containers.associate { it.id to words(it.name).filter { word -> word !in FILLER }.distinct() }

        // Every word of the name is there; a name of one letter is never enough.
        fun holds(
            field: Set<String>,
            name: List<String>,
        ): Boolean = name.isNotEmpty() && name.sumOf { codePoints(it) } >= 2 && field.containsAll(name)
        val groups =
            containers
                .filter { container -> container.kind == "group" && fields.any { holds(it.words, names.getValue(container.id)) } }
                .map { it.id }
                .toSet()

        val found =
            containers.mapNotNull { container ->
                val name = names.getValue(container.id)
                var best: Match? = null
                val text = name.joinToString(" ")
                for (field in fields) {
                    val tier: Int
                    val count: Int
                    if (holds(field.words, name)) {
                        tier = WHOLE
                        count = name.size
                    } else {
                        count = name.count { codePoints(it) >= 3 && it in field.words }
                        if (count == 0) continue
                        tier = PART
                    }
                    val current = best
                    if (current == null || tier > current.tier || (tier == current.tier && count > current.words)) {
                        best = Match(container, tier, count, field.rank, text, field.name)
                    }
                }
                when {
                    best != null -> best
                    container.groupId != null && container.groupId in groups -> Match(container, GROUP, 0, 0, text)
                    name.isNotEmpty() && type.nameHints.containsAll(name) -> Match(container, HINT, 0, 0, text)
                    else -> null
                }
            }
        return found.sortedWith { a, b ->
            val usedA = a.container.lastUsed ?: Long.MIN_VALUE
            val usedB = b.container.lastUsed ?: Long.MIN_VALUE
            when {
                a.tier != b.tier -> b.tier.compareTo(a.tier)
                a.words != b.words -> b.words.compareTo(a.words)
                a.rank != b.rank -> b.rank.compareTo(a.rank)
                usedA != usedB -> usedB.compareTo(usedA)
                a.name != b.name -> compareCodePoints(a.name, b.name)
                else -> compareCodePoints(a.container.id, b.container.id)
            }
        }
    }

    /** [BookingShape]'s words (lower case, no accents), each without its English plural. */
    internal fun words(text: String?): List<String> =
        if (text == null) {
            emptyList()
        } else {
            BookingShape
                .words(text)
                .split(' ')
                .filter { it.isNotEmpty() }
                .map(::stem)
        }

    /** Both sides are cut the same way, so it only has to be consistent ("movies" and "movie" both become "movy"). */
    private fun stem(word: String): String {
        var out = word
        if (codePoints(out) > 3) {
            if (listOf("sses", "xes", "ches", "shes").any { out.endsWith(it) }) {
                out = out.dropLast(2)
            } else if (out.endsWith("s") && !out.endsWith("ss")) {
                out = out.dropLast(1)
            }
        }
        if (codePoints(out) > 3 && out.endsWith("ie")) out = out.dropLast(2) + "y"
        return out
    }

    private fun codePoints(text: String): Int = text.codePointCount(0, text.length)

    /** Code point order, the same on both platforms. */
    private fun compareCodePoints(
        a: String,
        b: String,
    ): Int {
        var i = 0
        while (i < a.length && i < b.length) {
            val x = a.codePointAt(i)
            val y = b.codePointAt(i)
            if (x != y) return x.compareTo(y)
            i += Character.charCount(x)
        }
        return a.length.compareTo(b.length)
    }
}

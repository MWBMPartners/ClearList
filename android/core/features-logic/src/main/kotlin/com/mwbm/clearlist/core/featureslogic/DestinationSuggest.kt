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
    /** A trip's last day, "YYYY-MM-DD". Once it is over, nothing is suggested for it. */
    val lastDay: String? = null,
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
    /**
     * learned, datesInTrip, newTrip, dated, nameMatch, groupMatch, typeMatch, tripNearby or recent. With a `capture` also
     * startedHere, rule, related, purpose and fits (the reading chose it from the lists it may see), and never typeMatch.
     */
    val reason: String,
    /** `learned`: how many times in a row. `purpose`: how many of the list's items share what fits. */
    val count: Int? = null,
    /** `learned`: sender, type, what or concept. `rule`: written or accepted. `fits`: well or loosely. */
    val by: String? = null,
    /** `nameMatch`: sender, title or place. `purpose`: chosen, contents, purpose, name or about. */
    val field: String? = null,
    /** `purpose`: the capture's own words that fit, best first. */
    val words: List<String>? = null,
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
    /** What the capture means and where it was started, for a thing of any kind. Absent: only the rules above. */
    val capture: CaptureContext? = null,
)

public data class DestinationResult(
    /** Best first, at most [DestinationSuggest.MAX_SUGGESTIONS]. */
    val suggestions: List<DestinationSuggestion>,
    /** Whether the screen may preselect the first one. The person still confirms. */
    val preselect: Boolean,
    /** Why, part by part; only with a `capture`. */
    val check: DestinationCheck? = null,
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
    internal val FILLER = setOf("the", "a", "an", "my", "our", "of", "and", "for", "to", "list", "new")
    private val KINDS = setOf("list", "group", "project", "trip")

    /** The containers that may be suggested: editable, not archived (nor in an archived group), each id once. */
    public fun eligible(containers: List<DestinationContainer>): List<DestinationContainer> {
        val archived = containers.filter { it.kind == "group" && it.archived }.map { it.id }.toSet()
        // An id that reads as closed anywhere is closed: a second copy of it can't open it again.
        val shut =
            containers
                .filter { !it.editable || it.archived || (it.groupId != null && it.groupId in archived) }
                .map { it.id }
                .toSet()
        val seen = mutableSetOf<String>()
        return containers.take(MAX_CONTAINERS).filter {
            it.id !in shut && it.id.isNotEmpty() && it.kind in KINDS && seen.add(it.id)
        }
    }

    public fun suggest(input: DestinationInput): DestinationResult {
        if (input.capture != null) return suggest(input, input.capture)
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
        if (!calendar) recent(containers).forEach { offer("recent", "list", it) }

        val top = out.take(MAX_SUGGESTIONS)
        return DestinationResult(top, preselect(top.firstOrNull(), type, shape, byId, named))
    }

    /**
     * The same for a thing of any kind. The order is fixed: where it was started, a rule the person wrote, a rule they
     * accepted, a certain relation, then what they usually do and what fits. Understanding, evidence, match and risk are asked
     * one by one, so a good answer to one never makes up for a bad answer to another.
     */
    private fun suggest(
        input: DestinationInput,
        capture: CaptureContext,
    ): DestinationResult {
        val type = DestinationItemType.of(input.type)
        val meaning = capture.meaning
        val containers = eligible(input.containers)
        val byId = containers.associateBy { it.id }
        val shape = input.shape
        val dated = shape?.calendar != null || input.startDate?.let(CivilDate::day) != null
        // Being interested in something isn't having it in the calendar.
        val calendar = dated && type.goesInCalendar && meaning.confirmed
        val evidence = ItemFacts.Basis.entries.firstOrNull { it.raw == meaning.evidence } ?: ItemFacts.Basis.GUESSED

        fun usable(target: Destination): Destination? {
            val able = target.copy(calendar = target.calendar && dated)
            if (able.kind == null) return able.takeIf { it.calendar }
            return able.takeIf { it.id != null && byId[it.id]?.kind == it.kind }
        }
        val joined = shape?.tripId?.takeIf { shape.decision == "joinTrip" }
        val trips =
            (
                listOf(joined) +
                    shape
                        ?.choices
                        .orEmpty()
                        .filter { it.kind == "joinTrip" }
                        .map { it.tripId }
            ).filterNotNull()
                .filter { byId[it]?.kind == "trip" }

        /** A trip has its own days: a dated item goes there only when the dates say it could. */
        fun inTime(id: String): Boolean = byId[id]?.kind != "trip" || !dated || id in trips

        var match = "none"
        var risk = "none"
        var may = false
        val out = mutableListOf<DestinationSuggestion>()
        val seen = mutableSetOf<Destination>()

        /** [word] and [choose] count for the first one only. */
        fun add(
            suggestion: DestinationSuggestion,
            word: String,
            choose: Boolean = false,
        ) {
            if (out.isEmpty()) {
                match = word
                may = choose
            }
            if (seen.add(suggestion.destination)) out.add(suggestion)
        }

        fun offer(
            reason: String,
            target: Destination,
            word: String,
            choose: Boolean = false,
            by: String? = null,
        ) = add(DestinationSuggestion(target.calendar, target.kind, target.id, reason, by = by), word, choose)

        if (capture.startedIn != null) {
            val target = usable(capture.startedIn)
            if (target != null) offer("startedHere", target, "started", choose = true) else risk = "gone"
        }
        for (origin in listOf("written", "accepted")) {
            val rules = narrowest(capture.rules, origin, input, meaning)
            val targets = rules.mapNotNull(::usable)
            if (targets.size < rules.size && out.isEmpty()) risk = "gone"
            targets.forEach { offer("rule", it, "rule", choose = targets.size == 1 && meaning.isClear, by = origin) }
        }
        capture.related?.let(::usable)?.let { offer("related", it, "related", choose = evidence.isFirm) }
        if (joined != null && joined == trips.firstOrNull()) {
            offer("datesInTrip", Destination(calendar, "trip", joined), "related", choose = shape.reason == "daysAndPlace")
        }

        val today = CivilDate.day(input.today)

        /** A trip that is over takes only what was started in it or has a rule of its own. */
        fun isOver(id: String): Boolean {
            val last = byId[id]?.lastDay?.let(CivilDate::day)
            return today != null && last != null && last < today
        }

        fun isOpen(id: String): Boolean = inTime(id) && !isOver(id)

        val profiles = capture.profiles.filter { it.id in byId && isOpen(it.id) }
        val plain = ListPurpose.rank(meaning, profiles)
        // Where they put things like this themselves, newest first, goes before what the reading chose, and that before what the lists
        // are called and hold.
        val votes = Habit.votes(meaning, profiles)
        val habit = Habit.lead(votes, plain, meaning, profiles)
        val open = profiles.map { it.id }.toSet()

        /**
         * Only lists that were in the menu and are still there. [isShared]: those other people see, which the reading alone never
         * puts before the person's own.
         */
        fun chosen(isShared: Boolean): ReadingChoice? {
            val said = capture.choice?.takeIf { it.fit == "well" || it.fit == "loosely" } ?: return null

            // Without its first list the rest says nothing.
            if (said.list != null && (said.list !in said.menu || said.list !in open)) return null

            fun isKept(id: String) = id in said.menu && id in open && byId.getValue(id).shared == isShared
            return said
                .copy(list = said.list?.takeIf(::isKept), also = said.also.filter { it != said.list && isKept(it) })
                .takeIf { it.list != null || it.also.isNotEmpty() }
        }
        val choice = chosen(isShared = false)

        /** The first without the reading: only that may be chosen for them. */
        val own = habit.ifEmpty { plain }.firstOrNull()?.id
        val led = Habit.lead(votes, plain, meaning, profiles, choice)
        val ranked = led.ifEmpty { plain }
        val isDivided =
            choice != null && (listOfNotNull(choice.list) + choice.also).any { it != own } && votes.none { it.alike > 0 }

        /** Their last choices about things like this were all this list: only then may it be chosen for them. */
        fun holds(id: String?): Boolean {
            val made = votes.sumOf { it.like }
            return made == 0 || (votes.firstOrNull { it.id == id }?.run ?: -1) >= minOf(made, 3)
        }

        val strong = ranked.filter { it.strong }

        /** What they usually do is only chosen when nothing else fits well. */
        fun agrees(target: Destination): Boolean = strong.all { it.id == target.id }
        val usual =
            today?.let { MeaningLearning.rules(capture.learned, capture.account, meaning, it) }.orEmpty()
        for (rule in usual) {
            val target = usable(rule.choice)?.takeIf { it.id == null || isOpen(it.id) } ?: continue
            if (votes.isNotEmpty() && target.id != null && target.id != habit[0].id) continue
            add(
                DestinationSuggestion(target.calendar, target.kind, target.id, "learned", count = rule.count, by = rule.by),
                "learned",
                usual.size == 1 &&
                    meaning.isClear &&
                    agrees(target) &&
                    holds(target.id) &&
                    (habit.size < 2 || !ListPurpose.isClose(habit[0], habit[1])),
            )
        }
        learned(input, type, byId, dated, trips)?.let {
            // "The last three events" is too wide to go on by itself.
            add(it, "learned", it.by == "sender" && usual.isEmpty() && agrees(it.destination))
        }

        val named = matches(input, type, containers).filter { it.tier != HINT && it.isTelling && isOpen(it.container.id) }
        val whole = named.filter { it.tier == WHOLE }

        fun fits(
            id: String,
            fit: String?,
            word: String,
        ) = add(DestinationSuggestion(calendar, byId.getValue(id).kind, id, Habit.FITS, by = fit), word)

        /** How well the reading said a list fits; one it only named beside another fits loosely. */
        fun fitOf(
            id: String,
            of: ReadingChoice?,
        ): String = of?.fit?.takeIf { id == of.list } ?: "loosely"

        fun purpose(
            fit: ListPurpose.Match,
            word: String,
            choose: Boolean = false,
        ) = if (fit.from == Habit.FITS) {
            fits(fit.id, fitOf(fit.id, choice), word)
        } else {
            add(
                DestinationSuggestion(
                    calendar,
                    byId.getValue(fit.id).kind,
                    fit.id,
                    "purpose",
                    count = fit.items,
                    field = fit.from,
                    words = fit.words,
                ),
                word,
                choose,
            )
        }

        fun name(fit: Match) =
            add(DestinationSuggestion(calendar, fit.container.kind, fit.container.id, fit.reason, field = fit.field), "weak")
        if (calendar && shape?.decision == "newTrip") offer("newTrip", Destination(true, "newTrip"), "weak")
        val lead =
            if (led.isEmpty()) {
                ranked.takeWhile { it.strong }.take(2)
            } else {
                led.take(1) +
                    led.drop(1).take(1).filter {
                        it.strong || ListPurpose.isClose(led[0], it) || it.id in choice?.also.orEmpty()
                    }
            }
        lead.firstOrNull()?.let { best ->
            // Another list fits about as well, or the capture names another list in its own words: then the person says which.
            val rival =
                ListPurpose.isDoubted(ranked) ||
                    named.any { it.container.id != best.id }
            purpose(
                best,
                if (rival) {
                    "close"
                } else if (best.from == Habit.FITS) {
                    Habit.FITS
                } else {
                    "strong"
                },
                best.strong && holds(best.id) && best.id == own && !isDivided && !rival && meaning.isClear && evidence.isFirm,
            )
            lead.getOrNull(1)?.let { purpose(it, "strong") }
        }
        whole.take(2).forEach(::name)
        if (calendar) offer("dated", Destination(true), "weak", choose = type.isCalendarFirst && lead.isEmpty())
        ranked.drop(lead.size).take(MAX_SUGGESTIONS).forEach { purpose(it, "weak") }
        named.filter { it.tier != WHOLE }.take(MAX_SUGGESTIONS).forEach(::name)
        trips.take(2).forEach { offer("tripNearby", Destination(calendar, "trip", it), "weak") }
        if (dated && !calendar && type.goesInCalendar) offer("dated", Destination(true), "weak")
        val isFound = out.any { it.id != null }
        if (!calendar) recent(containers).forEach { offer("recent", Destination(false, "list", it), "none") }

        // Behind everything else, in the last places there are: a list other people see that the reading chose, or where nothing was
        // found, those whose words mean about the same.
        val behind = chosen(isShared = true)
        val shown = out.take(MAX_SUGGESTIONS).map { it.id }
        val last =
            when {
                behind != null -> (listOfNotNull(behind.list) + behind.also).filter { it !in shown }.take(1)
                isFound -> emptyList()
                else -> near(capture.alike.filter { it.id in open && !byId.getValue(it.id).shared }).filter { it !in shown }
            }
        if (last.isNotEmpty()) {
            while (out.size > MAX_SUGGESTIONS - last.size) seen -= out.removeAt(out.lastIndex).destination
            for (id in last) {
                if (behind != null) {
                    fits(id, fitOf(id, behind), Habit.FITS)
                } else {
                    offer("means", Destination(calendar, byId.getValue(id).kind, id), "weak")
                }
            }
        }
        val top = out.take(MAX_SUGGESTIONS)
        // Saving to something shared shows it to other people: that is always asked.
        if (top
                .firstOrNull()
                ?.id
                ?.let { byId[it] }
                ?.shared == true
        ) {
            risk = "shared"
        }
        val check = DestinationCheck(if (meaning.isClear) "clear" else "thin", meaning.evidence, match, risk)
        return DestinationResult(top, may && risk == "none", check)
    }

    /** The nearest in meaning, and one about as near. */
    private fun near(alike: List<ListAlike>): List<String> {
        val best =
            alike
                .filter { it.score >= ListAlike.FLOOR }
                .sortedWith(compareByDescending<ListAlike> { it.score }.thenBy(codePointOrder) { it.id })
                .take(2)
        return best.filter { best[0].score - it.score <= ListAlike.NEAR }.map { it.id }
    }

    /** The targets of the rules that hold and ask for the most, each once. */
    private fun narrowest(
        rules: List<FilingRule>,
        origin: String,
        input: DestinationInput,
        meaning: CaptureMeaning,
    ): List<Destination> {
        fun plain(text: String?): String = words(text).joinToString(" ")
        val known = (meaning.concepts + listOfNotNull(meaning.type)).map(::plain).toSet()
        val today = CivilDate.day(input.today)

        /** How much the rule asks for; 0 when it doesn't hold. */
        fun asks(rule: FilingRule): Int {
            val concepts =
                rule.concepts
                    .orEmpty()
                    .map(::plain)
                    .toSet()
            val last = rule.until?.let { CivilDate.day(it) ?: Int.MIN_VALUE } ?: Int.MAX_VALUE
            val holds =
                rule.origin == origin &&
                    (rule.until == null || (today != null && today <= last)) &&
                    known.containsAll(concepts) &&
                    "" !in concepts &&
                    (rule.type == null || (plain(rule.type).isNotEmpty() && plain(rule.type) == plain(meaning.type))) &&
                    (rule.sender == null || (plain(rule.sender).isNotEmpty() && plain(rule.sender) == plain(input.sender)))
            return if (holds) concepts.size + listOfNotNull(rule.type, rule.sender).size else 0
        }
        val best = rules.maxOfOrNull(::asks) ?: 0
        return if (best == 0) emptyList() else rules.filter { asks(it) == best }.map { it.target }.distinct()
    }

    private fun recent(containers: List<DestinationContainer>): List<String> =
        containers
            .filter { it.kind == "list" && it.lastUsed != null }
            .sortedWith(compareByDescending<DestinationContainer> { it.lastUsed }.thenBy(codePointOrder) { it.id })
            .take(MAX_SUGGESTIONS)
            .map { it.id }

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
        /** [PART]: how many words the name has, and which are there. */
        val length: Int = 0,
        val shared: List<String> = emptyList(),
    ) {
        /** The whole name, its group's, or at least half of it, without words people use of everything. */
        val isTelling: Boolean
            get() = tier != PART || (words * 2 >= length && !shared.all { it in ListPurpose.WIDE })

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
                        best = Match(container, tier, count, field.rank, text, field.name, name.size, name.filter(field.words::contains))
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
                a.name != b.name -> codePointOrder.compare(a.name, b.name)
                else -> codePointOrder.compare(a.container.id, b.container.id)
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
}

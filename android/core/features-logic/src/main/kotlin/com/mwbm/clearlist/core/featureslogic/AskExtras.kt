package com.mwbm.clearlist.core.featureslogic

// Ask ClearList's small rules (ClearList V2 G4; BRIEF §2.5), all worked out on the device: the suggestions for a screen, the
// words of a follow-up, whether a question is clearly nothing to do with ClearList, and reading "move my theatre booking into
// the London trip". A port of iOS UtilitiesAskExtras.swift; the shared cases are iOS's ClearlistTests/AskExtrasVectors.json
// (AskExtrasVectorsTest). Pure. English only. Words are OWNER REVIEW.

public object AskSuggestions {
    public enum class Screen { HOME, GROCERY_LIST, LIST, DINNER_PARTY, MEAL_PLAN, PROJECT }

    /** Two or three, fixed. Picking one fills the field; it isn't sent. */
    public fun forScreen(screen: Screen): List<String> =
        when (screen) {
            Screen.HOME ->
                listOf(
                    "Make a packing list for a weekend away",
                    "Plan a dinner party for 6 on Saturday",
                    "Suggest a quick dinner for tonight",
                )
            Screen.GROCERY_LIST -> listOf("What meals could I make from this list?", "What might be missing from this list?")
            Screen.LIST -> listOf("What is left on this list?", "What should I do first on this list?")
            Screen.DINNER_PARTY -> listOf("Plan the menu, shopping and timings for this dinner party", "What is left to do for this?")
            Screen.MEAL_PLAN -> listOf("What is planned this week?", "Suggest a dinner for a free day")
            Screen.PROJECT ->
                listOf("What should happen next on this project?", "Who has what on this project?", "What is left to do for this?")
        }
}

public object AskFollowUp {
    public data class Command(
        val text: String,
        val includesEarlier: Boolean,
    )

    /**
     * The words sent for a follow-up: the question before goes with it, so "and on Sunday?" means something. The preview shows
     * both. The earlier one is left out when the two don't fit ([AskContext.MAX_QUESTION]).
     */
    public fun command(
        earlier: String,
        follow: String,
    ): Command {
        val next = follow.trim()
        val both = "Earlier I asked: “${earlier.trim()}” Now: $next"
        return if (both.length <= AskContext.MAX_QUESTION) Command(both, true) else Command(next, false)
    }
}

public object AskTopic {
    /** Ways of asking for something ClearList doesn't do. Matched on whole words at the start, or anywhere. */
    private val starts =
        listOf(
            "who is",
            "who was",
            "who won",
            "whos the",
            "what is the capital",
            "whats the capital",
            "how tall",
            "how old is",
            "how far is",
            "tell me a joke",
            "tell me about",
            "tell me a story",
            "write a poem",
            "write me a poem",
            "write a story",
            "write me a story",
            "write a song",
            "write me a song",
            "write an essay",
            "write me an essay",
            "write code",
            "write me code",
            "translate",
            "what is the meaning of",
            "do you",
            "are you",
        )
    private val anywhere =
        listOf(
            "the weather",
            "the news",
            "stock market",
            "world cup",
            "prime minister",
            "the president",
            "football score",
            "lottery numbers",
        )

    /** Any of these and it may well be about their things, so it isn't called off topic. */
    private val ours =
        (
            "list lists buy bought shop shopping cook cooking recipe recipes meal meals dinner lunch breakfast food ingredient " +
                "ingredients party trip trips holiday pack packing flight hotel booking booked ticket tickets plan plans project " +
                "task tasks due remind reminder budget cost spend spent receipt folder group share shared item items add tick left my " +
                "our we"
        ).split(" ").toSet()

    /**
     * True only when it is clearly something else: it is asked in one of those ways, and nothing in it is a ClearList word or
     * the name of anything they have. The person can still send it.
     */
    public fun isClearlyOff(
        question: String,
        names: List<String>,
    ): Boolean {
        val words = NativeCommand.fold(question).split(' ').filter { it.isNotEmpty() }
        val text = (" " + words.joinToString(" ") + " ").let { if (it.startsWith(" please ")) it.substring(7) else it }
        val asked =
            (words.isNotEmpty() && isSum(question)) ||
                starts.any { text.startsWith(" $it ") } ||
                anywhere.any { text.contains(" $it ") }
        if (!asked || words.any { it in ours }) return false
        return names.none { name ->
            val folded = NativeCommand.fold(name)
            folded.isNotEmpty() && text.contains(" $folded ")
        }
    }

    /** "What is 17 x 23?": only figures and signs after the opening words. */
    private fun isSum(question: String): Boolean {
        val rest = question.lowercase().trim()
        val opening = listOf("what is ", "what's ", "whats ", "calculate ").firstOrNull { rest.startsWith(it) } ?: return false
        val sum = rest.removePrefix(opening)
        val signs = "+-*/x×÷=^"
        return sum.any(Char::isDigit) &&
            sum.any { it in signs } &&
            sum.all { it.isDigit() || it == ' ' || it == '.' || it == ',' || it == '?' || it in signs }
    }
}

/** Moving a booking into a trip: what the words name. */
public object BookingMove {
    public data class Thing(
        val id: String,
        val name: String,
        /** The list or trip it is on. */
        val placeId: String,
        /** It has a booking reference, a time or a day. */
        val booked: Boolean,
    )

    public data class Trip(
        val id: String,
        val name: String,
    )

    public data class Match(
        /** Best first, at most [MAX_CHOICES]. */
        val items: List<String>,
        val trips: List<String>,
    )

    public const val MAX_CHOICES: Int = 6
    private val generic = setOf("booking", "bookings", "reservation", "reservations", "ticket", "tickets", "confirmation")
    private val articles = setOf("my", "the", "our", "a", "an")
    private val tripWords = setOf("trip", "holiday")

    private fun words(text: String): List<String> = NativeCommand.fold(text).split(' ').filter { it.isNotEmpty() }

    /** Null unless it reads as "move <something booked> into <one of their trips>". */
    public fun read(
        text: String,
        things: List<Thing>,
        trips: List<Trip>,
    ): Match? {
        val said = words(text).dropWhile { it in setOf("please", "can", "could", "you") }
        if (said.firstOrNull() != "move") return null
        val rest = said.drop(1)
        val at = rest.indexOfLast { it == "into" || it == "to" }
        if (at < 0) return null
        var what = rest.subList(0, at).filter { it !in articles }
        val where = rest.subList(at + 1, rest.size).dropWhile { it in articles }
        val saidBooking = what.any { it in generic }
        what = what.filter { it !in generic }
        val wanted = where.filter { it !in tripWords }
        if (wanted.isEmpty() || (!saidBooking && what.isEmpty())) return null

        val exact = trips.filter { trip -> words(trip.name).filter { it !in tripWords } == wanted }
        val found = exact.ifEmpty { trips.filter { words(it.name).containsAll(wanted) } }
        if (found.isEmpty()) return null

        val items =
            things.filter { thing ->
                (thing.booked || saidBooking) && words(thing.name).containsAll(what) && !found.all { it.id == thing.placeId }
            }
        // "Move the booking" with no name: only things that are booked.
        val kept = if (what.isEmpty()) items.filter { it.booked } else items
        if (kept.isEmpty()) return null
        val ordered = kept.filter { it.booked } + kept.filter { !it.booked }
        return Match(ordered.take(MAX_CHOICES).map { it.id }, found.take(MAX_CHOICES).map { it.id })
    }
}

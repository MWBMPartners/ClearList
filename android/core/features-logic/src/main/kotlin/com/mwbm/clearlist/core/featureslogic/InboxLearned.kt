package com.mwbm.clearlist.core.featureslogic

// What the Smart Inbox says about its own suggestions and about what it has learned (ClearList V2 G8): the words a suggestion
// rests on, the weekly "What I learned" card and what a rule is called. Only words the item or a rule already holds are
// quoted; none are made up. iOS UtilitiesInboxLearned.swift, on ios/ClearlistTests/InboxLearnedVectors.json. Pure.

public data class InboxBasisInput(
    /** A [DestinationSuggestion.reason], or `rule` when a rule's own note is the one shown. */
    val reason: String,
    /** `learned`: sender or type. */
    val by: String? = null,
    /** `nameMatch`: sender, title or place. */
    val field: String? = null,
    val title: String? = null,
    val place: String? = null,
    val sender: String? = null,
    /** The date and time as they are to be read, already worded. */
    val date: String? = null,
    val time: String? = null,
    /** The server rule's `label`. */
    val ruleLabel: String? = null,
)

public object InboxBasisText {
    private const val LIMIT = 40

    public fun words(input: InboxBasisInput): String? {
        val parts =
            when (input.reason) {
                "rule" -> listOf(input.ruleLabel)
                "learned" -> if (input.by == "sender") listOf(input.sender) else emptyList()
                "nameMatch" ->
                    listOf(
                        when (input.field) {
                            "sender" -> input.sender
                            "place" -> input.place
                            else -> input.title
                        },
                    )
                "datesInTrip" -> listOf(input.date, input.place)
                "newTrip", "tripNearby" -> listOf(input.date)
                "dated" -> listOf(input.date, input.time)
                else -> emptyList()
            }
        return parts.mapNotNull(::short).takeIf { it.isNotEmpty() }?.joinToString(", ")
    }

    /** One line, at most [LIMIT] characters (Unicode scalars); null when blank. */
    private fun short(text: String?): String? {
        val clean = StringBuilder()
        var gap = false
        for (char in text.orEmpty()) {
            if (char.isWhitespace()) {
                gap = clean.isNotEmpty()
            } else {
                if (gap) clean.append(' ')
                gap = false
                clean.append(char)
            }
        }
        if (clean.isEmpty()) return null
        val line = clean.toString()
        if (line.codePointCount(0, line.length) <= LIMIT) return line
        return line.substring(0, line.offsetByCodePoints(0, LIMIT - 1)).trimEnd() + "…"
    }
}

/** What the card has already said, per account. */
public data class InboxLearnedSeen(
    /** The day (since 1970) the card was last dismissed. */
    val dismissed: Int? = null,
    val told: List<String> = emptyList(),
)

public object InboxLearnedCard {
    public const val DAYS: Int = 7

    public fun signature(rule: DestinationRule): String =
        "${rule.key}|${if (rule.choice.calendar) "calendar" else ""}|${rule.choice.kind.orEmpty()}|${rule.choice.id.orEmpty()}"

    /** The rules worth a card: ones it hasn't told of, and not within a week of being dismissed. */
    public fun news(
        rules: List<DestinationRule>,
        seen: InboxLearnedSeen,
        today: Int,
    ): List<DestinationRule> {
        // Compared this way round, a damaged day can't overflow.
        val dismissed = seen.dismissed
        if (dismissed != null && dismissed <= today && dismissed > today - DAYS) return emptyList()
        val told = seen.told.toSet()
        return rules.filter { signature(it) !in told }
    }

    public fun dismissing(
        rules: List<DestinationRule>,
        today: Int,
    ): InboxLearnedSeen = InboxLearnedSeen(today, rules.map(::signature))
}

/** What a rule's key is about: its type, and who it is from when it is a sender's. */
public data class InboxLearnedScope(
    val type: String,
    /** A provider code ([InboxProviders]' form: words joined by hyphens). */
    val provider: String? = null,
) {
    public companion object {
        /** "type:event" or "sender:event:ticketmaster"; null for a key that is neither. */
        public fun of(key: String): InboxLearnedScope? {
            val parts = key.split(":", limit = 3)
            if (parts.size < 2) return null
            val sender = parts.getOrNull(2)?.takeIf { parts[0] == "sender" }
            return InboxLearnedScope(parts[1], sender?.replace(' ', '-'))
        }
    }
}

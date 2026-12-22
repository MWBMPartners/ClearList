package com.mwbm.clearlist.core.featureslogic

import java.util.Locale

// "Review project" for a dinner party (ClearList V2 G5; BRIEF journey C): what the review sheet holds, what a proposal from
// Ask fills in, the money, what stops it being saved, and what would change. Nothing here writes anything, and nothing about
// anyone's diet or allergies is kept. A port of iOS UtilitiesDinnerPlan.swift; the shared cases are iOS's
// ClearlistTests/DinnerPlanVectors.json (DinnerPlanVectorsTest). Pure. Money is whole minor units.

/** Everything on the review sheet. A row is `saved` when it is already an item: its id is the item's. */
public data class DinnerDraft(
    val currency: String,
    val title: String = "",
    /** "yyyy-MM-dd". */
    val day: String? = null,
    val time: String? = null,
    val guests: Int? = null,
    val budgetMinor: Long? = null,
    val dishes: List<Dish> = emptyList(),
    val shopping: List<Buy> = emptyList(),
    val jobs: List<Job> = emptyList(),
) {
    public data class Dish(
        val id: String,
        val name: String,
        val saved: Boolean = false,
        /** Who cooks it ([AssignablePerson.id]). */
        val who: String? = null,
        val recipeId: String? = null,
    )

    public data class Buy(
        val id: String,
        val name: String,
        val saved: Boolean = false,
        val priceMinor: Long? = null,
    )

    public data class Job(
        val id: String,
        val name: String,
        val saved: Boolean = false,
        /** Days before the dinner; 0 is the day itself. */
        val daysBefore: Int = 0,
        /** "HH:mm". */
        val time: String? = null,
        val who: String? = null,
    )
}

public object DinnerPlan {
    public const val MAX_DISHES: Int = 30
    public const val MAX_SHOPPING: Int = 200
    public const val MAX_JOBS: Int = 100
    public const val MAX_GUESTS: Int = 500
    public const val MAX_DAYS_BEFORE: Int = 14
    public const val MAX_MINOR: Long = 100_000_000_000

    // From a proposal

    /** "18:30 Put the lamb in" is a job at 18:30; a line with no time is just a job. */
    public fun job(
        line: String,
        id: String,
    ): DinnerDraft.Job {
        val text = line.trim()
        val parts = text.split(' ', limit = 2)
        if (parts.size == 2) {
            val time = clock(parts[0])
            val rest = parts[1].trimStart(' ', '-', '–', ':')
            if (time != null && rest.isNotEmpty()) return DinnerDraft.Job(id, rest, time = time)
        }
        return DinnerDraft.Job(id, text)
    }

    private fun clock(word: String): String? {
        val parts = word.split(':')
        if (parts.size != 2 || parts[0].length !in 1..2 || parts[1].length != 2) return null
        if (!parts.all { part -> part.all { it in '0'..'9' } }) return null
        val hour = parts[0].toInt()
        val minute = parts[1].toInt()
        return if (hour < 24 && minute < 60) String.format(Locale.ROOT, "%02d:%02d", hour, minute) else null
    }

    public fun guests(text: String?): Int? = text?.trim()?.toIntOrNull()?.takeIf { it in 1..MAX_GUESTS }

    /** What Ask suggested, as a draft. [budgetMinor] is already read in [currency]. */
    public fun read(
        title: String,
        day: String?,
        time: String?,
        guests: String?,
        budgetMinor: Long?,
        currency: String,
        menu: List<String>,
        shopping: List<String>,
        preparation: List<String>,
    ): DinnerDraft =
        DinnerDraft(
            currency = currency,
            title = title,
            day = day,
            time = time,
            guests = guests(guests),
            budgetMinor = budgetMinor,
            dishes = menu.mapIndexed { index, name -> DinnerDraft.Dish("ask-d$index", name) },
            shopping = shopping.mapIndexed { index, name -> DinnerDraft.Buy("ask-s$index", name) },
            jobs = preparation.mapIndexed { index, line -> job(line, "ask-j$index") },
        )

    /** The suggestion on top of what is there: it fills what is empty and adds what isn't already listed. */
    public fun merge(
        draft: DinnerDraft,
        more: DinnerDraft,
    ): DinnerDraft {
        fun key(name: String) =
            name
                .lowercase()
                .split(' ')
                .filter { it.isNotEmpty() }
                .joinToString(" ")
        val dishes = draft.dishes.mapTo(HashSet()) { key(it.name) }
        val shopping = draft.shopping.mapTo(HashSet()) { key(it.name) }
        val jobs = draft.jobs.mapTo(HashSet()) { key(it.name) }
        return draft.copy(
            title = draft.title.ifBlank { more.title },
            day = draft.day ?: more.day,
            time = draft.time ?: more.time,
            guests = draft.guests ?: more.guests,
            budgetMinor = draft.budgetMinor ?: more.budgetMinor,
            dishes = draft.dishes + more.dishes.filter { dishes.add(key(it.name)) },
            shopping = draft.shopping + more.shopping.filter { shopping.add(key(it.name)) },
            jobs = draft.jobs + more.jobs.filter { jobs.add(key(it.name)) },
        )
    }

    // Money

    public data class Money(
        /** The prices typed in, added up. */
        val planned: Long,
        /** Shopping lines with a name and no price. */
        val unpriced: Int,
        /** Budget less planned; negative is over. Null without a budget. */
        val left: Long?,
    )

    public fun money(draft: DinnerDraft): Money {
        var planned = 0L
        var unpriced = 0
        for (line in draft.shopping.filter { it.name.isNotBlank() }) {
            val price = line.priceMinor
            if (price != null) planned = minOf(MAX_MINOR, planned + price.coerceIn(0, MAX_MINOR)) else unpriced++
        }
        return Money(planned, unpriced, draft.budgetMinor?.let { it - planned })
    }

    // Saving

    public enum class Problem(
        public val raw: String,
    ) {
        /** The dinner needs a name. */
        NO_TITLE("no_title"),

        /** A saved row can't lose its name: remove it on its list. */
        EMPTIED_ROW("emptied_row"),

        /** Preparation times need the dinner's date. */
        TIME_NEEDS_DAY("time_needs_day"),
        TOO_MANY("too_many"),
    }

    public fun problems(draft: DinnerDraft): List<Problem> =
        buildList {
            if (draft.title.isBlank()) add(Problem.NO_TITLE)
            val emptied =
                draft.dishes.any { it.saved && it.name.isBlank() } ||
                    draft.shopping.any { it.saved && it.name.isBlank() } ||
                    draft.jobs.any { it.saved && it.name.isBlank() }
            if (emptied) add(Problem.EMPTIED_ROW)
            if (draft.day == null && draft.jobs.any { it.name.isNotBlank() && it.time != null && !it.saved }) {
                add(Problem.TIME_NEEDS_DAY)
            }
            if (draft.dishes.size > MAX_DISHES || draft.shopping.size > MAX_SHOPPING || draft.jobs.size > MAX_JOBS) {
                add(Problem.TOO_MANY)
            }
        }

    public data class Due(
        val daysBefore: Int,
        val time: String,
    )

    /** One saved row's changes; only what `sets…` says is written. */
    public data class Edit(
        val id: String,
        val name: String? = null,
        val setsWho: Boolean = false,
        val who: String? = null,
        val setsDue: Boolean = false,
        val due: Due? = null,
        val setsPrice: Boolean = false,
        val priceMinor: Long? = null,
    ) {
        public val isEmpty: Boolean get() = name == null && !setsWho && !setsDue && !setsPrice
    }

    public data class Changes(
        val title: Boolean = false,
        val date: Boolean = false,
        val budget: Boolean = false,
        /** Rows to add, blank ones left out. */
        val dishes: List<DinnerDraft.Dish> = emptyList(),
        val shopping: List<DinnerDraft.Buy> = emptyList(),
        val jobs: List<DinnerDraft.Job> = emptyList(),
        val edits: List<Edit> = emptyList(),
    ) {
        public val isEmpty: Boolean
            get() = !title && !date && !budget && dishes.isEmpty() && shopping.isEmpty() && jobs.isEmpty() && edits.isEmpty()
    }

    public fun changes(
        old: DinnerDraft,
        new: DinnerDraft,
    ): Changes {
        val edits = mutableListOf<Edit>()
        for (row in new.dishes.filter { it.saved }) {
            val was = old.dishes.firstOrNull { it.id == row.id } ?: continue
            edits +=
                Edit(
                    row.id,
                    name = row.name.takeIf { it != was.name },
                    setsWho = was.who != row.who,
                    who = row.who.takeIf { was.who != row.who },
                )
        }
        for (row in new.shopping.filter { it.saved }) {
            val was = old.shopping.firstOrNull { it.id == row.id } ?: continue
            val priced = was.priceMinor != row.priceMinor
            edits +=
                Edit(row.id, name = row.name.takeIf { it != was.name }, setsPrice = priced, priceMinor = row.priceMinor.takeIf { priced })
        }
        for (row in new.jobs.filter { it.saved }) {
            val was = old.jobs.firstOrNull { it.id == row.id } ?: continue
            // A new date moves the times with it; a job with no time shown keeps whatever due date it had.
            val moved = was.time != row.time || was.daysBefore != row.daysBefore || (old.day != new.day && row.time != null)
            edits +=
                Edit(
                    row.id,
                    name = row.name.takeIf { it != was.name },
                    setsWho = was.who != row.who,
                    who = row.who.takeIf { was.who != row.who },
                    setsDue = moved,
                    due = row.time?.takeIf { moved }?.let { Due(row.daysBefore, it) },
                )
        }
        return Changes(
            title = old.title != new.title,
            date = old.day != new.day || old.time != new.time,
            budget = old.budgetMinor != new.budgetMinor || (new.budgetMinor != null && old.currency != new.currency),
            dishes = new.dishes.filter { !it.saved && it.name.isNotBlank() },
            shopping = new.shopping.filter { !it.saved && it.name.isNotBlank() },
            jobs = new.jobs.filter { !it.saved && it.name.isNotBlank() },
            edits = edits.filter { !it.isEmpty },
        )
    }
}

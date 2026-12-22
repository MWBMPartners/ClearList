package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.SwiftText

// What a project says about itself (ClearList V2, docs/clearlist-v2/ARCHITECTURE.md A5): its next step, its progress, who
// has what, and its budget. One pure function, [ProjectSummary.make], the same as iOS (UtilitiesProjectSummary.swift), over
// what the device already holds. The caller reads the clock and passes the instants; the shared cases are
// ios/ClearlistTests/ProjectVectors.json.
//
// Rules
// - Order in, order out: nothing depends on the order of the input. Ids are lowercase text, compared as text.
// - A task is done when it is ticked. Crossed out and not ticked, it counts nowhere. A tick waiting for approval is not done;
//   it is counted in `waiting`, and isn't anyone's next step.
// - Next step: the open tasks that are mine or nobody's, dated ones first by date, then mine before nobody's, then list
//   order, then id. Someone else's task only when there is none of those.
// - Overdue is due before `now`, as the item row shows it. Today is up to `startOfTomorrow`.
// - People are matched by id. A name with no id is its own person, never matched to someone with an id: that would be a
//   guess. Names compare trimmed and in NFC, case kept.
// - Money is whole minor units, added per currency and never converted. An amount that is missing, negative or above
//   `MAX_MINOR`, or whose currency isn't three capital letters, is counted in `unknownCosts` and added nowhere.
// - Spent and planned are never added together. What is left compares spent with a budget in the same currency only.

/** One task: a list item of the project. */
public data class ProjectTask(
    val id: String,
    val isDone: Boolean = false,
    val isCrossedOut: Boolean = false,
    /** A tick waits for an admin's approval (`tick_pending_by`). */
    val isWaiting: Boolean = false,
    val assigneeId: String? = null,
    val assigneeName: String? = null,
    /** `due_at` in whole seconds since 1970. */
    val due: Long? = null,
    val sortOrder: Int = 0,
)

/** One known cost of the project: a bill, an expense or a task's price. */
public data class ProjectCost(
    /** The record's id. A record that comes twice (its list is linked in two roles) counts once. */
    val id: String,
    val kind: Kind,
    /** Null when the record has no amount, or one without a currency (a list item's plain `price`). */
    val minor: Long? = null,
    val currency: String? = null,
) {
    public enum class Kind(
        public val raw: String,
    ) {
        SPENT("spent"),
        PLANNED("planned"),
    }
}

public data class ProjectBudget(
    val minor: Long,
    val currency: String,
)

public data class ProjectSummary(
    val nextStep: NextStep?,
    val progress: Progress,
    /** Me first, then by name, then by id. Only people with a task that counts. */
    val people: List<Person>,
    /** Tasks not done that nobody has. */
    val unassigned: Int,
    /** By currency code. */
    val money: List<Money>,
    val budget: Budget?,
    val unknownCosts: Int,
    /** Links whose target this person can't open. Their costs can't be in [money]. */
    val privateLinks: Int,
    /** Some costs are unknown or private, or were spent in another currency than the budget: say so beside any figure. */
    val isMoneyPartial: Boolean,
) {
    public data class NextStep(
        val taskId: String,
        val whose: Whose,
        val urgency: Urgency,
    ) {
        public enum class Whose(
            public val raw: String,
        ) {
            MINE("mine"),
            UNASSIGNED("unassigned"),
            SOMEONE_ELSE("someoneElse"),
        }

        /** iOS `When`. */
        public enum class Urgency(
            public val raw: String,
        ) {
            OVERDUE("overdue"),
            TODAY("today"),
            LATER("later"),
            UNDATED("undated"),
        }
    }

    public data class Progress(
        val done: Int,
        val total: Int,
        /** Ticks waiting for approval, among the tasks that aren't done. */
        val waiting: Int,
    )

    public data class Person(
        /** Null for someone known only by name. */
        val id: String?,
        val name: String?,
        val isMe: Boolean,
        val done: Int,
        /** Not done, waiting ones included. */
        val open: Int,
        val overdue: Int,
    )

    public data class Money(
        val currency: String,
        val spent: Long,
        val planned: Long,
    )

    /** The budget against what was spent in its currency. [left] below zero is over budget. */
    public data class Budget(
        val minor: Long,
        val currency: String,
        val spent: Long,
        val left: Long,
    )

    public companion object {
        /** The most one amount can be: bills' limit and the server's CHECKs. */
        public const val MAX_MINOR: Long = 1_000_000_000

        /** [linkStates] are the `state` values of `clearlist_project_links`; an unknown one reads as private. */
        public fun make(
            me: String?,
            now: Long,
            startOfTomorrow: Long,
            tasks: List<ProjectTask>,
            costs: List<ProjectCost>,
            budget: ProjectBudget?,
            linkStates: List<String>,
        ): ProjectSummary {
            val counted =
                tasks.filter { it.isDone || !it.isCrossedOut }.sortedWith(compareBy<ProjectTask> { it.sortOrder }.thenBy { it.id })
            val notDone = counted.filter { !it.isDone }
            val privateLinks = linkStates.count { it != "open" && it != "gone" }
            val (money, unknownCosts) = totals(costs)
            val against =
                budget?.takeIf { isKnown(it.minor, it.currency) && it.minor > 0 }?.let { set ->
                    val spent = money.firstOrNull { it.currency == set.currency }?.spent ?: 0
                    Budget(set.minor, set.currency, spent, set.minor - spent)
                }
            return ProjectSummary(
                nextStep = nextStep(me, now, startOfTomorrow, notDone.filter { !it.isWaiting }),
                progress = Progress(counted.size - notDone.size, counted.size, notDone.count { it.isWaiting }),
                people = people(me, now, counted),
                unassigned = notDone.count { owner(it) == null },
                money = money,
                budget = against,
                unknownCosts = unknownCosts,
                privateLinks = privateLinks,
                isMoneyPartial =
                    unknownCosts > 0 ||
                        privateLinks > 0 ||
                        (against != null && money.any { it.currency != against.currency && it.spent > 0 }),
            )
        }

        // Tasks

        private sealed interface Owner {
            data class Id(
                val id: String,
            ) : Owner

            data class Name(
                val name: String,
            ) : Owner
        }

        private fun owner(task: ProjectTask): Owner? {
            val id = task.assigneeId
            if (!id.isNullOrEmpty()) return Owner.Id(id)
            return trimmed(task.assigneeName)?.let(Owner::Name)
        }

        private fun trimmed(name: String?): String? = name?.let { SwiftText.canonical(SwiftText.trimmed(it)) }?.ifEmpty { null }

        /** [open] is in list order. */
        private fun nextStep(
            me: String?,
            now: Long,
            startOfTomorrow: Long,
            open: List<ProjectTask>,
        ): NextStep? {
            fun whose(task: ProjectTask): NextStep.Whose {
                val owner = owner(task) ?: return NextStep.Whose.UNASSIGNED
                return if (me != null && owner == Owner.Id(me)) NextStep.Whose.MINE else NextStep.Whose.SOMEONE_ELSE
            }
            // The first of equals is the earliest in list order.
            val first =
                open.minWithOrNull(
                    compareBy<ProjectTask> { whose(it) == NextStep.Whose.SOMEONE_ELSE }
                        .thenBy { it.due ?: Long.MAX_VALUE }
                        .thenBy { whose(it) != NextStep.Whose.MINE },
                ) ?: return null
            val due = first.due
            val urgency =
                when {
                    due == null -> NextStep.Urgency.UNDATED
                    due < now -> NextStep.Urgency.OVERDUE
                    due < startOfTomorrow -> NextStep.Urgency.TODAY
                    else -> NextStep.Urgency.LATER
                }
            return NextStep(first.id, whose(first), urgency)
        }

        /** [tasks] is in list order. A person's name is the first one their tasks carry. */
        private fun people(
            me: String?,
            now: Long,
            tasks: List<ProjectTask>,
        ): List<Person> {
            val found = LinkedHashMap<Owner, Person>()
            for (task in tasks) {
                val owner = owner(task) ?: continue
                val id = (owner as? Owner.Id)?.id
                var person = found[owner] ?: Person(id, null, id != null && id == me, 0, 0, 0)
                person = person.copy(name = person.name ?: trimmed(task.assigneeName))
                person =
                    if (task.isDone) {
                        person.copy(done = person.done + 1)
                    } else {
                        val late = task.due != null && task.due < now && !task.isWaiting
                        person.copy(open = person.open + 1, overdue = person.overdue + if (late) 1 else 0)
                    }
                found[owner] = person
            }
            return found.values.sortedWith(
                compareBy<Person> { !it.isMe }
                    .thenComparator { l, r -> scalarCompare(l.name, r.name) }
                    .thenComparator { l, r -> scalarCompare(l.id, r.id) },
            )
        }

        /**
         * Unicode scalar order, the same as iOS: not a locale's, which differs between phones, nor `compareTo`'s UTF-16 order.
         * A missing text goes last.
         */
        private fun scalarCompare(
            left: String?,
            right: String?,
        ): Int {
            fun scalars(text: String?) = (text ?: "\uDBFF\uDFFF").codePoints().toArray()
            val l = scalars(left)
            val r = scalars(right)
            for (i in 0 until minOf(l.size, r.size)) if (l[i] != r[i]) return l[i].compareTo(r[i])
            return l.size.compareTo(r.size)
        }

        // Money

        private fun isKnown(
            minor: Long?,
            currency: String?,
        ): Boolean = minor != null && currency != null && minor in 0..MAX_MINOR && currency.length == 3 && currency.all { it in 'A'..'Z' }

        private fun totals(costs: List<ProjectCost>): Pair<List<Money>, Int> {
            val seen = HashSet<Pair<ProjectCost.Kind, String>>()
            var unknown = 0
            val byCurrency = HashMap<String, Money>()
            for (cost in costs) {
                if (!seen.add(cost.kind to cost.id)) continue
                val minor = cost.minor
                val currency = cost.currency
                if (minor == null || currency == null || !isKnown(minor, currency)) {
                    unknown += 1
                    continue
                }
                val money = byCurrency[currency] ?: Money(currency, 0, 0)
                byCurrency[currency] =
                    when (cost.kind) {
                        ProjectCost.Kind.SPENT -> money.copy(spent = money.spent + minor)
                        ProjectCost.Kind.PLANNED -> money.copy(planned = money.planned + minor)
                    }
            }
            return byCurrency.values.sortedBy { it.currency } to unknown
        }
    }
}

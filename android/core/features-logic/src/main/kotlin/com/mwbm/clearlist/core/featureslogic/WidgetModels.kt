package com.mwbm.clearlist.core.featureslogic

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

// The widget derivations of docs/widgets/DESIGN.md §4.4, line for line with iOS `UtilitiesWidgetModels.swift`. Each function is pure
// and takes `now` and a time zone where the date matters. The List, Today, Group, Chores and Inbox widgets work out their content
// from the snapshot when they draw, so it changes at midnight with no write. `ios/ClearlistTests/WidgetVectors.json` holds the
// cases both apps run (`WidgetVectorsTest`); a failing case is fixed in both apps in one change.

/** One group as the Group widget reads it (iOS `WidgetGroupSnapshot`): its visible lists in Home order. */
public data class WidgetGroupSnapshot(
    val id: String,
    val name: String,
    val emoji: String,
    val accentColorHex: String,
    /** The group's visible lists, in Home order; ids present in the snapshot. */
    val listIDs: List<String>,
)

/** The Smart Inbox widget's one fact (iOS `WidgetInboxSnapshot`, W26): how many items need the person, and whether the account has the inbox. */
public data class WidgetInboxSnapshot(
    val count: Int,
    val enabled: Boolean,
)

/** One upcoming plan as Now and Next and Today read it (iOS `NowNextEntry`). */
public data class NowNextEntry(
    val tripID: String,
    val tripName: String,
    val tripEmoji: String,
    val accentColorHex: String,
    val stopID: String,
    val day: String,
    val planID: String,
    val planName: String,
    val start: Instant,
    val leaveBy: Instant?,
    val caption: String,
    val startText: String,
    val journey: String?,
    val modeSymbol: String?,
    /** `clearlist://directions?trip=<id>&plan=<id>`, when the plan has a place with coordinates (§4.5). */
    val directionsLink: String? = null,
)

/** Where the next plan stands, read from dates (iOS `NowNextPhase`'s list rules). */
public object NowNextEntries {
    /**
     * What Today reads of the Now and Next feed (iOS `NowNextService`'s entries): the plans [NowNext.snapshotPlans] holds that
     * belong to a trip in [trips], each with its words at the plan's own time.
     */
    public fun of(
        plans: List<NowNextPlan>,
        trips: Map<String, NowNextTrip>,
        now: Long,
        locale: Locale = Locale.getDefault(),
        use24Hour: Boolean? = null,
    ): List<NowNextEntry> =
        NowNext.snapshotPlans(plans, now).mapNotNull { plan ->
            val trip = trips[plan.tripId] ?: return@mapNotNull null
            val zone = NowNextText.zoneOf(plan)
            NowNextEntry(
                tripID = plan.tripId,
                tripName = trip.name,
                tripEmoji = trip.emoji,
                accentColorHex = trip.accentColorHex,
                stopID = plan.stopId,
                day = plan.day,
                planID = plan.id,
                planName = plan.name,
                start = Instant.ofEpochSecond(plan.start),
                leaveBy = NowNext.leaveBy(plan)?.let(Instant::ofEpochSecond),
                caption = NowNextText.caption(plan.name, plan.start, zone, locale, use24Hour),
                startText = NowNextText.time(plan.start, zone, locale, use24Hour),
                journey = NowNextText.journey(plan),
                modeSymbol = null,
                directionsLink = NowNextText.directionsLink(plan),
            )
        }

    /** The words and countdown target of [entry] at [now] (iOS `NowNextPhase(start:leaveBy:now:)`). */
    public fun phase(
        entry: NowNextEntry,
        now: Instant,
    ): NowNext.Phase {
        val leave = entry.leaveBy
        if (leave != null) {
            if (now < leave) return NowNext.Phase.LeaveIn(leave.epochSecond)
            return if (now < entry.start) NowNext.Phase.TimeToLeave(entry.start.epochSecond) else NowNext.Phase.StartingNow
        }
        return if (now < entry.start) NowNext.Phase.StartsIn(entry.start.epochSecond) else NowNext.Phase.StartingNow
    }

    /** The link a Next row opens: the plan's day. */
    public fun link(entry: NowNextEntry): String = TripDayLink.url(entry.tripID, entry.stopID, entry.day)

    /** The entry to show at [now]: the first whose start is after it. */
    public fun current(
        entries: List<NowNextEntry>,
        now: Instant,
    ): NowNextEntry? = entries.firstOrNull { it.start > now }

    /** Every leaveBy and start after [now], sorted, without repeats, at most 16. */
    public fun boundaries(
        entries: List<NowNextEntry>,
        now: Instant,
    ): List<Instant> =
        entries
            .flatMap { listOfNotNull(it.leaveBy, it.start) }
            .filter { it > now }
            .sorted()
            .distinct()
            .take(NowNext.MAX_BOUNDARIES)
}

/** An item with the list it is on (Today and Chores rows). */
public data class WidgetListedItem(
    val list: WidgetListSnapshot,
    val item: WidgetItemSnapshot,
) {
    /** `<list id>/<item id>`. */
    val key: String get() = "${list.id}/${item.id}"
}

/** The List widget's derivations (§4.4, §5.1). */
public object ListWidgetModel {
    /** The longest name a chip shows. */
    public const val CHIP_LENGTH: Int = 10

    /** Unticked items (pending included, which count as left) in snapshot order, then ticked ones, up to [limit]. */
    public fun rows(
        list: WidgetListSnapshot,
        limit: Int,
    ): List<WidgetItemSnapshot> {
        if (limit <= 0) return emptyList()
        val (done, left) = list.items.partition { it.isChecked }
        return (left + done).take(limit)
    }

    /** Items that aren't ticked. A pending tick is still left (W12). */
    public fun left(list: WidgetListSnapshot): Int = list.items.count { !it.isChecked }

    /** "5 left"; with nothing left, "Done" (OWNER REVIEW). */
    public fun leftText(left: Int): String = if (left > 0) "$left left" else "Done"

    /** The first word of [name], cut to [CHIP_LENGTH] characters; null when there is none. */
    public fun firstWord(name: String?): String? {
        val word = name?.trimStart { it.isWhitespace() }?.takeWhile { !it.isWhitespace() }?.takeIf { it.isNotEmpty() } ?: return null
        return word.codePointsPrefix(CHIP_LENGTH)
    }

    /** "You" for the person's own, else the assignee's first name. */
    public fun assigneeChip(item: WidgetItemSnapshot): String? = if (item.assignedToMe == true) "You" else firstWord(item.assignee)

    /** "+ Alex": who added it, on a shared list, when it wasn't the person. */
    public fun adderChip(item: WidgetItemSnapshot): String? = firstWord(item.addedBy)?.let { "+ $it" }

    /**
     * Whether a tap on [item]'s checkbox is offered (iOS `ToggleItemIntent.tapIsOffered`, W16): its `tick` is allowed, or pending on an
     * item that isn't already waiting (that tap asks for approval). A refused tick, a waiting one and a snapshot from before v2
     * (no `tick`) offer nothing.
     */
    public fun tapIsOffered(item: WidgetItemSnapshot): Boolean =
        item.tick == ItemRules.TICK_ALLOWED || (item.tick == ItemRules.TICK_PENDING && !item.isPending)

    /** The assignee, then the adder. */
    public fun chips(item: WidgetItemSnapshot): List<String> = listOfNotNull(assigneeChip(item), adderChip(item))

    /** The first [count] characters (Swift `prefix` counts Characters; whole code points keep surrogate pairs together). */
    private fun String.codePointsPrefix(count: Int): String {
        val end = offsetByCodePoints(0, minOf(count, codePointCount(0, length)))
        return substring(0, end)
    }
}

/** What Today shows (§5.2). */
public data class TodayModel(
    val next: NowNextEntry?,
    val due: List<WidgetListedItem>,
    val yours: List<WidgetListedItem>,
    val shopping: List<WidgetListSnapshot>,
) {
    val isEmpty: Boolean get() = next == null && due.isEmpty() && yours.isEmpty() && shopping.isEmpty()

    public companion object {
        /**
         * - `next`: the first plan that hasn't started.
         * - `due`: unticked items due before the start of tomorrow, overdue ones included, by due date then list order.
         * - `yours`: unticked items assigned to the person that aren't already in `due`, in list order.
         * - `shopping`: grocery lists with something left, the [groceryId] list first, then snapshot order.
         */
        public fun make(
            lists: List<WidgetListSnapshot>,
            nowNext: List<NowNextEntry>,
            groceryId: String?,
            now: Instant,
            zone: ZoneId,
        ): TodayModel {
            val startOfTomorrow = WidgetTimelines.startOfTomorrow(now, zone)
            // One item in several lists shows once: its own row when that is among them.
            val unticked =
                lists
                    .flatMap { list -> list.items.filter { !it.isChecked }.map { WidgetListedItem(list, it) } }
                    .sortedBy { it.item.sameItem != null }
                    .distinctBy { it.item.sameItem ?: it.item.id }
                    .toSet()
                    .let { once -> lists.flatMap { list -> list.items.map { WidgetListedItem(list, it) } }.filter { it in once } }
            val due =
                unticked
                    .withIndex()
                    .filter { (_, entry) -> entry.item.dueAt?.let { it < startOfTomorrow } == true }
                    .sortedWith(compareBy({ it.value.item.dueAt }, { it.index }))
                    .map { it.value }
            val dueKeys = due.map { it.key }.toSet()
            val yours = unticked.filter { it.item.assignedToMe == true && it.key !in dueKeys }
            val groceries = lists.filter { it.listType == "grocery" && ListWidgetModel.left(it) > 0 }
            val shopping = groceries.filter { it.id == groceryId } + groceries.filter { it.id != groceryId }
            return TodayModel(NowNextEntries.current(nowNext, now), due, yours, shopping)
        }
    }
}

/** The Group widget's rows (§5.3). */
public data class GroupWidgetModel(
    val rows: List<Row>,
    val totalLeft: Int,
    /** The group's items, one in several lists counted once. */
    val total: Int = rows.sumOf { it.total },
) {
    public data class Row(
        val listID: String,
        val emoji: String,
        val name: String,
        val accentColorHex: String,
        val left: Int,
        val total: Int,
    )

    public companion object {
        /** The group's lists in `listIDs` order; a list that isn't in [lists] is skipped. */
        public fun make(
            group: WidgetGroupSnapshot,
            lists: List<WidgetListSnapshot>,
        ): GroupWidgetModel {
            // The first of any repeated id, as iOS keeps it.
            val byId = LinkedHashMap<String, WidgetListSnapshot>()
            for (list in lists) byId.putIfAbsent(list.id, list)
            val shown = group.listIDs.mapNotNull { byId[it] }
            val rows = shown.map { Row(it.id, it.emoji, it.name, it.accentColorHex, ListWidgetModel.left(it), it.items.size) }
            // One item in several of the group's lists counts once, done when its own row is.
            val items = shown.flatMap { it.items }.groupBy { it.sameItem ?: it.id }
            val done = items.count { (id, held) -> (held.firstOrNull { it.id == id } ?: held.first()).isChecked }
            return GroupWidgetModel(rows, items.size - done, items.size)
        }
    }
}

/** The Chores widget's content (§5.4, W12). */
public data class ChoresModel(
    val pane: Pane,
    /** Pending ticks other people made, on lists where this person approves, oldest first. */
    val approvals: List<WidgetListedItem>,
    /** The person's own unticked chores on approval lists they don't run. */
    val mine: List<WidgetListedItem>,
    /** Over the same lists and chores as [mine], ticked ones included: ticked, waiting for approval, and all. */
    val done: Int,
    val waiting: Int,
    val total: Int,
) {
    public enum class Mode(
        public val raw: String,
    ) {
        AUTOMATIC("automatic"),
        TO_APPROVE("toApprove"),
        MY_CHORES("myChores"),
        ;

        public companion object {
            public fun fromRaw(raw: String): Mode? = entries.firstOrNull { it.raw == raw }
        }
    }

    /** Which pane the widget draws. */
    public enum class Pane(
        public val raw: String,
    ) {
        APPROVALS("approvals"),
        MINE("mine"),
        NOTHING_TO_APPROVE("nothingToApprove"),
        NO_CHORES("noChores"),
    }

    /** What the person has left: neither ticked nor waiting. */
    val left: Int get() = maxOf(total - done - waiting, 0)

    public companion object {
        public fun make(
            lists: List<WidgetListSnapshot>,
            mode: Mode,
        ): ChoresModel {
            val approvalLists = lists.filter { it.isAdmin == true && it.isShared == true }
            val approvals =
                approvalLists
                    .withIndex()
                    .flatMap { (listIndex, list) ->
                        list.items.withIndex().mapNotNull { (itemIndex, item) ->
                            if (item.isPending &&
                                item.pendingMine != true
                            ) {
                                Ranked(listIndex, itemIndex, WidgetListedItem(list, item))
                            } else {
                                null
                            }
                        }
                    }.sortedWith { a, b ->
                        compareOptional(a.entry.item.pendingAt, b.entry.item.pendingAt).takeIf { it != 0 } ?: a.compareIndex(b)
                    }.map { it.entry }

            val choreLists = lists.filter { it.needsApproval == true && it.isAdmin == false }
            val chores =
                choreLists.withIndex().flatMap { (listIndex, list) ->
                    list.items.withIndex().mapNotNull { (itemIndex, item) ->
                        if (item.assignedToMe == true ||
                            item.assignee == null
                        ) {
                            Ranked(listIndex, itemIndex, WidgetListedItem(list, item))
                        } else {
                            null
                        }
                    }
                }
            val mine =
                chores
                    .filter { !it.entry.item.isChecked }
                    .sortedWith { a, b ->
                        val (l, r) = a.entry.item to b.entry.item
                        when {
                            (l.assignedToMe == true) != (r.assignedToMe == true) -> if (l.assignedToMe == true) -1 else 1
                            else -> compareOptional(l.dueAt, r.dueAt).takeIf { it != 0 } ?: a.compareIndex(b)
                        }
                    }.map { it.entry }
            val done = chores.count { it.entry.item.isChecked }
            val waiting = chores.count { it.entry.item.isPending && it.entry.item.pendingMine == true }

            val pane =
                when (mode) {
                    Mode.AUTOMATIC ->
                        when {
                            approvals.isNotEmpty() -> Pane.APPROVALS
                            mine.isNotEmpty() -> Pane.MINE
                            lists.any { it.needsApproval == true && it.isAdmin == true } -> Pane.NOTHING_TO_APPROVE
                            else -> Pane.NO_CHORES
                        }
                    Mode.TO_APPROVE -> if (approvals.isEmpty()) Pane.NOTHING_TO_APPROVE else Pane.APPROVALS
                    Mode.MY_CHORES -> if (chores.isEmpty()) Pane.NO_CHORES else Pane.MINE
                }
            return ChoresModel(pane, approvals, mine, done, waiting, chores.size)
        }

        private class Ranked(
            val listIndex: Int,
            val itemIndex: Int,
            val entry: WidgetListedItem,
        ) {
            fun compareIndex(other: Ranked): Int = compareValuesBy(this, other, { it.listIndex }, { it.itemIndex })
        }

        /** Earlier first, a missing date last, equal dates tied (0). */
        private fun compareOptional(
            a: Instant?,
            b: Instant?,
        ): Int =
            when {
                a != null && b != null -> a.compareTo(b)
                a != null -> -1
                b != null -> 1
                else -> 0
            }
    }
}

/** The Smart Inbox widget's one sentence (W26). */
public object InboxWidgetModel {
    public fun text(snapshot: WidgetInboxSnapshot?): String {
        if (snapshot == null) return "Nothing needs you"
        if (!snapshot.enabled) return "Smart Inbox is off"
        return when {
            snapshot.count < 1 -> "Nothing needs you"
            snapshot.count == 1 -> "1 item needs you"
            else -> "${snapshot.count} items need you"
        }
    }
}

/** When each widget's timeline has an entry (§4.6). */
public object WidgetTimelines {
    /** How long a provider waits before it asks again (W14). */
    public val refresh: Duration = Duration.ofHours(1)

    public fun startOfTomorrow(
        now: Instant,
        zone: ZoneId,
    ): Instant =
        now
            .atZone(zone)
            .toLocalDate()
            .plusDays(1)
            .atStartOfDay(zone)
            .toInstant()

    /** The next local midnight after [now]. */
    public fun nextMidnight(
        now: Instant,
        zone: ZoneId,
    ): Instant = startOfTomorrow(now, zone)

    /**
     * The List widget: [now], the event countdown's boundaries, and the next local midnight when a due date is today or tomorrow
     * (so "due today" changes on time). Ascending, no repeats.
     */
    public fun listDates(
        eventDate: Instant?,
        dueDates: List<Instant>,
        now: Instant,
        zone: ZoneId,
    ): List<Instant> {
        val dates = mutableListOf(now)
        dates += WidgetCountdown.boundaries(eventDate, now)
        val today = now.atZone(zone).toLocalDate()
        val start = today.atStartOfDay(zone).toInstant()
        val afterTomorrow = today.plusDays(2).atStartOfDay(zone).toInstant()
        if (dueDates.any { it >= start && it < afterTomorrow }) dates += nextMidnight(now, zone)
        return ascending(dates)
    }

    /** Today: [now], the Now and Next boundaries (at most 16), then the next local midnight. */
    public fun todayDates(
        nowNext: List<NowNextEntry>,
        now: Instant,
        zone: ZoneId,
    ): List<Instant> = ascending(listOf(now) + NowNextEntries.boundaries(nowNext, now) + nextMidnight(now, zone))

    /** Today's reload: the earliest of the next local midnight, its last boundary and [now] + 60 minutes. */
    public fun todayReloadAt(
        nowNext: List<NowNextEntry>,
        now: Instant,
        zone: ZoneId,
    ): Instant = (listOf(nextMidnight(now, zone), now + refresh) + NowNextEntries.boundaries(nowNext, now).takeLast(1)).min()

    private fun ascending(dates: List<Instant>): List<Instant> = dates.sorted().distinct()
}

/** How much the system should surface a widget (iOS `TimelineEntryRelevance`). */
public object WidgetRelevance {
    public data class Score(
        val score: Double,
        /** Seconds the score lasts; null for a score of 0. */
        val duration: Double?,
    )

    /**
     * 100 when the next plan's leave-by (or start) is within 90 minutes, until its start; else 70 when something is due or yours,
     * until midnight; else 40 when there is shopping, for 3 hours; else 0.
     */
    public fun today(
        model: TodayModel,
        now: Instant,
        zone: ZoneId,
    ): Score {
        model.next?.let { next ->
            val soonest = listOfNotNull(next.leaveBy?.takeIf { it > now }, next.start).min()
            if (seconds(now, soonest) <= 90 * 60) return Score(100.0, maxOf(seconds(now, next.start), 0.0))
        }
        if (model.due.isNotEmpty() || model.yours.isNotEmpty()) {
            return Score(70.0, seconds(now, WidgetTimelines.nextMidnight(now, zone)))
        }
        if (model.shopping.isNotEmpty()) return Score(40.0, 3 * 3_600.0)
        return Score(0.0, null)
    }

    private fun seconds(
        from: Instant,
        to: Instant,
    ): Double = Duration.between(from, to).toMillis() / 1_000.0
}

/** What a Live Activity shows when it has no pushed rows (W27). */
public object LiveActivityRows {
    /** The first [limit] unticked items of the list whose tick isn't refused. */
    public fun fallback(
        listId: String,
        snapshot: List<WidgetListSnapshot>,
        limit: Int,
    ): List<WidgetItemSnapshot> {
        if (limit <= 0) return emptyList()
        val list = snapshot.firstOrNull { it.id == listId } ?: return emptyList()
        return list.items.filter { !it.isChecked && it.tick != ItemRules.TICK_REFUSED }.take(limit)
    }
}

/** A failure line the Chores widget shows (iOS `WidgetNotice`, W18): it runs out at [until]. */
public data class WidgetNotice(
    /** "chores". */
    val kind: String,
    val text: String,
    val until: Instant,
) {
    public companion object {
        public const val CHORES: String = "chores"

        /** How long a notice stays (W18). */
        public val LIFETIME: Duration = Duration.ofHours(1)

        /** The newest notice of [kind] that hasn't run out at [now], or null. */
        public fun live(
            notices: List<WidgetNotice>,
            kind: String,
            now: Instant,
        ): WidgetNotice? = notices.filter { it.kind == kind && it.until > now }.maxByOrNull { it.until }
    }
}

/** A review waiting for the app to send it (iOS `ReviewQueueItem`, W18, W19). */
public data class ReviewQueueItem(
    val listId: String,
    val itemIds: List<String>,
    /** "confirm" or "reject". */
    val action: String,
    val requestedAt: Instant,
)

/** The Chores widget's optimistic approvals (W18): items the person approved that the server hasn't answered for yet. */
public object WidgetApprovals {
    /**
     * [data] with the items whose ids are in [approved] shown as approved: ticked, no longer waiting, and offered as allowed. The
     * widget reads Room, so this stands where iOS writes the optimistic state to its snapshot file; it ends when the review is
     * answered (or refused and put back) and the store holds the truth.
     */
    public fun show(
        data: WidgetData,
        approved: Set<String>,
    ): WidgetData {
        if (approved.isEmpty()) return data
        val ids = approved.map { it.lowercase() }.toSet()
        if (data.lists.none { list -> list.items.any { it.id.lowercase() in ids } }) return data
        return data.copy(
            lists =
                data.lists.map { list ->
                    if (list.items.none { it.id.lowercase() in ids }) {
                        list
                    } else {
                        list.copy(
                            items =
                                list.items.map {
                                    if (it.id.lowercase() !in ids) {
                                        it
                                    } else {
                                        it.copy(
                                            isChecked = true,
                                            isPending = false,
                                            tick = ItemRules.TICK_ALLOWED,
                                            pendingMine = null,
                                            pendingBy = null,
                                            pendingAt = null,
                                        )
                                    }
                                },
                        )
                    }
                },
        )
    }
}

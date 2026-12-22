package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.SwiftText
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.floor

// What V2's Home shows and in what order (iOS `UtilitiesHomeFeed.swift`; docs/clearlist-v2/ARCHITECTURE.md A3, BRIEF §2.2 and §6).
// Pure: no model is called and nothing leaves the device. `ios/ClearlistTests/HomeFeedVectors.json` holds the cases both apps run
// (`HomeFeedVectorsTest`); a failing case is fixed in both apps in one change.

// Facts

/** A live trip, as Home needs it (iOS `HomeTripFact`). */
public data class HomeTripFact(
    val id: String,
    val name: String,
    val emoji: String,
    val accentColorHex: String,
    /** yyyy-MM-dd in the trip's own zone. */
    val startDay: String,
    val endDay: String,
    val zoneID: String,
    /** Unticked items on the trip's packing lists. */
    val unpacked: Int = 0,
    val clashes: List<Clash> = emptyList(),
    /** Bookings not ticked or crossed out that carry a cancel-by. */
    val deadlines: List<Deadline> = emptyList(),
    /** Ticks in the trip, crossed-out items aside. */
    val done: Int? = null,
    val total: Int? = null,
    /** The trip hub's next step ([TripHub.make]). */
    val step: Step? = null,
) {
    public data class Deadline(
        val planID: String,
        val name: String,
        val stopID: String,
        /** `list_items.cancel_by` as stored ([StoredCancelBy.text]). */
        val cancelBy: String,
        val day: String? = null,
    )

    public data class Step(
        /** [TripHubStep.kind]. */
        val kind: String,
        /** The plan it is about. */
        val name: String? = null,
    )

    /** Two plans on one day whose times overlap. */
    public data class Clash(
        val stopID: String,
        val day: String,
        val planID: String,
        val planName: String,
        val otherName: String,
    )
}

/** Something ticked off before, with every time it was. */
public data class HomeStockFact(
    /** Lowercased and trimmed, as purchase history keeps it. */
    val name: String,
    val emoji: String = "",
    val purchases: List<Instant>,
)

/** A meal on a meal plan, crossed-out ones left out (iOS `HomeMealFact`). */
public data class HomeMealFact(
    /** The plan. */
    val listID: String,
    val itemID: String,
    val name: String,
    /** yyyy-MM-dd, the plan's local day. */
    val date: String,
    /** [MealShopping.Slot]'s order: breakfast 0, lunch, dinner, snack, other. */
    val slot: Int,
    /** Ticked. */
    val isDone: Boolean = false,
)

/** A saved recipe that has been cooked (iOS `HomeRecipeFact`). */
public data class HomeRecipeFact(
    val id: String,
    val name: String,
    val lastCooked: Instant,
)

public data class HomeFeedFacts(
    val lists: List<WidgetListSnapshot> = emptyList(),
    val nowNext: List<NowNextEntry> = emptyList(),
    val trips: List<HomeTripFact> = emptyList(),
    /** The list a grocery suggestion adds to; null offers none. */
    val groceryID: String? = null,
    val inboxToReview: Int = 0,
    val stock: List<HomeStockFact> = emptyList(),
    val meals: List<HomeMealFact> = emptyList(),
    /** By meal plan id (lowercase): unticked items the plan put on its shopping lists. */
    val mealShopping: Map<String, Int> = emptyMap(),
    val recipes: List<HomeRecipeFact> = emptyList(),
)

// Cards

/** Home's sections, in order; [limit] is how many cards show before "more". */
public enum class HomeSection(
    public val raw: String,
    public val limit: Int,
) {
    ATTENTION("attention", 3),
    TODAY("today", 5),
    PINNED("pinned", 6),
    PLANS("plans", 3),
    SUGGESTIONS("suggestions", 2),
    ;

    public companion object {
        public fun fromRaw(raw: String): HomeSection? = entries.firstOrNull { it.raw == raw }
    }
}

public enum class HomeCardKind(
    public val raw: String,
) {
    CANCEL_BY("cancelBy"),
    CLASH("clash"),
    OVERDUE("overdue"),
    UNASSIGNED("unassigned"),
    APPROVALS("approvals"),
    INBOX("inbox"),
    OVER_BUDGET("overBudget"),
    NEXT_PLAN("nextPlan"),
    EVENT_TODAY("eventToday"),
    DUE_TODAY("dueToday"),
    MEAL_TODAY("mealToday"),
    YOURS("yours"),
    PINNED("pinned"),
    RECENT("recent"),
    TRIP("trip"),
    EVENT("event"),
    PROJECT("project"),
    MEAL_PLAN("mealPlan"),
    PACKING("packing"),
    MEAL_PREP("mealPrep"),
    LOW_STOCK("lowStock"),
    COOK_AGAIN("cookAgain"),
    ;

    /** Pinned and recent lists are the person's own choice and use: they are unpinned or left alone, not dismissed. */
    public val isDismissible: Boolean get() = this != PINNED && this != RECENT

    public companion object {
        public fun fromRaw(raw: String): HomeCardKind? = entries.firstOrNull { it.raw == raw }
    }
}

public data class HomeCard(
    /** The kind and its subject, the same on every computation. */
    val id: String,
    val kind: HomeCardKind,
    /** The facts a dismissal covers: the card returns when they change. */
    val fingerprint: String,
    val listID: String? = null,
    val itemID: String? = null,
    val stopID: String? = null,
    val day: String? = null,
    val name: String = "",
    val otherName: String? = null,
    val emoji: String = "",
    val accentColorHex: String? = null,
    val count: Int? = null,
    val date: Instant? = null,
    /** Whole days from today; 0 is today and a trip under way is negative. */
    val days: Int? = null,
    val isShared: Boolean? = null,
    /** A meal's [HomeMealFact.slot]. */
    val slot: Int? = null,
    /** A plan's progress. */
    val done: Int? = null,
    val total: Int? = null,
    /** A plan's next step: "item", or a trip hub step's kind; with the item or plan it is about. */
    val step: String? = null,
    val stepName: String? = null,
    /** [StoredCancelBy.text]. */
    val cancelBy: String? = null,
)

/** Home as it shows: the [blocks] in [HomeSection] order, empty sections left out (iOS `HomeFeed`). */
public data class HomeFeed(
    val blocks: List<Block>,
) {
    public data class Block(
        val section: HomeSection,
        val cards: List<HomeCard>,
        /** Cards past the limit. */
        val more: Int,
    )

    public companion object {
        public const val PLAN_HORIZON_DAYS: Int = 30
        public const val PACKING_HORIZON_DAYS: Int = 3

        public const val UNASSIGNED_HORIZON_DAYS: Int = 3

        /** A cancel-by is shown this long before its moment, and ranked first this close to it. */
        public val CANCEL_BY_WINDOW: Duration = Duration.ofDays(3)
        public val CANCEL_BY_URGENT: Duration = Duration.ofDays(1)

        /** One kind can't fill Needs attention. */
        public const val ATTENTION_PER_KIND: Int = 2

        /** With nothing pinned, how many of the lists used most show. */
        private const val RECENT_LISTS = 4

        public fun make(
            facts: HomeFeedFacts,
            prefs: HomeFeedPrefs = HomeFeedPrefs(),
            now: Instant,
            zone: ZoneId,
            limited: Boolean = true,
        ): HomeFeed {
            // Items a shown "nobody assigned" card counts, so Today doesn't list them again. [HomeSection] puts attention first.
            val counted = HashSet<String>()
            val blocks =
                HomeSection.entries.mapNotNull { section ->
                    if (section in prefs.hiddenSections) return@mapNotNull null
                    val cards =
                        cards(section, facts, prefs, now, zone).filter {
                            !prefs.hides(it, now) && !(it.kind == HomeCardKind.DUE_TODAY && "${it.listID}/${it.itemID}" in counted)
                        }
                    if (cards.isEmpty()) return@mapNotNull null
                    val shown = mutableListOf<HomeCard>()
                    val perKind = HashMap<HomeCardKind, Int>()
                    for (card in cards) {
                        if (shown.size >= section.limit) break
                        val ofKind = perKind[card.kind] ?: 0
                        if (section == HomeSection.ATTENTION && ofKind >= ATTENTION_PER_KIND) continue
                        perKind[card.kind] = ofKind + 1
                        shown += card
                    }
                    // Only what is on screen stands in for an item: a card behind "more", dismissed or stopped hides nothing.
                    for (card in shown.filter { it.kind == HomeCardKind.UNASSIGNED }) {
                        for (list in facts.lists.filter { it.id == card.listID }) {
                            unassigned(list, now, zone).forEach { counted += "${list.id}/${it.id}" }
                        }
                    }
                    if (!limited) Block(section, cards, 0) else Block(section, shown, cards.size - shown.size)
                }
            return HomeFeed(blocks)
        }

        private fun cards(
            section: HomeSection,
            facts: HomeFeedFacts,
            prefs: HomeFeedPrefs,
            now: Instant,
            zone: ZoneId,
        ): List<HomeCard> =
            when (section) {
                HomeSection.ATTENTION -> attention(facts, now, zone)
                HomeSection.TODAY -> today(facts, now, zone)
                HomeSection.PINNED -> pinnedOrRecent(facts, prefs, now, zone)
                HomeSection.PLANS -> plans(facts, now, zone)
                HomeSection.SUGGESTIONS -> suggestions(facts, now, zone)
            }

        // Needs attention

        private class Ranked(
            val rank: Int,
            val date: Instant,
            val card: HomeCard,
        )

        private fun attention(
            facts: HomeFeedFacts,
            now: Instant,
            zone: ZoneId,
        ): List<HomeCard> {
            val ranked = mutableListOf<Ranked>()
            for (trip in facts.trips) {
                val today = HomeDays.text(now, trip.zoneID, zone)
                val over = HomeDays.between(today, trip.endDay)?.let { it < 0 } == true
                for (deadline in if (over) emptyList() else trip.deadlines) {
                    val moment = moment(deadline.cancelBy) ?: continue
                    val left = Duration.between(now, moment)
                    if (left <= Duration.ZERO || left > CANCEL_BY_WINDOW) continue
                    ranked +=
                        Ranked(
                            if (left <= CANCEL_BY_URGENT) -1 else 2,
                            moment,
                            HomeCard(
                                id = "cancelBy:${deadline.planID}",
                                kind = HomeCardKind.CANCEL_BY,
                                fingerprint = HomeDays.stamp(moment),
                                listID = trip.id,
                                stopID = deadline.stopID,
                                day = deadline.day,
                                name = deadline.name,
                                otherName = trip.name,
                                emoji = trip.emoji,
                                accentColorHex = trip.accentColorHex,
                                date = moment,
                                cancelBy = deadline.cancelBy,
                            ),
                        )
                }
                for (clash in trip.clashes) {
                    val days = HomeDays.between(today, clash.day)?.takeIf { it >= 0 } ?: continue
                    ranked +=
                        Ranked(
                            if (days <= 1) 0 else 2,
                            now.plus(days.toLong(), ChronoUnit.DAYS),
                            HomeCard(
                                id = "clash:${clash.planID}",
                                kind = HomeCardKind.CLASH,
                                fingerprint = "${clash.day}|${clash.otherName}",
                                listID = trip.id,
                                stopID = clash.stopID,
                                day = clash.day,
                                name = clash.planName,
                                otherName = clash.otherName,
                                emoji = trip.emoji,
                                accentColorHex = trip.accentColorHex,
                                days = days,
                            ),
                        )
                }
            }
            val startOfToday = startOfDay(now, zone)
            for (due in dueEntries(facts.lists)) {
                if (due.due < startOfToday) ranked += Ranked(1, due.due, itemCard(HomeCardKind.OVERDUE, due))
            }
            for (list in facts.lists) {
                val items = unassigned(list, now, zone)
                val first = items.mapNotNull { it.dueAt }.minOrNull() ?: continue
                ranked +=
                    Ranked(
                        3,
                        first,
                        HomeCard(
                            id = "unassigned:${list.id}",
                            kind = HomeCardKind.UNASSIGNED,
                            fingerprint = items.size.toString(),
                            listID = list.id,
                            name = list.name,
                            emoji = list.emoji,
                            accentColorHex = list.accentColorHex,
                            count = items.size,
                        ),
                    )
            }
            val approvals = ChoresModel.make(facts.lists, ChoresModel.Mode.TO_APPROVE).approvals
            approvals.firstOrNull()?.let { first ->
                val oneList = approvals.map { it.list.id }.toSet().size == 1
                ranked +=
                    Ranked(
                        3,
                        first.item.pendingAt ?: now,
                        HomeCard(
                            id = "approvals",
                            kind = HomeCardKind.APPROVALS,
                            fingerprint = approvals.size.toString(),
                            listID = first.list.id,
                            name = if (oneList) first.list.name else "",
                            emoji = first.list.emoji,
                            count = approvals.size,
                        ),
                    )
            }
            if (facts.inboxToReview > 0) {
                ranked +=
                    Ranked(
                        4,
                        now,
                        HomeCard(
                            id = "inbox",
                            kind = HomeCardKind.INBOX,
                            fingerprint = facts.inboxToReview.toString(),
                            count = facts.inboxToReview,
                        ),
                    )
            }
            for (list in facts.lists) {
                val ratio = list.budgetUsageRatio ?: continue
                val budget = list.budget ?: continue
                if (ratio <= 1) continue
                ranked +=
                    Ranked(
                        5,
                        now,
                        HomeCard(
                            id = "overBudget:${list.id}",
                            kind = HomeCardKind.OVER_BUDGET,
                            // Half up, as Swift's `rounded()` of a positive number.
                            fingerprint = floor(budget + 0.5).toLong().toString(),
                            listID = list.id,
                            name = list.name,
                            emoji = list.emoji,
                            accentColorHex = list.accentColorHex,
                        ),
                    )
            }
            return ranked.sortedWith(compareBy({ it.rank }, { it.date }, { it.card.id })).map { it.card }
        }

        /** The moment a stored cancel-by ends: its time, or the end of its day when none is printed. */
        public fun moment(stored: String): Instant? {
            val by = StoredCancelBy.parse(stored)?.by ?: return null
            val at = TripTree.zoneOf(by.zone) ?: return null
            val minute = by.time?.let(CancelBy::minute)
            if (minute != null) return TripTime.instant(by.date, minute, at)
            val day = TripTime.parseDay(by.date) ?: return null
            return TripTime.instant(day.plusDays(1).toString(), 0, at)
        }

        /** The next time a cancel-by card appears, moves up or goes, so Home can be worked out again then. */
        public fun nextChange(
            facts: HomeFeedFacts,
            now: Instant,
        ): Instant? =
            facts.trips
                .flatMap { it.deadlines }
                .mapNotNull { moment(it.cancelBy) }
                .flatMap { listOf(it - CANCEL_BY_WINDOW, it - CANCEL_BY_URGENT, it) }
                .filter { it > now }
                .minOrNull()

        /**
         * A shared project's or dated list's unticked items, due from today to the horizon, that nobody has. Overdue ones
         * have their own card. Not for someone who can only view: there is nothing they can do.
         */
        private fun unassigned(
            list: WidgetListSnapshot,
            now: Instant,
            zone: ZoneId,
        ): List<WidgetItemSnapshot> {
            if (list.isShared != true || (list.isProject != true && list.eventDate == null) || list.isReadOnly == true) return emptyList()
            val today = now.atZone(zone).toLocalDate()
            return list.items.filter { item ->
                val due = item.dueAt
                !item.isChecked &&
                    !item.isPending &&
                    item.assignee == null &&
                    item.assignedToMe != true &&
                    due != null &&
                    ChronoUnit.DAYS.between(today, due.atZone(zone).toLocalDate()) in 0..UNASSIGNED_HORIZON_DAYS
            }
        }

        // Today

        private fun today(
            facts: HomeFeedFacts,
            now: Instant,
            zone: ZoneId,
        ): List<HomeCard> {
            val startOfToday = startOfDay(now, zone)
            val startOfTomorrow = WidgetTimelines.startOfTomorrow(now, zone)
            val cards = mutableListOf<HomeCard>()
            val next = NowNextEntries.current(facts.nowNext, now)
            if (next != null && next.start < startOfTomorrow) {
                cards +=
                    HomeCard(
                        id = "nextPlan:${next.planID}",
                        kind = HomeCardKind.NEXT_PLAN,
                        fingerprint = HomeDays.stamp(next.start),
                        listID = next.tripID,
                        itemID = next.planID,
                        stopID = next.stopID,
                        day = next.day,
                        name = next.planName,
                        otherName = next.tripName,
                        emoji = next.tripEmoji,
                        accentColorHex = next.accentColorHex,
                        date = next.start,
                    )
            }
            cards +=
                events(facts, now, zone)
                    .filter { it.days == 0 }
                    .map { it.copy(id = "eventToday:${it.listID.orEmpty()}", kind = HomeCardKind.EVENT_TODAY) }
            cards +=
                dueEntries(facts.lists)
                    .filter { it.due >= startOfToday && it.due < startOfTomorrow }
                    .sortedWith(compareBy({ it.due }, { it.entry.key }))
                    .map { itemCard(HomeCardKind.DUE_TODAY, it) }
            cards +=
                meals(facts, 0, now, zone).map { (meal, plan) ->
                    HomeCard(
                        id = "mealToday:${meal.itemID}",
                        kind = HomeCardKind.MEAL_TODAY,
                        fingerprint = "${meal.date}|${meal.slot}|${meal.name}",
                        listID = plan.id,
                        itemID = meal.itemID,
                        name = meal.name,
                        otherName = plan.name,
                        emoji = plan.emoji,
                        accentColorHex = plan.accentColorHex,
                        slot = meal.slot,
                    )
                }
            for (list in facts.lists) {
                val mine =
                    list.items.count { item ->
                        !item.isChecked && item.assignedToMe == true && (item.dueAt?.let { it >= startOfTomorrow } ?: true)
                    }
                if (mine == 0) continue
                cards +=
                    HomeCard(
                        id = "yours:${list.id}",
                        kind = HomeCardKind.YOURS,
                        fingerprint = mine.toString(),
                        listID = list.id,
                        name = list.name,
                        emoji = list.emoji,
                        accentColorHex = list.accentColorHex,
                        count = mine,
                    )
            }
            return cards
        }

        // Pinned, or the lists used most when nothing is pinned

        private fun pinnedOrRecent(
            facts: HomeFeedFacts,
            prefs: HomeFeedPrefs,
            now: Instant,
            zone: ZoneId,
        ): List<HomeCard> {
            val trips = LinkedHashMap<String, HomeTripFact>()
            for (trip in facts.trips) trips.putIfAbsent(trip.id.lowercase(), trip)

            fun card(
                kind: HomeCardKind,
                list: WidgetListSnapshot,
            ): HomeCard {
                val days =
                    trips[list.id.lowercase()]?.let { HomeDays.between(HomeDays.text(now, it.zoneID, zone), it.startDay) }
                return HomeCard(
                    id = "${kind.raw}:${list.id}",
                    kind = kind,
                    fingerprint = "",
                    listID = list.id,
                    name = list.name,
                    emoji = list.emoji,
                    accentColorHex = list.accentColorHex,
                    count = ListWidgetModel.left(list),
                    days = days,
                    isShared = list.isShared == true,
                )
            }
            val pinned = facts.lists.filter { it.isPinned }
            if (pinned.isNotEmpty()) return pinned.map { card(HomeCardKind.PINNED, it) }
            // A stable sort keeps the snapshot's order for lists used the same.
            return facts.lists
                .map { it to prefs.use(it.id, now) }
                .sortedWith(
                    compareByDescending<Pair<WidgetListSnapshot, HomeFeedPrefs.Use>> { it.second.count }
                        .thenByDescending { it.second.last ?: Instant.MIN },
                ).take(RECENT_LISTS)
                .map { card(HomeCardKind.RECENT, it.first) }
        }

        // Active plans

        /** Dated plans by date, then the undated in the lists' own order. */
        private fun plans(
            facts: HomeFeedFacts,
            now: Instant,
            zone: ZoneId,
        ): List<HomeCard> {
            val pinned = facts.lists.filter { it.isPinned }.mapTo(HashSet()) { it.id.lowercase() }
            val trips =
                facts.trips.mapNotNull { trip ->
                    val today = HomeDays.text(now, trip.zoneID, zone)
                    if (trip.id.lowercase() in pinned) return@mapNotNull null
                    val start = HomeDays.between(today, trip.startDay) ?: return@mapNotNull null
                    val end = HomeDays.between(today, trip.endDay) ?: return@mapNotNull null
                    if (end < 0 || start > PLAN_HORIZON_DAYS) return@mapNotNull null
                    HomeCard(
                        id = "trip:${trip.id}",
                        kind = HomeCardKind.TRIP,
                        fingerprint = trip.startDay,
                        listID = trip.id,
                        name = trip.name,
                        emoji = trip.emoji,
                        accentColorHex = trip.accentColorHex,
                        days = start,
                        done = trip.done,
                        total = trip.total,
                        step = trip.step?.kind,
                        stepName = trip.step?.name,
                    )
                }
            val events = events(facts, now, zone).filter { (it.days ?: 0) > 0 && it.listID.orEmpty().lowercase() !in pinned }
            val dated = (trips + events).sortedWith(compareBy({ maxOf(it.days ?: 0, 0) }, { it.id }))
            return dated + undated(facts, now, zone).filter { it.listID.orEmpty().lowercase() !in pinned }
        }

        /** Meal plans with a meal today or later, and other projects with something left, without a date of their own. */
        private fun undated(
            facts: HomeFeedFacts,
            now: Instant,
            zone: ZoneId,
        ): List<HomeCard> {
            val trips = facts.trips.mapTo(HashSet()) { it.id.lowercase() }
            val today = HomeDays.text(now, zone)
            val meals = facts.meals.groupBy { it.listID.lowercase() }
            return facts.lists.mapNotNull { list ->
                if (list.eventDate != null || list.id.lowercase() in trips) return@mapNotNull null
                val planned = meals[list.id.lowercase()]
                val kind =
                    if (planned != null) {
                        val current = planned.any { meal -> HomeDays.between(today, meal.date)?.let { it in 0..PLAN_HORIZON_DAYS } == true }
                        if (!current) return@mapNotNull null
                        HomeCardKind.MEAL_PLAN
                    } else {
                        if (list.isProject != true || list.items.all { it.isChecked }) return@mapNotNull null
                        HomeCardKind.PROJECT
                    }
                val card =
                    withProgress(
                        HomeCard(
                            id = "${kind.raw}:${list.id}",
                            kind = kind,
                            fingerprint = "",
                            listID = list.id,
                            name = list.name,
                            emoji = list.emoji,
                            accentColorHex = list.accentColorHex,
                        ),
                        list,
                    )
                // Dismissed until something is ticked, added or becomes the next step.
                card.copy(fingerprint = "${card.done ?: 0}/${card.total ?: 0}|${card.stepName.orEmpty()}")
            }
        }

        /**
         * Done of total, and the next step by the project's own rule ([ProjectSummary]): the earliest due unticked item, else
         * the first, someone else's only when there is nothing else, never one waiting for approval.
         */
        private fun withProgress(
            card: HomeCard,
            list: WidgetListSnapshot,
        ): HomeCard {
            val tasks =
                list.items.mapIndexed { index, item ->
                    ProjectTask(
                        id = item.id,
                        isDone = item.isChecked,
                        isWaiting = item.isPending,
                        assigneeId = if (item.assignedToMe == true) "me" else item.assignee,
                        assigneeName = item.assignee,
                        due = item.dueAt?.epochSecond,
                        sortOrder = index,
                    )
                }
            val summary = ProjectSummary.make("me", 0, 0, tasks, emptyList(), null, emptyList())
            val next = summary.nextStep?.let { step -> list.items.firstOrNull { it.id == step.taskId } }
            return card.copy(
                done = summary.progress.done,
                total = summary.progress.total,
                step = next?.let { "item" },
                stepName = next?.name,
            )
        }

        // Meals

        /** Unticked meals [days] from today on a plan in the facts' lists, in the order of the day. */
        private fun meals(
            facts: HomeFeedFacts,
            days: Int,
            now: Instant,
            zone: ZoneId,
        ): List<Pair<HomeMealFact, WidgetListSnapshot>> {
            val today = HomeDays.text(now, zone)
            val plans = facts.lists.associateBy { it.id.lowercase() }
            return facts.meals
                .mapNotNull { meal ->
                    if (meal.isDone || HomeDays.between(today, meal.date) != days) return@mapNotNull null
                    plans[meal.listID.lowercase()]?.let { meal to it }
                }.sortedWith(compareBy({ it.first.slot }, { it.second.id }, { it.first.itemID }))
        }

        /** Lists with a date from today to the horizon. Trips have their own card. */
        private fun events(
            facts: HomeFeedFacts,
            now: Instant,
            zone: ZoneId,
        ): List<HomeCard> {
            val trips = facts.trips.mapTo(HashSet()) { it.id.lowercase() }
            val today = now.atZone(zone).toLocalDate()
            return facts.lists.mapNotNull { list ->
                if (list.id.lowercase() in trips) return@mapNotNull null
                val date = list.eventDate?.takeIf { EventPhase.of(it, now) != EventPhase.OVER } ?: return@mapNotNull null
                val days = ChronoUnit.DAYS.between(today, date.atZone(zone).toLocalDate())
                if (days < 0 || days > PLAN_HORIZON_DAYS) return@mapNotNull null
                val card =
                    HomeCard(
                        id = "event:${list.id}",
                        kind = HomeCardKind.EVENT,
                        fingerprint = HomeDays.stamp(date),
                        listID = list.id,
                        name = list.name,
                        emoji = list.emoji,
                        accentColorHex = list.accentColorHex,
                        count = ListWidgetModel.left(list),
                        date = date,
                        days = days.toInt(),
                    )
                withProgress(card, list)
            }
        }

        // Suggestions

        private fun suggestions(
            facts: HomeFeedFacts,
            now: Instant,
            zone: ZoneId,
        ): List<HomeCard> {
            val packing =
                facts.trips
                    .mapNotNull { trip ->
                        val today = HomeDays.text(now, trip.zoneID, zone)
                        if (trip.unpacked <= 0) return@mapNotNull null
                        val days = HomeDays.between(today, trip.startDay) ?: return@mapNotNull null
                        if (days < 0 || days > PACKING_HORIZON_DAYS) return@mapNotNull null
                        HomeCard(
                            id = "packing:${trip.id}",
                            kind = HomeCardKind.PACKING,
                            fingerprint = trip.startDay,
                            listID = trip.id,
                            name = trip.name,
                            emoji = trip.emoji,
                            accentColorHex = trip.accentColorHex,
                            count = trip.unpacked,
                            days = days,
                        )
                    }.sortedWith(compareBy({ it.days ?: 0 }, { it.id }))
            val prep =
                meals(facts, 1, now, zone)
                    .distinctBy { it.second.id }
                    .mapNotNull { (meal, plan) ->
                        val left = facts.mealShopping[plan.id.lowercase()]?.takeIf { it > 0 } ?: return@mapNotNull null
                        HomeCard(
                            id = "mealPrep:${plan.id}",
                            kind = HomeCardKind.MEAL_PREP,
                            fingerprint = meal.date,
                            listID = plan.id,
                            name = plan.name,
                            emoji = plan.emoji,
                            accentColorHex = plan.accentColorHex,
                            count = left,
                        )
                    }.sortedBy { it.id }
            return packing + prep + runningLow(facts, now, zone) + cookAgain(facts, now, zone)
        }

        /** How long since a recipe was cooked before Home offers it again, and after which it stops. */
        public val COOK_AGAIN_DAYS: IntRange = 28..365

        /** One recipe: the one cooked longest ago, unless it is planned today or later. */
        public fun cookAgain(
            facts: HomeFeedFacts,
            now: Instant,
            zone: ZoneId,
        ): List<HomeCard> {
            val today = HomeDays.text(now, zone)
            val planned = facts.meals.filter { it.date >= today && !it.isDone }.mapTo(HashSet()) { StockEstimate.key(it.name) }
            val due =
                facts.recipes.mapNotNull { recipe ->
                    val cooked = HomeDays.text(recipe.lastCooked, zone)
                    val days = HomeDays.between(cooked, today)?.takeIf { it in COOK_AGAIN_DAYS } ?: return@mapNotNull null
                    if (StockEstimate.key(recipe.name) in planned) return@mapNotNull null
                    HomeCard(
                        id = "cookAgain:${recipe.id}",
                        kind = HomeCardKind.COOK_AGAIN,
                        fingerprint = cooked,
                        itemID = recipe.id,
                        name = recipe.name,
                        days = days,
                    )
                }
            return listOfNotNull(due.minWithOrNull(compareByDescending<HomeCard> { it.days }.thenBy { it.id }))
        }

        /**
         * What may be running low and could be added to the grocery list, the most overdue first. Home shows these, and so
         * does that list's own screen; a dismissal covers both.
         */
        public fun runningLow(
            facts: HomeFeedFacts,
            now: Instant,
            zone: ZoneId,
        ): List<HomeCard> {
            val grocery = facts.groceryID?.let { id -> facts.lists.firstOrNull { it.id == id } }
            if (grocery == null || grocery.canAdd != true) return emptyList()
            val waiting =
                facts.lists.flatMapTo(HashSet()) { list -> list.items.filter { !it.isChecked }.map { StockEstimate.key(it.name) } }
            val low =
                facts.stock
                    .mapNotNull { fact ->
                        if (StockEstimate.key(fact.name) in waiting) return@mapNotNull null
                        val estimate = StockEstimate.make(fact.purchases, now, zone)?.takeIf { it.isLikelyLow } ?: return@mapNotNull null
                        estimate.score to
                            HomeCard(
                                id = "lowStock:${fact.name}",
                                kind = HomeCardKind.LOW_STOCK,
                                fingerprint = estimate.lastDay,
                                listID = grocery.id,
                                name = fact.name,
                                otherName = grocery.name,
                                emoji = fact.emoji,
                                count = estimate.typicalDays,
                                days = estimate.elapsedDays,
                            )
                    }.sortedWith(compareByDescending<Pair<Int, HomeCard>> { it.first }.thenBy { it.second.id })
                    .map { it.second }
            return low
        }

        // Items with a due date

        private class DueEntry(
            val due: Instant,
            val entry: WidgetListedItem,
        )

        /** Unticked items with a due date, less those given to someone else. */
        private fun dueEntries(lists: List<WidgetListSnapshot>): List<DueEntry> =
            lists.flatMap { list ->
                list.items.mapNotNull { item ->
                    val due = item.dueAt
                    if (item.isChecked || due == null || (item.assignee != null && item.assignedToMe != true)) {
                        null
                    } else {
                        DueEntry(due, WidgetListedItem(list, item))
                    }
                }
            }

        private fun itemCard(
            kind: HomeCardKind,
            due: DueEntry,
        ): HomeCard {
            val list = due.entry.list
            val item = due.entry.item
            return HomeCard(
                id = "${kind.raw}:${list.id}/${item.id}",
                kind = kind,
                fingerprint = HomeDays.stamp(due.due),
                listID = list.id,
                itemID = item.id,
                name = item.name,
                otherName = list.name,
                emoji = item.emoji.ifEmpty { list.emoji },
                accentColorHex = list.accentColorHex,
                date = due.due,
            )
        }

        private fun startOfDay(
            now: Instant,
            zone: ZoneId,
        ): Instant =
            now
                .atZone(zone)
                .toLocalDate()
                .atStartOfDay(zone)
                .toInstant()
    }
}

// Announcing

/**
 * Which Needs attention cards are new since Home was last worked out, for TalkBack (iOS `HomeNews`). The first answer is
 * never news, and neither is a change to a card already there.
 */
public class HomeNews {
    private var seen: Set<String>? = null

    public fun news(feed: HomeFeed): List<HomeCard> {
        val cards =
            feed.blocks
                .firstOrNull { it.section == HomeSection.ATTENTION }
                ?.cards
                .orEmpty()
        val before = seen
        seen = cards.mapTo(HashSet()) { it.id }
        return if (before == null) emptyList() else cards.filter { it.id !in before }
    }
}

// Days

/** Calendar days as yyyy-MM-dd text, so a trip's days compare in the trip's own zone (iOS `HomeDays`). */
public object HomeDays {
    public fun text(
        date: Instant,
        zoneID: String,
        fallback: ZoneId,
    ): String = text(date, TripTree.zoneOf(zoneID) ?: fallback)

    public fun text(
        date: Instant,
        zone: ZoneId,
    ): String = date.atZone(zone).toLocalDate().toString()

    /** Whole days from one day to another; null when either isn't a day. */
    public fun between(
        from: String,
        to: String,
    ): Int? {
        val start = day(from) ?: return null
        val end = day(to) ?: return null
        return ChronoUnit.DAYS.between(start, end).toInt()
    }

    /** A moment as whole seconds, the same text on both platforms. */
    public fun stamp(date: Instant): String = date.epochSecond.toString()

    private fun day(text: String): LocalDate? =
        if (text.length != 10) {
            null
        } else {
            try {
                LocalDate.parse(text)
            } catch (_: DateTimeParseException) {
                null
            }
        }
}

// Likely low

/**
 * Whether something bought regularly may be running low, from the days it was ticked off (iOS `StockEstimate`). An estimate,
 * never a stock count: it needs four separate days at a fairly steady interval, and gives up once the habit looks over.
 */
public data class StockEstimate(
    /** The median gap in days, rounded down. */
    val typicalDays: Int,
    val elapsedDays: Int,
    /** yyyy-MM-dd of the last time. */
    val lastDay: String,
    /** Whether two thirds of the gaps are within half the median of it. */
    val isSteady: Boolean,
) {
    val isLikelyLow: Boolean
        get() = isSteady && typicalDays in TYPICAL_RANGE && elapsedDays >= typicalDays && elapsedDays <= typicalDays * 3

    /** How far past the usual gap, in thousandths. */
    val score: Int get() = if (typicalDays > 0) elapsedDays * 1_000 / typicalDays else 0

    public companion object {
        public const val MIN_DAYS: Int = 4
        public val TYPICAL_RANGE: IntRange = 2..45

        public fun key(name: String): String = SwiftText.trimmed(SwiftText.lowercased(name))

        public fun make(
            purchases: List<Instant>,
            now: Instant,
            zone: ZoneId,
        ): StockEstimate? {
            val days =
                purchases
                    .filter { it <= now }
                    .map { HomeDays.text(it, zone) }
                    .toSortedSet()
                    .toList()
            if (days.size < MIN_DAYS) return null
            val last = days.last()
            val elapsed = HomeDays.between(last, HomeDays.text(now, zone)) ?: return null
            val gaps = days.zipWithNext().mapNotNull { (a, b) -> HomeDays.between(a, b) }.sorted()
            if (gaps.size != days.size - 1) return null
            // Twice the median, so an even count needs no fraction.
            val middle = gaps.size / 2
            val twice = if (gaps.size % 2 == 0) gaps[middle - 1] + gaps[middle] else gaps[middle] * 2
            val near = gaps.count { abs(it * 2 - twice) * 2 <= twice }
            return StockEstimate(twice / 2, elapsed, last, near * 3 >= gaps.size * 2)
        }
    }
}

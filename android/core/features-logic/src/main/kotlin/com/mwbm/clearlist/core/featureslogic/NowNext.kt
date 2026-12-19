package com.mwbm.clearlist.core.featureslogic

import java.time.Instant
import java.time.ZoneId
import java.util.Locale

// Now and next (holiday plan M9a §2; iOS UtilitiesNowNext.swift): the pure rules behind the ongoing notification, the widget and
// the "Leave in 10 min for ..." reminders. Plans arrive as values and the clock is a parameter, so every rule is testable with no
// store, alarm manager or notification. Times are whole seconds since 1970. The shared vectors are NowNextVectors.json.

/** One timed plan on a trip, reduced to what Now and next reads. */
public data class NowNextPlan(
    /** The plan's id, lowercase. */
    val id: String,
    /** The root's id, lowercase. */
    val tripId: String,
    /** The plan's list, lowercase. */
    val stopId: String,
    /** Its dayDate, yyyy-MM-dd. */
    val day: String,
    val name: String,
    val placeName: String? = null,
    val start: Long,
    /** The stop's zone id (`TripTree.zone(of: stop)`): times display in it. */
    val zoneId: String,
    val checked: Boolean = false,
    val crossedOut: Boolean = false,
    /** dayDate is one of the stop's days. An Idea keeps a remembered startAt (M5 §6.6): never "next". */
    val onDay: Boolean = true,
    /** The reminder rule for shared trips (§2.6); display ignores it. */
    val remindsHere: Boolean = true,
    /** The M6 leg into this plan, from the cache (fresh or stale); null when there's no leg or no value. */
    val travelSeconds: Long? = null,
    val travelMode: TravelMode? = null,
    /** The plan has a place with coordinates, so "Directions" has somewhere to go (docs/widgets/DESIGN.md §4.5). */
    val hasCoordinates: Boolean = false,
)

/** The trip a plan belongs to, as the surfaces show it. */
public data class NowNextTrip(
    val name: String,
    val emoji: String,
    val accentColorHex: String,
)

public object NowNext {
    /** iOS: ActivityKit's 8 hours. Android doesn't use it. */
    public const val ACTIVITY_WINDOW: Long = 8 * 3_600L

    /** Android: the ongoing notification's final hour. */
    public const val POST_WINDOW: Long = 3_600L
    public const val LEGS_TO_ASK: Int = 3
    public const val LEG_HORIZON: Long = 12 * 3_600L
    public const val SNAPSHOT_COUNT: Int = 8
    public const val SNAPSHOT_HORIZON: Long = 36 * 3_600L

    /** The most boundaries the widget schedules a redraw for. */
    public const val MAX_BOUNDARIES: Int = 16

    public fun eligible(p: NowNextPlan): Boolean = !p.checked && !p.crossedOut && p.onDay

    private val ORDER: Comparator<NowNextPlan> = compareBy<NowNextPlan> { it.start }.thenComparator { a, b -> a.id.compareTo(b.id) }

    /** Eligible plans with start > now, by (start, id), at most [limit]. */
    public fun upcoming(
        plans: List<NowNextPlan>,
        now: Long,
        limit: Int = Int.MAX_VALUE,
    ): List<NowNextPlan> = plans.filter { eligible(it) && it.start > now }.sortedWith(ORDER).take(maxOf(0, limit))

    /** start − TravelMath.minutes(travel) × 60; null without travel. Same rounding as the gap row's "Leave by". */
    public fun leaveBy(p: NowNextPlan): Long? = p.travelSeconds?.let { p.start - TravelMath.minutes(it) * 60L }

    public sealed interface Phase {
        public data class LeaveIn(
            val until: Long,
        ) : Phase

        public data class TimeToLeave(
            val until: Long,
        ) : Phase

        public data class StartsIn(
            val until: Long,
        ) : Phase

        public data object StartingNow : Phase
    }

    /**
     * With travel: now < leaveBy → LeaveIn(leaveBy); now < start → TimeToLeave(start); else StartingNow.
     * Without: now < start → StartsIn(start); else StartingNow.
     */
    public fun phase(
        p: NowNextPlan,
        now: Long,
    ): Phase {
        val leave = leaveBy(p)
        if (leave != null) {
            if (now < leave) return Phase.LeaveIn(leave)
            return if (now < p.start) Phase.TimeToLeave(p.start) else Phase.StartingNow
        }
        return if (now < p.start) Phase.StartsIn(p.start) else Phase.StartingNow
    }

    /** The first upcoming plan, if it starts within [ACTIVITY_WINDOW] (inclusive). iOS only. */
    public fun activityTarget(
        plans: List<NowNextPlan>,
        now: Long,
    ): NowNextPlan? = upcoming(plans, now, 1).firstOrNull()?.takeIf { it.start - now <= ACTIVITY_WINDOW }

    /**
     * Who sees a reminder for a plan: everyone on a personal trip; on a shared trip (the root's isSharedRemotely), the plan's
     * assignee or, unassigned, everyone. The assignee id compares case-insensitively.
     */
    public fun remindsHere(
        tripIsShared: Boolean,
        assigneeKey: String?,
        assigneeUserId: String?,
        me: String?,
    ): Boolean {
        if (!tripIsShared) return true
        if (assigneeKey == null) return true
        if (me == null || assigneeUserId == null) return false
        return assigneeUserId.lowercase(Locale.ROOT) == me.lowercase(Locale.ROOT)
    }

    /** The legs worth asking for: the first [LEGS_TO_ASK] upcoming plans that start within [LEG_HORIZON] of [now]. */
    public fun legsWorthAsking(
        plans: List<NowNextPlan>,
        now: Long,
    ): List<NowNextPlan> = upcoming(plans, now, LEGS_TO_ASK).filter { it.start - now <= LEG_HORIZON }

    /** The plans the widget holds: the next [SNAPSHOT_COUNT] within [SNAPSHOT_HORIZON]. */
    public fun snapshotPlans(
        plans: List<NowNextPlan>,
        now: Long,
    ): List<NowNextPlan> = upcoming(plans, now, SNAPSHOT_COUNT).filter { it.start - now <= SNAPSHOT_HORIZON }

    /**
     * Every leaveBy and start after [now] of the upcoming plans, sorted, without repeats, at most [MAX_BOUNDARIES]: when the
     * widget's words change by themselves (iOS `NowNextPhase.boundaries`).
     */
    public fun boundaries(
        plans: List<NowNextPlan>,
        now: Long,
    ): List<Long> =
        snapshotPlans(plans, now)
            .flatMap { listOfNotNull(leaveBy(it), it.start) }
            .filter { it > now }
            .distinct()
            .sorted()
            .take(MAX_BOUNDARIES)

    /**
     * Android's ongoing notification: the first upcoming plan only.
     * - It shows from open = (leaveBy ?: start) − [POST_WINDOW] until start.
     * - Alarms: "open" (when it isn't open yet); "leave" (while shown with leaveBy > now); "start" (while shown).
     */
    public fun ongoing(
        plans: List<NowNextPlan>,
        now: Long,
    ): Ongoing {
        val next = upcoming(plans, now, 1).firstOrNull() ?: return Ongoing(null, null, emptyMap())
        val leave = leaveBy(next)
        val open = (leave ?: next.start) - POST_WINDOW
        if (now < open) return Ongoing(null, null, mapOf(Ongoing.OPEN to open))
        val alarms = LinkedHashMap<String, Long>()
        if (leave != null && leave > now) alarms[Ongoing.LEAVE] = leave
        alarms[Ongoing.START] = next.start
        return Ongoing(next, phase(next, now), alarms)
    }
}

/** What the ongoing notification shows now and which alarms keep it right (see [NowNext.ongoing]). */
public data class Ongoing(
    val show: NowNextPlan?,
    val phase: NowNext.Phase?,
    /** Alarm name ("open", "leave", "start") → when, in seconds. */
    val alarms: Map<String, Long>,
) {
    public companion object {
        public const val OPEN: String = "open"
        public const val LEAVE: String = "leave"
        public const val START: String = "start"
    }
}

// MARK: - Leave reminders

public object LeaveNotices {
    /** + plan id lowercase: the alarm id and the notification's tag. */
    public const val PREFIX: String = "clearlist.leave."

    /** Fires 10 min before leave-by. */
    public const val LEAD: Long = 600L

    /** Never scheduled less than 5 s ahead (never late). */
    public const val MIN_AHEAD: Long = 5L

    /** At most a day ahead. */
    public const val HORIZON: Long = 86_400L
    public const val MAX_PENDING: Int = 6

    /** Fired records whose plan started longer ago than this are forgotten. */
    public const val KEEP_FIRED: Long = 86_400L

    /**
     * The latest an inexact leave alarm goes off after its moment: half of the 10-minute window AndroidNowNext centres on it
     * (`AlarmManagerDueReminderAlarms.WINDOW / 2`). Android only.
     */
    public const val INEXACT_LATE: Long = 300L

    public data class Notice(
        val id: String,
        val plan: NowNextPlan,
        val fireAt: Long,
        val leaveBy: Long,
    )

    private val ORDER: Comparator<Notice> = compareBy<Notice> { it.fireAt }.thenComparator { a, b -> a.plan.id.compareTo(b.plan.id) }

    /**
     * - Upcoming, remindsHere, with leaveBy.
     * - fireAt = leaveBy − [LEAD]; now + [MIN_AHEAD] ≤ fireAt ≤ now + [HORIZON].
     * - Not already fired for this start (`fired[plan.id] == plan.start`).
     * - By (fireAt, plan id); the first [MAX_PENDING].
     */
    public fun plan(
        plans: List<NowNextPlan>,
        now: Long,
        fired: Map<String, Long>,
    ): List<Notice> =
        NowNext
            .upcoming(plans, now)
            .mapNotNull { p ->
                val leave = NowNext.leaveBy(p)
                if (!p.remindsHere || leave == null) return@mapNotNull null
                val fireAt = leave - LEAD
                if (fireAt < now + MIN_AHEAD || fireAt > now + HORIZON || fired[p.id] == p.start) return@mapNotNull null
                Notice(PREFIX + p.id, p, fireAt, leave)
            }.sortedWith(ORDER)
            .take(MAX_PENDING)

    /**
     * The previously scheduled notices that are about to go off (fireAt < now + [MIN_AHEAD]) for a plan still to remind: upcoming,
     * reminded here, with a travel time and the same start (iOS `LeaveNotices.imminent`, UtilitiesNowNext.swift). [plan] no longer
     * wants them (never late), but cancelling one in its last seconds (or, for an inexact alarm, inside its window) would lose it and
     * arming it again would repeat it, so they are left as they are and kept in the ledger until [fired] records them. (A plan done,
     * moved or gone still loses it; a new travel time whose moment is still ahead replaces it under the same id.) [lateBy]: how long
     * after its moment one may still be on its way ([INEXACT_LATE] on Android; iOS passes only the requests still pending). By
     * (fireAt, plan id).
     */
    public fun imminent(
        scheduled: List<Notice>,
        plans: List<NowNextPlan>,
        now: Long,
        lateBy: Long = 0,
    ): List<Notice> {
        val upcoming = NowNext.upcoming(plans, now).associateBy { it.id }
        return scheduled
            .mapNotNull { notice ->
                val p = upcoming[notice.plan.id]
                val leave = p?.let(NowNext::leaveBy)
                val soon = notice.fireAt < now + MIN_AHEAD && notice.fireAt > now - lateBy
                if (!soon || p == null || !p.remindsHere || p.start != notice.plan.start || leave == null) return@mapNotNull null
                Notice(notice.id, p, notice.fireAt, leave)
            }.sortedWith(ORDER)
    }

    /**
     * The fired ledger after a refresh:
     * - a previously scheduled notice whose fireAt ≤ now has fired, so record plan id → start;
     * - drop records whose start < now − [KEEP_FIRED].
     */
    public fun fired(
        previous: Map<String, Long>,
        scheduled: List<Notice>,
        now: Long,
    ): Map<String, Long> {
        val result = LinkedHashMap(previous)
        for (notice in scheduled) if (notice.fireAt <= now) result[notice.plan.id] = notice.plan.start
        return result.filterValues { it >= now - KEEP_FIRED }
    }

    /** At delivery: ceil((leaveBy − now) / 60), 0 when ≤ 0. */
    public fun minutesLeft(
        leaveBy: Long,
        now: Long,
    ): Int = if (leaveBy > now) ((leaveBy - now + 59) / 60).toInt() else 0
}

// MARK: - The prompt card

public object LeavePrompt {
    /** `enabled && notAskedYet && !dismissed && isToday && hasUpcomingTimedPlan`. */
    public fun shows(
        enabled: Boolean,
        notAskedYet: Boolean,
        dismissed: Boolean,
        isToday: Boolean,
        hasUpcomingTimedPlan: Boolean,
    ): Boolean = enabled && notAskedYet && !dismissed && isToday && hasUpcomingTimedPlan
}

// MARK: - The day link

/** `clearlist://list?id=<root>&stop=<stop>&day=<yyyy-MM-dd>`: opens a trip on one of its days. */
public object TripDayLink {
    public data class Target(
        /** Lowercase. */
        val stopId: String,
        val day: String,
    )

    /** A UUID and a real `yyyy-MM-dd` ([TripTime.parseDay]); else null. The stop comes back lowercase. */
    public fun parse(
        stop: String?,
        day: String?,
    ): Target? {
        if (stop == null || day == null || !isUuid(stop) || TripTime.parseDay(day) == null) return null
        return Target(stop.lowercase(Locale.ROOT), day)
    }

    /** The stored value ("clearlist.openTripDay"): "<stop lowercase>|<day>". */
    public fun stored(target: Target): String = "${target.stopId}|${target.day}"

    public fun parseStored(value: String?): Target? {
        val parts = value?.split('|') ?: return null
        return if (parts.size == 2) parse(parts[0], parts[1]) else null
    }

    /**
     * The link text. Its parts are a UUID and a digit date, so nothing needs percent-encoding (a plain string, no `Uri`, so it
     * reads the same on the JVM and ART).
     */
    public fun url(
        tripId: String,
        stopId: String,
        day: String,
    ): String = "clearlist://list?id=${tripId.lowercase(Locale.ROOT)}&stop=${stopId.lowercase(Locale.ROOT)}&day=$day"

    /** 8-4-4-4-12 hex digits, either case (Foundation's `UUID(uuidString:)`); no regex. */
    private fun isUuid(text: String): Boolean {
        if (text.length != 36) return false
        return text.indices.all { i ->
            val c = text[i]
            if (i == 8 || i == 13 || i == 18 || i == 23) c == '-' else c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
        }
    }
}

// MARK: - Words

public object NowNextText {
    /** "Next · Tower of London · 11:00" (the M5 `TripNowNext` wording). */
    public fun caption(
        name: String,
        start: Long,
        zone: ZoneId,
        locale: Locale = Locale.getDefault(),
        use24Hour: Boolean? = null,
    ): String = "Next · $name · ${time(start, zone, locale, use24Hour)}"

    /** "Next: Tower of London 11:00": the ongoing notice's title (docs/widgets/DESIGN.md §6.2, OWNER REVIEW). */
    public fun nextTitle(
        name: String,
        start: Long,
        zone: ZoneId,
        locale: Locale = Locale.getDefault(),
        use24Hour: Boolean? = null,
    ): String = "Next: $name ${time(start, zone, locale, use24Hour)}"

    /** The label of the notice's action that opens directions (OWNER REVIEW). */
    public const val DIRECTIONS: String = "Directions"

    /**
     * `clearlist://directions?trip=<id>&plan=<id>` (docs/widgets/DESIGN.md §4.5, W21), for a plan with a place that has
     * coordinates; null otherwise. The ids are lowercase, as the plan holds them.
     */
    public fun directionsLink(plan: NowNextPlan): String? =
        if (plan.hasCoordinates) "clearlist://directions?trip=${plan.tripId}&plan=${plan.id}" else null

    /** "11:00" in the stop's zone. */
    public fun time(
        start: Long,
        zone: ZoneId,
        locale: Locale = Locale.getDefault(),
        use24Hour: Boolean? = null,
    ): String = TripText.time(Instant.ofEpochSecond(start), zone, locale, use24Hour)

    /** "14 min walking": null without a travel time or a mode. */
    public fun journey(plan: NowNextPlan): String? {
        val seconds = plan.travelSeconds ?: return null
        val mode = plan.travelMode ?: return null
        return TravelText.journey(TravelMath.minutes(seconds), mode)
    }

    /** "Leave in 10 min for Tower of London". */
    public fun leaveTitle(
        minutes: Int,
        name: String,
    ): String = "Leave in ${TripText.duration(minutes)} for $name"

    /** Android, a reminder delivered at or after leave-by (no minutes left): "Time to leave for Tower of London". */
    public fun timeToLeaveTitle(name: String): String = "Time to leave for $name"

    /** The title of a delivered reminder: [LeaveNotices.minutesLeft] of 1 or more says how long, 0 says it is time. */
    public fun leaveTitleAt(
        leaveBy: Long,
        now: Long,
        name: String,
    ): String = LeaveNotices.minutesLeft(leaveBy, now).let { if (it >= 1) leaveTitle(it, name) else timeToLeaveTitle(name) }

    /** "14 min walking · starts 11:00"; without a journey just "Starts 11:00". */
    public fun leaveBody(
        plan: NowNextPlan,
        locale: Locale = Locale.getDefault(),
        use24Hour: Boolean? = null,
    ): String {
        val clock = time(plan.start, zoneOf(plan), locale, use24Hour)
        val journey = journey(plan) ?: return "Starts $clock"
        return "$journey · starts $clock"
    }

    /**
     * The ongoing notification's text: leaveIn "Leave by 10:42 · 14 min walking" (M6 [TravelText.leaveBy]), timeToLeave
     * "Time to leave · 14 min walking", startsIn the place name, else "🗼 Spring tour". With no journey the leave-by parts read
     * without it, and a missing place falls back to the trip line.
     */
    public fun ongoingText(
        plan: NowNextPlan,
        phase: NowNext.Phase,
        trip: NowNextTrip,
        locale: Locale = Locale.getDefault(),
        use24Hour: Boolean? = null,
    ): String {
        val journey = journey(plan)
        val trail = if (journey == null) "" else " · $journey"
        return when (phase) {
            is NowNext.Phase.LeaveIn -> {
                val clock = time(phase.until, zoneOf(plan), locale, use24Hour)
                TravelText.leaveBy(clock) + trail
            }
            is NowNext.Phase.TimeToLeave -> "Time to leave$trail"
            is NowNext.Phase.StartsIn, NowNext.Phase.StartingNow ->
                plan.placeName?.takeIf { it.isNotEmpty() }
                    ?: "${trip.emoji} ${trip.name}"
        }
    }

    /** The plan's stop zone, else the device's (the widget and the notices read times in it). */
    public fun zoneOf(plan: NowNextPlan): ZoneId = runCatching { ZoneId.of(plan.zoneId) }.getOrElse { ZoneId.systemDefault() }
}

// MARK: - The widget

/**
 * What the Now and Next widget shows at [now]: the first upcoming plan's words and phase, and the one after it. Null when
 * nothing is coming up.
 */
public data class NowNextWidgetContent(
    val tripName: String,
    val tripEmoji: String,
    val accentColorHex: String,
    val planId: String,
    val planName: String,
    /** "Next · Tower of London · 11:00". */
    val caption: String,
    val startText: String,
    val phase: NowNext.Phase,
    /** What the countdown runs to: leaveBy in LeaveIn, the start in TimeToLeave and StartsIn, null once it is starting. */
    val countdownTo: Instant?,
    /** "Time to leave", "Starting now", or null while a countdown is the big line (LeaveIn, StartsIn). */
    val headline: String?,
    val journey: String?,
    val then: Then?,
    /** The day link the tap opens. */
    val link: String,
) {
    public data class Then(
        val planName: String,
        val startText: String,
    )

    public companion object {
        public fun of(
            plans: List<NowNextPlan>,
            trips: Map<String, NowNextTrip>,
            now: Long,
            locale: Locale = Locale.getDefault(),
            use24Hour: Boolean? = null,
        ): NowNextWidgetContent? {
            val up = NowNext.snapshotPlans(plans, now).filter { it.tripId in trips }
            val plan = up.firstOrNull() ?: return null
            val trip = trips.getValue(plan.tripId)
            val phase = NowNext.phase(plan, now)
            val zone = NowNextText.zoneOf(plan)
            return NowNextWidgetContent(
                tripName = trip.name,
                tripEmoji = trip.emoji,
                accentColorHex = trip.accentColorHex,
                planId = plan.id,
                planName = plan.name,
                caption = NowNextText.caption(plan.name, plan.start, zone, locale, use24Hour),
                startText = NowNextText.time(plan.start, zone, locale, use24Hour),
                phase = phase,
                countdownTo =
                    when (phase) {
                        is NowNext.Phase.LeaveIn -> Instant.ofEpochSecond(phase.until)
                        is NowNext.Phase.TimeToLeave -> Instant.ofEpochSecond(phase.until)
                        is NowNext.Phase.StartsIn -> Instant.ofEpochSecond(phase.until)
                        NowNext.Phase.StartingNow -> null
                    },
                headline =
                    when (phase) {
                        is NowNext.Phase.TimeToLeave -> "Time to leave"
                        NowNext.Phase.StartingNow -> "Starting now"
                        else -> null
                    },
                journey = NowNextText.journey(plan),
                then =
                    up.getOrNull(1)?.let {
                        Then(it.name, NowNextText.time(it.start, NowNextText.zoneOf(it), locale, use24Hour))
                    },
                link = TripDayLink.url(plan.tripId, plan.stopId, plan.day),
            )
        }
    }
}

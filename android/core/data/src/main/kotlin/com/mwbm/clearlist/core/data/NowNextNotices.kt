package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.LeaveNotices
import com.mwbm.clearlist.core.featureslogic.NowNext
import com.mwbm.clearlist.core.featureslogic.NowNextPlan
import com.mwbm.clearlist.core.featureslogic.NowNextText
import com.mwbm.clearlist.core.featureslogic.Ongoing
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.time.Instant
import java.util.Locale

/** The ongoing "Next · Tower of London · 11:00" notification's content (holiday plan M9a §2.4). */
public data class NowNextPost(
    val planId: String,
    val rootId: String,
    val stopId: String,
    val day: String,
    /** [NowNextText.nextTitle]: "Next: Tower of London 11:00". */
    val title: String,
    /** [NowNextText.ongoingText]. */
    val text: String,
    /** What the chronometer counts down to: leave-by while leaving is ahead, else the start. */
    val countdownTo: Instant,
    val accentColorHex: String,
    /** The plan's start: the notification times itself out then. */
    val start: Instant,
    /** `clearlist://directions?trip=&plan=` for a plan with a place with coordinates ([NowNextText.directionsLink]): the "Directions" action. */
    val directionsLink: String? = null,
)

/** Where the ongoing notification and its alarms live: Android's notification manager and AlarmManager. */
public interface NowNextSurface {
    /** Posts (or updates in place) the ongoing notification: silent, tag "now-next", id 6. */
    public fun post(post: NowNextPost)

    /** Removes it (nothing happens if none is posted). */
    public fun cancel()

    /** Arms the alarm called [name] ("open", "leave", "start") at [at]; arming it again replaces it. */
    public fun arm(
        name: String,
        at: Instant,
    )

    /** Disarms the alarm called [name]. */
    public fun disarm(name: String)
}

/** One "Leave in 10 min for ..." reminder, as an alarm carries it (iOS `LeaveRequest`, ServicesNowNext.swift:166-175). */
public data class LeaveAlarm(
    /** [LeaveNotices.PREFIX] + the plan id: the alarm's id and the notification's tag. */
    val id: String,
    val fireAt: Instant,
    val leaveBy: Instant,
    val start: Instant,
    val name: String,
    /** [NowNextText.leaveBody]: "14 min walking · starts 11:00". */
    val body: String,
    val rootId: String,
    val stopId: String,
    val day: String,
) {
    /** The plan's id (what the fired ledger is keyed by). */
    public val planId: String get() = id.removePrefix(LeaveNotices.PREFIX)

    /**
     * What to show when the alarm goes off at [now]: "Leave in 8 min for ..." (the minutes left, since an inexact alarm may be
     * late), "Time to leave for ..." from leave-by on; null once the plan has started (never late: nothing is posted then).
     */
    public fun delivery(now: Instant): LeaveDelivery? {
        if (now >= start) return null
        return LeaveDelivery(NowNextText.leaveTitleAt(leaveBy.epochSecond, now.epochSecond, name), body)
    }
}

/** A reminder's words at delivery. */
public data class LeaveDelivery(
    val title: String,
    val body: String,
)

/** The alarms behind the leave reminders ([NowNextNotices]; iOS `UNTimeIntervalNotificationTrigger`s). */
public interface LeaveAlarms {
    /** Arms [alarm] under its id; arming it again replaces it. */
    public fun arm(alarm: LeaveAlarm)

    public fun cancel(id: String)
}

/** `clearlist.trip.leaveScheduled` (iOS `LeaveScheduledRecord`, ServicesNowNext.swift:196-200): the same keys and JSON. */
@Serializable
internal data class LeaveScheduledRecord(
    val plan: String,
    val fireAt: Long,
    val start: Long,
)

/**
 * Now and next on Android (holiday plan M9a §2.4, §2.6; iOS `NowNextService` and `LeaveReminderScheduler`, ServicesNowNext.swift): from
 * the feed it
 * - asks for the legs of the next few plans, in the foreground only ([askForLegs]);
 * - posts the ongoing notification for the final hour before the next plan and keeps the alarms that change it ([NowNext.ongoing]);
 * - arms "Leave in 10 min for ..." alarms ([LeaveNotices.plan]: never late, at most six, a day ahead) and keeps the two ledgers iOS keeps,
 *   `clearlist.trip.leaveScheduled` and `clearlist.trip.leaveFired`.
 *
 * Alarm limits (iOS holds 64 pending requests and keeps six of them free for leave reminders): Android's AlarmManager holds 500 alarms
 * an app, and this app arms at most [DueReminders.ROOM] due reminders, the lists' own notices, two for the event countdown, three for
 * the ongoing notification and [LeaveNotices.MAX_PENDING] leave reminders, so no room needs reserving ([ALARM_LIMIT]).
 * Notifications refused, or the channel off: nothing is posted or armed, and the pending ones go.
 *
 * Runs on the app's scope: [refresh] at launch, after a reboot, a time or zone change, an update and on every alarm; [follow] keeps it
 * in step with the plans, the answers to legs and the setting. One apply at a time.
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
public class NowNextNotices(
    private val feed: Flow<NowNextData>,
    private val surface: NowNextSurface,
    private val leaveAlarms: LeaveAlarms,
    private val prefs: PreferenceStore,
    /** [AppSetting.LEAVE_REMINDERS]. */
    private val leaveReminders: Flow<Boolean>,
    /** The app may post the ongoing notification (notifications allowed and its channel on). */
    private val canPostOngoing: () -> Boolean,
    /** The app may post leave reminders (notifications allowed and the leave channel on). */
    private val canPostLeave: () -> Boolean,
    private val isForeground: () -> Boolean,
    private val travel: TravelEtaStore,
    private val clock: () -> Instant = Instant::now,
    private val locale: () -> Locale = Locale::getDefault,
    /** The device's 24-hour setting; null reads the locale's. */
    private val use24Hour: () -> Boolean? = { null },
) {
    public companion object {
        /** The ongoing notification's plan id, posted now. */
        public const val POSTED_KEY: String = "clearlist.nowNext.posted"

        /** The ongoing notification's armed alarm names, comma-separated. */
        public const val ARMED_KEY: String = "clearlist.nowNext.armed"

        /** What is armed for leave reminders, by notification id (iOS `LeaveReminders.scheduledKey`). */
        public const val SCHEDULED_KEY: String = "clearlist.trip.leaveScheduled"

        /** Plan id → the start it was reminded for (iOS `LeaveReminders.firedKey`). */
        public const val FIRED_KEY: String = "clearlist.trip.leaveFired"

        /** AlarmManager's cap on one app's alarms (Android 12 and later). */
        public const val ALARM_LIMIT: Int = 500

        /** The most alarms Now and next arms: the ongoing notification's three names and the leave reminders. */
        public const val MAX_ALARMS: Int = 3 + LeaveNotices.MAX_PENDING

        private val json = Json { ignoreUnknownKeys = true }
        private val scheduledSerializer = MapSerializer(String.serializer(), LeaveScheduledRecord.serializer())
        private val firedSerializer = MapSerializer(String.serializer(), Long.serializer())
    }

    private val serial = Mutex()

    /** Plan id → the start it was reminded for. */
    public val fired: Map<String, Long>
        get() = prefs.getString(FIRED_KEY)?.let { runCatching { json.decodeFromString(firedSerializer, it) }.getOrNull() }.orEmpty()

    private val scheduled: Map<String, LeaveScheduledRecord>
        get() = prefs.getString(SCHEDULED_KEY)?.let { runCatching { json.decodeFromString(scheduledSerializer, it) }.getOrNull() }.orEmpty()

    /** The ids the leave alarms are armed under, as recorded. */
    public val armedLeaveIds: Set<String> get() = scheduled.keys

    /** Brings everything in line with the plans now. */
    public suspend fun refresh() {
        val data = feed.first()
        val enabled = leaveReminders.first()
        apply(data, enabled)
    }

    /** Follows the plans, the answers to legs and the setting from now on. */
    public fun follow(scope: CoroutineScope): Job =
        scope.launch {
            combine(feed, leaveReminders, ::Pair)
                .debounce(DueReminders.SETTLE)
                .distinctUntilChanged()
                .collect { (data, enabled) -> apply(data, enabled) }
        }

    /**
     * A leave alarm went off for [planId], reminding for [start]: remembers it so the plan isn't reminded again for that start, and that
     * it is no longer armed, then looks again (the next reminder is armed).
     */
    public suspend fun leaveDelivered(
        planId: String,
        start: Long,
    ) {
        serial.withLock {
            saveFired(fired + (planId to start))
            saveScheduled(scheduled - (LeaveNotices.PREFIX + planId))
        }
        refresh()
    }

    private suspend fun apply(
        data: NowNextData,
        enabled: Boolean,
    ) {
        serial.withLock {
            val now = clock().epochSecond
            if (isForeground()) data.askForLegs(now, travel)
            applyOngoing(data, now)
            applyLeave(data.plans, now, enabled)
        }
    }

    // The ongoing notification (§2.4)

    private fun applyOngoing(
        data: NowNextData,
        now: Long,
    ) {
        val ongoing = if (canPostOngoing()) NowNext.ongoing(data.plans, now) else Ongoing(null, null, emptyMap())
        val plan = ongoing.show
        val trip = plan?.let { data.trips[it.tripId] }
        val phase = ongoing.phase
        val posted = prefs.getString(POSTED_KEY)
        if (plan != null && trip != null && phase != null) {
            val zone = NowNextText.zoneOf(plan)
            val countdown =
                when (phase) {
                    is NowNext.Phase.LeaveIn -> phase.until
                    is NowNext.Phase.TimeToLeave -> phase.until
                    is NowNext.Phase.StartsIn -> phase.until
                    NowNext.Phase.StartingNow -> plan.start
                }
            surface.post(
                NowNextPost(
                    planId = plan.id,
                    rootId = plan.tripId,
                    stopId = plan.stopId,
                    day = plan.day,
                    title = NowNextText.nextTitle(plan.name, plan.start, zone, locale(), use24Hour()),
                    text = NowNextText.ongoingText(plan, phase, trip, locale(), use24Hour()),
                    countdownTo = Instant.ofEpochSecond(countdown),
                    accentColorHex = trip.accentColorHex,
                    start = Instant.ofEpochSecond(plan.start),
                    directionsLink = NowNextText.directionsLink(plan),
                ),
            )
            prefs.putString(POSTED_KEY, plan.id)
        } else if (posted != null) {
            surface.cancel()
            prefs.remove(POSTED_KEY)
        }
        // Re-arm every wanted name, and disarm the ones no longer wanted.
        val wanted = ongoing.alarms
        val armed =
            prefs
                .getString(ARMED_KEY)
                ?.split(',')
                ?.filter { it.isNotEmpty() }
                .orEmpty()
        for (name in armed - wanted.keys) surface.disarm(name)
        for ((name, at) in wanted) surface.arm(name, Instant.ofEpochSecond(at))
        if (wanted.isEmpty()) prefs.remove(ARMED_KEY) else prefs.putString(ARMED_KEY, wanted.keys.joinToString(","))
    }

    // Leave reminders (§2.6)

    private fun applyLeave(
        plans: List<NowNextPlan>,
        now: Long,
        enabled: Boolean,
    ) {
        val previous = scheduled
        // A scheduled notice whose time has passed has fired.
        val before =
            previous.map { (id, record) ->
                LeaveNotices.Notice(id, NowNextPlan(record.plan, "", "", "", "", null, record.start, ""), record.fireAt, 0)
            }
        val firedNow = LeaveNotices.fired(fired, before, now)
        saveFired(firedNow)
        if (!enabled || !canPostLeave()) {
            for (id in previous.keys) leaveAlarms.cancel(id)
            saveScheduled(emptyMap())
            return
        }
        val wanted = LeaveNotices.plan(plans, now, firedNow)
        // One about to go off (or inside an inexact alarm's window) is left alone: cancelling it would lose it, arming it again
        // would repeat it (iOS LeaveReminderScheduler.perform, ServicesNowNext.swift).
        val imminent = LeaveNotices.imminent(before, plans, now, LeaveNotices.INEXACT_LATE)
        val keep = (wanted + imminent).mapTo(HashSet()) { it.id }
        for (id in previous.keys - keep) leaveAlarms.cancel(id)
        val ledger = LinkedHashMap<String, LeaveScheduledRecord>()
        for (notice in imminent) ledger[notice.id] = LeaveScheduledRecord(notice.plan.id, notice.fireAt, notice.plan.start)
        for (notice in wanted) {
            val plan = notice.plan
            val body = NowNextText.leaveBody(plan, locale(), use24Hour())
            leaveAlarms.arm(
                LeaveAlarm(
                    id = notice.id,
                    fireAt = Instant.ofEpochSecond(notice.fireAt),
                    leaveBy = Instant.ofEpochSecond(notice.leaveBy),
                    start = Instant.ofEpochSecond(plan.start),
                    name = plan.name,
                    body = body,
                    rootId = plan.tripId,
                    stopId = plan.stopId,
                    day = plan.day,
                ),
            )
            ledger[notice.id] = LeaveScheduledRecord(plan.id, notice.fireAt, plan.start)
        }
        saveScheduled(ledger)
    }

    private fun saveFired(value: Map<String, Long>) {
        prefs.putString(FIRED_KEY, json.encodeToString(firedSerializer, value))
    }

    private fun saveScheduled(value: Map<String, LeaveScheduledRecord>) {
        prefs.putString(SCHEDULED_KEY, json.encodeToString(scheduledSerializer, value))
    }
}

package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.ListNotifications
import com.mwbm.clearlist.core.featureslogic.ReminderAct
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.core.sync.json
import com.mwbm.clearlist.core.sync.putJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Where due reminders wait to fire: Android's AlarmManager (iOS `UNUserNotificationCenter`'s pending requests). A
 * reminder armed again with the same id replaces the one before.
 */
public interface DueReminderAlarms {
    /** Arms [reminder] to post its notice at [ListNotifications.DueReminder.at]. */
    public fun arm(reminder: ListNotifications.DueReminder)

    /** Disarms the reminder named [id] (nothing happens if none is armed). */
    public fun cancel(id: String)
}

/**
 * This device's due-item reminders (iOS `NotificationService.refreshDueReminders`, ServicesNotificationService.swift:
 * 137-175): an alarm at the minute each open item with a due date falls due, the nearest [ROOM] of them, on the lists
 * the account sees, and on a shared list only for the user's own items and nobody's ([ListNotifications.remindsHere]).
 *
 * [refresh] re-arms them all, as iOS does when Item Details closes, at launch and on foreground; here also after a
 * reboot, a time-zone or clock change and an app update, when alarms are lost or their minutes move. [follow] keeps
 * them in step with the store in between (iOS waits for its next refresh): an item ticked, deleted, given to someone
 * else or moved to another time, a list archived, another account signed in. What's armed is recorded (AlarmManager
 * can't be asked), so a reminder no longer wanted is cancelled even after the app restarts. Use from one thread.
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
public class DueReminders(
    /** The open items with a due date on the lists [scope] sees that are neither archived nor templates ([ListStore.dueItems]). */
    private val dueItems: (scope: String) -> Flow<List<Pair<ListItem, ClearList>>>,
    /** The account's scope now, then each change. */
    private val accountScope: Flow<String>,
    /** The signed-in user's id, whose items on a shared list remind here. */
    private val myUserId: () -> String?,
    private val alarms: DueReminderAlarms,
    private val prefs: PreferenceStore,
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    /** ClearList V2: the plans with a cancel-by date on the trips [scope] sees; empty while V2 is off. */
    private val cancelByPlans: (scope: String) -> Flow<List<Pair<ListItem, ClearList>>> = { flowOf(emptyList()) },
    /** A stored cancel-by date in words, as of the minute it is said. */
    private val cancelByWords: (stored: String, at: Long) -> String? = { _, _ -> null },
    /** ClearList V2: the items with details on the lists [scope] sees; empty while V2 is off. */
    private val datedItems: (scope: String) -> Flow<List<Pair<ListItem, ClearList>>> = { flowOf(emptyList()) },
    private val dated: ItemDateReminders? = null,
) {
    public companion object {
        /**
         * iOS arms up to 60 (a margin under its 64 pending requests) less the lists' own reset and reminder requests.
         * Android has no such cap, so the lists' own notices ([ListReminders]) leave all 60 to the items.
         */
        public const val ROOM: Int = 60

        /** The reminders armed now, by id (this device only: never backed up). */
        public const val KEY: String = "clearlist.dueReminders.armed"

        /** How long [follow] lets the store settle before it looks again (a pull writes many rows at once). */
        public val SETTLE: Duration = 1.seconds
    }

    private val ledger = ArmedReminders(prefs, KEY, alarms)

    /** The reminders armed now, nearest first, as recorded. */
    public val armed: List<ListNotifications.DueReminder> get() = ledger.armed

    /** Re-arms every due reminder for the account now: the ones no longer wanted go, the rest are armed afresh. */
    public suspend fun refresh() {
        val scope = accountScope.first()
        ledger.apply(plan(dueItems(scope).first(), cancelByPlans(scope).first(), datedItems(scope).first()), rearmAll = true)
    }

    /** Follows the store and the account from now on, arming and cancelling what changed. */
    public fun follow(scope: CoroutineScope): Job =
        scope.launch {
            accountScope
                .distinctUntilChanged()
                .flatMapLatest { account -> combine(dueItems(account), cancelByPlans(account), datedItems(account), ::Triple) }
                .debounce(SETTLE)
                .map { (items, plans, details) -> plan(items, plans, details) }
                .distinctUntilChanged()
                .collect { ledger.apply(it, rearmAll = false) }
        }

    /** The soonest of all fit under the ceiling. */
    private fun plan(
        items: List<Pair<ListItem, ClearList>>,
        plans: List<Pair<ListItem, ClearList>>,
        details: List<Pair<ListItem, ClearList>>,
    ): List<ListNotifications.DueReminder> {
        val now = clock()
        val due = ListNotifications.dueReminders(items, myUserId(), ROOM, now = now, zone = zone())
        val cancelBy = if (plans.isEmpty()) emptyList() else ListNotifications.cancelByReminders(plans, myUserId(), now, cancelByWords)
        val dates = if (details.isEmpty()) emptyList() else dated?.plan(details, myUserId(), now, zone()).orEmpty()
        if (cancelBy.isEmpty() && dates.isEmpty()) return due
        val kept = (due + cancelBy + dates).sortedBy { it.at }.take(ROOM)
        dated?.scheduled(kept, now)
        return kept
    }
}

/**
 * Notices armed in [alarms], recorded under [key] in [prefs] (AlarmManager can't be asked what's armed): [apply] cancels
 * what's no longer wanted and arms what's new or changed (or everything, to re-arm after a reboot), so a notice no
 * longer wanted is cancelled even after the app restarts. Due reminders and lists' own notices each keep one.
 */
internal class ArmedReminders(
    private val prefs: PreferenceStore,
    private val key: String,
    private val alarms: DueReminderAlarms,
) {
    @Serializable
    private data class Armed(
        val at: Long,
        val title: String,
        val body: String,
        val listId: String,
        val act: ReminderAct? = null,
    ) {
        fun reminder(id: String) =
            ListNotifications.DueReminder(
                id,
                ListNotifications.Notice(title, body, UUID.fromString(listId)),
                Instant.ofEpochSecond(at),
                act,
            )

        companion object {
            fun of(reminder: ListNotifications.DueReminder) =
                Armed(
                    reminder.at.epochSecond,
                    reminder.notice.title,
                    reminder.notice.body,
                    reminder.notice.listId.toString(),
                    reminder.act,
                )
        }
    }

    private val serial = Mutex()

    /** The notices armed now, soonest first, as recorded. */
    val armed: List<ListNotifications.DueReminder>
        get() = load().map { (id, armed) -> armed.reminder(id) }.sortedBy { it.at }

    suspend fun apply(
        wanted: List<ListNotifications.DueReminder>,
        rearmAll: Boolean,
    ) {
        serial.withLock {
            val before = load()
            val after = wanted.associate { it.id to Armed.of(it) }
            for (id in before.keys - after.keys) alarms.cancel(id)
            for (reminder in wanted) {
                if (rearmAll || before[reminder.id] != after[reminder.id]) alarms.arm(reminder)
            }
            if (after != before) save(after)
        }
    }

    private fun load(): Map<String, Armed> = prefs.json(key, ARMED, json).orEmpty()

    private fun save(armed: Map<String, Armed>): Unit = prefs.putJson(key, ARMED, armed.ifEmpty { null }, json)

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
        val ARMED = MapSerializer(String.serializer(), Armed.serializer())
    }
}

/**
 * Whether the app has asked for permission to post notifications (iOS `UNAuthorizationStatus.notDetermined` until
 * `requestAuthorization`): iOS asks once, the first time a shared list's screen opens (ViewsListDetailView.swift:
 * 458-462), and never again whatever the answer. Android's system lets an app ask twice, so the app keeps the answer
 * itself, on this device only.
 */
public class NotificationPrompt(
    private val prefs: PreferenceStore,
    /** Notifications were just allowed (iOS `enable(prompting: true)` registering once permission is given). */
    private val onAllowed: () -> Unit = {},
) {
    public companion object {
        public const val KEY: String = "clearlist.notifications.asked"
    }

    /** True once the app has asked. */
    public val hasAsked: Boolean get() = prefs.getString(KEY) == "1"

    /** The app is asking now. */
    public fun asking() {
        prefs.putString(KEY, "1")
    }

    /** The person answered; allowed, this device registers for shared-list alerts ([PushRegistration.enable]). */
    public fun answered(allowed: Boolean) {
        if (allowed) onAllowed()
    }
}

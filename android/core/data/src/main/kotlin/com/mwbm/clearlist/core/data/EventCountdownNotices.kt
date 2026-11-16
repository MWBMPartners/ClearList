package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.EventCountdownWindow
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant

/** A list's event, as the final-hour notification needs it (iOS `EventCountdownActivityService.Event`). */
public data class CountdownEvent(
    /** The list's id, lowercase: the notification's name and its alarm's. */
    val id: String,
    val name: String,
    val emoji: String,
    val accentColorHex: String,
    val date: Instant,
)

/** Where the final-hour notification and its T-60 alarm live: Android's notification manager and AlarmManager. */
public interface EventCountdownSurface {
    /** Posts (or updates in place) the ongoing countdown for [event]; it times itself out at the event's moment. */
    public fun post(event: CountdownEvent)

    /** Removes the countdown posted for [id] (nothing happens if none is). */
    public fun cancel(id: String)

    /**
     * Arms an alarm at [at] that brings the app to look again, named [id]; arming it again replaces it. Exact when the
     * app may set one, else a window of ten minutes (the due-reminder policy).
     */
    public fun arm(
        id: String,
        at: Instant,
    )

    /** Disarms the alarm named [id]. */
    public fun disarm(id: String)
}

/**
 * The final-hour countdown (Android's stand-in for iOS's `EventCountdownActivityService`, ServicesEventCountdownActivity
 * .swift:19-48, the Live Activity): an ongoing chronometer notification for the soonest event inside its last hour
 * ([EventCountdownWindow.soonest]: non-archived, non-template, one at a time), moved when the event moves and removed
 * when it is deleted, cleared, archived or its moment comes.
 *
 * Unlike a Live Activity, which only starts while the app runs, an alarm at T-60 min brings it up
 * ([EventCountdownSurface.arm]), and while one is posted an alarm at its event's moment hands over to the next event
 * (A at 10:00, B at 10:20: B shows once A has passed). Only the next T-60 is armed, not one per future event, since
 * every alarm counts toward the system's cap of 500. [refresh] also runs at launch and after a reboot, a time-zone or clock change, an
 * update. [follow] keeps it in step with the store. What's posted and armed is recorded on this device so a stale one
 * is removed after a restart. Use from one thread.
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
public class EventCountdownNotices(
    /** The lists [scope] sees that are neither archived nor templates ([ListStore.activeLists]). */
    private val activeLists: (scope: String) -> Flow<List<ClearList>>,
    private val accountScope: Flow<String>,
    private val surface: EventCountdownSurface,
    private val prefs: PreferenceStore,
    private val clock: () -> Instant = Instant::now,
) {
    public companion object {
        public const val POSTED_KEY: String = "clearlist.eventCountdown.posted"
        public const val ARMED_KEY: String = "clearlist.eventCountdown.armed"
    }

    private val serial = Mutex()

    /** Brings the notification and the alarms in line with the lists now. */
    public suspend fun refresh() {
        val scope = accountScope.first()
        apply(events(activeLists(scope).first()))
    }

    /** Follows the store and the account from now on. */
    public fun follow(scope: CoroutineScope): Job =
        scope.launch {
            accountScope
                .distinctUntilChanged()
                .flatMapLatest { account -> activeLists(account) }
                .debounce(DueReminders.SETTLE)
                .map { lists -> events(lists) }
                .distinctUntilChanged()
                .collect { apply(it) }
        }

    private fun events(lists: List<ClearList>): List<CountdownEvent> =
        lists.mapNotNull { list ->
            // Everyday lists only (`isEverydayList`; ContentView.swift `activeLists`, M5 design §3.3): never a trip's stop. Nor a trip's root
            // (`isTripNode`; EventCountdownEvent.events, ServicesNowNext.swift:55-59): its eventDate is an arbitrary noon on day 1, and
            // Now and next covers trips from their first timed plan (M9a §2.8).
            if (!list.isEverydayList || list.isTemplate || list.isTripNode) return@mapNotNull null
            list.eventDate?.let { CountdownEvent(list.id.toString().lowercase(), list.name, list.emoji, list.accentColorHex, it) }
        }

    private suspend fun apply(events: List<CountdownEvent>) {
        serial.withLock {
            val now = clock()
            val show = EventCountdownWindow.soonest(events.map { it.id to it.date }, now)?.first?.let { id -> events.first { it.id == id } }
            val posted = prefs.getString(POSTED_KEY)
            if (show != null) {
                surface.post(show)
                if (posted != null && posted != show.id) surface.cancel(posted)
                prefs.putString(POSTED_KEY, show.id)
            } else if (posted != null) {
                surface.cancel(posted)
                prefs.remove(POSTED_KEY)
            }
            // Two alarms at most: the next T-60 still ahead, and the handover at the posted event's moment. They belong to
            // different events (the posted one's T-60 is behind it), so one id each.
            val wanted = linkedMapOf<String, Instant>()
            events
                .map { it to it.date.minus(EventCountdownWindow.length) }
                .filter { (_, at) -> at > now }
                .minByOrNull { (_, at) -> at }
                ?.let { (event, at) -> wanted[event.id] = at }
            if (show != null && show.date > now) wanted[show.id] = show.date
            val armed =
                prefs
                    .getString(ARMED_KEY)
                    ?.split(',')
                    ?.filter { it.isNotEmpty() }
                    .orEmpty()
            for (id in armed - wanted.keys) surface.disarm(id)
            for ((id, at) in wanted) surface.arm(id, at)
            if (wanted.isEmpty()) prefs.remove(ARMED_KEY) else prefs.putString(ARMED_KEY, wanted.keys.joinToString(","))
        }
    }
}

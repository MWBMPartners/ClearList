package com.mwbm.clearlist.core.data.cooking

import com.mwbm.clearlist.core.featureslogic.CookAlert
import com.mwbm.clearlist.core.featureslogic.CookAnchor
import com.mwbm.clearlist.core.featureslogic.CookClock
import com.mwbm.clearlist.core.featureslogic.CookControl
import com.mwbm.clearlist.core.featureslogic.CookEvent
import com.mwbm.clearlist.core.featureslogic.CookPayload
import com.mwbm.clearlist.core.featureslogic.CookPlan
import com.mwbm.clearlist.core.featureslogic.CookQueuedTap
import com.mwbm.clearlist.core.featureslogic.CookRefusal
import com.mwbm.clearlist.core.featureslogic.CookReply
import com.mwbm.clearlist.core.featureslogic.CookSessionState
import com.mwbm.clearlist.core.featureslogic.wire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

/** The timers' alerts, as the engine sets them; the app's are AlarmManager alarms and notifications. */
public interface CookingAlerts {
    /** Sets [id]'s alarm for [seconds] from now, replacing one already set. */
    public fun arm(
        id: String,
        seconds: Long,
    )

    public fun cancel(id: String)

    /** The alert itself, now. */
    public fun post(alert: CookAlert)
}

/** Why cooking stopped, or what was refused; the screen shows it until dismissed. */
public enum class CookingNotice {
    REMOVED,
    VIEWER_NOW,
    ENDED,

    /** Taps the server can never store. */
    TAPS_LOST,

    /** Ending for everyone didn't reach the server. */
    CANT_END,
}

/** What the screens read. */
public data class CookingSnapshot(
    val state: CookSessionState? = null,
    /** The last sync got no answer. */
    val isOffline: Boolean = false,
    val notice: CookingNotice? = null,
)

/**
 * The one cooking session on this device (iOS `CookingEngine`; docs/clearlist-v2/ARCHITECTURE.md A6). Alone, it never
 * leaves the phone. Together, it sends taps with `clearlist_cook_sync` and keeps what couldn't be sent. What it holds is
 * written to disk at every change, so a session survives the app being closed. Confined to the main thread.
 */
public class CookingEngine(
    private val store: CookingStore,
    private val clock: () -> CookClock,
    private val alerts: CookingAlerts,
    private val transport: CookingTransport,
    /** The signed-in account's scope, "guest" without one. */
    private val account: () -> String,
    /** ClearList V2's switch: off, there is no session and no alert. */
    private val enabled: () -> Boolean,
    private val work: CoroutineScope,
) {
    private val current = MutableStateFlow(CookingSnapshot())
    public val snapshot: StateFlow<CookingSnapshot> get() = current.asStateFlow()

    public val state: CookSessionState? get() = current.value.state

    private var scope: String? = null
    private var syncing: Job? = null
    private var syncAgain = false

    /** The session's time now. */
    public val now: Long
        get() {
            val read = clock()
            return state?.anchor?.now(read) ?: read.wall
        }

    public val wall: Long get() = clock().wall

    // Loading

    /**
     * Reads what was kept for this account, and sets its alarms again. At launch, on the foreground, when the account or
     * the V2 switch changes, after a reboot and when an alarm fires.
     */
    public fun restore() {
        if (!enabled()) {
            turnedOff()
            return
        }
        ensureAccount()
        val kept = state ?: store.load(account())
        if (kept == null) {
            arm()
            return
        }
        // After a restart the monotonic clock is a new one: anchor on it, so a later change of the phone's time moves nothing.
        val read = clock()
        val rebased = if (kept.anchor.clock.boot == read.boot) kept else kept.copy(anchor = CookAnchor(kept.anchor.now(read), read))
        show(rebased)
        if (rebased.isExpired(now)) stop(null) else save()
    }

    /** ClearList V2 was turned off: no alert for a screen that can't be opened. The session waits on disk. */
    public fun turnedOff() {
        cancelAlerts()
        current.value = CookingSnapshot()
    }

    /** Another account's session is never shown to this one: it is dropped, with its alerts and its file. */
    private fun ensureAccount() {
        val now = account()
        if (scope == now) return
        // Alarms set for another account, by this process or an earlier one.
        if (store.alarms().scope.let { it != null && it != now }) cancelAlerts()
        current.value = CookingSnapshot()
        scope = now
        store.deleteAll(except = setOf(now, GUEST))
    }

    private fun show(state: CookSessionState?) {
        current.value = current.value.copy(state = state)
    }

    private fun save() {
        val state = state ?: return
        store.save(state, scope ?: account())
        arm()
    }

    public fun dismissNotice() {
        current.value = current.value.copy(notice = null)
    }

    private fun begin(state: CookSessionState) {
        cancelAlerts()
        current.value = CookingSnapshot(state)
        save()
    }

    // Starting

    /** Cooking on this device only. [payload]'s `serveAt` is the serving time. */
    public fun startAlone(payload: CookPayload) {
        if (!enabled()) return
        ensureAccount()
        val read = clock()
        begin(CookSessionState(payload, startedAt = read.wall, cooks = listOf(ALONE), me = ALONE, anchor = CookAnchor(read.wall, read)))
    }

    /** Starts on a shared project, or joins what is already running there. */
    public suspend fun startTogether(
        payload: CookPayload,
        project: UUID,
        me: String,
        cooks: List<String>,
        names: Map<String, String>,
    ) {
        ensureAccount()
        val plan = payload.encoded()
        if (!payload.isComplete || plan == null) throw CookingRefused(CookRefusal.INVALID)
        val owner = account()
        val reply = transport.start(project.toString().lowercase(), plan, cooks)
        if (!adopt(reply, owner, project, me, names, canTap = true)) throw CookingRefused(CookRefusal.OFFLINE)
    }

    /** The project's running session, if there is one. */
    public suspend fun join(
        project: UUID,
        me: String,
        names: Map<String, String>,
        canTap: Boolean,
    ): Boolean {
        ensureAccount()
        val owner = account()
        val reply = transport.sync(project.toString().lowercase(), null, 0, CookingWire.events(emptyList()) { 0 })
        return adopt(reply, owner, project, me, names, canTap)
    }

    private fun adopt(
        reply: CookReply,
        owner: String,
        project: UUID,
        me: String,
        names: Map<String, String>,
        canTap: Boolean,
    ): Boolean {
        // The account or the switch changed while we waited.
        if (owner != account() || !enabled()) return false
        val session = reply.sessionId
        val payload = reply.plan?.let(CookPayload::decode)
        val startedAt = reply.startedAt
        if (session == null || reply.endedAt != null || payload == null || startedAt == null) return false
        begin(
            CookSessionState(
                payload = payload,
                startedAt = startedAt,
                cooks = reply.cookIds,
                me = me.lowercase(),
                names = names,
                offProject = offProject(reply),
                projectId = project.toString().lowercase(),
                sessionId = session.lowercase(),
                canTap = canTap,
                events = reply.events,
                lastSeq = reply.events.maxOfOrNull { it.seq } ?: 0,
                anchor = CookAnchor(reply.now, clock()),
                expiresAt = reply.expiresAt,
            ),
        )
        return true
    }

    private fun offProject(reply: CookReply): Set<String> =
        reply.cooks.filter { !it.onProject }.mapNotNullTo(LinkedHashSet()) { it.id?.lowercase() }

    /** The project's names and this person's role, as the screen reads them from the list. */
    public fun update(
        names: Map<String, String>,
        canTap: Boolean,
    ) {
        ensureAccount()
        var state = state?.takeIf { it.isShared } ?: return
        val merged = state.names + names
        if (merged == state.names && canTap == state.canTap) return
        state = state.copy(names = merged, canTap = canTap)
        if (!canTap && state.queue.isNotEmpty()) {
            state = state.copy(queue = emptyList())
            current.value = current.value.copy(notice = CookingNotice.VIEWER_NOW)
        }
        show(state)
        save()
    }

    // Tapping

    /**
     * One tap. Nothing happens when it wouldn't change the step, so a double tap counts once. True when it set a timer
     * going: the moment to ask to send notifications.
     */
    public fun tap(
        kind: CookPlan.EventKind,
        step: String,
    ): Boolean {
        ensureAccount()
        val state = state?.takeIf { it.canTap } ?: return false
        val now = now
        val status =
            state
                .live(state.plan, now)
                .steps
                .firstOrNull { it.id == step }
                ?.status ?: return false
        if (!CookSessionState.allows(kind, status)) return false
        val id = UUID.randomUUID().toString()
        val at = state.stamp(step, now)
        show(
            if (state.isShared) {
                state.copy(queue = state.queue + CookQueuedTap(id, kind.wire, step, at, clock(), state.lastSeq))
            } else {
                state.copy(events = state.events + CookEvent(id, kind.wire, step, at, state.me))
            },
        )
        save()
        if (state.isShared) sync()
        return (kind == CookPlan.EventKind.STARTED || kind == CookPlan.EventKind.RESUMED) && state.isTimed(step)
    }

    /**
     * Pause, resume or done from a notification: the step [CookControl] picks, tapped. Null when there is nothing it would
     * change.
     */
    public fun control(
        action: CookControl.Action,
        named: String? = null,
    ): String? {
        ensureAccount()
        val state = state?.takeIf { it.canTap } ?: return null
        val live = state.live(state.plan, now)
        val step = CookControl.step(action, live.steps.map { it.id to it.status }, state.focus(live, null), named) ?: return null
        tap(action.kind, step)
        return step
    }

    /** Alone only: a shared plan's serving time is set for everyone when it starts. */
    public fun setServingTime(time: Long) {
        ensureAccount()
        val state = state?.takeIf { !it.isShared } ?: return
        show(state.copy(payload = state.payload.copy(serveAt = time)))
        save()
    }

    /** Alone only: how long a step's timer is, or a timer for a step without one. */
    public fun setTimer(
        step: String,
        minutes: Int,
    ) {
        ensureAccount()
        val state = state?.takeIf { !it.isShared } ?: return
        if (state.payload.steps.none { it.id == step }) return
        show(state.copy(payload = state.payload.timed(step, minutes)))
        save()
    }

    /**
     * Alone only: [step]'s timer from the start again at [minutes], for more time after it is up or another of the step's
     * times. True when it set a timer going, as [tap].
     */
    public fun restart(
        step: String,
        minutes: Int,
    ): Boolean {
        ensureAccount()
        val state = state?.takeIf { !it.isShared } ?: return false
        if (state.payload.steps.none { it.id == step }) return false
        show(state.copy(payload = state.payload.timed(step, minutes), events = state.events.filterNot { it.step == step }))
        return tap(CookPlan.EventKind.STARTED, step)
    }

    /** Alone only: the step on screen, kept for a cook without a schedule. */
    public fun show(step: String) {
        ensureAccount()
        val state = state?.takeIf { !it.isShared } ?: return
        show(state.copy(shown = step))
        save()
    }

    private fun CookPayload.timed(
        step: String,
        minutes: Int,
    ): CookPayload {
        val kept = minutes.coerceIn(1, CookPlan.MAX_MINUTES)
        return copy(steps = steps.map { if (it.id == step) it.copy(minutes = kept) else it })
    }

    // Syncing

    /** Sends what is queued and reads what others did. One at a time; a call made meanwhile runs again after. */
    public fun sync(): Job {
        syncing?.let {
            syncAgain = true
            return it
        }
        var finished = false
        val job =
            work.launch {
                try {
                    do {
                        syncAgain = false
                        syncOnce()
                    } while (syncAgain)
                } finally {
                    finished = true
                    syncing = null
                }
            }
        // A scope that runs it at once has finished by now.
        if (!finished) syncing = job
        return job
    }

    private suspend fun syncOnce() {
        ensureAccount()
        val sent = state ?: return
        val project = sent.projectId ?: return
        val session = sent.sessionId ?: return
        val owner = account()
        val batch = if (sent.canTap) sent.queue.take(BATCH) else emptyList()
        val read = clock()
        val reply =
            try {
                transport.sync(project, session, sent.lastSeq, CookingWire.events(batch) { read.secondsSince(it.clock) })
            } catch (refused: CookingRefused) {
                if (owner == account()) refused(refused.refusal, session, batch)
                return
            }
        // Ended, replaced or another account's while we waited.
        if (owner != account()) return
        val state = state?.takeIf { it.sessionId == session } ?: return
        if (reply.sessionId == null || reply.endedAt != null) {
            stop(CookingNotice.ENDED)
            return
        }
        val answered = batch.mapTo(HashSet()) { it.id }
        val held = state.events.mapTo(HashSet()) { it.id }
        val events = (state.events + reply.events.filter { held.add(it.id) }).sortedBy { it.seq }
        val next =
            state.copy(
                queue = state.queue.filterNot { it.id in answered },
                events = events,
                lastSeq = events.maxOfOrNull { it.seq } ?: 0,
                offProject = offProject(reply),
                anchor = CookAnchor(reply.now, clock()),
                expiresAt = reply.expiresAt ?: state.expiresAt,
            )
        current.value = current.value.copy(state = next, isOffline = false)
        if (next.queue.isNotEmpty() && next.canTap) syncAgain = true
        save()
    }

    private fun refused(
        refusal: CookRefusal,
        session: String,
        batch: List<CookQueuedTap>,
    ) {
        var state = state?.takeIf { it.sessionId == session } ?: return
        val notice: CookingNotice
        when (refusal) {
            CookRefusal.FORBIDDEN -> {
                stop(CookingNotice.REMOVED)
                return
            }
            CookRefusal.READ_ONLY -> {
                state = state.copy(queue = emptyList(), canTap = false)
                notice = CookingNotice.VIEWER_NOW
                // Once more, to read without them. Never again for a refused read, which would loop.
                if (batch.isNotEmpty()) syncAgain = true
            }
            CookRefusal.TOO_MANY, CookRefusal.INVALID, CookRefusal.NOT_A_PROJECT, CookRefusal.NOT_A_COOK -> {
                // These taps can never be stored: kept, they would block every later one.
                val dropped = batch.mapTo(HashSet()) { it.id }
                state = state.copy(queue = state.queue.filterNot { it.id in dropped })
                notice = CookingNotice.TAPS_LOST
            }
            CookRefusal.OFFLINE, CookRefusal.UNAVAILABLE -> {
                current.value = current.value.copy(isOffline = true)
                return
            }
        }
        current.value = current.value.copy(state = state, notice = notice)
        save()
    }

    // Ending

    /**
     * Ends the session: for everyone when it is shared and this person can edit. False when the server couldn't be told,
     * and nothing changed.
     */
    public suspend fun end(): Boolean {
        ensureAccount()
        val state = state ?: return true
        val project = state.projectId
        val session = state.sessionId
        if (state.canTap && project != null && session != null) {
            val owner = account()
            try {
                transport.end(project, session)
            } catch (refused: CookingRefused) {
                if (refused.refusal != CookRefusal.FORBIDDEN) {
                    if (owner == account()) current.value = current.value.copy(notice = CookingNotice.CANT_END)
                    return false
                }
            }
            if (owner != account() || this.state?.sessionId != session) return true
        }
        stop(null)
        return true
    }

    /** Stops on this phone only. */
    public fun leave() {
        ensureAccount()
        stop(null)
    }

    private fun stop(notice: CookingNotice?) {
        cancelAlerts()
        current.value = CookingSnapshot(notice = notice)
        store.delete(scope ?: account())
    }

    // Alerts

    private fun cancelAlerts() {
        store.alarms().ids.forEach(alerts::cancel)
        store.setAlarms(account(), emptySet())
    }

    /**
     * Makes the alarms set match the running timers. A timer that ran out with its alarm still waiting (an inexact one, or
     * the phone was off) is announced now rather than cancelled in silence. An alert's words come from the session kept
     * here, so they are there after the app was killed or the phone restarted.
     */
    public fun arm() {
        if (!enabled()) {
            cancelAlerts()
            return
        }
        val state = state
        val now = now
        val wanted = CookAlert.wanted(state, now)
        val keep = wanted.mapTo(LinkedHashSet()) { it.id }
        val ranOut =
            if (state == null || !state.canTap || state.isExpired(now)) {
                emptyMap()
            } else {
                state
                    .live(state.plan, now)
                    .steps
                    .filter { it.overdue && state.isTimed(it.id) }
                    .mapNotNull { CookAlert.of(state, it.id, 0) }
                    .associateBy { it.id }
            }
        for (id in store.alarms().ids) {
            if (id in keep) continue
            alerts.cancel(id)
            ranOut[id]?.let(alerts::post)
        }
        // Written first: a killed process must not leave an alarm nothing remembers.
        store.setAlarms(account(), keep)
        wanted.forEach { alerts.arm(it.id, it.seconds) }
    }

    public companion object {
        /** The id of the person cooking alone. */
        public const val ALONE: String = "me"
        private const val GUEST = "guest"
        private const val BATCH = 100
    }
}

package com.mwbm.clearlist.feature.inbox

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mwbm.clearlist.core.data.inbox.InboxAddedEvent
import com.mwbm.clearlist.core.data.inbox.InboxCalendarAdditions
import com.mwbm.clearlist.core.data.inbox.InboxCalendarPending
import com.mwbm.clearlist.core.featureslogic.CalendarDraft
import com.mwbm.clearlist.core.featureslogic.ClashFinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What adding to the calendar needs from the app, when the phone's calendar can be asked for (ARCHITECTURE A9). */
public class InboxCalendarSupport(
    public val additions: InboxCalendarAdditions,
    /** The signed-in account's scope. */
    public val account: () -> String,
    /** Calendar Scanning, its own choice: access given here must not start it. */
    public val scanning: () -> Boolean,
    public val setScanning: suspend (Boolean) -> Unit,
)

/** Something is there already or at the same time, and the person tapped without having seen it said. */
internal class InboxCalendarQuestion(
    val pending: InboxCalendarPending,
    val finding: ClashFinding,
)

/**
 * The calendar app's new-event screen for one choice's entries, one after another as the person comes back. It reports
 * nothing. With full calendar access the app looks for the one event that appeared, which can then be undone; without it,
 * all ClearList records is that the calendar was opened.
 */
internal class InboxCalendar(
    private val support: InboxCalendarSupport?,
    private val scope: CoroutineScope,
    /** False when there is no calendar app. */
    private val launch: (CalendarDraft) -> Boolean,
    /** The system's prompt for reading and writing the calendar. */
    private val ask: () -> Unit,
    private val finished: suspend (String, Boolean) -> Unit,
) {
    var noApp by mutableStateOf(false)
    var question by mutableStateOf<InboxCalendarQuestion?>(null)
        private set

    /** Bumped when the calendar or what is kept may have changed, so lines are read again. */
    var revision by mutableIntStateOf(0)
        private set

    private val onScreen = HashMap<String, String>()
    private val tappedOn = HashMap<String, String>()

    /** Without [support] the queue lives here, and nothing is looked up. */
    private var memory: InboxCalendarPending? = null
    private var starting = false

    val canAsk: Boolean get() = support != null

    private fun load(): InboxCalendarPending? = if (support == null) memory else support.additions.pending(support.account())

    private fun save(pending: InboxCalendarPending?) {
        if (support == null) memory = pending else support.additions.setPending(support.account(), pending)
    }

    fun refresh() {
        revision++
    }

    suspend fun check(drafts: List<CalendarDraft>): ClashFinding? = support?.additions?.check(drafts)

    /** The line under [action] says [finding]. */
    fun shown(
        action: String,
        finding: ClashFinding?,
    ) {
        val words = InboxCalendarAdditions.shownAs(finding)
        if (words == null) onScreen.remove(action) else onScreen[action] = words
    }

    /** A button that may lead to the calendar was tapped: what had been said by then is what the person saw. */
    fun tapped(action: String) {
        val words = onScreen[action]
        if (words == null) tappedOn.remove(action) else tappedOn[action] = words
    }

    fun show(
        action: String,
        drafts: List<CalendarDraft>,
    ) {
        if (drafts.isEmpty() || starting) return
        val pending = InboxCalendarPending(action, drafts, seen = tappedOn.remove(action))
        if (support == null) {
            open(pending, first = true, latest = null)
            return
        }
        starting = true
        scope.launch {
            try {
                val calendar = support.additions.calendar
                if (!calendar.canWrite() && !support.additions.hasAsked) {
                    // Access given here must not start Calendar Scanning, which is on until someone turns it off.
                    val restores = !calendar.canRead() && support.scanning()
                    if (restores) support.setScanning(false)
                    save(pending.copy(restoresScanning = restores))
                    support.additions.hasAsked = true
                    ask()
                } else {
                    proceed(pending)
                }
            } finally {
                starting = false
            }
        }
    }

    /** The prompt closed, whatever the answer. */
    fun permissionAnswered() {
        val support = support ?: return
        val pending = load() ?: return
        scope.launch {
            if (pending.restoresScanning && !support.additions.calendar.canRead()) support.setScanning(true)
            revision++
            proceed(pending.copy(restoresScanning = false))
        }
    }

    private suspend fun proceed(pending: InboxCalendarPending) {
        val finding = check(pending.drafts)
        if (finding != null && InboxCalendarAdditions.shownAs(finding) != pending.seen) {
            save(pending)
            question = InboxCalendarQuestion(pending, finding)
        } else {
            openFirst(pending)
        }
    }

    fun addAnyway() {
        val asked = question ?: return
        question = null
        scope.launch { openFirst(asked.pending) }
    }

    fun dontAdd() {
        question = null
        save(null)
    }

    private suspend fun openFirst(pending: InboxCalendarPending) = open(pending, first = true, latest = latest())

    /** The mark to compare with afterwards, only where Undo could follow. */
    private suspend fun latest(): Long? =
        support
            ?.additions
            ?.calendar
            ?.takeIf { it.canWrite() }
            ?.latestEventId()

    private fun open(
        pending: InboxCalendarPending,
        first: Boolean,
        latest: Long?,
    ) {
        save(pending.copy(latestBefore = latest))
        val opened = launch(pending.drafts[pending.index])
        if (!opened) save(null)
        if (first) {
            noApp = !opened
            scope.launch { finished(pending.action, opened) }
        }
    }

    /** The calendar app closed: whether one event appeared, then the next entry. */
    fun editorClosed() {
        val pending = load() ?: return
        if (support == null) {
            next(pending, null)
            return
        }
        scope.launch {
            val account = support.account()
            pending.latestBefore?.let { before ->
                support.additions.identify(account, pending.action, pending.index, pending.drafts[pending.index], before) {
                    support.account() == account && support.additions.pending(account) != null
                }
            }
            revision++
            // Signed out meanwhile: nothing is left to open.
            if (support.account() != account || load() == null) return@launch
            if (pending.index + 1 < pending.drafts.size) next(pending, latest()) else save(null)
        }
    }

    private fun next(
        pending: InboxCalendarPending,
        latest: Long?,
    ) {
        if (pending.index + 1 < pending.drafts.size) {
            open(pending.copy(index = pending.index + 1), first = false, latest = latest)
        } else {
            save(null)
        }
    }

    fun added(action: String): List<InboxAddedEvent> = support?.additions?.added(support.account(), action).orEmpty()
}

package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.data.PhoneCalendar
import com.mwbm.clearlist.core.data.PhoneEvent
import com.mwbm.clearlist.core.data.PhoneEventLookup
import com.mwbm.clearlist.core.featureslogic.CalendarClash
import com.mwbm.clearlist.core.featureslogic.CalendarDraft
import com.mwbm.clearlist.core.featureslogic.ClashDraft
import com.mwbm.clearlist.core.featureslogic.ClashEvent
import com.mwbm.clearlist.core.featureslogic.ClashFinding
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

// Adding to the phone's calendar with full access (ARCHITECTURE A9): what is there already, which event the calendar app
// saved, and Undo for that one event. What is kept stays in the sync preferences, which no backup carries, per account,
// and goes with the inbox's other device data ([removeAccountNotes]).

/** The event one capture's entry made, with its name and times as saved. */
@Serializable
public data class InboxAddedEvent(
    /** Which of the action's entries (`InboxStore.calendarDrafts`). */
    val index: Int,
    val eventId: Long,
    val title: String,
    val start: Long,
    val end: Long,
    val allDay: Boolean,
    /**
     * It has the draft's name and start. When only one of them agrees, it was edited while it was added, or it is another
     * event that arrived just then: Undo asks first.
     */
    val sure: Boolean = true,
)

/** The entries being opened, written down so the app can be recreated while a prompt or the calendar app is in front. */
@Serializable
public data class InboxCalendarPending(
    val action: String,
    val drafts: List<CalendarDraft>,
    val index: Int = 0,
    /** The highest event id before the calendar app opened; null when the app couldn't look. */
    val latestBefore: Long? = null,
    /** Calendar Scanning was switched off while asking, and is switched back if the answer is no. */
    val restoresScanning: Boolean = false,
    /** What the person had been shown when they tapped ([InboxCalendarAdditions.shownAs]). */
    val seen: String? = null,
)

/** What became of taking one added event back. */
public sealed interface InboxCalendarUndo {
    public data object Removed : InboxCalendarUndo

    public data object Gone : InboxCalendarUndo

    /** It repeats: removing it would reach further than what ClearList added. */
    public data object Repeats : InboxCalendarUndo

    /** Others are invited: the same. */
    public data object HasGuests : InboxCalendarUndo

    /** Changed since it was added, or not surely the one added: asked about first, by its name. */
    public data class Changed(
        val title: String,
    ) : InboxCalendarUndo

    public data object NoAccess : InboxCalendarUndo

    public data object Failed : InboxCalendarUndo

    /** Changed, and the person chose to keep it. */
    public data object Left : InboxCalendarUndo

    /** One may be there that this phone never found: no access, or another device added it. Said again, as the card did before. */
    public data object Stays : InboxCalendarUndo
}

/** Changed entries an Undo found, asked about one at a time. */
public data class InboxCalendarAsk(
    /** The action's id, in lower case. */
    val action: String,
    val events: List<InboxAddedEvent>,
    /** As they are named now. */
    val titles: List<String>,
)

public class InboxCalendarAdditions(
    public val calendar: PhoneCalendar,
    private val prefs: PreferenceStore,
    /** A calendar app may still be saving as it closes. */
    private val wait: suspend () -> Unit = { delay(SAVE_WAIT_MILLIS) },
) {
    /** Whether the system's prompt has been shown: it is asked once, on a tap. */
    public var hasAsked: Boolean
        get() = prefs.getString(ASKED) != null
        set(value) = if (value) prefs.putString(ASKED, "1") else prefs.remove(ASKED)

    /** What the calendar holds at the time of each draft, or null for nothing to say (or no access). */
    public suspend fun check(drafts: List<CalendarDraft>): ClashFinding? {
        var already: ClashEvent? = null
        val clashes = LinkedHashMap<String, ClashEvent>()
        for (draft in drafts) {
            val to = if (draft.allDay) draft.androidBegin + DAY else draft.androidEnd
            val events = calendar.overlapping(draft.androidBegin, to) ?: return null
            val found =
                CalendarClash.check(
                    ClashDraft(draft.title, draft.androidBegin, draft.androidEnd, draft.allDay),
                    events.map { it.clash() },
                )
            already = already ?: found.already
            found.clashes.forEach { clashes[it.id + "@" + it.start] = it }
        }
        val ordered = clashes.values.sortedWith(compareBy<ClashEvent> { it.start }.thenBy { it.title }.thenBy { it.id })
        return ClashFinding(already, ordered.take(CalendarClash.MOST)).takeUnless { it.isEmpty }
    }

    /**
     * The one event made since [latestBefore] with the draft's name or start, remembered beside [action]. None or several:
     * nothing is kept, so there is no Undo.
     */
    public suspend fun identify(
        account: String,
        action: String,
        index: Int,
        draft: CalendarDraft,
        latestBefore: Long,
        stillThere: () -> Boolean = { true },
    ): InboxAddedEvent? {
        var found = calendar.addedSince(latestBefore, draft.title, draft.androidBegin) ?: return null
        if (found.isEmpty()) {
            wait()
            found = calendar.addedSince(latestBefore, draft.title, draft.androidBegin) ?: return null
        }
        val event = found.singleOrNull() ?: return null
        if (!stillThere()) return null
        val sure = event.title.trim() == draft.title.trim() && event.start == draft.androidBegin
        val added = InboxAddedEvent(index, event.id, event.title, event.start, event.end, event.allDay, sure)
        keep(account, action, added(account, action).filterNot { it.index == index } + added)
        return added
    }

    /** Removes [added] and nothing else. [evenIfChanged]: the person said to remove it although it has changed. */
    public suspend fun remove(
        added: InboxAddedEvent,
        evenIfChanged: Boolean = false,
    ): InboxCalendarUndo {
        if (!calendar.canWrite()) return InboxCalendarUndo.NoAccess
        val event =
            when (val found = calendar.event(added.eventId)) {
                PhoneEventLookup.NoAccess -> return InboxCalendarUndo.NoAccess
                PhoneEventLookup.Gone -> return InboxCalendarUndo.Gone
                is PhoneEventLookup.Found -> found.event
            }
        if (event.repeats) return InboxCalendarUndo.Repeats
        if (event.hasGuests) return InboxCalendarUndo.HasGuests
        val changed =
            !added.sure ||
                event.title != added.title ||
                event.start != added.start ||
                event.end != added.end ||
                event.allDay != added.allDay
        if (changed && !evenIfChanged) return InboxCalendarUndo.Changed(event.title)
        return when (calendar.remove(added.eventId)) {
            null -> InboxCalendarUndo.NoAccess
            false -> InboxCalendarUndo.Failed
            true -> InboxCalendarUndo.Removed
        }
    }

    /**
     * Undo of [action]: each event kept for it, by [remove]. What is left to ask about (changed since) stays kept;
     * the rest is forgotten, removed or not.
     */
    public suspend fun takeBack(
        account: String,
        action: String,
    ): List<Pair<InboxAddedEvent, InboxCalendarUndo>> {
        val results = added(account, action).map { it to remove(it) }
        if (results.isNotEmpty()) keep(account, action, results.filter { it.second is InboxCalendarUndo.Changed }.map { it.first })
        return results
    }

    /** The events kept for [action], in the order of its entries. */
    public fun added(
        account: String,
        action: String,
    ): List<InboxAddedEvent> = all(account)[action.lowercase()].orEmpty()

    public fun keep(
        account: String,
        action: String,
        events: List<InboxAddedEvent>,
    ) {
        val rest = all(account) - action.lowercase()
        val next = if (events.isEmpty()) rest else rest + (action.lowercase() to events.sortedBy { it.index })
        if (next.isEmpty()) {
            prefs.remove(addedKey(account))
        } else {
            prefs.putString(addedKey(account), Json.encodeToString(ADDED, next))
        }
    }

    private fun all(account: String): Map<String, List<InboxAddedEvent>> =
        prefs.getString(addedKey(account))?.let { runCatching { Json.decodeFromString(ADDED, it) }.getOrNull() } ?: emptyMap()

    public fun pending(account: String): InboxCalendarPending? =
        prefs.getString(pendingKey(account))?.let {
            runCatching { Json.decodeFromString(InboxCalendarPending.serializer(), it) }.getOrNull()
        }

    public fun setPending(
        account: String,
        pending: InboxCalendarPending?,
    ) {
        if (pending == null) {
            prefs.remove(pendingKey(account))
        } else {
            prefs.putString(pendingKey(account), Json.encodeToString(InboxCalendarPending.serializer(), pending))
        }
    }

    public companion object {
        private const val DAY = 86_400L
        private const val SAVE_WAIT_MILLIS = 1_000L

        /** The device's, not an account's: the system's answer is for the whole app. */
        private const val ASKED = "clearlist.calendarAccessAsked"
        private val ADDED = MapSerializer(String.serializer(), ListSerializer(InboxAddedEvent.serializer()))

        private fun addedKey(account: String) = "clearlist.inbox.calendarAdded.$account"

        private fun pendingKey(account: String) = "clearlist.inbox.calendarPending.$account"

        /** A finding as one string, to tell whether it is what was on screen. */
        public fun shownAs(finding: ClashFinding?): String? =
            finding?.let { found -> "${found.already?.id}|" + found.clashes.joinToString(",") { "${it.id}@${it.start}" } }

        /** Sign-out, account deletion, Delete Smart Inbox Data and consent withdrawal. */
        public fun removeAll(
            account: String,
            prefs: PreferenceStore,
        ) {
            prefs.remove(addedKey(account))
            prefs.remove(pendingKey(account))
        }

        private fun PhoneEvent.clash() = ClashEvent(id.toString(), title, start, end, allDay, busy, declined, cancelled)
    }
}

package com.mwbm.clearlist.feature.inbox

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mwbm.clearlist.core.data.FakePhoneCalendar
import com.mwbm.clearlist.core.data.PhoneEvent
import com.mwbm.clearlist.core.data.inbox.InboxCalendarAdditions
import com.mwbm.clearlist.core.data.inbox.InboxCalendarAsk
import com.mwbm.clearlist.core.data.inbox.InboxCalendarUndo
import com.mwbm.clearlist.core.data.inbox.InboxChoiceOutcome
import com.mwbm.clearlist.core.data.inbox.InboxDecisionOutcome
import com.mwbm.clearlist.core.data.inbox.InboxStoreState
import com.mwbm.clearlist.core.featureslogic.CalendarDraft
import com.mwbm.clearlist.core.featureslogic.CalendarDraftInput
import com.mwbm.clearlist.core.featureslogic.ShapeCalendar
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore

/** The made-up concert with a phone calendar behind it: [calendar] is what the phone holds and what access it gives. */
class CalendarHost(
    val calendar: FakePhoneCalendar = FakePhoneCalendar(),
    drafts: List<CalendarDraft> = listOf(draft()),
    private val base: ChoosingHost = ChoosingHost(outcome = InboxChoiceOutcome.Done(drafts), drafts = drafts),
) : InboxHost by base {
    val prefs = InMemoryPreferenceStore()
    val additions = InboxCalendarAdditions(calendar, prefs) {}
    var scanning = true
    val finished = ArrayList<Boolean>()

    override val calendarSupport = InboxCalendarSupport(additions, { "alice" }, { scanning }, { scanning = it })

    /** The sheet's state, where an Undo writes what it did, as the store does (InboxCalendarStoreTest holds the store to it). */
    var state by mutableStateOf(InboxStoreState())

    override suspend fun undo(action: InboxActionRow): InboxDecisionOutcome {
        val results = additions.takeBack("alice", action.id.lowercase())
        state =
            state.copy(
                calendarNotes = mapOf(action.id.lowercase() to results.map { it.second }),
                calendarAsk =
                    results
                        .filter { it.second is InboxCalendarUndo.Changed }
                        .takeIf { it.isNotEmpty() }
                        ?.let { changed ->
                            InboxCalendarAsk(
                                action.id.lowercase(),
                                changed.map { it.first },
                                changed.map { (it.second as InboxCalendarUndo.Changed).title },
                            )
                        },
            )
        return InboxDecisionOutcome.Done(action)
    }

    override suspend fun answerCalendarAsk(remove: Boolean) {
        val ask = state.calendarAsk ?: return
        val added = ask.events.first()
        val result = if (remove) additions.remove(added, evenIfChanged = true) else InboxCalendarUndo.Left
        additions.keep("alice", ask.action, emptyList())
        state = state.copy(calendarNotes = mapOf(ask.action to listOf(result)), calendarAsk = null)
    }

    override suspend fun calendarFinished(
        actionId: String,
        opened: Boolean,
    ) {
        finished += opened
    }

    /** [base] as the sheet has it now: an Undo leaves the capture "undone", with what it did in the calendar. */
    fun now(base: InboxStoreState): InboxStoreState {
        val rows =
            if (state.calendarNotes.isEmpty()) {
                base.rows
            } else {
                base.rows.map { row -> row.copy(actions = row.actions.map { it.copy(state = "undone") }) }
            }
        return base.copy(rows = rows, calendarNotes = state.calendarNotes, calendarAsk = state.calendarAsk)
    }

    companion object {
        fun draft(title: String = "The Lanterns"): CalendarDraft =
            CalendarDraft.make(
                CalendarDraftInput(
                    ShapeCalendar(title, "2027-03-12", "19:30", "UTC", null, null, null, allDay = false, place = null, endKnown = false),
                    deviceZone = "UTC",
                ),
            )!!

        /** An event [minutes] after the concert starts. */
        fun event(
            id: Long,
            title: String = "The Lanterns",
            minutes: Long = 0,
        ): PhoneEvent {
            val start = draft().androidBegin + minutes * 60
            return PhoneEvent(id, title, start, start + 3600, allDay = false)
        }
    }
}

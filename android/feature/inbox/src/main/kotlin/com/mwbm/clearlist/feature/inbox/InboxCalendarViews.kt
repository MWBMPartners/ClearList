package com.mwbm.clearlist.feature.inbox

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.mwbm.clearlist.core.data.inbox.InboxCalendarAsk
import com.mwbm.clearlist.core.data.inbox.InboxCalendarUndo
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.CalendarDraft
import com.mwbm.clearlist.core.featureslogic.ClashFinding
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import com.mwbm.clearlist.core.platform.calendarInsertIntent
import kotlinx.coroutines.launch
import java.util.Date

public fun inboxCalendarClashTag(id: String): String = "inbox-calendar-clash-$id"

public fun inboxCalendarNoteTag(id: String): String = "inbox-calendar-note-$id"

public const val INBOX_CALENDAR_ADD_ANYWAY_TAG: String = "inbox-calendar-add-anyway"
public const val INBOX_CALENDAR_DONT_ADD_TAG: String = "inbox-calendar-dont-add"
public const val INBOX_CALENDAR_REMOVE_TAG: String = "inbox-calendar-remove"
public const val INBOX_CALENDAR_KEEP_TAG: String = "inbox-calendar-keep"

/** The sheet's one [InboxCalendar], with the system's screens it opens and the questions it asks. */
@Composable
internal fun rememberInboxCalendar(host: InboxHost): InboxCalendar {
    val scope = rememberCoroutineScope()
    val holder = remember(host) { arrayOfNulls<InboxCalendar>(1) }
    val editor = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { holder[0]?.editorClosed() }
    val access =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { holder[0]?.permissionAnswered() }
    val calendar =
        remember(host) {
            InboxCalendar(
                host.calendarSupport,
                scope,
                launch = { draft ->
                    try {
                        editor.launch(calendarInsertIntent(draft))
                        true
                    } catch (_: ActivityNotFoundException) {
                        false
                    }
                },
                ask = { access.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)) },
                finished = host::calendarFinished,
            ).also { holder[0] = it }
        }
    // Coming back from the calendar app or the phone's settings: what is there may have changed.
    LifecycleResumeEffect(calendar) {
        calendar.refresh()
        onPauseOrDispose {}
    }
    InboxCalendarDialogs(calendar)
    return calendar
}

@Composable
private fun InboxCalendarDialogs(calendar: InboxCalendar) {
    val context = LocalContext.current
    calendar.question?.let { asked ->
        AlertDialog(
            onDismissRequest = calendar::dontAdd,
            title = { Text(stringResource(R.string.inbox_calendar_question_title)) },
            text = { Text(clashLines(context, asked.finding).joinToString("\n")) },
            confirmButton = {
                TextButton(calendar::addAnyway, Modifier.testTag(INBOX_CALENDAR_ADD_ANYWAY_TAG)) {
                    Text(stringResource(R.string.inbox_calendar_add_anyway))
                }
            },
            dismissButton = {
                TextButton(calendar::dontAdd, Modifier.testTag(INBOX_CALENDAR_DONT_ADD_TAG)) {
                    Text(stringResource(R.string.inbox_calendar_dont_add))
                }
            },
        )
    }
}

/** An Undo found an entry the person changed since: remove it, or keep it. */
@Composable
internal fun InboxCalendarAskDialog(
    ask: InboxCalendarAsk?,
    answer: suspend (Boolean) -> Unit,
) {
    if (ask == null) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { scope.launch { answer(false) } },
        title = { Text(stringResource(R.string.inbox_calendar_changed_title)) },
        text = {
            Text(
                stringResource(
                    R.string.inbox_calendar_changed,
                    ask.titles
                        .firstOrNull()
                        .orEmpty()
                        .ifBlank { noTitle(context) },
                ),
            )
        },
        confirmButton = {
            TextButton({ scope.launch { answer(true) } }, Modifier.testTag(INBOX_CALENDAR_REMOVE_TAG)) {
                Text(stringResource(R.string.inbox_calendar_remove))
            }
        },
        dismissButton = {
            TextButton({ scope.launch { answer(false) } }, Modifier.testTag(INBOX_CALENDAR_KEEP_TAG)) {
                Text(stringResource(R.string.inbox_calendar_keep))
            }
        },
    )
}

private fun noTitle(context: Context): String = context.getString(R.string.inbox_calendar_no_title)

/** "Already in your calendar", and "At the same time: Swimming, 10:30", each where it applies. */
internal fun clashLines(
    context: Context,
    finding: ClashFinding,
): List<String> {
    val time = DateFormat.getTimeFormat(context)
    val already = finding.already?.let { context.getString(R.string.inbox_calendar_already) }
    val clashes =
        finding.clashes.takeIf { it.isNotEmpty() }?.let { events ->
            val named =
                events.joinToString("; ") {
                    context.getString(
                        R.string.inbox_calendar_clash_event,
                        it.title.ifBlank { noTitle(context) },
                        time.format(Date(it.start * 1000)),
                    )
                }
            context.getString(R.string.inbox_calendar_same_time, named)
        }
    return listOfNotNull(already, clashes)
}

/** The line on a calendar suggestion, when access was already given. It only says; it never blocks. */
@Composable
internal fun InboxCalendarClashLine(
    action: InboxActionRow,
    calendar: InboxCalendar,
    drafts: () -> List<CalendarDraft>,
) {
    if (!calendar.canAsk) return
    val context = LocalContext.current
    val finding by produceState<ClashFinding?>(null, action.id, action.version, calendar.revision) {
        value = calendar.check(drafts())
        calendar.shown(action.id, value)
    }
    val found = finding ?: return
    val colors = ClearlistTheme.colors
    Column(
        Modifier.semantics(mergeDescendants = true) {}.testTag(inboxCalendarClashTag(action.id.lowercase())),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (line in clashLines(context, found)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Symbol("exclamationmark.triangle", 15f, colors.text)
                BasicText(line, Modifier.weight(1f, fill = false), style = appText(13f, colors.text))
            }
        }
    }
}

/** What an Undo did in the calendar, each thing said once. Null for nothing to say. */
internal fun calendarUndone(
    context: Context,
    results: List<InboxCalendarUndo>,
): String? =
    results
        .mapNotNull { result ->
            when (result) {
                InboxCalendarUndo.Removed -> R.string.inbox_calendar_removed
                InboxCalendarUndo.Gone -> R.string.inbox_calendar_gone
                InboxCalendarUndo.Repeats -> R.string.inbox_calendar_repeats
                InboxCalendarUndo.HasGuests -> R.string.inbox_calendar_guests
                InboxCalendarUndo.NoAccess -> R.string.inbox_calendar_no_access
                InboxCalendarUndo.Failed -> R.string.inbox_calendar_remove_failed
                InboxCalendarUndo.Left -> R.string.inbox_calendar_left
                InboxCalendarUndo.Stays -> R.string.inbox_calendar_stays
                // Asked in a dialog.
                is InboxCalendarUndo.Changed -> null
            }
        }.map(context::getString)
        .distinct()
        .joinToString(" ")
        .ifEmpty { null }

@Composable
internal fun InboxCalendarNote(
    action: String,
    results: List<InboxCalendarUndo>,
) {
    val words = calendarUndone(LocalContext.current, results) ?: return
    BasicText(
        words,
        Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag(inboxCalendarNoteTag(action.lowercase())),
        style = appText(13f, ClearlistTheme.colors.text),
    )
}

package com.mwbm.clearlist.feature.inbox

import android.content.Context
import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.inbox.InboxFiledNote
import com.mwbm.clearlist.core.data.inbox.InboxFiledNotice
import com.mwbm.clearlist.core.data.inbox.InboxFiledPlace
import com.mwbm.clearlist.core.data.inbox.InboxStore
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.styledCard
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

// "Added to <place> · Undo" after the Smart Inbox files something (ClearList V2 G8; iOS ViewsInboxFiledNotice.swift), on the
// screen the person is on: over the app, and inside the inbox while its sheet covers it. It is read by TalkBack and stays
// long enough to use.

private const val NOTICE_MILLIS = 10_000
private const val TOUCH_EXPLORATION_MILLIS = 60_000

/** Ten seconds, a minute with TalkBack, or longer where the person has asked the system for more time. */
private fun noticeMillis(context: Context): Long {
    val manager = context.getSystemService(AccessibilityManager::class.java)
    var millis = if (manager?.isTouchExplorationEnabled == true) TOUCH_EXPLORATION_MILLIS else NOTICE_MILLIS
    if (manager != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val flags = AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS
        millis = maxOf(millis, manager.getRecommendedTimeoutMillis(millis, flags))
    }
    return millis.toLong()
}

/** The notice's words: where it went, or what became of Undo. */
@Composable
private fun filedText(notice: InboxFiledNotice): String =
    when (val note = notice.note) {
        null -> {
            val place =
                when (val place = notice.place) {
                    is InboxFiledPlace.Named -> place.name
                    InboxFiledPlace.Receipts -> stringResource(R.string.inbox_filed_receipts)
                    InboxFiledPlace.Recipes -> stringResource(R.string.inbox_filed_recipes)
                    InboxFiledPlace.Bills -> stringResource(R.string.inbox_filed_bills)
                }
            stringResource(R.string.inbox_filed_added, place)
        }
        InboxFiledNote.ValuesChanged -> stringResource(R.string.item_action_values_changed)
        InboxFiledNote.Undone -> stringResource(R.string.inbox_filed_undone)
        is InboxFiledNote.Kept -> InboxSheetModel.keptNote(note.count)
        is InboxFiledNote.Failed -> InboxSheetModel.message(note.outcome) ?: stringResource(R.string.inbox_filed_undone)
    }

@Composable
internal fun InboxFiledNoticeBar(
    notice: InboxFiledNotice,
    undo: suspend () -> Unit,
    dismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    val text = listOfNotNull(filedText(notice), calendarUndone(context, notice.calendar)).joinToString(" ")
    val spoken = if (notice.canUndo) stringResource(R.string.inbox_filed_undo_available, text) else text
    // The time runs only while this copy is the one on show, and waits while the calendar's screen covers the app.
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(notice.serial, owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(noticeMillis(context))
            dismiss()
        }
    }
    val shape = ClearlistTheme.metrics.cardRadius
    Row(
        modifier
            .padding(horizontal = 16.dp)
            .widthIn(max = 600.dp)
            .fillMaxWidth()
            .shadow(
                8.dp,
                androidx.compose.foundation.shape
                    .RoundedCornerShape(shape),
            ).styledCard()
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .testTag("inbox-filed"),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            text,
            Modifier.weight(1f).semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = spoken
            },
            style = appText(15f, colors.text, FontWeight.SemiBold),
        )
        if (notice.canUndo) {
            Box(
                Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .clickable(enabled = !working, role = Role.Button) {
                        scope.launch {
                            working = true
                            undo()
                            working = false
                        }
                    }.testTag("inbox-filed-undo"),
                contentAlignment = Alignment.Center,
            ) { BasicText(stringResource(R.string.inbox_undo), style = appText(15f, colors.accent, FontWeight.SemiBold)) }
        }
        val close = stringResource(R.string.inbox_filed_close)
        Box(
            Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = dismiss)
                .semantics { contentDescription = close }
                .testTag("inbox-filed-close"),
            contentAlignment = Alignment.Center,
        ) { Symbol("xmark", 15f, colors.textSecondary) }
    }
}

@HiltViewModel
public class InboxFiledViewModel
    @Inject
    constructor(
        private val store: InboxStore,
    ) : ViewModel() {
        internal val state = store.state

        internal fun dismiss() = store.dismissFiled()

        // Kept going if the notice leaves the screen part way.
        internal suspend fun undo() = viewModelScope.launch { store.undoFiled() }.join()

        internal suspend fun answerCalendarAsk(remove: Boolean) = viewModelScope.launch { store.answerCalendarAsk(remove) }.join()
    }

/** The app's copy of the notice, waiting while the inbox sheet shows its own. */
@Composable
public fun InboxFiledNoticeHost(
    modifier: Modifier = Modifier,
    viewModel: InboxFiledViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    if (!state.sheetOpen) InboxCalendarAskDialog(state.calendarAsk, viewModel::answerCalendarAsk)
    val notice = state.filed?.takeIf { !state.sheetOpen } ?: return
    InboxFiledNoticeBar(notice, viewModel::undo, viewModel::dismiss, modifier)
}

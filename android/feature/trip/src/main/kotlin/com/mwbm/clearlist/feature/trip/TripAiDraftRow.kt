package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.mwbm.clearlist.core.data.TripAiAction
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.featureslogic.TripAiDecisions
import com.mwbm.clearlist.core.featureslogic.TripAiEditForm
import com.mwbm.clearlist.core.network.TripAiChanges
import com.mwbm.clearlist.core.network.TripAiError
import com.mwbm.clearlist.core.network.TripAiItem
import com.mwbm.clearlist.core.network.TripAiSuggestion
import com.mwbm.clearlist.core.network.TripAiTaxonomy
import com.mwbm.clearlist.core.network.TripAiVote
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.util.UUID

// A draft with everything it needs to act, and a day's actions (AI trips A2; iOS ViewsTripAIDraftCard.swift `TripAIDraftRow`,
// `TripAIDayActions`, `TripAIVisibility`). The decisions are answered by [TripAiResult]: a `checks_required` is put to the person
// ("Accept Anyway") and the same request goes again acknowledged; a refusal is said in an alert (a conflict names each draft)
// and the store has read the state again.
//
// THE QUESTIONS LIVE ABOVE THE LIST. The edit sheet, "Accept Anyway" and the refusal alert are [TripAiController]'s state, drawn once by
// [TripAiDialogs] over the whole trip screen, so a card scrolled out of the agenda's lazy list (or moved by the next poll) doesn't lose
// the question it asked.
//
// NOTHING HERE READS A LIST'S SCROLL STATE. The agenda's All view steers its add bar by the day in view; the rows below take the
// state and the controller and nothing else, and the agenda works out their placement once per change of its inputs (never per scroll),
// so a card growing taller or sitting at a pinned header can't feed the scroll back into the placement.

/** The trip screen's AI decisions: what has been asked of the person and not yet answered. */
@Stable
internal class TripAiController(
    private val ai: TripAiActions,
    private val scope: CoroutineScope,
) {
    /** The draft whose edit sheet is open. */
    var editing by mutableStateOf<UUID?>(null)

    /** The request waiting on "Accept Anyway": sent again with `acknowledgeChecks: true` after a yes. */
    var confirm by mutableStateOf<TripAiAction?>(null)

    /** The refusal being told. */
    var failure by mutableStateOf<TripAiError?>(null)

    /** Sends [action]: `checks_required` asks, a refusal is told, anything else is the store's to show. */
    fun send(action: TripAiAction) {
        scope.launch { settle(ai.perform(action)) }
    }

    private fun settle(result: TripAiResult) {
        when (result) {
            is TripAiResult.ChecksRequired -> confirm = result.action
            is TripAiResult.Failed -> failure = result.error
            TripAiResult.Done, TripAiResult.Skipped -> Unit
        }
    }

    /** Accept on a draft: a draft that needs checking asks first, before anything is sent. */
    fun accept(draft: TripAiSuggestion) {
        val action = TripAiAction.Accept(listOf(TripAiItem(draft.id, draft.revision)), false)
        if (TripAiDecisions.needsChecking(listOf(draft))) confirm = action else send(action)
    }

    fun discard(draft: TripAiSuggestion): Unit = send(TripAiAction.Discard(listOf(TripAiItem(draft.id, draft.revision))))

    fun restore(draft: TripAiSuggestion): Unit = send(TripAiAction.Restore(draft.id, draft.revision))

    fun poll(draft: TripAiSuggestion): Unit = send(TripAiAction.Poll(draft.id, draft.revision, !draft.pollOpen))

    fun vote(
        draft: TripAiSuggestion,
        value: TripAiVote?,
    ): Unit = send(TripAiAction.Vote(draft.id, draft.revision, value))

    /** Accept Day: the day's drafts, at most the server's 24; asks first when one needs checking. */
    fun acceptDay(live: List<TripAiSuggestion>) {
        val action = TripAiAction.Accept(TripAiDecisions.items(live, TripAiTaxonomy.MAX_ACCEPT_BATCH), false)
        if (TripAiDecisions.needsChecking(live)) confirm = action else send(action)
    }

    /** Discard Remaining: at most the server's 50. */
    fun discardRemaining(live: List<TripAiSuggestion>): Unit =
        send(TripAiAction.Discard(TripAiDecisions.items(live, TripAiTaxonomy.MAX_DISCARD_BATCH)))

    /** Undo Discard: each discarded draft of the day, one by one, each with the revision seen; a refusal stops the rest and is told. */
    fun restoreAll(discarded: List<TripAiSuggestion>) {
        scope.launch {
            for (draft in discarded) {
                val result = ai.perform(TripAiAction.Restore(draft.id, draft.revision))
                settle(result)
                if (result is TripAiResult.Failed) break
            }
        }
    }

    /** The edit sheet's Save: true once the sheet is done (taken, or asking to confirm: the question follows it). */
    suspend fun edit(
        draft: TripAiSuggestion,
        changes: TripAiChanges,
    ): Boolean {
        val result = ai.perform(TripAiAction.Edit(draft.id, draft.revision, changes, false))
        settle(result)
        return result is TripAiResult.Done || result is TripAiResult.ChecksRequired
    }

    /** "Accept Anyway": the same request again, acknowledged. */
    fun acceptAnyway() {
        val action = confirm ?: return
        confirm = null
        send(action.acknowledgingChecks)
    }

    fun cancelConfirm() {
        confirm = null
    }
}

internal val LocalTripAi = compositionLocalOf<TripAiController?> { null }

/** A refusal in words: a conflict names each draft it can't take, with its reason (iOS `failureMessage`). */
internal fun failureMessage(
    error: TripAiError,
    drafts: List<TripAiSuggestion>,
): String = if (error is TripAiError.Conflict) TripAiDecisions.conflictMessage(error.conflicts, drafts) else error.message

/**
 * While a trip screen shows (and the app is in the foreground) its AI state is read once and then polled (one poller per trip however
 * many screens ask; iOS `TripAIVisibility`). The lifecycle's resumed state is the foreground; leaving the composition ends it.
 */
@Composable
internal fun TripAiVisibility(ai: TripAiActions) {
    LifecycleResumeEffect(ai) {
        ai.begin()
        onPauseOrDispose { ai.end() }
    }
}

/** A draft on a stop's agenda, Ideas or day page. */
@Composable
internal fun TripAiDraftRow(
    draft: TripAiSuggestion,
    state: TripState,
    zone: ZoneId,
    accent: Color,
    modifier: Modifier = Modifier,
    inset: Dp = 16.dp,
) {
    val held = state.ai.state ?: return
    val controller = LocalTripAi.current ?: return
    TripAiDraftCard(
        draft,
        held,
        zone,
        accent,
        state.ai.busy,
        onAccept = { controller.accept(draft) },
        onEdit = { controller.editing = draft.id },
        onDiscard = { controller.discard(draft) },
        onPoll = { controller.poll(draft) },
        onVote = { vote -> controller.vote(draft, vote) },
        onUndo = { controller.restore(draft) },
        modifier = modifier.padding(horizontal = inset),
    )
}

/**
 * Accept Day, Discard Remaining and Undo Discard for one stop's day, above its drafts (iOS `TripAIDayActions`). Accept Day takes this
 * stop's suggested drafts of the day, at most the server's 24; Discard Remaining at most 50; Undo Discard restores each discarded
 * draft of the day one by one.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TripAiDayActions(
    state: TripState,
    stop: UUID,
    day: String,
    accent: Color,
    modifier: Modifier = Modifier,
    inset: Dp = 16.dp,
) {
    val held = state.ai.state?.takeIf { TripAiDecisions.showsDecisions(it) } ?: return
    val controller = LocalTripAi.current ?: return
    val live = TripAiDecisions.dayDrafts(held, stop, day)
    val discarded = TripAiDecisions.discardedOn(held, stop, day)
    if (live.isEmpty() && discarded.isEmpty()) return
    val busy = state.ai.busy
    FlowRow(
        modifier.fillMaxWidth().padding(horizontal = inset),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (live.isNotEmpty()) {
            TripAiButton(
                stringResource(R.string.trip_ai_accept_day),
                "checkmark.circle.fill",
                "trip-ai-accept-day",
                accent,
                busy,
                prominent = true,
            ) { controller.acceptDay(live) }
            TripAiButton(stringResource(R.string.trip_ai_discard_remaining), "trash", "trip-ai-discard-day", accent, busy) {
                controller.discardRemaining(live)
            }
        }
        if (discarded.isNotEmpty()) {
            TripAiButton(stringResource(R.string.trip_ai_undo_discard), "arrow.uturn.backward", "trip-ai-undo-discard", accent, busy) {
                controller.restoreAll(discarded)
            }
        }
    }
}

/**
 * The questions the decisions can raise, over the whole trip screen: the edit sheet, "Accept Anyway" and the refusal alert (iOS's
 * `.sheet`, `.confirmationDialog` and `.alert` on each row).
 */
@Composable
internal fun TripAiDialogs(
    state: TripState,
    controller: TripAiController,
) {
    val held = state.ai.state
    controller.editing?.let { id ->
        val draft = held?.suggestions?.firstOrNull { it.id == id }
        if (draft == null) {
            // Someone else decided it meanwhile: there is nothing left to edit.
            controller.editing = null
        } else {
            androidx.compose.runtime.key(id) {
                TripAiEditSheet(
                    TripAiEditForm.of(draft, state.aiEditStops()),
                    onDismiss = { controller.editing = null },
                    save = { changes -> controller.edit(draft, changes) },
                )
            }
        }
    }
    if (controller.confirm != null) {
        Prompt(
            stringResource(R.string.trip_ai_checks_title),
            onDismiss = controller::cancelConfirm,
            buttons = {
                PromptButton(
                    stringResource(R.string.trip_ai_cancel),
                    controller::cancelConfirm,
                    Modifier.testTag("trip-ai-checks-cancel"),
                    bold = true,
                )
                PromptButton(
                    stringResource(R.string.trip_ai_accept_anyway),
                    controller::acceptAnyway,
                    Modifier.testTag("trip-ai-checks-accept"),
                )
            },
        ) { PromptMessage(stringResource(R.string.trip_ai_checks_body)) }
    }
    controller.failure?.let { error ->
        val dismiss = { controller.failure = null }
        Prompt(
            stringResource(R.string.trip_ai_couldnt_decide),
            onDismiss = dismiss,
            buttons = { PromptButton(stringResource(R.string.trip_ai_ok), dismiss, Modifier.testTag("trip-ai-failure-ok"), bold = true) },
        ) { PromptMessage(failureMessage(error, held?.suggestions.orEmpty())) }
    }
}

package com.mwbm.clearlist.feature.home

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.data.ask.AskReview
import com.mwbm.clearlist.core.data.ask.AskSession
import com.mwbm.clearlist.core.data.ask.AskStage
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.featureslogic.AskText
import java.util.UUID

/**
 * The screen a card's review opens: the recipe editor, a meal to check or Review Project. The first function records what was
 * saved (its words and the list to open); the second only closes it.
 */
public typealias AskReviewScreen = @Composable (AskReview, (AskText, UUID?) -> Unit, () -> Unit) -> Unit

/** Presents Ask over any screen (iOS `AskPresenter`, ViewsAskEntry.swift): the sheet of [ask]'s question, while it has one. */
@Composable
public fun AskPresenter(
    ask: AskViewModel,
    onOpenList: (UUID) -> Unit,
    onAddAsItem: (String) -> Unit,
    review: AskReviewScreen,
) {
    val session by ask.home.session.collectAsStateWithLifecycle()
    session?.let { AskSheetHost(it, ask, onOpenList, onAddAsItem, review) }
    val unavailable by ask.unavailable.collectAsStateWithLifecycle()
    unavailable?.let { words ->
        AlertDialog(
            onDismissRequest = ask::unavailableShown,
            title = { Text(stringResource(R.string.ask_shortcut_unavailable)) },
            text = {
                Text(
                    if (words.isEmpty()) {
                        stringResource(R.string.ask_shortcut_check)
                    } else {
                        stringResource(R.string.ask_shortcut_you_asked, words)
                    },
                )
            },
            confirmButton = { TextButton(ask::unavailableShown) { Text(stringResource(android.R.string.ok)) } },
        )
    }
}

/** The Ask ClearList sheet for [session]. Closing it stops the request and forgets the question. */
@Composable
private fun AskSheetHost(
    session: AskSession,
    ask: AskViewModel,
    onOpenList: (UUID) -> Unit,
    onAddAsItem: (String) -> Unit,
    review: AskReviewScreen,
) {
    val state by session.state.collectAsStateWithLifecycle()
    val voice by ask.voice.collectAsStateWithLifecycle()
    LaunchedEffect(session) { ask.start() }
    val reminder =
        (state.stage as? AskStage.Answered)
            ?.cards
            ?.firstOrNull { it.asksNotifications }
            ?.card
            ?.index
    AskNotifications(
        reminder != null,
        { reminder?.let { session.notificationsAnswered(it, true) } },
        { reminder?.let { session.notificationsAnswered(it, false) } },
    )
    val sheet = rememberClearlistSheetState()
    ClearlistBottomSheet(onDismissRequest = ask::closeSession, state = sheet) {
        AskSheetContent(
            state.question,
            state,
            AskSheetActions(
                agree = ask::agree,
                choose = ask::choose,
                send = ask::send,
                cancel = ask::cancel,
                retry = ask::retry,
                approve = ask::approve,
                revise = ask::revise,
                dismissProposal = ask::dismissProposal,
                undo = ask::undo,
                open = {
                    ask.closeSession()
                    onOpenList(it)
                },
                addAsItem = {
                    onAddAsItem(state.question)
                    ask.closeSession()
                },
                close = ask::closeSession,
                setDraft = ask::setDraft,
                submit = ask::submitField,
                dropScope = ask::dropScope,
                followUp = ask::followUp,
                press = ask::pressLocal,
                dictate = ask::dictate,
                dictationRefused = ask::dictationRefused,
            ),
            voice,
        )
    }
    state.review?.let { open ->
        review(open, { message, listId -> ask.reviewSaved(open, message, listId) }, ask::closeReview)
    }
}

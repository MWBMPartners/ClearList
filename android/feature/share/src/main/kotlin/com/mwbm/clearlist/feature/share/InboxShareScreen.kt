package com.mwbm.clearlist.feature.share

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.data.inbox.InboxShareReport
import com.mwbm.clearlist.core.designsystem.component.Symbol

/** The accessibility ids of iOS's `SmartInboxSaveView` (ViewsShareView.swift), which the UI tests find it by. */
internal const val INBOX_SHARE_STATUS_TAG = "inbox-share-status"
internal const val INBOX_SHARE_SAVED_TAG = "inbox-share-saved"
internal const val INBOX_SHARE_DONE_TAG = "inbox-share-done"

/** The smart-filing share on its [viewModel]; [onClose] once the confirmation is done (or Done is tapped). */
@Composable
public fun InboxShareScreen(
    viewModel: InboxShareViewModel,
    onClose: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val close by rememberUpdatedState(onClose)
    LaunchedEffect(state.finished) { if (state.finished) close() }
    InboxShareContent(state, onClose)
}

/**
 * "Saved on Device", never "Received": the server hasn't confirmed anything yet (iOS `SmartInboxSaveView`). No prompt: a short
 * confirmation, or, when something wasn't saved or smart filing is off, what happened and Done.
 */
@Composable
internal fun InboxShareContent(
    state: InboxShareState,
    onDone: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(ShareColors.sheet())
            .padding(16.dp)
            .testTag(INBOX_SHARE_STATUS_TAG),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (state.phase) {
                InboxSharePhase.SAVING -> {
                    CircularProgressIndicator(color = ShareColors.blue())
                    Headline(stringResource(R.string.share_inbox_saving))
                }
                InboxSharePhase.SAVED -> Saved(stringResource(R.string.share_inbox_saved_detail))
                InboxSharePhase.SAVED_WITH_PROBLEMS -> {
                    Saved(problems(state.report ?: InboxShareReport()))
                    DoneButton(onDone)
                }
                InboxSharePhase.OFF -> {
                    Symbol("tray", 44f, ShareColors.secondary())
                    Headline(stringResource(R.string.share_inbox_off_title))
                    Detail(stringResource(R.string.share_inbox_off_detail))
                    DoneButton(onDone)
                }
                InboxSharePhase.FAILED -> {
                    Symbol("exclamationmark.triangle.fill", 44f, Color(0xFFFF9500))
                    Headline(stringResource(R.string.share_inbox_failed_title))
                    Detail(
                        stringResource(
                            when (state.failure) {
                                InboxShareFailure.TOO_LARGE -> R.string.share_inbox_failed_too_large
                                InboxShareFailure.UNSUPPORTED -> R.string.share_inbox_failed_unsupported
                                else -> R.string.share_inbox_failed_generic
                            },
                        ),
                    )
                    DoneButton(onDone)
                }
            }
        }
    }
}

@Composable
private fun Saved(detail: String) {
    Symbol("checkmark.circle.fill", 44f, Color(0xFF34C759))
    Headline(stringResource(R.string.share_inbox_saved), Modifier.testTag(INBOX_SHARE_SAVED_TAG))
    Detail(detail)
}

/** What was left out, as iOS words it: "1 too large, 2 not supported." */
@Composable
private fun problems(report: InboxShareReport): String {
    val left = ArrayList<String>()
    if (report.tooLarge > 0) left += stringResource(R.string.share_inbox_left_too_large, report.tooLarge)
    if (report.unsupported > 0) left += stringResource(R.string.share_inbox_left_unsupported, report.unsupported)
    if (report.skipped + report.failed > 0) left += stringResource(R.string.share_inbox_left_not_saved, report.skipped + report.failed)
    return left.joinToString(", ") + "."
}

@Composable
private fun Headline(
    text: String,
    modifier: Modifier = Modifier,
) {
    BasicText(text, modifier, style = systemText(17f, ShareColors.label(), FontWeight.SemiBold).copy(textAlign = TextAlign.Center))
}

@Composable
private fun Detail(text: String) {
    BasicText(text, style = systemText(15f, ShareColors.secondary()).copy(textAlign = TextAlign.Center))
}

/** iOS's `.borderedProminent` button. */
@Composable
private fun DoneButton(onDone: () -> Unit) {
    Box(
        Modifier
            .background(ShareColors.blue(), RoundedCornerShape(50))
            .clickable(role = Role.Button, onClick = onDone)
            .padding(horizontal = 24.dp, vertical = 12.dp)
            .testTag(INBOX_SHARE_DONE_TAG),
    ) {
        BasicText(stringResource(R.string.share_inbox_done), style = systemText(17f, Color.White, FontWeight.SemiBold))
    }
}

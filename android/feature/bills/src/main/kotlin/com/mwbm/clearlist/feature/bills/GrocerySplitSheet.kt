package com.mwbm.clearlist.feature.bills

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.data.GrocerySplitRequest
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle

// The grocery split sheet (holiday plan M9.9, docs/plans/designs/M9d-grocery-splits-optout-price.md §1.7.2): matching items to people,
// then the bill editor with Who Had What, then the saved bill's claim screen with Done. iOS: ViewsGrocerySplitSheet.swift:243-333.

/**
 * The split sheet for [request], which can't be swiped away (iOS `.interactiveDismissDisabled`): a receipt to split matches its lines to
 * people and shows the editor; a bill that already splits the receipt opens its claim screen. [onClosed] runs once it has gone, by
 * Cancel, Done or OK.
 */
@Composable
public fun GrocerySplitSheet(
    request: GrocerySplitRequest,
    onClosed: () -> Unit,
) {
    when (val kind = request.kind) {
        is GrocerySplitRequest.Kind.Open ->
            BillClaimSheet(BillRef(kind.billId, request.target.id, true), onClosed)
        is GrocerySplitRequest.Kind.Split -> {
            val owner = rememberBillShowing()
            val viewModel =
                hiltViewModel<GrocerySplitViewModel, GrocerySplitViewModel.Factory>(owner, key = "grocery-split") { it.create(request) }
            val state by viewModel.state.collectAsStateWithLifecycle()
            val sentences = rememberBillSentences()
            LaunchedEffect(viewModel) { viewModel.start(sentences.words) }
            GrocerySplitContent(
                request = request,
                state = state,
                onSaved = viewModel::saved,
                onAlreadySplit = viewModel::alreadySplit,
                onOpenSplit = viewModel::openExisting,
                onDismissAlreadySplit = viewModel::dismissAlreadySplit,
                onClosed = onClosed,
            )
        }
    }
}

/** The sheet on its state: [onClosed] after the sheet slides away. */
@Composable
internal fun GrocerySplitContent(
    request: GrocerySplitRequest,
    state: GrocerySplitState,
    onSaved: (BillRef) -> Unit,
    onAlreadySplit: () -> Unit,
    onOpenSplit: () -> Unit,
    onDismissAlreadySplit: () -> Unit,
    onClosed: () -> Unit,
) {
    val scope = BillScope(request.target.id, true)
    BillSheet(onClosed, dismissible = false) { close ->
        val saved = state.saved
        val prepared = state.prepared
        when {
            // Keyed by the bill: Open Split over a refused save shows the kept bill's claim screen, not the refused one's.
            saved != null -> key(saved) { GrocerySplitClaim(saved, close) }
            prepared == null -> GrocerySplitMatching(close)
            else ->
                BillEditorHost(
                    BillEditorRequest.New(prepared.draft, scope, grocery = prepared),
                    onCancel = close,
                    onSaved = onSaved,
                    // A saved split goes on to its claim screen; Done closes the sheet.
                    onSavedClose = {},
                    onAlreadySplit = onAlreadySplit,
                )
        }
        if (state.alreadySplit) {
            Prompt(
                stringResource(R.string.bill_split_already),
                onDismiss = onDismissAlreadySplit,
                buttons = {
                    PromptButton(stringResource(R.string.bill_split_open), onOpenSplit, Modifier.testTag(GrocerySplitTags.OPEN_SPLIT))
                    PromptButton(stringResource(R.string.bill_split_already_ok), {
                        onDismissAlreadySplit()
                        close()
                    }, bold = true)
                },
            ) { PromptMessage(stringResource(R.string.bill_split_already_message)) }
        }
    }
}

/** "Matching items to people…" until the draft is ready, with Cancel (iOS `matching`). */
@Composable
private fun ColumnScope.GrocerySplitMatching(close: () -> Unit) {
    SheetBar(
        stringResource(R.string.bill_split_receipt_title),
        BAR_HEIGHT,
        BAR_CENTRE,
        leading = {
            SheetButton(stringResource(R.string.bill_cancel), barButtonText(), Modifier.testTag(BillTags.CANCEL), onClick = close)
        },
    )
    Column(
        Modifier
            .weight(1f)
            .fillMaxSize()
            .testTag(GrocerySplitTags.MATCHING)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(color = ClearlistTheme.colors.accent)
        BasicText(stringResource(R.string.bill_split_matching), style = billText(AppTextStyle.BODY, ClearlistTheme.colors.textSecondary))
    }
}

/** The saved bill's claim screen, whose Done closes the sheet (iOS `BillClaimView(ref:, embedded: true)` with a Done button). */
@Composable
private fun ColumnScope.GrocerySplitClaim(
    ref: BillRef,
    close: () -> Unit,
) {
    val owner = rememberBillShowing()
    val viewModel = hiltViewModel<BillClaimViewModel, BillClaimViewModel.Factory>(owner, key = "bill-claim") { it.create(ref) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions = remember(viewModel) { viewModel.actions() }
    // Done top right (iOS's `.confirmationAction`, ViewsGrocerySplitSheet.swift:273).
    BillClaimPage(state, actions, ref, leading = {}, leave = close, done = {
        SheetButton(stringResource(R.string.bill_done), barButtonText(semibold = true), Modifier.testTag(BillTags.DONE), onClick = close)
    })
}

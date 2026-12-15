package com.mwbm.clearlist.feature.receipts

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import com.mwbm.clearlist.core.data.GrocerySplitRequest

// The grocery split's offer after Save Receipt (holiday plan M9.9, docs/plans/designs/M9d-grocery-splits-optout-price.md §1.7.1):
// "Split This Shop?" and "Receipt Already Split", and the sheet that follows. iOS: ViewsGrocerySplitSheet.swift:204-240.

/**
 * The split sheet the app shows over the review ([GrocerySplitRequest]): `:feature:bills` depends on this module, so the sheet is the app's
 * to give. [onClosed] runs once it has gone, whichever way it closed; the review then closes.
 */
public fun interface GrocerySplitHost {
    @Composable
    public fun Content(
        request: GrocerySplitRequest,
        onClosed: () -> Unit,
    )
}

/**
 * The app's split sheet, set once by the shell. The scanner is shown from four modules, so the host reaches the review through the
 * composition rather than through each of their calls. With none (a review shown alone, as in its tests), the offer is still made and
 * Split Receipt closes the review at once, the receipt saved; :app's GrocerySplitEntriesSourcesTest pins that the shell provides it.
 */
public val LocalGrocerySplitHost: ProvidableCompositionLocal<GrocerySplitHost?> = compositionLocalOf<GrocerySplitHost?> { null }

/** Test tags: iOS's accessibility identifiers (ViewsGrocerySplitSheet.swift:213-223). */
internal object SplitTags {
    const val SPLIT = "receipt-split"
    const val SKIP = "receipt-split-skip"
    const val OPEN = "receipt-open-split"
}

/** "Split This Shop?" or "Receipt Already Split" for [stage]; Back is Not Now (or OK). */
@Composable
internal fun GrocerySplitAlert(
    stage: SplitStage?,
    actions: ReceiptReviewActions,
) {
    when (stage) {
        null -> Unit
        SplitStage.Offer ->
            AlertDialog(
                onDismissRequest = actions.declineSplit,
                properties = DialogProperties(dismissOnClickOutside = false),
                title = { Text(stringResource(R.string.receipt_split_title)) },
                text = { Text(stringResource(R.string.receipt_split_message)) },
                confirmButton = {
                    TextButton(onClick = actions.beginSplit, modifier = Modifier.testTag(SplitTags.SPLIT)) {
                        Text(stringResource(R.string.receipt_split))
                    }
                },
                dismissButton = {
                    TextButton(onClick = actions.declineSplit, modifier = Modifier.testTag(SplitTags.SKIP)) {
                        Text(stringResource(R.string.receipt_split_not_now))
                    }
                },
            )
        is SplitStage.AlreadySplit ->
            AlertDialog(
                onDismissRequest = actions.declineSplit,
                properties = DialogProperties(dismissOnClickOutside = false),
                title = { Text(stringResource(R.string.receipt_already_split)) },
                text = { Text(stringResource(R.string.receipt_already_split_message)) },
                confirmButton = {
                    TextButton(onClick = actions.openSplit, modifier = Modifier.testTag(SplitTags.OPEN)) {
                        Text(stringResource(R.string.receipt_open_split))
                    }
                },
                dismissButton = { TextButton(onClick = actions.declineSplit) { Text(stringResource(R.string.receipt_already_split_ok)) } },
            )
    }
}

/** The split sheet for [request], from the app's [LocalGrocerySplitHost]; with none the review just closes. */
@Composable
internal fun GrocerySplitSheetSlot(
    request: GrocerySplitRequest,
    onClosed: () -> Unit,
) {
    val host = LocalGrocerySplitHost.current
    if (host != null) {
        host.Content(request, onClosed)
    } else {
        val closed = rememberUpdatedState(onClosed)
        LaunchedEffect(request) { closed.value() }
    }
}

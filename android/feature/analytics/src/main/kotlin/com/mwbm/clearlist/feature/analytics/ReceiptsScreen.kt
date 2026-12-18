package com.mwbm.clearlist.feature.analytics

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.AccentButton
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptSort
import java.util.UUID

/** What the Receipts screen can ask for; a null [onScanReceipt] hides the camera button and Scan Receipt (M11b). */
internal data class ReceiptsActions(
    val onBack: () -> Unit = {},
    val onSearch: (String) -> Unit = {},
    val onSort: (ReceiptSort) -> Unit = {},
    val onOpenReceipt: (UUID) -> Unit = {},
    val onScanReceipt: (() -> Unit)? = null,
    /** Split a Bill in the bar (holiday plan M7); null hides it. */
    val onSplitBill: (() -> Unit)? = null,
    /** The Bills row, shown while there are personal bills; null hides it. */
    val onOpenBills: (() -> Unit)? = null,
)

/**
 * The Receipts screen pushed from Analytics (iOS `ReceiptsHistoryView`, ViewsReceiptsHistoryView.swift): back, the
 * sort menu, "Receipts", the search field, this month's summary and a card per receipt; one tap opens it
 * ([onOpenReceipt]). Without any receipts, "No Receipts Yet".
 */
@Composable
public fun ReceiptsScreen(
    viewModel: ReceiptsViewModel,
    onBack: () -> Unit,
    onOpenReceipt: (UUID) -> Unit,
    modifier: Modifier = Modifier,
    onScanReceipt: (() -> Unit)? = null,
    onSplitBill: (() -> Unit)? = null,
    onOpenBills: (() -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions =
        remember(viewModel, onBack, onOpenReceipt, onScanReceipt, onSplitBill, onOpenBills) {
            ReceiptsActions(onBack, viewModel::search, viewModel::sortBy, onOpenReceipt, onScanReceipt, onSplitBill, onOpenBills)
        }
    ReceiptsFrame(state, actions, modifier)
}

@Composable
internal fun ReceiptsFrame(
    state: ReceiptsState,
    actions: ReceiptsActions,
    modifier: Modifier = Modifier,
    initialSortMenuOpen: Boolean = false,
    scroll: ScrollState = rememberScrollState(),
) {
    val colors = ClearlistTheme.colors
    var sorting by remember { mutableStateOf(initialSortMenuOpen) }
    Column(modifier.fillMaxSize().background(colors.canvas)) {
        NavigationBar(onBack = actions.onBack) {
            Box {
                BarButton("arrow.up.arrow.down.circle", stringResource(R.string.receipts_sort), { sorting = true })
                SortMenu(sorting, state.sort, onPick = actions.onSort, onDismiss = { sorting = false })
            }
            actions.onSplitBill?.let {
                BarButton("person.2", stringResource(R.string.receipts_split_bill), it, Modifier.testTag(AnalyticsTags.SPLIT_BILL))
            }
            actions.onScanReceipt?.let { BarButton("camera.fill", stringResource(R.string.scan_receipt), it) }
        }
        LargeTitle(stringResource(R.string.receipts_title))
        SearchField(state.query, actions.onSearch)
        when {
            !state.loaded -> Unit
            state.isEmpty -> {
                BillsRow(state.billCount, actions.onOpenBills, Modifier.padding(horizontal = 16.dp).padding(top = 8.dp))
                ReceiptsEmptyState(actions.onScanReceipt, Modifier.weight(1f))
            }
            // A search nothing matches isn't a blank page under the cards (FL2-S6): the Bills row stays, as on iOS.
            state.query.isNotEmpty() && state.shown.isEmpty() -> {
                BillsRow(state.billCount, actions.onOpenBills, Modifier.padding(horizontal = 16.dp).padding(top = 8.dp))
                ReceiptsNoResults(state.query, Modifier.weight(1f))
            }
            else ->
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(scroll)
                        .testTag(AnalyticsTags.RECEIPTS_LIST)
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BillsRow(state.billCount, actions.onOpenBills)
                    MonthSummaryCard(state)
                    for (receipt in state.shown) {
                        ReceiptCard(receipt, state.currencyCode) { actions.onOpenReceipt(receipt.id) }
                    }
                    // Clear of the system navigation bar, which a pushed screen draws behind (edge to edge).
                    Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                }
        }
    }
}

/**
 * Personal bills, while there are any: the first row, before the receipts (iOS `billsRow`, ViewsReceiptsHistoryView.swift:
 * 164-188). `receipts-bills`.
 */
@Composable
private fun BillsRow(
    count: Int,
    onOpen: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    if (count <= 0 || onOpen == null) return
    val colors = ClearlistTheme.colors
    val title = stringResource(R.string.receipts_bills)
    Row(
        modifier
            .fillMaxWidth()
            .testTag(AnalyticsTags.BILLS)
            .analyticsCard(16.dp)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onOpen)
            .semantics(mergeDescendants = true) { contentDescription = "$title, $count" },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The row's label has the words: TalkBack reads them once, not again after it (iOS `.accessibilityElement(children: .ignore)`).
        Symbol("person.2", 17f, colors.text)
        Line(title, appText(17f, colors.text, FontWeight.SemiBold), Modifier.weight(1f).clearAndSetSemantics {})
        Line("$count", appText(17f, colors.textSecondary), Modifier.clearAndSetSemantics {})
        Symbol("chevron.forward", 13f, colors.textTertiary)
    }
}

/** The search field (iOS `.searchable(prompt: "Search stores or items")`): iOS 26's capsule under the large title. */
@Composable
private fun SearchField(
    query: String,
    onSearch: (String) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val fill =
        if (tokens.darkMode) {
            Color.White.copy(alpha = 0.125f).compositeOver(colors.canvas)
        } else {
            Color.Black.copy(alpha = 0.075f).compositeOver(colors.canvas)
        }
    val style = appText(17f, colors.text)
    BasicTextField(
        value = query,
        onValueChange = onSearch,
        singleLine = true,
        textStyle = style,
        cursorBrush = SolidColor(colors.accent),
        modifier =
            Modifier
                .padding(horizontal = 16.dp)
                .fillMaxWidth()
                .height(44.dp)
                .testTag(AnalyticsTags.RECEIPTS_SEARCH),
        decorationBox = { field ->
            Row(
                Modifier.fillMaxSize().background(fill, StyleMetrics.Capsule).padding(start = 13.dp, end = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Symbol("magnifyingglass", 17f, colors.textSecondary)
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Line(stringResource(R.string.receipts_search), style.copy(color = colors.textSecondary))
                    field()
                }
            }
        },
    )
}

/** The sort menu (iOS `Menu { Picker("Sort") }`): each order with its icon, a tick on the chosen one. */
@Composable
private fun SortMenu(
    expanded: Boolean,
    chosen: ReceiptSort,
    onPick: (ReceiptSort) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = Modifier.widthIn(min = 250.dp),
        shape = RoundedCornerShape(26.dp),
        containerColor = colors.surface,
    ) {
        Line(
            stringResource(R.string.receipts_sort_title),
            appText(13f, colors.textSecondary),
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
        for (order in ReceiptSort.entries) {
            DropdownMenuItem(
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                            if (order == chosen) Symbol("checkmark", 14f, colors.text)
                        }
                        Line(order.label(), appText(17f, colors.text), Modifier.weight(1f))
                        Symbol(order.symbol, 17f, colors.text)
                    }
                },
                onClick = {
                    onPick(order)
                    onDismiss()
                },
                modifier = Modifier.semantics { selected = order == chosen },
            )
        }
    }
}

/** "This Month" (:128-166): the month's total, its shops and the average per shop. */
@Composable
private fun MonthSummaryCard(state: ReceiptsState) {
    val colors = ClearlistTheme.colors
    val money = money(state.currencyCode)
    val month = state.month
    Row(Modifier.analyticsCard().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Line(stringResource(R.string.receipts_this_month), appText(13f, colors.textSecondary, FontWeight.SemiBold))
            Line(money.of(month.total), appText(28f, colors.text, FontWeight.Bold))
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Line(
                pluralStringResource(R.plurals.receipts_trips, month.count, month.count),
                appText(14f, colors.textSecondary, FontWeight.Medium),
            )
            month.average?.let { Line(stringResource(R.string.receipts_avg_per_shop, money.of(it)), appText(13f, colors.textTertiary)) }
        }
    }
}

/** A receipt's card (iOS `ReceiptCardView`, :188-235): its emoji tile, store, date and lines, total and the verified seal. */
@Composable
private fun ReceiptCard(
    receipt: Receipt,
    currencyCode: String,
    onOpen: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val money = money(currencyCode)
    val dates = analyticsDates()
    // One spoken line in the order a person says it, not the emoji, a dot and the pieces (iOS `accessibilityLabel`, FL2-S7).
    val items = pluralStringResource(R.plurals.receipt_items, receipt.itemCount, receipt.itemCount)
    val spoken =
        stringResource(
            if (receipt.isFullyVerified) R.string.receipt_spoken_verified else R.string.receipt_spoken,
            receipt.storeName,
            dates.long(receipt.receiptDate),
            items,
            money.of(receipt.total),
        )
    val shows = stringResource(R.string.receipt_shows_hint)
    Row(
        Modifier
            .analyticsCard(14.dp)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClickLabel = shows, onClick = onOpen)
            .semantics(mergeDescendants = true) { contentDescription = spoken }
            .testTag(AnalyticsTags.receipt(receipt.storeName)),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(54.dp).background(tokens.system.fill, RoundedCornerShape(10.dp)).clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            BasicText(receipt.storeEmoji, style = appText(28f, colors.text))
        }
        Column(Modifier.weight(1f).clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Line(receipt.storeName, appText(16f, colors.text, FontWeight.SemiBold), maxLines = 2)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Line(dates.medium(receipt.receiptDate), appText(13f, colors.textSecondary))
                Line(stringResource(R.string.receipt_dot), appText(13f, colors.textTertiary))
                Line(
                    pluralStringResource(R.plurals.receipt_items, receipt.itemCount, receipt.itemCount),
                    appText(13f, colors.textSecondary),
                )
            }
        }
        Column(Modifier.clearAndSetSemantics {}, horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Line(money.of(receipt.total), digitsText(18f, colors.text, FontWeight.Bold))
            if (receipt.isFullyVerified) {
                Symbol("checkmark.seal.fill", 14f, tokens.system.green, contentDescription = stringResource(R.string.receipt_verified))
            }
        }
    }
}

/** A search nothing matches (iOS `ContentUnavailableView`, ViewsReceiptsHistoryView.swift:143-146), as Home's search says it. */
@Composable
private fun ReceiptsNoResults(
    query: String,
    modifier: Modifier,
) {
    val colors = ClearlistTheme.colors
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Symbol("magnifyingglass", 44f, colors.textSecondary)
        Spacer(Modifier.height(14.dp))
        BasicText(
            stringResource(R.string.receipts_no_results_title, query.trim()),
            Modifier.semantics { heading() },
            style = appText(22f, colors.text, FontWeight.Bold).copy(textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(4.dp))
        BasicText(
            stringResource(R.string.receipts_no_results_message),
            style = appText(15f, colors.textSecondary).copy(textAlign = TextAlign.Center),
        )
    }
}

/**
 * No receipts (iOS's `ContentUnavailableView`, ViewsReceiptsHistoryView.swift:230-240): the receipt glyph, "No Receipts Yet",
 * the prompt, and Scan Receipt once scanning exists, centred as the app's other empty states draw it.
 */
@Composable
private fun ReceiptsEmptyState(
    onScanReceipt: (() -> Unit)?,
    modifier: Modifier,
) {
    val colors = ClearlistTheme.colors
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(1f))
        Symbol("doc.text.viewfinder", 44f, colors.textSecondary)
        Spacer(Modifier.height(14.dp))
        BasicText(
            stringResource(R.string.receipts_empty_title),
            Modifier.semantics { heading() },
            style = appText(22f, colors.text, FontWeight.Bold).copy(textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(4.dp))
        BasicText(
            stringResource(R.string.receipts_empty_message),
            style = appText(15f, colors.textSecondary).copy(textAlign = TextAlign.Center),
        )
        if (onScanReceipt != null) {
            Spacer(Modifier.height(16.dp))
            AccentButton(
                stringResource(R.string.scan_receipt_action),
                onScanReceipt,
                Modifier.padding(horizontal = 16.dp),
                symbol = "camera.fill",
            )
        }
        Spacer(Modifier.weight(1f))
    }
}

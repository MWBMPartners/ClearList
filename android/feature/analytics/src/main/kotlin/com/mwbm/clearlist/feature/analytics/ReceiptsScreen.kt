package com.mwbm.clearlist.feature.analytics

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.TextAutoSize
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
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.ColorMarker
import com.mwbm.clearlist.core.designsystem.component.PageAction
import com.mwbm.clearlist.core.designsystem.component.PageCard
import com.mwbm.clearlist.core.designsystem.component.PageChevron
import com.mwbm.clearlist.core.designsystem.component.PageRow
import com.mwbm.clearlist.core.designsystem.component.PageRows
import com.mwbm.clearlist.core.designsystem.component.PageScreen
import com.mwbm.clearlist.core.designsystem.component.PageSection
import com.mwbm.clearlist.core.designsystem.component.PageTitle
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.bodySize
import com.mwbm.clearlist.core.designsystem.component.noteSize
import com.mwbm.clearlist.core.designsystem.component.pageColors
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptSort
import com.mwbm.clearlist.core.featureslogic.ReceiptsHistory
import com.mwbm.clearlist.core.featureslogic.RecipeHue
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
 * The Receipts section (iOS `ReceiptsHistoryView`, ViewsReceiptsHistoryView.swift), from Lists' header, a question on Home
 * and Insights: back, the sort menu and the search over everything a receipt says, then "Receipts", this month's total and
 * a row per receipt under each month; one tap opens it ([onOpenReceipt]). Without any receipts, "No receipts yet".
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
    var sorting by remember { mutableStateOf(initialSortMenuOpen) }
    PageScreen(
        modifier,
        AnalyticsTags.RECEIPTS_LIST,
        bar = {
            NavigationBar(onBack = actions.onBack) {
                if (state.all.isNotEmpty()) {
                    Box {
                        BarButton("arrow.up.arrow.down.circle", stringResource(R.string.receipts_sort), { sorting = true })
                        SortMenu(sorting, state.sort, onPick = actions.onSort, onDismiss = { sorting = false })
                    }
                }
                actions.onSplitBill?.let {
                    BarButton("person.2", stringResource(R.string.receipts_split_bill), it, Modifier.testTag(AnalyticsTags.SPLIT_BILL))
                }
                actions.onScanReceipt?.let { BarButton("camera.fill", stringResource(R.string.scan_receipt), it) }
            }
            SearchField(state.query, actions.onSearch)
        },
        scroll = scroll,
    ) {
        if (!state.loaded) return@PageScreen
        if (state.query.isEmpty()) PageTitle(stringResource(R.string.receipts_title))
        when {
            state.isEmpty -> {
                PageSection(stringResource(R.string.receipts_empty_title), note = stringResource(R.string.receipts_empty_message)) {
                    actions.onScanReceipt?.let { PageAction(stringResource(R.string.scan_receipt_action), "camera.fill", it) }
                }
                BillsRow(state.billCount, actions.onOpenBills)
            }
            // A search nothing matches isn't a blank page: it says so, as Home's does.
            state.query.isNotEmpty() && state.shown.isEmpty() -> ReceiptsNoResults(state.query, Modifier.padding(top = 80.dp))
            else -> {
                if (state.query.isEmpty()) {
                    MonthSection(state)
                    BillsRow(state.billCount, actions.onOpenBills)
                }
                for (run in ReceiptsHistory.runs(state.shown, state.sort)) {
                    ReceiptRun(run, state.currencyCode, actions.onOpenReceipt)
                }
            }
        }
    }
}

/** A month's receipts under its name and total, or all of them when they are by total. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReceiptRun(
    run: ReceiptsHistory.Run,
    currencyCode: String,
    onOpen: (UUID) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (run.month != null) {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                StyleSectionTitle(analyticsDates().monthYear(run.receipts.first().receiptDate), Modifier.weight(1f), hasRule = false)
                BasicText(
                    money(currencyCode).of(run.total),
                    style = digitsText(tokens.noteSize, tokens.colors.textSecondary, FontWeight.Medium),
                )
            }
        }
        PageRows(run.receipts, hex = { RecipeHue.hex(it.storeName) }, plain = true) { receipt ->
            ReceiptRow(receipt, currencyCode) { onOpen(receipt.id) }
        }
    }
}

/**
 * Personal bills, while there are any (iOS `billsRow`). `receipts-bills`.
 */
@Composable
private fun BillsRow(
    count: Int,
    onOpen: (() -> Unit)?,
) {
    if (count <= 0 || onOpen == null) return
    val tokens = ClearlistTheme.tokens
    val title = stringResource(R.string.receipts_bills)
    PageCard {
        Box(
            Modifier
                .testTag(AnalyticsTags.BILLS)
                .clickable(role = Role.Button, onClick = onOpen)
                .semantics(mergeDescendants = true) { contentDescription = "$title, $count" },
        ) {
            // The row's label has the words: TalkBack reads them once, not again after it (iOS `.accessibilityElement(children: .ignore)`).
            PageRow(
                title,
                Modifier.clearAndSetSemantics {},
                leading = { Symbol("person.2", 17f, tokens.colors.accent) },
                trailing = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        BasicText("$count", style = digitsText(tokens.bodySize, tokens.colors.textSecondary))
                        PageChevron()
                    }
                },
            )
        }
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

/** The month so far, as the page's one big figure (iOS `month`). */
@Composable
private fun MonthSection(state: ReceiptsState) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val money = money(state.currencyCode)
    val month = state.month
    val average = month.average
    val detail =
        if (average == null) {
            stringResource(R.string.receipts_none_so_far)
        } else if (month.count == 1) {
            stringResource(R.string.receipts_one_shop)
        } else {
            pluralStringResource(R.plurals.receipts_average, month.count, month.count, money.of(average))
        }
    val (size, weight) =
        when (tokens.style) {
            ClearlistStyle.LEDGER -> 56f to FontWeight.Light
            ClearlistStyle.COMPACT -> 26f to FontWeight.Bold
            else -> 34f to FontWeight.Bold
        }
    PageSection(stringResource(R.string.receipts_this_month)) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 12.dp).semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            BasicText(
                money.of(month.total),
                style = digitsText(size, colors.text, weight),
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 17.sp, maxFontSize = size.sp),
            )
            BasicText(detail, style = appText(if (tokens.style == ClearlistStyle.COMPACT) 13f else 15f, colors.textSecondary))
        }
    }
}

/** A receipt's row: the shop, its date and how many lines, its total and the verified seal. One spoken line. */
@Composable
private fun ReceiptRow(
    receipt: Receipt,
    currencyCode: String,
    onOpen: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val money = money(currencyCode)
    val dates = analyticsDates()
    val colors = pageColors()
    // One spoken line in the order a person says it, not a dot and the pieces (iOS `accessibilityLabel`, FL2-S7).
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
    Box(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = shows, onClick = onOpen)
            .semantics(mergeDescendants = true) { contentDescription = spoken }
            .testTag(AnalyticsTags.receipt(receipt.storeName)),
    ) {
        PageRow(
            receipt.storeName,
            Modifier.clearAndSetSemantics {},
            detail = "${dates.medium(receipt.receiptDate)} · $items",
            leading =
                if (tokens.style == ClearlistStyle.LEDGER) {
                    null
                } else {
                    { ColorMarker(RecipeHue.hex(receipt.storeName), "receipt", size = 34.dp) }
                },
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    BasicText(
                        money.of(receipt.total),
                        style =
                            digitsText(
                                tokens.bodySize,
                                if (tokens.style == ClearlistStyle.TINT) colors.accent else tokens.colors.text,
                                FontWeight.SemiBold,
                            ),
                    )
                    if (receipt.isFullyVerified) Symbol("checkmark.seal.fill", 13f, colors.accent)
                }
            },
        )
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
        modifier.fillMaxWidth().padding(horizontal = 16.dp),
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

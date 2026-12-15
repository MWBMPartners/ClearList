package com.mwbm.clearlist.feature.analytics

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.data.GrocerySplitRequest
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.tactile
import com.mwbm.clearlist.core.designsystem.currentLocale
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.designsystem.type.FontDesign
import com.mwbm.clearlist.core.featureslogic.AnalyticsText
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptDetail
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.model.ClearList

/** What a receipt's screen can ask for; a null [onBuyAgain] hides Buy Again (its sheet is M11's). */
internal data class ReceiptDetailActions(
    val onBack: () -> Unit = {},
    val onShare: (String) -> Unit = {},
    val onDelete: () -> Unit = {},
    val onBuyAgain: ((Receipt) -> Unit)? = null,
    /** Split This Receipt (M9.9): one list goes straight to the split, several ask which. */
    val startSplit: () -> Unit = {},
    val pickSplitList: (ClearList) -> Unit = {},
    val cancelPickingList: () -> Unit = {},
    val openExistingSplit: () -> Unit = {},
    val dismissAlreadySplit: () -> Unit = {},
    /** The split sheet is the app's: [onSplit] shows it for a request, and [requestHandled] says it was taken. */
    val onSplit: (GrocerySplitRequest) -> Unit = {},
    val requestHandled: () -> Unit = {},
)

/**
 * A receipt opened from the Receipts screen (iOS `ReceiptDetailView`, ViewsReceiptDetailView.swift): back, its store
 * inline and Share (its text through the Android share sheet); the store, date, payment, address, shopper and
 * points; its lines by aisle; the totals; its nutrition from the cache; notes and Delete Receipt. It closes itself
 * once the receipt has gone, deleted here or elsewhere ([onBack]).
 */
@Composable
public fun ReceiptDetailScreen(
    viewModel: ReceiptDetailViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onBuyAgain: ((Receipt) -> Unit)? = null,
    /** Shows the split sheet the app owns (`:feature:bills` can't be reached from here): the receipt's grocery split, or the one already made. */
    onSplit: (GrocerySplitRequest) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val actions =
        remember(viewModel, onBack, onBuyAgain, onSplit) {
            ReceiptDetailActions(
                onBack,
                { text -> context.shareText(text) },
                viewModel::delete,
                onBuyAgain,
                viewModel::startSplit,
                viewModel::pick,
                viewModel::cancelChoosing,
                viewModel::openExistingSplit,
                viewModel::dismissAlreadySplit,
                onSplit,
                viewModel::requestHandled,
            )
        }
    ReceiptDetailFrame(state, actions, modifier)
}

/** The Android share sheet with [text] (iOS `ShareLink(item: receipt.exportText)`). */
private fun Context.shareText(text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@Composable
internal fun ReceiptDetailFrame(
    state: ReceiptDetailState,
    actions: ReceiptDetailActions,
    modifier: Modifier = Modifier,
    scroll: ScrollState = rememberScrollState(),
    initialDeleteAlert: Boolean = false,
) {
    val colors = ClearlistTheme.colors
    val receipt = state.receipt
    // Deleted here or elsewhere: never shown again, and the screen goes (iOS `dismiss()`).
    LaunchedEffect(state.isGone) { if (state.isGone) actions.onBack() }
    var confirmingDelete by rememberSaveable { mutableStateOf(initialDeleteAlert) }
    val locale = currentLocale()
    // The split sheet is the app's: hand it the request once, then say it was taken.
    val request = state.splitRequest
    LaunchedEffect(request) {
        if (request != null) {
            actions.onSplit(request)
            actions.requestHandled()
        }
    }
    Column(modifier.fillMaxSize().background(colors.canvas)) {
        // The header card names the store; the bar doesn't repeat it.
        NavigationBar(onBack = actions.onBack, title = receipt?.let { stringResource(R.string.receipt_title) }) {
            if (receipt != null) {
                BarButton("square.and.arrow.up", stringResource(R.string.receipt_share), {
                    actions.onShare(receipt.exportText(state.currencyCode, locale))
                })
            }
        }
        if (receipt != null) {
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scroll)
                    .testTag(AnalyticsTags.RECEIPT_LIST),
            ) {
                HeaderCard(state, receipt)
                ItemsSection(receipt, state.currencyCode)
                TotalsCard(receipt, state.currencyCode)
                NutritionSummary(state, receipt)
                ActionsSection(receipt, actions, state.splitLists.isNotEmpty(), onDelete = { confirmingDelete = true })
                Spacer(Modifier.height(40.dp))
                // Clear of the system navigation bar, which a pushed screen draws behind (edge to edge).
                Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
            }
        }
    }
    if (state.choosingList) SplitWithSheet(state.splitLists, actions.pickSplitList, actions.cancelPickingList)
    if (state.alreadySplit != null) {
        AlertDialog(
            onDismissRequest = actions.dismissAlreadySplit,
            title = { Text(stringResource(R.string.receipt_already_split)) },
            text = { Text(stringResource(R.string.receipt_already_split_message)) },
            confirmButton = {
                TextButton(onClick = actions.openExistingSplit, modifier = Modifier.testTag(AnalyticsTags.OPEN_SPLIT)) {
                    Text(stringResource(R.string.receipt_open_split))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = actions.dismissAlreadySplit,
                ) { Text(stringResource(R.string.receipt_already_split_ok)) }
            },
        )
    }
    if (confirmingDelete && receipt != null) {
        AlertDialog(
            onDismissRequest = { confirmingDelete = false },
            title = { Text(stringResource(R.string.receipt_delete_title)) },
            text = { Text(stringResource(R.string.receipt_delete_message)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmingDelete = false
                    actions.onDelete()
                }) { Text(stringResource(R.string.receipt_delete_confirm), color = ClearlistTheme.tokens.system.red) }
            },
            dismissButton = { TextButton(onClick = { confirmingDelete = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/**
 * A grouped section's header (`Items`, `Totals`) in capitals, as iOS's `.textCase(.uppercase)`: 13 pt semibold, secondary;
 * [detail] at the trailing edge.
 */
@Composable
private fun SectionHeader(
    title: String,
    detail: String? = null,
) {
    val colors = ClearlistTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Line(title.uppercase(currentLocale()), appText(13f, colors.textSecondary, FontWeight.SemiBold), Modifier.weight(1f))
        if (detail != null) Line(detail, appText(13f, colors.textTertiary))
    }
}

/** A card inset 16 from the screen's sides (`.cardStyle().padding(.horizontal, 16)`). */
@Composable
private fun InsetCard(
    padding: androidx.compose.ui.unit.Dp = 16.dp,
    spacing: androidx.compose.ui.unit.Dp = 0.dp,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier.padding(horizontal = 16.dp).analyticsCard(padding),
        verticalArrangement = Arrangement.spacedBy(spacing),
        horizontalAlignment = horizontalAlignment,
        content = content,
    )
}

/** The header card (:132-207): the store and date, the seal, payment, address, shopper and points. */
@Composable
private fun HeaderCard(
    state: ReceiptDetailState,
    receipt: Receipt,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val money = money(state.currencyCode)
    val dates = analyticsDates()
    // 8 below iOS 26's inline bar, which is 54 tall (its buttons in the top 44): 18 below this one.
    Box(Modifier.padding(top = 18.dp)) {
        InsetCard(spacing = 12.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(receipt.storeEmoji, style = appText(40f, colors.text))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    BasicText(receipt.storeName, style = appText(22f, colors.text, FontWeight.Bold))
                    Line(dates.long(receipt.receiptDate), appText(15f, colors.textSecondary))
                }
                if (receipt.isFullyVerified) {
                    Symbol("checkmark.seal.fill", 22f, tokens.system.green, contentDescription = stringResource(R.string.receipt_verified))
                }
            }
            // Android draws no Apple logo: Apple Pay gets the card glyph.
            receipt.paymentMethod?.let { method -> DetailLine(drawnSymbol(ReceiptDetail.paymentSymbol(method), "creditcard"), method) }
            receipt.storeAddress?.let { address -> DetailLine("location", address) }
            state.shopper?.let { member ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    BasicText(member.emoji, style = AppFont.app(AppTextStyle.BODY).copy(color = colors.text))
                    Line(stringResource(R.string.receipt_shopped_by, member.name), appText(14f, colors.textSecondary))
                }
            }
            state.card?.let { card ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    BasicText(card.emoji, style = AppFont.app(AppTextStyle.BODY).copy(color = colors.text))
                    Line(
                        stringResource(
                            R.string.receipt_points,
                            AnalyticsText.fixed(card.estimatedPoints(receipt.total), 0),
                            card.pointsName,
                        ),
                        appText(14f, hexColor(card.accentColorHex), FontWeight.Medium),
                    )
                    Line(
                        stringResource(R.string.receipt_points_value, money.of(card.estimatedValue(receipt.total))),
                        appText(13f, colors.textSecondary),
                    )
                }
            }
        }
    }
}

/** An icon and a line of the header, both secondary (payment method, address). */
@Composable
private fun DetailLine(
    symbol: String,
    text: String,
) {
    val colors = ClearlistTheme.colors
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Symbol(symbol, 14f, colors.textSecondary)
        BasicText(text, Modifier.weight(1f), style = appText(14f, colors.textSecondary))
    }
}

/** ITEMS (:211-251): each aisle's band on the canvas, then its lines, a hairline under each. */
@Composable
private fun ItemsSection(
    receipt: Receipt,
    currencyCode: String,
) {
    val colors = ClearlistTheme.colors
    val money = money(currencyCode)
    SectionHeader(
        stringResource(R.string.receipt_items_header),
        pluralStringResource(R.plurals.receipt_items, receipt.itemCount, receipt.itemCount),
    )
    val sections = ReceiptDetail.sections(receipt)
    if (sections.isEmpty()) return
    InsetCard(padding = 0.dp) {
        for (section in sections) {
            Row(
                Modifier.fillMaxWidth().background(colors.canvas).padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(section.category.emoji, style = appText(16f, colors.text))
                Line(section.category.displayName, appText(14f, colors.textSecondary, FontWeight.SemiBold))
            }
            for (item in section.items) {
                ItemRow(item, money)
                Divider(Modifier.padding(start = 52.dp))
            }
        }
    }
}

/** A line (:253-282): its emoji, name and "3x @ £1.45", the line's price. */
@Composable
private fun ItemRow(
    item: ReceiptItem,
    money: Money,
) {
    val colors = ClearlistTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(36.dp), contentAlignment = Alignment.Center) { BasicText(item.emoji, style = appText(28f, colors.text)) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Line(item.name, appText(16f, colors.text, FontWeight.Medium), maxLines = 2)
            if (item.quantity > 1) {
                Line(stringResource(R.string.receipt_quantity, item.quantity, money.of(item.unitPrice)), appText(13f, colors.textTertiary))
            }
        }
        Line(money.of(item.totalPrice), digitsText(16f, colors.text, FontWeight.SemiBold))
    }
}

/** TOTALS (:286-321): subtotal and tax when read, then the total. */
@Composable
private fun TotalsCard(
    receipt: Receipt,
    currencyCode: String,
) {
    val colors = ClearlistTheme.colors
    val money = money(currencyCode)
    SectionHeader(stringResource(R.string.receipt_totals))
    InsetCard(spacing = 8.dp) {
        receipt.subtotal?.let { TotalRow(stringResource(R.string.receipt_subtotal), money.of(it)) }
        receipt.tax?.let { TotalRow(stringResource(R.string.receipt_tax), money.of(it)) }
        Divider()
        Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
            Line(stringResource(R.string.receipt_total), appText(18f, colors.text, FontWeight.Bold), Modifier.weight(1f))
            Line(money.of(receipt.total), digitsText(22f, colors.text, FontWeight.Bold))
        }
    }
}

@Composable
private fun TotalRow(
    label: String,
    value: String,
) {
    val colors = ClearlistTheme.colors
    Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        Line(label, appText(15f, colors.textSecondary), Modifier.weight(1f))
        Line(value, digitsText(15f, colors.text))
    }
}

/** A macro on the receipt's donut: its name, grams bought, colour and the letter inside its slice. */
private class Macro(
    val name: String,
    val grams: Double,
    val color: Color,
    val letter: String,
)

private val PROTEIN = Color(0xFFFF3B30)
private val CARBS = Color(0xFF007AFF)
private val FAT = Color(0xFFFFCC00)

/** NUTRITION (ESTIMATED) (:335-509), when any line has figures: calories, the macro donut, Nutri-Score and NOVA. */
@Composable
private fun NutritionSummary(
    state: ReceiptDetailState,
    receipt: Receipt,
) {
    if (state.nutrition.isEmpty()) return
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val locale = currentLocale()
    val caption = AppFont.app(AppTextStyle.CAPTION).copy(color = colors.textSecondary)
    val caption2 = AppFont.app(AppTextStyle.CAPTION2)
    SectionHeader(stringResource(R.string.receipt_nutrition))
    InsetCard(spacing = 16.dp, horizontalAlignment = Alignment.CenterHorizontally) {
        receipt.estimatedTotalCalories?.takeIf { it.isFinite() }?.let { calories ->
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Line(stringResource(R.string.receipt_estimated_total), appText(13f, colors.textSecondary))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Line(
                        AnalyticsText.grouped(calories, locale),
                        AppFont
                            .app(tokens.style, 28f, FontWeight.Bold, FontDesign.ROUNDED)
                            .copy(color = colors.text, fontFeatureSettings = AppFont.TABULAR_DIGITS),
                        Modifier.alignByBaseline(),
                    )
                    Line(stringResource(R.string.receipt_kcal), appText(15f, colors.textSecondary), Modifier.alignByBaseline())
                }
            }
        }
        val macros = ReceiptDetail.macros(state.nutrition)
        if (macros.total > 0) {
            val parts =
                listOf(
                    Macro(
                        stringResource(R.string.nutrition_protein),
                        macros.protein,
                        PROTEIN,
                        stringResource(R.string.receipt_macro_protein),
                    ),
                    Macro(stringResource(R.string.nutrition_carbs), macros.carbs, CARBS, stringResource(R.string.receipt_macro_carbs)),
                    Macro(stringResource(R.string.nutrition_fat), macros.fat, FAT, stringResource(R.string.receipt_macro_fat)),
                )
            val legends = parts.map { stringResource(R.string.receipt_macro_legend, it.name, AnalyticsText.grouped(it.grams, locale)) }
            DonutChart(
                "receipt-macros",
                // Black on the fat's yellow (white was 1.5:1).
                parts.map { DonutSlice(it.grams, it.color, if (it.grams > 0) it.letter else null, darkInside = it.color == FAT) },
                140.dp,
                legends.joinToString("; "),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                parts.forEachIndexed { index, part -> LegendDot(part.color, legends[index], caption) }
            }
        }
        val scores = ReceiptDetail.nutriScoreDistribution(state.nutrition)
        if (scores.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Line(stringResource(R.string.nutrition_score_distribution), appText(13f, colors.textSecondary, FontWeight.SemiBold))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for ((score, count) in scores) {
                        Column(
                            Modifier.semantics(mergeDescendants = true) {},
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Line("$count", caption2.copy(color = colors.text, fontWeight = FontWeight.SemiBold))
                            Box(
                                Modifier.size(24.dp).background(hexColor(score.colorHex), RoundedCornerShape(4.dp)),
                                contentAlignment = Alignment.Center,
                            ) { Line(score.displayName, caption2.copy(color = hexColor(score.letterHex), fontWeight = FontWeight.Bold)) }
                        }
                    }
                }
            }
        }
        val nova = ReceiptDetail.novaDistribution(state.nutrition)
        if (nova.isNotEmpty()) {
            val total = maxOf(nova.sumOf { it.second }, 1)
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Line(stringResource(R.string.receipt_nova), appText(13f, colors.textSecondary, FontWeight.SemiBold))
                Row(Modifier.fillMaxWidth().height(12.dp).clip(StyleMetrics.Capsule)) {
                    for ((group, count) in nova) {
                        Box(Modifier.weight(count.toFloat() / total).height(12.dp).background(hexColor(group.colorHex)))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for ((group, count) in nova) {
                        LegendDot(
                            hexColor(group.colorHex),
                            stringResource(R.string.receipt_nova_count, group.displayName, count),
                            caption2.copy(color = colors.textSecondary),
                        )
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Symbol("info.circle", AppFont.size(tokens.style, AppTextStyle.CAPTION), colors.textTertiary)
            BasicText(stringResource(R.string.receipt_nutrition_disclaimer), style = caption2.copy(color = colors.textTertiary))
        }
    }
}

/** Notes, Buy Again and Delete Receipt (:552-582). */
@Composable
private fun ActionsSection(
    receipt: Receipt,
    actions: ReceiptDetailActions,
    canSplit: Boolean,
    onDelete: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    Column(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val notes = receipt.notes
        if (!notes.isNullOrEmpty()) {
            Line(stringResource(R.string.receipt_notes), appText(13f, colors.textSecondary, FontWeight.SemiBold), Modifier.fillMaxWidth())
            BasicText(notes, style = appText(15f, colors.textSecondary).copy(textAlign = TextAlign.Center))
        }
        actions.onBuyAgain?.let { buyAgain ->
            WideButton("cart.badge.plus", stringResource(R.string.receipt_buy_again), colors.text, colors.field) { buyAgain(receipt) }
        }
        // Split This Receipt, between Buy Again and Delete: where a shared list can take it (iOS :613-627).
        if (canSplit) {
            WideButton(
                "person.2",
                stringResource(R.string.receipt_detail_split),
                colors.text,
                colors.field,
                Modifier.testTag(AnalyticsTags.DETAIL_SPLIT),
                actions.startSplit,
            )
        }
        val red = tokens.system.red
        WideButton("trash", stringResource(R.string.receipt_delete), red, red.copy(alpha = 0.08f), onClick = onDelete)
    }
}

/** A full-width labelled button on a 12 pt rounded fill, pressing shrinks (`.buttonStyle(.tactile)`). */
@Composable
private fun WideButton(
    symbol: String,
    text: String,
    tint: Color,
    fill: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier
            .fillMaxWidth()
            .tactile(source)
            .clip(shape)
            .background(fill, shape)
            .clickable(source, null, role = Role.Button, onClick = onClick)
            .padding(vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(symbol, 15f, tint)
        Line(text, appText(15f, tint, FontWeight.Medium))
    }
}

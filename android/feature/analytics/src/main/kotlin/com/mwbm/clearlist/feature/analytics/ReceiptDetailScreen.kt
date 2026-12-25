package com.mwbm.clearlist.feature.analytics

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.data.GrocerySplitRequest
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.LocalItemPictures
import com.mwbm.clearlist.core.designsystem.component.LocalPageHex
import com.mwbm.clearlist.core.designsystem.component.NamedItemPicture
import com.mwbm.clearlist.core.designsystem.component.PageAction
import com.mwbm.clearlist.core.designsystem.component.PageCard
import com.mwbm.clearlist.core.designsystem.component.PageRow
import com.mwbm.clearlist.core.designsystem.component.PageScreen
import com.mwbm.clearlist.core.designsystem.component.PageSection
import com.mwbm.clearlist.core.designsystem.component.PageTitle
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.bodySize
import com.mwbm.clearlist.core.designsystem.component.noteSize
import com.mwbm.clearlist.core.designsystem.component.pageColors
import com.mwbm.clearlist.core.designsystem.currentLocale
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.designsystem.type.FontDesign
import com.mwbm.clearlist.core.featureslogic.AnalyticsText
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptDetail
import com.mwbm.clearlist.core.featureslogic.RecipeHue
import com.mwbm.clearlist.core.model.AisleCategory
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
 * A receipt (iOS `ReceiptDetailView`, ViewsReceiptDetailView.swift), from Receipts or a question on Home: back and
 * Share (its text through the Android share sheet); the shop and date, what else it says; its lines by aisle; the
 * totals; notes; its nutrition from the cache; Buy Again, Split and Delete Receipt. It closes itself once the receipt
 * has gone, deleted here or elsewhere ([onBack]).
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
    PageScreen(
        modifier,
        // Tagged only once there is a receipt to show.
        AnalyticsTags.RECEIPT_LIST.takeIf { receipt != null },
        bar = {
            // The page's title names the store; the bar doesn't repeat it.
            NavigationBar(onBack = actions.onBack, title = receipt?.let { stringResource(R.string.receipt_title) }) {
                if (receipt != null) {
                    BarButton("square.and.arrow.up", stringResource(R.string.receipt_share), {
                        actions.onShare(receipt.exportText(state.currencyCode, locale))
                    })
                }
            }
        },
        scroll = scroll,
    ) {
        if (receipt == null) return@PageScreen
        CompositionLocalProvider(LocalPageHex provides RecipeHue.hex(receipt.storeName)) {
            Header(state, receipt)
            ItemsSection(receipt, state.currencyCode)
            Totals(receipt, state.currencyCode)
            receipt.notes?.takeIf { it.isNotEmpty() }?.let { notes ->
                PageSection(stringResource(R.string.receipt_notes)) { PageRow(notes, prose = true) }
            }
            NutritionSummary(state, receipt)
            PageCard {
                actions.onBuyAgain?.let { buyAgain ->
                    PageAction(stringResource(R.string.receipt_buy_again), "cart.badge.plus", { buyAgain(receipt) })
                }
                // Split This Receipt: where a shared list can take it.
                if (state.splitLists.isNotEmpty()) {
                    PageAction(
                        stringResource(R.string.receipt_detail_split),
                        "person.2",
                        actions.startSplit,
                        Modifier.testTag(AnalyticsTags.DETAIL_SPLIT),
                    )
                }
                PageAction(stringResource(R.string.receipt_delete), "trash", { confirmingDelete = true }, destructive = true)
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

/** The shop and date, then what else the receipt says (iOS `header`). */
@Composable
private fun Header(
    state: ReceiptDetailState,
    receipt: Receipt,
) {
    val money = money(state.currencyCode)
    val accent = pageColors().accent
    val verified = stringResource(R.string.receipt_verified)
    PageTitle(
        receipt.storeName,
        detail = analyticsDates().full(receipt.receiptDate),
        trailing =
            if (receipt.isFullyVerified) {
                { Symbol("checkmark.seal.fill", 22f, accent, contentDescription = verified) }
            } else {
                null
            },
    )
    val facts = mutableListOf<Fact>()
    // Android draws no Apple logo: Apple Pay gets the card glyph.
    receipt.paymentMethod?.let {
        facts += Fact(stringResource(R.string.receipt_paid_with), it, drawnSymbol(ReceiptDetail.paymentSymbol(it), "creditcard"))
    }
    receipt.storeAddress?.let { facts += Fact(stringResource(R.string.receipt_address), it, "location") }
    state.shopper?.let { facts += Fact(stringResource(R.string.receipt_shopper), it.name, "person") }
    state.card?.let { card ->
        val points =
            stringResource(
                R.string.receipt_points_fact,
                AnalyticsText.fixed(card.estimatedPoints(receipt.total), 0),
                card.pointsName,
                money.of(card.estimatedValue(receipt.total)),
            )
        facts += Fact(stringResource(R.string.receipt_estimated_points), points, "star")
    }
    if (facts.isEmpty()) return
    PageCard {
        for (fact in facts) {
            PageRow(
                fact.text,
                Modifier.semantics(mergeDescendants = true) {},
                detail = fact.label,
                leading = { Symbol(fact.symbol, 17f, accent) },
            )
        }
    }
}

private class Fact(
    val label: String,
    val text: String,
    val symbol: String,
)

/** The lines, shelf by shelf (iOS `itemsSection`). */
@Composable
private fun ItemsSection(
    receipt: Receipt,
    currencyCode: String,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val money = money(currencyCode)
    val sections = ReceiptDetail.sections(receipt)
    // Lines from the Smart Inbox have no pictures or shelves: no column of boxes, and no lone "Other".
    val pictures =
        LocalItemPictures.current.isOn && tokens.style != ClearlistStyle.LEDGER && receipt.items.any { it.emoji != "📦" }
    val shelves = sections.any { it.category != AisleCategory.OTHER }
    PageSection(
        stringResource(R.string.receipt_items_header),
        trailing = {
            BasicText(
                pluralStringResource(R.plurals.receipt_items, receipt.itemCount, receipt.itemCount),
                style = appText(tokens.noteSize, colors.textSecondary),
            )
        },
    ) {
        if (receipt.itemCount == 0) PageRow(stringResource(R.string.receipt_no_items), prose = true)
        for (section in sections) {
            if (shelves) {
                BasicText(
                    section.category.displayName,
                    Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp).semantics { heading() },
                    style = appText(tokens.noteSize, colors.textSecondary, FontWeight.SemiBold),
                )
            }
            for (item in section.items) {
                PageRow(
                    item.name,
                    Modifier.semantics(mergeDescendants = true) {},
                    detail =
                        if (item.quantity > 1) {
                            stringResource(R.string.receipt_quantity, item.quantity, money.of(item.unitPrice))
                        } else {
                            null
                        },
                    leading =
                        if (pictures) {
                            { NamedItemPicture(item.name, 26f, emoji = item.emoji, aisle = item.category) }
                        } else {
                            null
                        },
                    trailing = { Price(money.of(item.totalPrice)) },
                )
            }
        }
    }
}

/** Subtotal and tax when read, then the total (iOS `totalsSection`). */
@Composable
private fun Totals(
    receipt: Receipt,
    currencyCode: String,
) {
    val tokens = ClearlistTheme.tokens
    val money = money(currencyCode)
    PageSection(stringResource(R.string.receipt_totals)) {
        receipt.subtotal?.let { TotalRow(stringResource(R.string.receipt_subtotal)) { Price(money.of(it)) } }
        receipt.tax?.let { TotalRow(stringResource(R.string.receipt_tax)) { Price(money.of(it)) } }
        TotalRow(stringResource(R.string.receipt_total)) {
            val (size, weight) =
                when (tokens.style) {
                    ClearlistStyle.LEDGER -> 22f to FontWeight.Medium
                    ClearlistStyle.COMPACT -> 18f to FontWeight.Bold
                    else -> 22f to FontWeight.Bold
                }
            BasicText(money.of(receipt.total), style = digitsText(size, tokens.colors.text, weight))
        }
    }
}

@Composable
private fun TotalRow(
    label: String,
    value: @Composable () -> Unit,
) = PageRow(label, Modifier.semantics(mergeDescendants = true) {}, trailing = value)

@Composable
private fun Price(text: String) {
    val tokens = ClearlistTheme.tokens
    BasicText(text, style = digitsText(tokens.bodySize, tokens.colors.text, FontWeight.Medium))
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
    PageSection(stringResource(R.string.receipt_nutrition)) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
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
                FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                                ) {
                                    Line(
                                        score.displayName,
                                        caption2.copy(color = hexColor(score.letterHex), fontWeight = FontWeight.Bold),
                                    )
                                }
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
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
}

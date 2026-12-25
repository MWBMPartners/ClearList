package com.mwbm.clearlist.feature.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.AccentButton
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.tactile
import com.mwbm.clearlist.core.designsystem.currentLocale
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.designsystem.type.FontDesign
import com.mwbm.clearlist.core.featureslogic.Analytics
import com.mwbm.clearlist.core.featureslogic.AnalyticsSection
import com.mwbm.clearlist.core.featureslogic.AnalyticsSectionData
import com.mwbm.clearlist.core.featureslogic.AnalyticsSeries
import com.mwbm.clearlist.core.featureslogic.AnalyticsText
import com.mwbm.clearlist.core.featureslogic.ItemDetail
import com.mwbm.clearlist.core.featureslogic.ItemLookup
import com.mwbm.clearlist.core.featureslogic.ItemStats
import com.mwbm.clearlist.core.model.NovaGroup
import com.mwbm.clearlist.core.model.NutriScore
import kotlin.math.abs
import kotlin.math.roundToInt

// The eight sections of the Analytics tab, each as iOS lays it out (ViewsAnalyticsView.swift:334-1560).

/** A hairline between rows (SwiftUI `Divider`). */
@Composable
internal fun Divider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(0.5.dp).background(ClearlistTheme.colors.separator))
}

/** A message in a card with nothing to show, centred in the secondary colour (14 pt). */
@Composable
private fun CardMessage(
    text: String,
    vertical: Dp,
) {
    BasicText(
        text,
        Modifier.fillMaxWidth().padding(vertical = vertical, horizontal = 8.dp),
        style = appText(14f, ClearlistTheme.colors.textSecondary).copy(textAlign = TextAlign.Center),
    )
}

/** A card of rows: [content] stacked 12 apart (`VStack(alignment: .leading, spacing: 12)`). */
@Composable
private fun Card(
    modifier: Modifier = Modifier,
    padding: Dp = 16.dp,
    spacing: Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.analyticsCard(padding), verticalArrangement = Arrangement.spacedBy(spacing), content = content)
}

/** A card's header: its title and, at the trailing edge, an SF Symbol. */
@Composable
private fun CardHeader(
    title: String,
    symbol: String?,
    symbolTint: Color = ClearlistTheme.colors.textSecondary,
    size: Float = 17f,
    weight: FontWeight = FontWeight.Bold,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Line(title, appText(size, ClearlistTheme.colors.text, weight), Modifier.weight(1f))
        if (symbol != null) Symbol(symbol, 17f, symbolTint)
    }
}

/** A figure over its caption (`VStack(alignment: .leading, spacing: 2)`). */
@Composable
private fun Figure(
    value: String,
    caption: String,
    size: Float,
    digits: Boolean = true,
) {
    val colors = ClearlistTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Line(value, if (digits) digitsText(size, colors.text, FontWeight.Bold) else appText(size, colors.text, FontWeight.Bold))
        Line(caption, appText(13f, colors.textSecondary))
    }
}

// Overview

@Composable
internal fun OverviewSection(
    state: AnalyticsState,
    data: AnalyticsSectionData.Overview?,
    actions: AnalyticsActions,
) {
    val money = money(state.currencyCode)
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (data != null) {
            ThisMonthCard(data.overview, money)
            ThisYearCard(data.overview, money)
            if (state.hasLoyaltyCards) {
                LinkCard(
                    symbol = "star.fill",
                    tint = systemYellow(),
                    title = stringResource(R.string.overview_loyalty),
                    detail =
                        stringResource(
                            R.string.overview_points_this_month,
                            AnalyticsText.fixed(data.overview.monthlyLoyaltyPoints, 0),
                        ),
                    onClick = { actions.onSelectSection(AnalyticsSection.LOYALTY_POINTS) },
                )
            }
        }
        val basketTracker = actions.onOpenBasketTracker
        if (state.trackedBaskets > 0 && basketTracker != null) {
            LinkCard(
                symbol = "basket.fill",
                tint = ClearlistTheme.tokens.brand,
                title = stringResource(R.string.overview_basket_tracker),
                detail = pluralStringResource(R.plurals.overview_baskets_tracked, state.trackedBaskets, state.trackedBaskets),
                onClick = basketTracker,
            )
        }
        if (!state.hasReceipts) EmptyAnalyticsCard(actions.onScanReceipt)
    }
}

/** This Month (:419-480): the total, the change against last month to date, shops and the average per shop. */
@Composable
private fun ThisMonthCard(
    overview: Analytics.Overview,
    money: Money,
) {
    val colors = ClearlistTheme.colors
    val system = ClearlistTheme.tokens.system
    val change = AnalyticsText.monthChange(overview)
    val average = if (overview.monthTrips > 0) overview.monthTotal / overview.monthTrips else 0.0
    Card {
        CardHeader(stringResource(R.string.overview_this_month), "calendar", size = 15f, weight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Line(money.of(overview.monthTotal), digitsText(34f, colors.text, FontWeight.Bold))
            if (overview.lastMonthToDateTotal > 0) {
                // A rise in the warning colour, a fall with a green arrow: red and green text don't pass contrast (iOS).
                val up = change >= 0
                val arrow = if (up) WarningText.color() else system.green
                val percent = AnalyticsText.changePercent(change)
                // TalkBack reads it as one phrase, the direction in words, in place of its number (iOS's accessibilityLabel).
                val label = stringResource(if (up) R.string.change_up else R.string.change_down, percent)
                Row(
                    Modifier
                        .background((if (up) system.orange else system.green).copy(alpha = 0.12f), RoundedCornerShape(percent = 50))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .semantics(mergeDescendants = true) { contentDescription = label },
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Symbol(if (up) "arrow.up.right" else "arrow.down.right", 13f, arrow)
                    Line(
                        percent,
                        appText(13f, if (up) arrow else colors.text, FontWeight.SemiBold),
                        Modifier.semantics { hideFromAccessibility() },
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Figure(overview.monthTrips.toString(), stringResource(R.string.overview_trips), 20f, digits = false)
            Figure(money.of(average), stringResource(R.string.overview_avg_trip), 20f)
        }
    }
}

/** This Year (:482-523): the total, the average per calendar month so far, and the highest month. */
@Composable
private fun ThisYearCard(
    overview: Analytics.Overview,
    money: Money,
) {
    val colors = ClearlistTheme.colors
    val dates = analyticsDates()
    Card {
        CardHeader(stringResource(R.string.overview_this_year), "chart.line.uptrend.xyaxis", size = 15f, weight = FontWeight.SemiBold)
        Line(money.of(overview.yearTotal), digitsText(28f, colors.text, FontWeight.Bold))
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Figure(money.whole(overview.yearTotal / maxOf(1, overview.monthsThisYear)), stringResource(R.string.overview_avg_month), 18f)
            overview.topMonth?.let { top ->
                Figure(money.whole(top.amount), stringResource(R.string.overview_highest, dates.month(top.date)), 18f)
            }
        }
    }
}

/** The overview's Loyalty Points and Basket Tracker cards (:359-417): an icon, two lines and a chevron; pressing shrinks. */
@Composable
private fun LinkCard(
    symbol: String,
    tint: Color,
    title: String,
    detail: String,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .tactile(source)
            .analyticsCard(14.dp)
            .clickable(source, null, role = Role.Button, onClick = onClick),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(36.dp), contentAlignment = Alignment.Center) { Symbol(symbol, 22f, tint) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Line(title, appText(15f, colors.text, FontWeight.SemiBold))
            Line(detail, appText(13f, colors.textSecondary))
        }
        Symbol("chevron.right", 13f, quaternaryLabel())
    }
}

/**
 * No receipts yet (iOS's `ContentUnavailableView`, ViewsAnalyticsView.swift:530-541): the chart glyph, "No Receipts Yet", what to
 * do and, once scanning exists, Scan Receipt.
 */
@Composable
private fun EmptyAnalyticsCard(onScanReceipt: (() -> Unit)?) {
    AnalyticsEmptyState(
        "chart.bar.xaxis",
        stringResource(R.string.overview_empty_title),
        stringResource(R.string.overview_empty),
        action = stringResource(R.string.scan_receipt_action),
        actionSymbol = "camera.fill",
        onAction = onScanReceipt,
    )
}

/**
 * An empty state as the app draws iOS's `ContentUnavailableView` (Receipts, Basket Tracker): the glyph, the title, what to
 * do, and at most one button, centred. It sits in the section's scrolling column, so it keeps its own height.
 */
@Composable
private fun AnalyticsEmptyState(
    symbol: String,
    title: String,
    message: String,
    action: String? = null,
    actionSymbol: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val colors = ClearlistTheme.colors
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Symbol(symbol, 44f, colors.textSecondary)
        Spacer(Modifier.height(14.dp))
        BasicText(
            title,
            Modifier.semantics { heading() },
            style = appText(22f, colors.text, FontWeight.Bold).copy(textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(4.dp))
        BasicText(message, style = appText(15f, colors.textSecondary).copy(textAlign = TextAlign.Center))
        if (action != null && onAction != null) {
            Spacer(Modifier.height(16.dp))
            AccentButton(action, onAction, Modifier.padding(horizontal = 16.dp), symbol = actionSymbol)
        }
    }
}

// Spending

@Composable
internal fun SpendingSection(
    state: AnalyticsState,
    data: AnalyticsSectionData.Spending?,
    series: AnalyticsSeries.Spending?,
    actions: AnalyticsActions,
) {
    val money = money(state.currencyCode)
    val dates = analyticsDates()
    val title = stringResource(R.string.spending_title)
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PeriodPicker(state.period, actions.onSelectPeriod)
        Card {
            CardTitle(title)
            val points = series?.points
            when {
                // Not worked out yet: the chart's height is kept so nothing jumps.
                points == null -> Spacer(Modifier.height(220.dp))
                points.isEmpty() ->
                    Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                        Line(stringResource(R.string.spending_empty), appText(14f, ClearlistTheme.colors.textSecondary))
                    }
                else -> {
                    val marks =
                        remember(points, money, dates) {
                            points.map { ChartPoint(chartDay(it.date), it.amount, dates.monthDay(it.date), money.of(it.amount)) }
                        }
                    SpendingChart(marks, money, dates, chartDescription(title, marks))
                }
            }
            IntervalPicker(state.interval, actions.onSelectInterval)
        }
        val changes = data?.priceChanges.orEmpty()
        if (changes.isNotEmpty()) {
            Card {
                CardTitle(stringResource(R.string.price_changes_title))
                changes.forEachIndexed { index, change ->
                    val colors = ClearlistTheme.colors
                    val up = change.changePercent > 0
                    // Dearer in the warning colour, cheaper with a green arrow (iOS): red and green text don't pass contrast.
                    val tint = if (up) WarningText.color() else ClearlistTheme.tokens.system.green
                    val percent = "${AnalyticsText.fixed(abs(change.changePercent), 0)}%"
                    // TalkBack reads the change as one phrase, the direction in words, in place of its number (iOS).
                    val label = stringResource(if (up) R.string.change_up else R.string.change_down, percent)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        BasicText(change.emoji, style = appText(24f, colors.text))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Line(AnalyticsText.capitalized(change.name), appText(15f, colors.text, FontWeight.Medium), maxLines = 2)
                            Line(
                                stringResource(R.string.price_change_prices, money.of(change.oldPrice), money.of(change.newPrice)),
                                appText(13f, colors.textSecondary),
                            )
                        }
                        Row(
                            Modifier.semantics(mergeDescendants = true) { contentDescription = label },
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Symbol(if (up) "arrow.up" else "arrow.down", 14f, tint)
                            Line(
                                percent,
                                appText(14f, if (up) tint else colors.text, FontWeight.SemiBold),
                                Modifier.semantics { hideFromAccessibility() },
                            )
                        }
                    }
                    if (index < changes.lastIndex) Divider()
                }
            }
        }
    }
}

// Categories

@Composable
internal fun CategoriesSection(
    state: AnalyticsState,
    data: AnalyticsSectionData.Categories?,
    actions: AnalyticsActions,
) {
    val money = money(state.currencyCode)
    val colors = ClearlistTheme.colors
    val title = stringResource(R.string.categories_title)
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PeriodPicker(state.period, actions.onSelectPeriod)
        if (data != null) {
            Card {
                CardTitle(title)
                if (data.breakdown.isEmpty()) {
                    CardMessage(stringResource(R.string.no_data_for_period), 40.dp)
                } else {
                    val marks =
                        data.breakdown.map {
                            ChartPoint(
                                0.0,
                                it.amount,
                                it.category.displayName,
                                "${money.of(it.amount)}, ${AnalyticsText.fixed(it.percentage, 0)}%",
                            )
                        }
                    DonutChart(
                        "categories",
                        data.breakdown.map { DonutSlice(it.amount, hexColor(it.category.colorHex)) },
                        220.dp,
                        chartDescription(title, marks),
                        spacing = SECTOR_GAP,
                    )
                    for (item in data.breakdown) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(12.dp).background(hexColor(item.category.colorHex), CircleShape))
                            Line(
                                "${item.category.emoji} ${item.category.displayName}",
                                appText(14f, colors.text, FontWeight.Medium),
                                Modifier.weight(1f),
                            )
                            Line(money.of(item.amount), digitsText(14f, colors.text))
                            // iOS's 36 wide, wider at a large font scale rather than cut (M14a).
                            BasicText(
                                "${AnalyticsText.fixed(item.percentage, 0)}%",
                                Modifier.widthIn(min = 36.dp),
                                style = appText(13f, colors.textSecondary).copy(textAlign = TextAlign.End),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Swift's `angularInset: 2` insets each side of a sector by 2 pt: 4 between neighbours. */
private val SECTOR_GAP = 4.dp

// Stores

@Composable
internal fun StoresSection(
    state: AnalyticsState,
    data: AnalyticsSectionData.Stores?,
    actions: AnalyticsActions,
) {
    val money = money(state.currencyCode)
    val colors = ClearlistTheme.colors
    val title = stringResource(R.string.analytics_stores_title)
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PeriodPicker(state.period, actions.onSelectPeriod)
        if (data != null) {
            Card {
                CardTitle(title)
                if (data.stores.isEmpty()) {
                    CardMessage(stringResource(R.string.no_data_for_period), 40.dp)
                } else {
                    val marks =
                        data.stores.mapIndexed {
                            index,
                            store,
                            ->
                            ChartPoint(index.toDouble(), store.averageSpend, store.store, money.of(store.averageSpend))
                        }
                    BarChart(
                        "stores",
                        marks,
                        listOf(SolidColor(colors.accentFill)),
                        cornerRadius = 6.dp,
                        height = 200.dp,
                        description = chartDescription(title, marks),
                        valueLabel = { money.whole(it) },
                        axisLabel = { money.whole(it) },
                    )
                    data.stores.forEachIndexed { index, store ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            BasicText("🏪", style = appText(24f, colors.text))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Line(store.store, appText(15f, colors.text, FontWeight.Medium), maxLines = 2)
                                Line(
                                    pluralStringResource(R.plurals.stores_visits, store.tripCount, store.tripCount),
                                    appText(13f, colors.textSecondary),
                                )
                            }
                            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Line(money.of(store.totalSpend), digitsText(15f, colors.text, FontWeight.SemiBold))
                                Line(stringResource(R.string.avg_per_trip, money.of(store.averageSpend)), appText(12f, colors.textTertiary))
                            }
                        }
                        if (index < data.stores.lastIndex) Divider()
                    }
                }
            }
        }
    }
}

// Items

@Composable
internal fun ItemsSection(
    state: AnalyticsState,
    data: AnalyticsSectionData.Items?,
    actions: AnalyticsActions,
) {
    val money = money(state.currencyCode)
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PeriodPicker(state.period, actions.onSelectPeriod)
        if (data != null) {
            Card {
                CardTitle(stringResource(R.string.items_most_purchased))
                if (data.topItems.isEmpty()) {
                    CardMessage(stringResource(R.string.no_data_for_period), 20.dp)
                } else {
                    data.topItems.forEachIndexed { index, item ->
                        RankedRow(
                            index,
                            item.emoji,
                            AnalyticsText.capitalized(item.name),
                            pluralStringResource(R.plurals.items_bought_times, item.count, item.count),
                            null,
                            money.of(item.totalSpend),
                        )
                        if (index < data.topItems.lastIndex) Divider(Modifier.padding(start = 56.dp))
                    }
                }
            }
            FrequencyCard(data.frequency, money)
        }
        LookupCard(state, actions, money)
    }
}

/** A ranked row (:1310-1337, :1455-1493): the place, the emoji, the name and how often, the amount at the end. */
@Composable
private fun RankedRow(
    index: Int,
    emoji: String,
    name: String,
    detail: String,
    every: String?,
    amount: String?,
) {
    val colors = ClearlistTheme.colors
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicText(
            "${index + 1}",
            Modifier.width(20.dp),
            style = appText(14f, colors.textSecondary, FontWeight.Bold).copy(textAlign = TextAlign.Center),
        )
        BasicText(emoji, style = appText(24f, colors.text))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Line(name, appText(15f, colors.text, FontWeight.Medium), maxLines = 2)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Line(detail, appText(13f, colors.textSecondary))
                if (every != null) Line(every, appText(12f, colors.textTertiary, FontWeight.Medium))
            }
        }
        if (amount != null) Line(amount, digitsText(15f, colors.text, FontWeight.SemiBold))
    }
}

/** Shopping Frequency (:1443-1497): the most ticked-off items, how often and how far apart, priced from receipts. */
@Composable
private fun FrequencyCard(
    items: List<Analytics.CheckOffFrequencyItem>,
    money: Money,
) {
    Card {
        CardTitle(stringResource(R.string.frequency_title))
        if (items.isEmpty()) {
            CardMessage(stringResource(R.string.frequency_empty), 20.dp)
        } else {
            items.forEachIndexed { index, item ->
                RankedRow(
                    index,
                    item.emoji,
                    AnalyticsText.capitalized(item.name),
                    pluralStringResource(R.plurals.items_bought_times, item.checkOffCount, item.checkOffCount),
                    AnalyticsText.everyDays(item.averageDaysBetween)?.let { pluralStringResource(R.plurals.frequency_every, it, it) },
                    item.averagePrice?.let { money.of(it) },
                )
                if (index < items.lastIndex) Divider(Modifier.padding(start = 56.dp))
            }
        }
    }
}

/** Item Lookup (:1346-1376): the field, then what receipts and check-offs say about the item it finds. */
@Composable
private fun LookupCard(
    state: AnalyticsState,
    actions: AnalyticsActions,
    money: Money,
) {
    val colors = ClearlistTheme.colors
    Card {
        CardTitle(stringResource(R.string.lookup_title))
        LookupField(state.lookupText, actions.onLookup)
        val lookup = state.lookup
        if (state.lookupText.isNotEmpty() && lookup != null) {
            val receipt = lookup.receiptStats
            val checkOff = lookup.checkOffStats
            when {
                receipt != null -> ItemStatsView(receipt, lookup, money)
                checkOff != null -> CheckOffStatsView(checkOff, money)
                else -> BasicText(stringResource(R.string.lookup_nothing, state.lookupText), style = appText(14f, colors.textSecondary))
            }
            if (receipt != null && checkOff != null) {
                Divider()
                CheckOffStatsView(checkOff, money)
            }
        }
    }
}

/** SwiftUI's `.roundedBorder` text field: the system background, a hairline border, 5 pt corners, body text. */
@Composable
private fun LookupField(
    text: String,
    onChange: (String) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val style = AppFont.app(AppTextStyle.BODY).copy(color = colors.text)
    val shape = RoundedCornerShape(5.dp)
    BasicTextField(
        value = text,
        onValueChange = onChange,
        singleLine = true,
        textStyle = style,
        cursorBrush = SolidColor(colors.accent),
        modifier = Modifier.fillMaxWidth().testTag(AnalyticsTags.LOOKUP_FIELD),
        decorationBox = { field ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(if (tokens.darkMode) Color(0xFF1C1C1E) else Color.White, shape)
                    .border(0.5.dp, colors.separator, shape)
                    .padding(horizontal = 7.dp, vertical = 6.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (text.isEmpty()) Line(stringResource(R.string.lookup_prompt), style.copy(color = tokens.system.placeholder))
                field()
            }
        },
    )
}

/** What receipts say about an item (:1379-1439): its figures in a two-column grid, then its price history. */
@Composable
private fun ItemStatsView(
    stats: ItemStats,
    lookup: ItemLookup,
    money: Money,
) {
    val cells =
        buildList {
            add(stringResource(R.string.stat_avg_price) to money.of(stats.averagePrice))
            add(stringResource(R.string.stat_times_bought) to stats.purchaseCount.toString())
            add(
                stringResource(R.string.stat_price_range) to
                    stringResource(R.string.stat_range, money.of(stats.minPrice), money.of(stats.maxPrice)),
            )
            add(stringResource(R.string.stat_total_spent) to money.of(stats.totalSpend))
            ItemDetail.purchaseIntervalDays(stats.averageDaysBetween)?.let {
                add(stringResource(R.string.stat_buy_every) to pluralStringResource(R.plurals.buy_every_days, it, it))
            }
            add(stringResource(R.string.stat_avg_qty) to AnalyticsText.fixed(stats.averageQuantity, 1))
            stats.cheapestStore?.let { add(stringResource(R.string.stat_cheapest_at) to it) }
        }
    val dates = analyticsDates()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ItemHeader(stats.emoji, AnalyticsText.capitalized(stats.name))
        StatGrid(cells)
        if (lookup.priceHistory.size >= 2) {
            val title = stringResource(R.string.price_history)
            Line(title, appText(15f, ClearlistTheme.colors.text, FontWeight.SemiBold), Modifier.padding(top = 4.dp))
            val history = lookup.priceHistory
            val marks =
                remember(history, money, dates) {
                    history.map { ChartPoint(chartDay(it.first), it.second, dates.monthDay(it.first), money.of(it.second)) }
                }
            PriceHistoryChart(marks, money, chartDescription(title, marks))
        }
    }
}

/** What check-offs say about an item (:1501-1535). */
@Composable
private fun CheckOffStatsView(
    item: Analytics.CheckOffFrequencyItem,
    money: Money,
) {
    val dates = analyticsDates()
    val cells =
        buildList {
            add(stringResource(R.string.stat_times_bought) to item.checkOffCount.toString())
            ItemDetail.purchaseIntervalDays(item.averageDaysBetween)?.let {
                add(stringResource(R.string.stat_buy_every) to pluralStringResource(R.plurals.buy_every_days, it, it))
            }
            item.averagePrice?.let { add(stringResource(R.string.stat_avg_price) to money.of(it)) }
            item.averageQuantity?.let { add(stringResource(R.string.stat_avg_qty) to AnalyticsText.fixed(it, 1)) }
            item.cheapestStore?.let { add(stringResource(R.string.stat_cheapest_at) to it) }
            item.lastCheckedOff?.let { add(stringResource(R.string.stat_last_bought) to dates.medium(it)) }
        }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ItemHeader(item.emoji, AnalyticsText.capitalized(item.name))
        StatGrid(cells)
    }
}

@Composable
private fun ItemHeader(
    emoji: String,
    name: String,
) {
    val colors = ClearlistTheme.colors
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicText(emoji, style = appText(32f, colors.text))
        Line(name, appText(18f, colors.text, FontWeight.Bold), Modifier.weight(1f), maxLines = 2)
    }
}

/** `LazyVGrid` of two flexible columns, 12 between rows: each cell its title over its value, on the canvas. */
@Composable
private fun StatGrid(cells: List<Pair<String, String>>) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (row in cells.chunked(2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((title, value) in row) StatCell(title, value, Modifier.weight(1f))
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** iOS `statCell` (:1546-1560). */
@Composable
private fun StatCell(
    title: String,
    value: String,
    modifier: Modifier,
) {
    val colors = ClearlistTheme.colors
    Column(
        modifier.background(colors.canvas, RoundedCornerShape(8.dp)).padding(10.dp).semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Line(title, appText(12f, colors.textSecondary))
        // `.lineLimit(2).minimumScaleFactor(0.8)`: a long value takes two lines, then shrinks to 80% before it's cut short.
        BasicText(
            value,
            style = digitsText(16f, colors.text, FontWeight.SemiBold),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            autoSize = TextAutoSize.StepBased(minFontSize = (16f * 0.8f).sp, maxFontSize = 16.sp, stepSize = 0.2.sp),
        )
    }
}

// Nutrition

private val PROTEIN = Color(0xFFFF3B30)
private val CARBS = Color(0xFF007AFF)
private val FAT = Color(0xFFFFCC00)

@Composable
internal fun NutritionSection(
    state: AnalyticsState,
    data: AnalyticsSectionData.Nutrition?,
    trend: AnalyticsSeries.NutriScoreTrend?,
    actions: AnalyticsActions,
) {
    val colors = ClearlistTheme.colors
    val locale = currentLocale()
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PeriodPicker(state.period, actions.onSelectPeriod)
        val report = data?.report
        when {
            report != null -> {
                NutritionProfileCard(report.summary)
                TrendCard(state, trend?.points.orEmpty(), actions)
                if (report.categoryNutrition.isNotEmpty()) {
                    val title = stringResource(R.string.nutrition_by_category)
                    val shown = report.categoryNutrition.take(8)
                    val marks =
                        shown.map {
                            ChartPoint(
                                0.0,
                                it.caloriePercentage,
                                it.category.displayName,
                                "${AnalyticsText.grouped(it.caloriePercentage, locale)}%",
                            )
                        }
                    Card {
                        CardTitle(title)
                        HorizontalBarChart(
                            shown.map { Triple(it.category.displayName, it.caloriePercentage, hexColor(it.category.colorHex)) },
                            chartDescription(title, marks),
                        ) { "${AnalyticsText.grouped(it, locale)}%" }
                    }
                }
                if (report.best.isNotEmpty()) {
                    Card {
                        CardTitle(stringResource(R.string.nutrition_healthiest))
                        Leaderboard(report.best)
                    }
                }
                if (report.watch.isNotEmpty()) {
                    Card {
                        CardTitle(stringResource(R.string.nutrition_consider))
                        BasicText(stringResource(R.string.nutrition_consider_message), style = caption(colors.textSecondary))
                        Leaderboard(report.watch)
                    }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(colors.surface.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Symbol("info.circle", AppFont.size(ClearlistTheme.style, AppTextStyle.SUBHEADLINE), colors.textSecondary)
                    BasicText(stringResource(R.string.nutrition_disclaimer), Modifier.weight(1f), style = caption(colors.textSecondary))
                }
            }
            // No data yet: the app's empty state (iOS's `ContentUnavailableView`, ViewsAnalyticsView.swift:801-805).
            data != null ->
                AnalyticsEmptyState(
                    "leaf",
                    stringResource(R.string.nutrition_empty_title),
                    stringResource(R.string.nutrition_empty_message),
                )
        }
    }
}

@Composable
private fun caption(color: Color) = AppFont.app(AppTextStyle.CAPTION).copy(color = color)

@Composable
private fun caption2(
    color: Color,
    weight: FontWeight? = null,
) = AppFont.app(AppTextStyle.CAPTION2, weight).copy(color = color)

/** "Your Grocery Nutrition Profile" (:555-670): calories per shop, the macro donut, Nutri-Score and NOVA. */
@Composable
private fun NutritionProfileCard(summary: Analytics.NutritionSummary) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val locale = currentLocale()
    Column(Modifier.analyticsCard(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            CardTitle(stringResource(R.string.nutrition_profile))
            Line(
                pluralStringResource(R.plurals.nutrition_based_on, summary.receiptCount, summary.receiptCount),
                appText(13f, colors.textSecondary),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Symbol("flame.fill", AppFont.size(tokens.style, AppTextStyle.BODY), tokens.system.orange)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Line(stringResource(R.string.nutrition_avg_per_shop), caption(colors.textSecondary))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
                    Line(
                        AnalyticsText.grouped(summary.avgCaloriesPerShop, locale),
                        AppFont
                            .app(tokens.style, 24f, FontWeight.Bold, FontDesign.ROUNDED)
                            .copy(color = colors.text, fontFeatureSettings = AppFont.TABULAR_DIGITS),
                        Modifier.alignByBaseline(),
                    )
                    Line(stringResource(R.string.nutrition_kcal_est), caption(colors.textSecondary), Modifier.alignByBaseline())
                }
            }
        }
        val total = summary.totalProtein + summary.totalCarbs + summary.totalFat
        if (total > 0) {
            val protein = stringResource(R.string.nutrition_protein)
            val carbs = stringResource(R.string.nutrition_carbs)
            val fat = stringResource(R.string.nutrition_fat)
            val parts =
                listOf(
                    Triple(protein, summary.totalProtein, PROTEIN),
                    Triple(carbs, summary.totalCarbs, CARBS),
                    Triple(fat, summary.totalFat, FAT),
                )
            val legends =
                parts.map {
                    stringResource(
                        R.string.nutrition_legend,
                        it.first,
                        AnalyticsText.grouped(it.second / total * 100, locale),
                    )
                }
            DonutChart(
                "macros",
                parts.map { DonutSlice(it.second, it.third) },
                160.dp,
                legends.joinToString("; "),
            )
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally)) {
                parts.forEachIndexed { index, part -> LegendDot(part.third, legends[index], caption(colors.textSecondary)) }
            }
        }
        val scores = summary.nutriScoreDistribution
        if (scores.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Line(stringResource(R.string.nutrition_score_distribution), appText(14f, colors.text, FontWeight.SemiBold))
                ScoreBar(scores)
            }
        }
        val nova = summary.novaDistribution
        if (nova.isNotEmpty()) {
            val novaTotal = nova.values.sum()
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Line(stringResource(R.string.nutrition_processing), appText(14f, colors.text, FontWeight.SemiBold))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (group in NovaGroup.entries) {
                        val count = nova[group] ?: continue
                        Column(
                            Modifier.weight(1f).semantics(mergeDescendants = true) {},
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            BasicText(group.emoji, style = AppFont.app(AppTextStyle.TITLE3).copy(color = colors.text))
                            Line(
                                stringResource(
                                    R.string.nutrition_percent,
                                    AnalyticsText.grouped(
                                        count.toDouble() / maxOf(novaTotal, 1) * 100,
                                        locale,
                                    ),
                                ),
                                AppFont.app(AppTextStyle.CAPTION, FontWeight.SemiBold).copy(color = colors.text),
                            )
                            Line(group.displayName, caption2(colors.textSecondary))
                        }
                    }
                }
            }
        }
    }
}

/** Each score's share of the distribution in whole percent, A to E, those with none left out (the bar's own total). */
internal fun nutriScoreShares(scores: Map<NutriScore, Int>): List<Pair<NutriScore, Int>> {
    val total = maxOf(scores.values.sum(), 1)
    return listOf(NutriScore.A, NutriScore.B, NutriScore.C, NutriScore.D, NutriScore.E)
        .filter { (scores[it] ?: 0) > 0 }
        .map { it to (((scores[it] ?: 0).toDouble() / total * 100).roundToInt()) }
}

/** The bar in words, every share A to E: "A 40%, B 30%" (iOS `nutriScoreSpoken`); [share] words one score's part. */
internal fun nutriScoreSpoken(
    scores: Map<NutriScore, Int>,
    share: (NutriScore, Int) -> String,
): String = nutriScoreShares(scores).joinToString(", ") { (score, percent) -> share(score, percent) }

/** The Nutri-Score distribution (:607-638): one capsule split A to E by share, a letter on each wide enough part. */
@Composable
private fun ScoreBar(scores: Map<NutriScore, Int>) {
    val total = maxOf(scores.values.sum(), 1)
    val shown = listOf(NutriScore.A, NutriScore.B, NutriScore.C, NutriScore.D, NutriScore.E).filter { (scores[it] ?: 0) > 0 }
    // The parts under 8% carry no letter and none has a share on screen: TalkBack gets every one (iOS `accessibilityValue`).
    val title = stringResource(R.string.nutrition_score_distribution)
    val resources = LocalContext.current.resources
    val spoken =
        nutriScoreSpoken(scores) { score, percent -> resources.getString(R.string.nutrition_score_share, score.displayName, percent) }
    Row(
        Modifier
            .fillMaxWidth()
            .height(24.dp)
            .clip(RoundedCornerShape(percent = 50))
            .clearAndSetSemantics { contentDescription = "$title, $spoken" },
    ) {
        for (score in shown) {
            val fraction = (scores[score] ?: 0).toFloat() / total
            Box(Modifier.weight(fraction).height(24.dp).background(hexColor(score.colorHex)), contentAlignment = Alignment.Center) {
                if (fraction > 0.08f) Line(score.displayName, caption2(hexColor(score.letterHex), FontWeight.Bold))
            }
        }
    }
}

/** Nutri-Score Trend (:672-718): the interval picker stays, so a sparse interval can be changed. */
@Composable
private fun TrendCard(
    state: AnalyticsState,
    points: List<Analytics.NutriScorePoint>,
    actions: AnalyticsActions,
) {
    val dates = analyticsDates()
    val title = stringResource(R.string.nutrition_trend)
    Card {
        CardTitle(title)
        IntervalPicker(state.interval, actions.onSelectInterval)
        if (points.size < 2) {
            CardMessage(stringResource(R.string.nutrition_trend_empty), 20.dp)
        } else {
            val marks =
                remember(points, dates) {
                    val letters = listOf("E", "D", "C", "B", "A")
                    points.map {
                        val grade = letters[(Math.round(it.averageScore).toInt() - 1).coerceIn(0, 4)]
                        ChartPoint(chartDay(it.date), it.averageScore, dates.monthDay(it.date), grade)
                    }
                }
            NutriScoreTrendChart(marks, chartDescription(title, marks))
        }
    }
}

/** Healthiest Purchases and Items to Consider (:752-788, :829-847): a scrolling row of 80 pt cards. */
@Composable
private fun Leaderboard(items: List<Analytics.ItemNutrition>) {
    val colors = ClearlistTheme.colors
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for (item in items) {
            Column(
                Modifier
                    .width(80.dp)
                    .background(colors.field, RoundedCornerShape(10.dp))
                    .padding(vertical = 8.dp)
                    .semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                BasicText(item.emoji, style = AppFont.app(AppTextStyle.TITLE2).copy(color = colors.text))
                // The whole name, wrapped to two lines in the 80 pt card (iOS).
                Line(item.name, caption(colors.text).copy(textAlign = TextAlign.Center), Modifier.padding(horizontal = 2.dp), maxLines = 2)
                Line(
                    item.nutriScore.displayName,
                    caption2(hexColor(item.nutriScore.letterHex), FontWeight.Bold),
                    Modifier
                        .background(hexColor(item.nutriScore.colorHex), RoundedCornerShape(percent = 50))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}

// Points

@Composable
internal fun LoyaltySection(
    state: AnalyticsState,
    data: AnalyticsSectionData.LoyaltyPoints?,
    series: AnalyticsSeries.LoyaltyPoints?,
    actions: AnalyticsActions,
) {
    val money = money(state.currencyCode)
    val colors = ClearlistTheme.colors
    val dates = analyticsDates()
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PeriodPicker(state.period, actions.onSelectPeriod)
        if (data != null) {
            Card {
                CardHeader(stringResource(R.string.points_title), "star.fill", symbolTint = systemYellow())
                if (data.summary.isEmpty()) {
                    CardMessage(stringResource(R.string.points_empty), 20.dp)
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        Figure(AnalyticsText.fixed(data.totalPoints, 0), stringResource(R.string.points_total), 28f)
                        Figure(money.of(data.totalValue), stringResource(R.string.points_value), 28f)
                    }
                    Divider()
                    for (card in data.summary) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            BasicText(card.emoji, style = appText(24f, colors.text))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Line(card.cardName, appText(15f, colors.text, FontWeight.Medium), maxLines = 2)
                                Line(
                                    stringResource(R.string.points_card_line, AnalyticsText.fixed(card.totalPoints, 0), card.pointsName),
                                    appText(13f, colors.textSecondary),
                                )
                            }
                            Line(money.of(card.totalValue), digitsText(15f, colors.text, FontWeight.SemiBold))
                        }
                    }
                }
            }
        }
        val points = series?.points.orEmpty()
        if (points.isNotEmpty()) {
            val title = stringResource(R.string.points_over_time)
            val yellow = systemYellow()
            Card {
                CardTitle(title)
                IntervalPicker(state.interval, actions.onSelectInterval)
                val marks =
                    remember(points, dates) {
                        points.map {
                            ChartPoint(
                                chartDay(it.date),
                                it.amount,
                                dates.monthDay(it.date),
                                AnalyticsText.fixed(it.amount, 0),
                            )
                        }
                    }
                BarChart(
                    "points",
                    marks,
                    listOf(yellow.gradient()),
                    cornerRadius = 4.dp,
                    height = 180.dp,
                    description = chartDescription(title, marks),
                    valueLabel = null,
                    axisLabel = { AnalyticsText.fixed(it, 0) },
                    dates = dates,
                )
            }
        }
    }
}

// Household

@Composable
internal fun HouseholdSection(
    state: AnalyticsState,
    data: AnalyticsSectionData.Household?,
    actions: AnalyticsActions,
) {
    val money = money(state.currencyCode)
    val colors = ClearlistTheme.colors
    val title = stringResource(R.string.analytics_household_title)
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PeriodPicker(state.period, actions.onSelectPeriod)
        if (data != null) {
            Card {
                CardHeader(title, "person.2.fill")
                if (data.breakdown.isEmpty()) {
                    CardMessage(stringResource(R.string.household_empty), 20.dp)
                } else {
                    val total = data.total
                    val marks =
                        data.breakdown.mapIndexed { index, member ->
                            ChartPoint(index.toDouble(), member.totalSpend, member.memberName, money.of(member.totalSpend))
                        }
                    BarChart(
                        "household",
                        marks,
                        data.breakdown.map { hexColor(it.colorHex).gradient() },
                        cornerRadius = 6.dp,
                        height = 200.dp,
                        description = chartDescription(title, marks),
                        valueLabel = { money.whole(it) },
                        axisLabel = { money.whole(it) },
                    )
                    Divider()
                    if (total > 0) {
                        DonutChart(
                            "household-share",
                            data.breakdown.map { DonutSlice(it.totalSpend, hexColor(it.colorHex)) },
                            180.dp,
                            chartDescription(
                                title,
                                data.breakdown.map {
                                    ChartPoint(0.0, it.totalSpend, it.memberName, "${AnalyticsText.fixed(it.totalSpend / total * 100, 0)}%")
                                },
                            ),
                            spacing = SECTOR_GAP,
                        )
                    }
                    Divider()
                    for (member in data.breakdown) {
                        val tint = hexColor(member.colorHex)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(34.dp).background(tint.copy(alpha = 0.15f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                BasicText(member.emoji, style = appText(24f, colors.text))
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Line(member.memberName, appText(15f, colors.text, FontWeight.Medium), maxLines = 2)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    val style = appText(13f, colors.textSecondary)
                                    Line(pluralStringResource(R.plurals.household_trips, member.tripCount, member.tripCount), style)
                                    member.favouriteStore?.let { Line(stringResource(R.string.household_store, it), style) }
                                }
                            }
                            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Line(money.of(member.totalSpend), digitsText(15f, colors.text, FontWeight.SemiBold))
                                if (total > 0) {
                                    Line("${AnalyticsText.fixed(member.totalSpend / total * 100, 0)}%", appText(13f, colors.textSecondary))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

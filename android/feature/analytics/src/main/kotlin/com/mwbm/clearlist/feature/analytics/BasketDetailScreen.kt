package com.mwbm.clearlist.feature.analytics

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.NamedItemPicture
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.AnalyticsCalendar
import com.mwbm.clearlist.core.featureslogic.AnalyticsText
import com.mwbm.clearlist.core.featureslogic.BasketDetailFigures
import com.mwbm.clearlist.core.featureslogic.BasketItemPrice
import com.mwbm.clearlist.core.featureslogic.BasketTracker
import com.mwbm.clearlist.core.featureslogic.ChartScale
import com.mwbm.clearlist.core.featureslogic.TimePeriod
import java.time.ZoneId

/** What a basket's detail can ask for: back, and another period. */
@Immutable
internal class BasketDetailActions(
    val onBack: () -> Unit = {},
    val onSelectPeriod: (TimePeriod) -> Unit = {},
)

/**
 * A basket opened from the Basket Tracker (iOS `BasketDetailView`, ViewsBasketTrackerView.swift:342-627): back and its
 * name inline; **Basket Cost Over Time** with the period picker (3M at first), today's like-for-like cost, its change
 * and the chart, or "Need more receipts to show trend"; **Items** at their newest prices and stores; **Highlights**,
 * when something rose or fell over the period. It closes once the basket has gone ([onBack]).
 */
@Composable
public fun BasketDetailScreen(
    viewModel: BasketDetailViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions = remember(viewModel, onBack) { BasketDetailActions(onBack, viewModel::selectPeriod) }
    BasketDetailFrame(state, actions, modifier)
}

@Composable
internal fun BasketDetailFrame(
    state: BasketDetailState,
    actions: BasketDetailActions,
    modifier: Modifier = Modifier,
    scroll: ScrollState = rememberScrollState(),
) {
    val colors = ClearlistTheme.colors
    // Deleted elsewhere: the screen goes (iOS `dismiss()`).
    LaunchedEffect(state.isGone) { if (state.isGone) actions.onBack() }
    Column(modifier.fillMaxSize().background(colors.canvas)) {
        NavigationBar(onBack = actions.onBack, title = state.basket?.name)
        val figures = state.figures
        if (state.basket != null && figures != null) {
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scroll)
                    .testTag(BasketTags.DETAIL),
            ) {
                Column(
                    Modifier.padding(start = 16.dp, end = 16.dp, top = DETAIL_TOP),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    CostOverTimeCard(state, figures, actions)
                    ItemsCard(figures.items, state.currencyCode)
                    if (figures.hasHighlights) HighlightsCard(figures)
                    Spacer(Modifier.height(20.dp))
                }
                // Clear of the system navigation bar, which a pushed screen draws behind (edge to edge).
                Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
            }
        }
    }
}

/** A detail card (`.padding(16).cardStyle()`), its rows 12 apart. */
@Composable
private fun DetailCard(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.analyticsCard(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

/**
 * Basket Cost Over Time (`costOverTimeCard`, :376-446): the title, the period picker, then with two points or more the
 * newest cost at 28 bold beside its change (↗ in the warning colour when it rose or held, a green ↘ when it fell, from a
 * first cost above nothing) and the chart; else "Need more receipts to show trend", centred in 100.
 */
@Composable
private fun CostOverTimeCard(
    state: BasketDetailState,
    figures: BasketDetailFigures,
    actions: BasketDetailActions,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val money = money(state.currencyCode)
    val dates = analyticsDates()
    DetailCard {
        CardTitle(stringResource(R.string.basket_cost_over_time))
        PeriodPicker(state.period, actions.onSelectPeriod)
        val latest = figures.latestCost
        if (figures.hasTrend && latest != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Line(money.of(latest), digitsText(28f, colors.text, FontWeight.Bold))
                figures.change?.let { change ->
                    // As Analytics' change (iOS), capped at "999%+": red and green text don't pass contrast.
                    val up = change >= 0
                    val tint = if (up) WarningText.color() else tokens.system.green
                    val fill = if (up) tokens.system.orange else tokens.system.green
                    val percent = AnalyticsText.changePercent(change)
                    // TalkBack reads it as one phrase, the direction in words, in place of its number (iOS's accessibilityLabel).
                    val label = stringResource(if (up) R.string.change_up else R.string.change_down, percent)
                    Row(
                        Modifier
                            .background(fill.copy(alpha = 0.12f), RoundedCornerShape(percent = 50))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                            .semantics(mergeDescendants = true) { contentDescription = label },
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Symbol(if (change >= 0) "arrow.up.right" else "arrow.down.right", 13f, tint)
                        Line(
                            percent,
                            appText(13f, if (up) tint else colors.text, FontWeight.SemiBold),
                            Modifier.semantics { hideFromAccessibility() },
                        )
                    }
                }
            }
            val zone = remember { ZoneId.systemDefault() }
            val points =
                remember(figures.points, money, dates) {
                    figures.points.map { ChartPoint(chartDay(it.date), it.cost, dates.medium(it.date), money.of(it.cost)) }
                }
            val marks =
                remember(figures.points, zone) {
                    ChartScale.automaticDateMarks(
                        exactDay(figures.points.first().date, zone),
                        exactDay(figures.points.last().date, zone),
                        AnalyticsCalendar(zone).firstDayOfWeek,
                    )
                }
            BasketCostChart(points, marks, money, dates, chartDescription(stringResource(R.string.basket_cost_over_time), points))
        } else {
            Box(Modifier.fillMaxWidth().height(100.dp), contentAlignment = Alignment.Center) {
                BasicText(stringResource(R.string.basket_need_more_receipts), style = appText(14f, colors.textSecondary))
            }
        }
    }
}

/** The day an instant falls in, with its time as a fraction (a date axis's marks start inside the span, not on it). */
private fun exactDay(
    at: java.time.Instant,
    zone: ZoneId,
): Double {
    val local = at.atZone(zone)
    return local.toLocalDate().toEpochDay() + local.toLocalTime().toSecondOfDay() / 86_400.0
}

/**
 * Items (`itemsCard`, :473-519): each tracked product's emoji at 24 and name capitalised, then its newest price (15
 * semibold) over the store it was from (11, tertiary), or "—"; dividers between them.
 */
@Composable
private fun ItemsCard(
    items: List<BasketItemPrice>,
    currencyCode: String,
) {
    val colors = ClearlistTheme.colors
    val money = money(currencyCode)
    DetailCard {
        CardTitle(stringResource(R.string.basket_items))
        items.forEachIndexed { index, row ->
            Row(
                Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag(BasketTags.item(row.item.normalizedItemName)),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NamedItemPicture(row.item.displayName, 28f, emoji = row.item.emoji)
                Line(AnalyticsText.capitalized(row.item.displayName), appText(15f, colors.text, FontWeight.Medium), Modifier.weight(1f))
                val latest = row.latest
                if (latest != null) {
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Line(money.of(latest.price), digitsText(15f, colors.text, FontWeight.SemiBold))
                        if (latest.store.isNotEmpty()) Line(latest.store, appText(11f, colors.textTertiary))
                    }
                } else {
                    BasicText(stringResource(R.string.basket_no_price), style = body(colors.textTertiary))
                }
            }
            if (index < items.lastIndex) Divider()
        }
    }
}

/**
 * Highlights (`highlightsCard`, :523-567): "📈 Biggest increase:" with the product and its rise (↑ in the warning colour),
 * "📉 Best saving:" with the product and its fall (a green ↓), each only when there's one: the same arrow and whole
 * percentage as the cost's change.
 */
@Composable
private fun HighlightsCard(figures: BasketDetailFigures) {
    DetailCard {
        CardTitle(stringResource(R.string.basket_highlights))
        figures.biggestIncrease?.let { HighlightRow("📈", stringResource(R.string.basket_biggest_increase), it, up = true) }
        figures.bestSaving?.let { HighlightRow("📉", stringResource(R.string.basket_best_saving), it, up = false) }
    }
}

@Composable
private fun HighlightRow(
    symbol: String,
    label: String,
    change: BasketTracker.ItemChange,
    up: Boolean,
) {
    val colors = ClearlistTheme.colors
    val warning = WarningText.color()
    val percent = AnalyticsText.changePercent(change.change)
    val changeLabel = stringResource(if (up) R.string.change_up else R.string.change_down, percent)
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(symbol, style = body(colors.text))
        BasicText(label, style = body(colors.textSecondary), maxLines = 1)
        Line(AnalyticsText.capitalized(change.name), appText(15f, colors.text, FontWeight.Medium), Modifier.weight(1f))
        // The change read in the row's words as one phrase, the direction in words, in place of its number (iOS's label).
        Row(
            Modifier.semantics { contentDescription = changeLabel },
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol(if (up) "arrow.up" else "arrow.down", 14f, if (up) warning else ClearlistTheme.tokens.system.green)
            Line(
                percent,
                appText(14f, if (up) warning else colors.text, FontWeight.SemiBold),
                Modifier.semantics { hideFromAccessibility() },
            )
        }
    }
}

/** Text with no font of its own (`Text("—")`, `Text("Biggest increase:")`): the style's body. */
@Composable
private fun body(color: androidx.compose.ui.graphics.Color) = AppFont.app(AppTextStyle.BODY).copy(color = color)

/** 8 below iOS 26's inline bar, which is 54 tall where this one is 44. */
private val DETAIL_TOP = 18.dp

package com.mwbm.clearlist.feature.analytics

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.AiHintBanner
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import com.mwbm.clearlist.core.featureslogic.AnalyticsSection
import com.mwbm.clearlist.core.featureslogic.AnalyticsSectionData
import com.mwbm.clearlist.core.featureslogic.AnalyticsSeries
import com.mwbm.clearlist.core.featureslogic.ChartInterval
import com.mwbm.clearlist.core.featureslogic.TimePeriod

/**
 * Everything the Analytics tab can ask for. The view model answers the pickers and Item Lookup; the shell answers
 * what opens elsewhere. A null entry hides its control: Export Spending (the export sheet), Scan Receipt (the receipt
 * scanner) and the Basket Tracker card (which also shows only once a basket exists, as iOS's does).
 */
internal data class AnalyticsActions(
    val onSelectSection: (AnalyticsSection) -> Unit = {},
    val onSelectPeriod: (TimePeriod) -> Unit = {},
    val onSelectInterval: (ChartInterval) -> Unit = {},
    val onLookup: (String) -> Unit = {},
    val onOpenReceipts: () -> Unit = {},
    val onExport: (() -> Unit)? = null,
    val onScanReceipt: (() -> Unit)? = null,
    val onOpenBasketTracker: (() -> Unit)? = null,
    /** The AI hint's Dismiss Tip. */
    val onDismissAiHint: () -> Unit = {},
)

/**
 * The Analytics tab in the current style (iOS `AnalyticsView`, ViewsAnalyticsView.swift): the navigation bar with
 * Receipts (and Export Spending once [onExport] exists), the large title, the section picker and the chosen section,
 * and at the foot the style's tab bar ([tabBar]; Native's is the shell's system bar). [onOpenReceipts] pushes the
 * Receipts screen.
 */
@Composable
public fun AnalyticsScreen(
    viewModel: AnalyticsViewModel,
    onOpenReceipts: () -> Unit,
    tabBar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onExport: (() -> Unit)? = null,
    onScanReceipt: (() -> Unit)? = null,
    onOpenBasketTracker: (() -> Unit)? = null,
    /** V2's Insights: a pushed screen, titled "Insights", with the way back. Null is the Analytics tab. */
    onBack: (() -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val aiHint by viewModel.aiHint.collectAsStateWithLifecycle()
    val actions =
        remember(viewModel, onOpenReceipts, onExport, onScanReceipt, onOpenBasketTracker) {
            AnalyticsActions(
                onSelectSection = viewModel::selectSection,
                onSelectPeriod = viewModel::selectPeriod,
                onSelectInterval = viewModel::selectInterval,
                onLookup = viewModel::setLookupText,
                onOpenReceipts = onOpenReceipts,
                onExport = onExport,
                onScanReceipt = onScanReceipt,
                onOpenBasketTracker = onOpenBasketTracker,
                onDismissAiHint = viewModel::dismissAiHint,
            )
        }
    AnalyticsFrame(state, actions, tabBar, modifier, aiHint = aiHint, onBack = onBack)
}

/** The tab for [state]; [scroll] lets screenshots show a section further down. */
@Composable
internal fun AnalyticsFrame(
    state: AnalyticsState,
    actions: AnalyticsActions,
    tabBar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    scroll: ScrollState = rememberScrollState(),
    /** The AI hint above the section picker (AI & Automation on, not dismissed). */
    aiHint: Boolean = false,
    onBack: (() -> Unit)? = null,
) {
    val tokens = ClearlistTheme.tokens
    Column(modifier.fillMaxSize().background(tokens.colors.canvas)) {
        NavigationBar(onBack = onBack) {
            actions.onExport?.let { BarButton("square.and.arrow.up", stringResource(R.string.analytics_export), it) }
            BarButton("doc.text", stringResource(R.string.analytics_receipts), actions.onOpenReceipts)
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)) {
            LargeTitle(stringResource(if (onBack == null) R.string.analytics_title else R.string.analytics_insights_title))
            Column(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // iOS `AIHintBanner` (ViewsAnalyticsView.swift:70-73): Siri's words, Android's assistant (an owner decision).
                if (aiHint) AiHintBanner(stringResource(R.string.ai_hint_analytics), actions.onDismissAiHint)
                SectionPicker(state.section, actions.onSelectSection)
                if (state.loaded) SectionContent(state, actions)
                Spacer(Modifier.height(20.dp))
            }
        }
        if (!tokens.metrics.usesSystemTabBar) tabBar()
    }
}

@Composable
private fun SectionContent(
    state: AnalyticsState,
    actions: AnalyticsActions,
) {
    val data = state.data
    when (state.section) {
        AnalyticsSection.OVERVIEW -> OverviewSection(state, data as? AnalyticsSectionData.Overview, actions)
        AnalyticsSection.SPENDING ->
            SpendingSection(state, data as? AnalyticsSectionData.Spending, state.currentSeries as? AnalyticsSeries.Spending, actions)
        AnalyticsSection.CATEGORIES -> CategoriesSection(state, data as? AnalyticsSectionData.Categories, actions)
        AnalyticsSection.STORES -> StoresSection(state, data as? AnalyticsSectionData.Stores, actions)
        AnalyticsSection.ITEMS -> ItemsSection(state, data as? AnalyticsSectionData.Items, actions)
        AnalyticsSection.NUTRITION ->
            NutritionSection(
                state,
                data as? AnalyticsSectionData.Nutrition,
                state.currentSeries as? AnalyticsSeries.NutriScoreTrend,
                actions,
            )
        AnalyticsSection.LOYALTY_POINTS ->
            LoyaltySection(
                state,
                data as? AnalyticsSectionData.LoyaltyPoints,
                state.currentSeries as? AnalyticsSeries.LoyaltyPoints,
                actions,
            )
        AnalyticsSection.HOUSEHOLD -> HouseholdSection(state, data as? AnalyticsSectionData.Household, actions)
    }
}

/**
 * The section picker (:255-280): a scrolling row of capsules, the chosen one in the accent fill with its own text
 * colour, the others on the field colour; a 12 pt icon and the 14 pt medium title, 8 apart. Choosing springs (0.25 s).
 * The chosen one is scrolled into view along the row (at once as the tab opens, then animated), also when the
 * overview's Loyalty Points card chooses Points, which iOS leaves to the person; the page itself never moves for it.
 */
@Composable
private fun SectionPicker(
    selected: AnalyticsSection,
    onSelect: (AnalyticsSection) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val scroll = rememberScrollState()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // Each chip's extent along the row's content from its start, as last placed: the scroll counts from the start,
    // the right right to left (M14b).
    val extents = remember { mutableStateMapOf<AnalyticsSection, IntRange>() }
    var shown by remember { mutableStateOf(false) }
    val target = extents[selected]
    LaunchedEffect(selected, target, scroll.viewportSize) {
        val extent = target ?: return@LaunchedEffect
        val viewport = scroll.viewportSize.takeIf { it > 0 } ?: return@LaunchedEffect
        val goal =
            when {
                extent.last > scroll.value + viewport -> extent.last - viewport
                extent.first < scroll.value -> extent.first
                else -> null
            }
        if (goal != null) {
            if (shown) scroll.animateScrollTo(goal) else scroll.scrollTo(goal)
        }
        shown = true
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(scroll).testTag(AnalyticsTags.SECTION_PICKER),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (section in AnalyticsSection.entries) {
            val chosen = section == selected
            val fill by animateColorAsState(
                if (chosen) colors.accentFill else colors.field,
                ClearlistMotion.iosSpring(0.25, 0.825),
                label = "section",
            )
            val ink = if (chosen) colors.onAccentFill else colors.text
            Row(
                Modifier
                    .onPlaced { placed ->
                        val left = placed.positionInParent().x.toInt()
                        val right = left + placed.size.width
                        val row = placed.parentLayoutCoordinates?.size?.width ?: right
                        extents[section] = if (rtl) (row - right)..(row - left) else left..right
                    }.clip(StyleMetrics.Capsule)
                    .background(fill, StyleMetrics.Capsule)
                    .clickable(role = Role.Tab) { onSelect(section) }
                    .semantics { this.selected = chosen }
                    .testTag(AnalyticsTags.section(section))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Symbol(section.symbol, 12f, ink)
                Line(section.label(), appText(14f, ink, FontWeight.Medium))
            }
        }
    }
}

/**
 * The period picker (:284-305): 1W to All, 6 apart; the chosen one in the accent on a 15% accent capsule, the rest
 * in the secondary colour. Shared by every section but the overview.
 */
@Composable
internal fun PeriodPicker(
    selected: TimePeriod,
    onSelect: (TimePeriod) -> Unit,
) {
    // 9 apart (iOS: 6) and 3 further below the section picker, so each capsule has 48 dp to touch (docs/ACCESSIBILITY.md).
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 3.dp)
            .horizontalScroll(rememberScrollState())
            .testTag(AnalyticsTags.PERIOD_PICKER),
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        for (period in TimePeriod.entries) {
            PickerCapsule(period.label(), period == selected, 13f, FontWeight.SemiBold, 12.dp, 6.dp, AnalyticsTags.period(period)) {
                onSelect(period)
            }
        }
    }
}

/** The interval picker (:310-332): Daily, Weekly, Monthly, like the period picker a size smaller. */
@Composable
internal fun IntervalPicker(
    selected: ChartInterval,
    onSelect: (ChartInterval) -> Unit,
) {
    Row(Modifier.testTag(AnalyticsTags.INTERVAL_PICKER), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (interval in ChartInterval.entries) {
            PickerCapsule(interval.label(), interval == selected, 12f, FontWeight.Medium, 10.dp, 5.dp, AnalyticsTags.interval(interval)) {
                onSelect(interval)
            }
        }
    }
}

@Composable
private fun PickerCapsule(
    text: String,
    chosen: Boolean,
    size: Float,
    weight: FontWeight,
    horizontal: androidx.compose.ui.unit.Dp,
    vertical: androidx.compose.ui.unit.Dp,
    tag: String,
    onClick: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val accent = tokens.brand
    Line(
        text,
        appText(size, if (chosen) accent else tokens.colors.textSecondary, weight),
        Modifier
            .clip(StyleMetrics.Capsule)
            .background(if (chosen) accent.copy(alpha = 0.15f) else androidx.compose.ui.graphics.Color.Transparent, StyleMetrics.Capsule)
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics { selected = chosen }
            .testTag(tag)
            .padding(horizontal = horizontal, vertical = vertical),
    )
}

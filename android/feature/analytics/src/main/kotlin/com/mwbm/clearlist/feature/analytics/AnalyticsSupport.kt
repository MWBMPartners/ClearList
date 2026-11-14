package com.mwbm.clearlist.feature.analytics

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.Rgb
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.icon.ClearlistIcons
import com.mwbm.clearlist.core.designsystem.icon.SymbolIcon
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.AnalyticsSection
import com.mwbm.clearlist.core.featureslogic.ChartInterval
import com.mwbm.clearlist.core.featureslogic.ReceiptSort
import com.mwbm.clearlist.core.featureslogic.TimePeriod
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// What the Analytics, Receipts and receipt screens share: SF Symbols and text at iOS sizes, the analytics card, the
// glass buttons of iOS 26's navigation bar, and money and dates as iOS writes them.

/** iOS identifiers (inventory §6) and the tags tests find things by. */
internal object AnalyticsTags {
    const val SECTION_PICKER = "analytics-sections"
    const val PERIOD_PICKER = "analytics-periods"
    const val INTERVAL_PICKER = "analytics-intervals"
    const val LOOKUP_FIELD = "analytics-item-lookup"
    const val RECEIPTS_SEARCH = "receipts-search"
    const val RECEIPTS_LIST = "receipts-list"
    const val SPLIT_BILL = "receipts-split-bill"
    const val BILLS = "receipts-bills"
    const val RECEIPT_LIST = "receipt-detail"

    // Grocery splits (M9.9; ViewsReceiptDetailView.swift:625, ViewsGrocerySplitSheet.swift:214, :351)
    const val DETAIL_SPLIT = "receipt-detail-split"
    const val OPEN_SPLIT = "receipt-open-split"

    fun splitList(name: String): String = "receipt-split-list-$name"

    fun section(section: AnalyticsSection): String = "analytics-section-${section.raw}"

    fun period(period: TimePeriod): String = "analytics-period-${period.raw}"

    fun interval(interval: ChartInterval): String = "analytics-interval-${interval.raw}"

    fun receipt(store: String): String = "receipt-$store"

    fun chart(name: String): String = "chart-$name"
}

/**
 * An SF Symbol at [pointSize] in [tint] (SwiftUI `Image(systemName:).font(.app(size:))`): Material glyphs fill about
 * four fifths of their box, so the box is 1.25 × the point size, as the design system draws them, and follows the
 * font scale.
 */
@Composable
internal fun Symbol(
    symbol: String,
    pointSize: Float,
    tint: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val size: Dp = with(LocalDensity.current) { (pointSize * SYMBOL_BOX).sp.toDp() }
    SymbolIcon(symbol, contentDescription, tint, modifier, size)
}

private const val SYMBOL_BOX = 1.25f

/** [symbol], or [fallback] where the design system draws no Android icon for it (`apple.logo`: Apple's licence). */
internal fun drawnSymbol(
    symbol: String,
    fallback: String,
): String = if (ClearlistIcons.forSymbol(symbol) != null) symbol else fallback

/** `Font.app(size:weight:)` in [color]. */
@Composable
@ReadOnlyComposable
internal fun appText(
    size: Float,
    color: Color,
    weight: FontWeight = FontWeight.Normal,
): TextStyle = AppFont.app(size, weight).copy(color = color)

/** `Font.app(size:weight:)` with `.monospacedDigit()`: the style's typeface with tabular figures. */
@Composable
@ReadOnlyComposable
internal fun digitsText(
    size: Float,
    color: Color,
    weight: FontWeight = FontWeight.Normal,
): TextStyle = AppFont.app(size, weight).copy(color = color, fontFeatureSettings = AppFont.TABULAR_DIGITS)

/** One line of text, cut short with an ellipsis. */
@Composable
internal fun Line(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
) = BasicText(text, modifier, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis)

/** SwiftUI's `.yellow` (the loyalty star), as UIKit draws it on iOS 26. */
@Composable
@ReadOnlyComposable
internal fun systemYellow(): Color = if (ClearlistTheme.tokens.darkMode) Color(0xFFFFD600) else Color(0xFFFFCC00)

/**
 * SwiftUI's `.quaternary` foreground (a row's chevron) under `appStyled`, which sets only three levels
 * (`foregroundStyle(theme.text, theme.textSecondary, theme.textTertiary)`, UtilitiesStyle.swift:512): the fourth is
 * the third, the style's tertiary text (measured on docs/ios-reference/analytics/basket-* in every style).
 */
@Composable
@ReadOnlyComposable
internal fun quaternaryLabel(): Color = ClearlistTheme.colors.textTertiary

/** A colour from a stored hex, as iOS's `Color(hex:)` reads it. */
internal fun hexColor(hex: String): Color = Rgb.fromHex(hex).toColor()

/**
 * iOS `analyticsCard(padding:)`, the style's card (UtilitiesTheme.swift:76-101 via ViewsAnalyticsView.swift:1742-1748):
 * Tint's field grey, else the surface, clipped to the card radius; Ledger and Compact add a hairline border.
 */
@Composable
internal fun Modifier.analyticsCard(padding: Dp = 16.dp): Modifier {
    val card = ClearlistTheme.metrics.card
    return this
        .fillMaxWidth()
        .clip(card.shape)
        .background(card.fill, card.shape)
        .then(card.border?.let { Modifier.border(1.dp, it, card.shape) } ?: Modifier)
        .padding(padding)
}

/** A card's title (`.font(.app(size: 17, weight: .bold))`), a heading for TalkBack. */
@Composable
internal fun CardTitle(
    text: String,
    modifier: Modifier = Modifier,
) = Line(text, appText(17f, ClearlistTheme.colors.text, FontWeight.Bold), modifier.semantics { heading() })

/** Money as iOS's `asCurrency` writes it, in Settings' currency. */
internal class Money(
    private val code: String,
    private val locale: Locale,
) {
    fun of(value: Double): String = CurrencyFormat.asCurrency(value, code, locale)

    /** `asCurrencyWhole`: "£42". */
    fun whole(value: Double): String = CurrencyFormat.asCurrencyWhole(value, code, locale)
}

@Composable
@ReadOnlyComposable
internal fun currentLocale(): Locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT

/** Remembered, so the charts' `remember(money)` keys hold across recompositions. */
@Composable
internal fun money(code: String): Money {
    val locale = currentLocale()
    return remember(code, locale) { Money(code, locale) }
}

/**
 * Dates as iOS writes them, in the device's zone: Apple's `.abbreviated` and `.long` date styles are the locale's
 * medium and long dates ("27 Oct 2026", "27 October 2026"); the charts' `.dateTime.month(.abbreviated).day()` and
 * `.month(.abbreviated)` are ICU skeletons ("21 Sep", "Oct"), which Android resolves with its own ICU data (CLDR's
 * British English writes September "Sept", where Apple's writes "Sep").
 */
internal class AnalyticsDates(
    private val locale: Locale,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    // Immutable and thread-safe, so built once.
    private val mediumDate = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).withZone(zone)
    private val longDate = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale).withZone(zone)

    fun medium(at: Instant): String = mediumDate.format(at)

    fun long(at: Instant): String = longDate.format(at)

    /** `.dateTime.month(.abbreviated).day()`. */
    fun monthDay(at: Instant): String = skeleton("MMMd", at)

    /** `.dateTime.month(.abbreviated)`. */
    fun month(at: Instant): String = skeleton("MMM", at)

    /** `.dateTime.year()`: a date axis's marks a year or more apart. */
    fun year(at: Instant): String = skeleton("y", at)

    private fun skeleton(
        skeleton: String,
        at: Instant,
    ): String {
        val pattern =
            android.text.format.DateFormat
                .getBestDateTimePattern(locale, skeleton)
        return java.text
            .SimpleDateFormat(pattern, locale)
            .apply { timeZone = TimeZone.getTimeZone(zone) }
            .format(Date.from(at))
    }
}

/** Remembered per locale and zone (the zone is read each time, so a change of zone still shows). */
@Composable
internal fun analyticsDates(): AnalyticsDates {
    val locale = currentLocale()
    val zone = ZoneId.systemDefault()
    return remember(locale, zone) { AnalyticsDates(locale, zone) }
}

/** The section picker's titles (iOS `AnalyticsSection.label`). */
@Composable
@ReadOnlyComposable
internal fun AnalyticsSection.label(): String =
    stringResource(
        when (this) {
            AnalyticsSection.OVERVIEW -> R.string.section_overview
            AnalyticsSection.SPENDING -> R.string.section_spending
            AnalyticsSection.CATEGORIES -> R.string.section_categories
            AnalyticsSection.STORES -> R.string.section_stores
            AnalyticsSection.ITEMS -> R.string.section_items
            AnalyticsSection.NUTRITION -> R.string.section_nutrition
            AnalyticsSection.LOYALTY_POINTS -> R.string.section_points
            AnalyticsSection.HOUSEHOLD -> R.string.section_household
        },
    )

/** The period picker's titles (iOS `TimePeriod.label`). */
@Composable
@ReadOnlyComposable
internal fun TimePeriod.label(): String =
    stringResource(
        when (this) {
            TimePeriod.ONE_WEEK -> R.string.period_one_week
            TimePeriod.ONE_MONTH -> R.string.period_one_month
            TimePeriod.THREE_MONTHS -> R.string.period_three_months
            TimePeriod.SIX_MONTHS -> R.string.period_six_months
            TimePeriod.ONE_YEAR -> R.string.period_one_year
            TimePeriod.ALL -> R.string.period_all
        },
    )

/** The interval picker's titles (iOS `TimeInterval_.label`). */
@Composable
@ReadOnlyComposable
internal fun ChartInterval.label(): String =
    stringResource(
        when (this) {
            ChartInterval.DAILY -> R.string.interval_daily
            ChartInterval.WEEKLY -> R.string.interval_weekly
            ChartInterval.MONTHLY -> R.string.interval_monthly
        },
    )

/** The sort menu's titles (iOS `ReceiptSort.label`). */
@Composable
@ReadOnlyComposable
internal fun ReceiptSort.label(): String =
    stringResource(
        when (this) {
            ReceiptSort.DATE_NEWEST -> R.string.sort_newest
            ReceiptSort.DATE_OLDEST -> R.string.sort_oldest
            ReceiptSort.TOTAL_HIGHEST -> R.string.sort_highest
            ReceiptSort.TOTAL_LOWEST -> R.string.sort_lowest
        },
    )

/**
 * The navigation bar's row under the status bar (44 tall), as iOS 26 draws it: a back button on its own glass
 * circle at the leading edge ([onBack], none on a tab's first screen), an inline [title] in the middle, and the
 * [trailing] buttons on one glass capsule.
 */
@Composable
internal fun NavigationBar(
    onBack: (() -> Unit)?,
    title: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val colors = ClearlistTheme.colors
    val backLabel = stringResource(R.string.back)
    Box(
        Modifier
            .statusBarsPadding()
            .fillMaxWidth()
            .height(BAR_HEIGHT)
            .padding(horizontal = 16.dp),
    ) {
        if (onBack != null) {
            GlassButtons(Modifier.align(Alignment.CenterStart)) {
                Box(
                    Modifier
                        .size(BAR_HEIGHT)
                        .clip(CircleShape)
                        .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onBack)
                        .semantics { contentDescription = backLabel },
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painterResource(R.drawable.ic_analytics_back),
                        contentDescription = null,
                        modifier = Modifier.size(32.dp),
                        colorFilter = ColorFilter.tint(colors.text),
                    )
                }
            }
        }
        if (title != null) {
            Line(
                title,
                appText(17f, colors.text, FontWeight.SemiBold),
                Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = BAR_HEIGHT + 24.dp)
                    .semantics { heading() },
            )
        }
        if (trailing != null) GlassButtons(Modifier.align(Alignment.CenterEnd), content = trailing)
    }
}

/** Buttons on iOS 26's glass: a white capsule with a soft shadow, or a lifted grey with a faint rim in dark mode. */
@Composable
internal fun GlassButtons(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val shape: Shape = StyleMetrics.Capsule
    val glass =
        if (ClearlistTheme.tokens.darkMode) {
            Modifier.background(Color(0xFF1C1C1E), shape).border(1.dp, Color.White.copy(alpha = 0.08f), shape)
        } else {
            Modifier
                .dropShadow(shape, Shadow(radius = 10.dp, color = Color.Black.copy(alpha = 0.08f), offset = DpOffset(0.dp, 2.dp)))
                .background(Color.White, shape)
        }
    // 4 apart, each 44 dp button has 48 dp to touch (Compose reaches 2 dp past it, docs/ACCESSIBILITY.md).
    Row(
        modifier.height(BAR_HEIGHT).then(glass),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** A toolbar icon (20 pt in the text colour, as iOS 26's bar draws them) in a 44 dp circle. */
@Composable
internal fun BarButton(
    symbol: String,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .size(BAR_HEIGHT)
            .clip(CircleShape)
            .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Symbol(symbol, BAR_SYMBOL, ClearlistTheme.colors.text) }
}

/** iOS's large title (`.navigationTitle`, 34 bold in the style's typeface), at the top of the scrolling content. */
@Composable
internal fun LargeTitle(
    text: String,
    modifier: Modifier = Modifier,
) {
    Line(
        text,
        appText(34f, ClearlistTheme.colors.text, FontWeight.Bold),
        modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp).semantics { heading() },
    )
}

internal val BAR_HEIGHT: Dp = 44.dp

/** The navigation bar's glyphs (measured on docs/ios-reference/analytics: about 20 pt). */
private const val BAR_SYMBOL = 19f

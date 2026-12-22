package com.mwbm.clearlist.feature.listdetail

import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.Rgb
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.LiveFlipClock
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.BudgetBanner
import com.mwbm.clearlist.core.featureslogic.BudgetTrailing
import com.mwbm.clearlist.core.featureslogic.EventRange
import com.mwbm.clearlist.core.featureslogic.EventText
import com.mwbm.clearlist.core.featureslogic.ListDetailContent
import com.mwbm.clearlist.core.model.ClearList

/**
 * "Template" and "Edit it here. Starting a list copies these items.", with Start List (iOS `templateBanner`,
 * ViewsListDetailView.swift:760-782), on the list's colour at 8%. Start List comes with templates (M7g): until then
 * [onStartList] is null and the button isn't drawn.
 */
@Composable
internal fun TemplateBanner(
    content: ListDetailContent,
    onStartList: (() -> Unit)?,
) {
    val colors = ClearlistTheme.colors
    val accent = listAccent(content.list)
    Row(
        Modifier
            .fillMaxWidth()
            .background(accent.copy(alpha = 0.08f))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("square.on.square", 14f, accent)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            BasicText(stringResource(R.string.template_title), style = appText(14f, colors.text, FontWeight.SemiBold))
            BasicText(stringResource(R.string.template_message), style = appText(12f, colors.textSecondary))
        }
        if (onStartList != null) {
            Spacer(Modifier.width(8.dp))
            val enabled = !content.isEmpty
            // White or black on the list's colour, whichever reads (`ListColors.onBase`).
            val onAccent = ClearlistTheme.tokens.listColors(content.list.accentColorHex).onBase
            BasicText(
                stringResource(R.string.template_start),
                Modifier
                    .background(if (enabled) accent else ClearlistTheme.tokens.system.gray4, StyleMetrics.Capsule)
                    .clickable(enabled = enabled, role = Role.Button, onClick = onStartList)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                style = appText(13f, onAccent, FontWeight.SemiBold),
            )
        }
    }
}

/**
 * The budget banner (iOS `budgetBanner`, ViewsListDetailView.swift:685-756): the currency icon (filled once there's a
 * budget, in the status colour), what's spent, "of {budget} budget" or "Tap to set a budget" ("estimated" for a
 * viewer), and the bar, "Over budget" or a chevron. Tapping it sets the budget, except on a viewer's copy.
 */
@Composable
internal fun BudgetBannerRow(
    banner: BudgetBanner,
    list: ClearList,
    currencyCode: String,
    onTap: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val status = Rgb.fromHex(banner.statusColorHex).toColor()
    val accent = listAccent(list)
    val locale = LocalConfiguration.current.locales[0]
    val symbol = CurrencyFormat.symbolName(currencyCode) + if (banner.hasBudget) ".fill" else ""
    Row(
        Modifier
            .fillMaxWidth()
            .then(
                if (banner.isReadOnly) {
                    Modifier
                } else {
                    Modifier.clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onTap)
                },
            ).background(if (banner.hasBudget) status.copy(alpha = 0.05f) else colors.field.copy(alpha = 0.6f))
            .padding(horizontal = 16.dp, vertical = 9.dp)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Symbol(symbol, 13f, if (banner.hasBudget) status else accent.copy(alpha = 0.7f))
            banner.spent?.let {
                BasicText(CurrencyFormat.asCurrency(it, currencyCode, locale), style = appText(13f, colors.text, FontWeight.SemiBold))
            }
            val label =
                when {
                    banner.budget != null ->
                        stringResource(
                            R.string.budget_of,
                            CurrencyFormat.asCurrency(banner.budget!!, currencyCode, locale),
                        )
                    banner.isReadOnly -> stringResource(R.string.budget_estimated)
                    else -> stringResource(R.string.budget_tap_to_set)
                }
            BasicText(label, style = appText(13f, colors.textSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when (val trailing = banner.trailing) {
            BudgetTrailing.OverBudget ->
                BasicText(
                    stringResource(R.string.budget_over),
                    // The warning text on the card colour: 5.1:1 light, 7:1 or more dark. White on the red was 3.6:1, and
                    // an orange tint over the banner's own red tint stays under 4.5:1.
                    Modifier
                        .background(colors.surface, StyleMetrics.Capsule)
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    style = appText(11f, WarningText.color(), FontWeight.SemiBold),
                )
            is BudgetTrailing.Bar ->
                Canvas(Modifier.size(60.dp, 5.dp).clearAndSetSemantics {}) {
                    val radius = CornerRadius(size.height / 2)
                    drawRoundRect(status.copy(alpha = 0.15f), cornerRadius = radius)
                    drawRoundRect(status, Offset.Zero, Size(size.width * trailing.fill.toFloat(), size.height), radius)
                }
            BudgetTrailing.Chevron -> Symbol("chevron.right", 11f, colors.textTertiary)
            BudgetTrailing.None -> Unit
        }
    }
}

/** "View insights" under a budget (ClearList V2 G7; iOS `budget-view-insights`, on the banner's own tint). */
@Composable
internal fun BudgetInsightsLink(
    banner: BudgetBanner,
    onOpen: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onOpen)
            .background(Rgb.fromHex(banner.statusColorHex).toColor().copy(alpha = 0.05f))
            .testTag("budget-view-insights")
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(stringResource(R.string.budget_view_insights), style = appText(13f, colors.accent, FontWeight.SemiBold))
        Symbol("chevron.right", 11f, colors.accent)
    }
}

/** "James is shopping now": someone else on the shared list is in shopping mode (iOS `ShoppingNowBanner`). */
@Composable
internal fun ShoppingNowBanner(text: String) {
    val green = ClearlistTheme.tokens.system.green
    val style = AppFont.app(AppTextStyle.SUBHEADLINE)
    Row(
        Modifier
            .padding(start = 16.dp, end = 16.dp, top = 8.dp)
            .fillMaxWidth()
            .background(green.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("cart.fill", style.fontSize.value, green)
        // The words in the text colour: green on the green tint was 2.0:1.
        BasicText(
            text,
            Modifier.weight(1f),
            style = style.copy(color = ClearlistTheme.colors.text, fontWeight = FontWeight.SemiBold),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The event card (iOS `ListEventCard`, ViewsListEventSheet.swift:216-260): the live countdown while the event is
 * ahead, when it is ("Sun 1 Nov at 19:00", on the device's clock) and where, and on a shared list who's coming
 * ([rsvpSummary], "2 going · 1 maybe", in the secondary colour), on the list's colour at 10%. Tapping opens the Event
 * sheet. `event-card`.
 */
@Composable
internal fun EventCard(
    list: ClearList,
    rsvpSummary: String?,
    onOpen: () -> Unit,
) {
    val clock = LocalNow.current
    val zone = LocalZone.current()
    val colors = ClearlistTheme.colors
    val accent = listAccent(list)
    val style = AppFont.app(AppTextStyle.SUBHEADLINE).copy(color = colors.text)
    val hint = stringResource(R.string.event_card_hint)
    val locale = LocalConfiguration.current.locales[0]
    val use24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val datePattern = remember(locale) { DateFormat.getBestDateTimePattern(locale, "EEEdMMM") }
    Column(
        Modifier
            .testTag("event-card")
            .padding(start = 16.dp, end = 16.dp, top = 8.dp)
            .fillMaxWidth()
            .background(accent.copy(alpha = 0.10f), RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClickLabel = hint, onClick = onOpen)
            .padding(12.dp)
            .semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        list.eventDate?.let { date ->
            // The flip clock counts down, says "It's time!" for the hour after, then goes (iOS ListEventCard, ViewsListEventSheet.swift:227-229).
            LiveFlipClock(date, accent, clock = clock)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Symbol("calendar", style.fontSize.value, colors.text)
                // The face of that weight: a copy with another weight would keep the regular face.
                BasicText(
                    EventText.range(date, EventRange.effectiveEnd(list), locale, zone, datePattern, use24Hour),
                    style = AppFont.app(AppTextStyle.SUBHEADLINE, FontWeight.SemiBold).copy(color = colors.text),
                )
            }
        }
        list.eventPlace?.takeIf { it.isNotEmpty() }?.let { place ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Symbol("mappin.and.ellipse", style.fontSize.value, colors.text)
                BasicText(place, style = style, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        rsvpSummary?.let { summary ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Symbol("person.2.fill", style.fontSize.value, colors.textSecondary)
                BasicText(summary, style = style.copy(color = colors.textSecondary))
            }
        }
    }
}

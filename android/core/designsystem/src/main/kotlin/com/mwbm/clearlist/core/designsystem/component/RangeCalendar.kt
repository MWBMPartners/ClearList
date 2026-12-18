package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.CalendarMonth
import com.mwbm.clearlist.core.featureslogic.DateRangePick
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.featureslogic.TripTime
import java.time.LocalDate

/**
 * The range calendar (F2, docs/plans/designs/F2-fewer-taps-itineraries.md §4.3; iOS `RangeCalendar`, ViewsRangeCalendar.swift,
 * `range-calendar`): two taps set a stop's or a trip's days, where two date dialogs took seven. One view for Stop Details,
 * Trip Details and New List's When row. The rules are the pure [DateRangePick] and [CalendarMonth].
 *
 * The month shown opens on [pick]'s first day, else [today]'s (a local date, in the zone the days read in), and follows a
 * first day set from outside; a tap never moves it, because every day it can tap is in the month shown.
 *
 * The first and last days are filled with [accent] and numbered in [onAccent]: the style's accentFill and onAccentFill,
 * or a list's base colour and its [com.mwbm.clearlist.core.designsystem.ListColors.onBase] (white on the dark-mode accents
 * read at 1.1–2.9:1).
 */
@Composable
public fun RangeCalendar(
    pick: DateRangePick,
    onPick: (DateRangePick) -> Unit,
    today: String,
    modifier: Modifier = Modifier,
    accent: Color = ClearlistTheme.colors.accentFill,
    onAccent: Color = ClearlistTheme.colors.onAccentFill,
) {
    val locale = LocalConfiguration.current.locales[0]
    val firstWeekday = remember(locale) { CalendarMonth.firstWeekday(locale) }
    val opening = remember { monthOf(pick.first ?: today) }
    var year by rememberSaveable { mutableIntStateOf(opening.first) }
    var month by rememberSaveable { mutableIntStateOf(opening.second) }
    var followed by rememberSaveable { mutableStateOf(pick.first) }
    LaunchedEffect(pick.first) {
        val first = pick.first
        if (first != null && first != followed) {
            val shown = monthOf(first)
            year = shown.first
            month = shown.second
        }
        followed = first
    }
    val step: (Int) -> Unit = { months ->
        val next = CalendarMonth.adding(months, year, month)
        year = next.first
        month = next.second
    }
    val haptics = rememberClearlistHaptics()
    val weeks = remember(year, month, firstWeekday) { CalendarMonth.weeks(year, month, firstWeekday) }
    Column(
        modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("range-calendar"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Header(TripText.monthTitle(year, month, locale), step)
        val initials = remember(firstWeekday, locale) { CalendarMonth.weekdayInitials(firstWeekday, locale) }
        Row(Modifier.fillMaxWidth().clearAndSetSemantics {}) {
            for (initial in initials) {
                BasicText(
                    initial,
                    Modifier.weight(1f),
                    style = formTextStyle(AppTextStyle.CAPTION, formSecondaryText()).copy(textAlign = TextAlign.Center),
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (week in weeks) {
                Row(Modifier.fillMaxWidth()) {
                    for (day in week) {
                        Box(Modifier.weight(1f)) {
                            if (day != null) {
                                DayCell(day, pick, today, accent, onAccent) {
                                    haptics(ClearlistHaptic.LIGHT)
                                    onPick(pick.tap(day))
                                }
                            } else {
                                Spacer(Modifier.fillMaxWidth().heightIn(min = CELL_HEIGHT))
                            }
                        }
                    }
                }
            }
        }
        BasicText(
            caption(pick),
            Modifier.fillMaxWidth().testTag("range-caption"),
            style = formTextStyle(AppTextStyle.FOOTNOTE, formSecondaryText()),
        )
    }
}

/** The month's title between the two arrows; TalkBack also reaches the months from the title's actions. */
@Composable
private fun Header(
    title: String,
    step: (Int) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val previous = stringResource(R.string.range_previous_month)
    val next = stringResource(R.string.range_next_month)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        MonthArrow("chevron.left", previous, "range-previous-month") { step(-1) }
        BasicText(
            title,
            Modifier.weight(1f).padding(horizontal = 4.dp).semantics {
                heading()
                customActions =
                    listOf(
                        CustomAccessibilityAction(previous) {
                            step(-1)
                            true
                        },
                        CustomAccessibilityAction(next) {
                            step(1)
                            true
                        },
                    )
            },
            style = formTextStyle(AppTextStyle.HEADLINE, colors.text).copy(textAlign = TextAlign.Center),
        )
        MonthArrow("chevron.right", next, "range-next-month") { step(1) }
    }
}

@Composable
private fun MonthArrow(
    symbol: String,
    label: String,
    tag: String,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(CELL_HEIGHT)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Symbol(symbol, 17f, ClearlistTheme.colors.accent)
    }
}

/**
 * One day: its number, bold for [today]; the two ends filled with the accent and the days between with a fifth of it.
 * Read aloud as "Wednesday 3 June", with "First day" or "Last day", and selected inside the range (iOS `.isSelected`).
 */
@Composable
private fun DayCell(
    day: String,
    pick: DateRangePick,
    today: String,
    accent: Color,
    onAccent: Color,
    onTap: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val locale = LocalConfiguration.current.locales[0]
    val ends = pick.saved
    val isFirst = ends?.first == day
    val isLast = ends != null && ends.second == day && ends.second != ends.first
    val inRange = pick.contains(day)
    val enabled = pick.canTap(day)
    val firstLabel = stringResource(R.string.range_first_day)
    val lastLabel = stringResource(R.string.range_last_day)
    val shape = RoundedCornerShape(10.dp)
    val fill =
        when {
            isFirst || isLast -> accent
            inRange -> accent.copy(alpha = RANGE_ALPHA)
            else -> Color.Transparent
        }
    val ink =
        when {
            isFirst || isLast -> onAccent
            !enabled -> colors.text.copy(alpha = DISABLED_ALPHA)
            else -> colors.text
        }
    val label = TripText.longDate(day, locale)
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = CELL_HEIGHT)
            .background(fill, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onTap)
            .semantics {
                contentDescription = label
                // iOS's value "First day" / "Last day" at the ends; none inside the range.
                when {
                    isFirst -> stateDescription = firstLabel
                    isLast -> stateDescription = lastLabel
                }
                selected = inRange
            }.testTag("range-day-$day"),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            TripText.dayOfMonth(day, locale),
            style =
                formBody(ink, if (day == today) FontWeight.Bold else null)
                    .copy(fontFeatureSettings = "tnum", textAlign = TextAlign.Center),
            maxLines = 1,
        )
    }
}

/** "Tap the first day", "Tap the last day", or "Wed 3 – Sat 6 Jun · 4 days" (iOS `caption`). */
@Composable
private fun caption(pick: DateRangePick): String {
    val locale = LocalConfiguration.current.locales[0]
    if (pick.awaitingLast) return stringResource(R.string.range_tap_last)
    val ends = pick.saved
    val count = pick.dayCount
    if (ends == null || count == null) return stringResource(R.string.range_tap_first)
    return "${TripText.dayRange(ends.first, ends.second, locale)} · ${TripText.dayCount(count)}"
}

/** The year and month of [day]; the phone's current month for text that isn't a date. */
private fun monthOf(day: String): Pair<Int, Int> {
    val date = TripTime.parseDay(day) ?: LocalDate.now()
    return date.year to date.monthValue
}

private val CELL_HEIGHT = 44.dp
private const val RANGE_ALPHA = 0.2f
private const val DISABLED_ALPHA = 0.3f

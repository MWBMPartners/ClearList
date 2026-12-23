package com.mwbm.clearlist.feature.itemdetail

import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.IosSwitch
import com.mwbm.clearlist.core.designsystem.component.LabelValueRow
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.systemText
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.CurrencyCatalog
import com.mwbm.clearlist.core.featureslogic.ItemDetail
import com.mwbm.clearlist.core.featureslogic.MinorUnitsText
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.TripZoneText
import com.mwbm.clearlist.core.model.ListItem
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/** Rows the trip's screens add at the end of a plan's card (V2); null draws nothing. */
public val LocalPlanExtraRows: ProvidableCompositionLocal<(@Composable (itemId: UUID) -> Unit)?> = staticCompositionLocalOf { null }

/** What the Plan section's controls do: the view model's plan writes (iOS `PlanDetailsFields`' setters). */
@androidx.compose.runtime.Immutable
internal class PlanActions(
    val setDay: (String?) -> Unit = {},
    val setTimed: (Boolean) -> Unit = {},
    val setStart: (Int) -> Unit = {},
    val setLength: (Int) -> Unit = {},
    val setEnd: (Int) -> Unit = {},
    val setDuration: (Int) -> Unit = {},
    val removePlace: () -> Unit = {},
    val setBookingRef: (String) -> Unit = {},
    val setCost: (String, String) -> Unit = { _, _ -> },
)

/** Test tags of the Plan section: iOS's accessibility identifiers (design §6.4). */
internal object PlanTags {
    const val DAY = "plan-day"
    const val TIME_TOGGLE = "plan-time-toggle"
    const val STARTS = "plan-starts"
    const val LENGTH = "plan-length"
    const val ENDS = "plan-ends"
    const val DURATION = "plan-duration"
    const val PLACE = "plan-place"
    const val PLACE_SEARCH = "plan-place-search"
    const val PLACE_REMOVE = "plan-place-remove"
    const val BOOKING_REF = "plan-booking-ref"
    const val COST = "plan-cost"
    const val CURRENCY = "plan-currency"
    const val ZONE_FOOTER = "plan-zone-footer"
}

/**
 * Item Details' "Plan" section (iOS `PlanDetailsSection`, ViewsPlanDetailsSection.swift:69-323), in place of Details for an
 * item in a trip: the day (Ideas or a day of its stop), Time with Starts and a Length (No End, Ends At, Duration) read in the
 * stop's zone, the place, a booking reference, and a cost in a currency. Changing the day or time re-flows the affected days
 * (design §7). The pickers are Android's: the time dialog, and a menu for the currency (iOS pushes `CurrencyPickerView`).
 */
@Composable
internal fun PlanDetailsSection(
    item: ListItem,
    state: ItemDetailState,
    accent: Color,
    readOnly: Boolean,
    actions: PlanActions,
    onFindPlace: (initialQuery: String) -> Unit,
    /** The phone's zone, read at each composition (it follows the system), for the footer and as the fallback of a trip with no place. */
    deviceZone: ZoneId = ZoneId.systemDefault(),
    now: Instant = Instant.now(),
) {
    val list = checkNotNull(state.list)
    val trip = checkNotNull(state.trip)
    val locale = LocalConfiguration.current.locales[0]
    val zone = remember(list, trip.lists, deviceZone) { TripTree.zone(list, trip.lists, deviceZone) }
    val days = remember(list, trip.lists, deviceZone) { TripTree.days(list, trip.lists, deviceZone) }
    Section(stringResource(R.string.plan_section)) {
        Card(Arrangement.spacedBy(12.dp)) {
            DayRow(item, days, readOnly, locale, actions)
            Divider()
            TimeRows(item, zone, accent, readOnly, locale, actions)
            Divider()
            PlaceRows(item, readOnly, actions, onFindPlace)
            Divider()
            BookingRow(item, readOnly, actions)
            Divider()
            CostRows(item, state, readOnly, locale, actions)
            // A booking's cancel-by date and what its confirmation said (V2 P7-3); nothing with V2 off.
            LocalPlanExtraRows.current?.invoke(item.id)
        }
        // "Times are Tokyo time (GMT+9). Starts at 02:00 your time.", only where the stop's zone differs from the phone's
        // (iOS `zoneFooter`, ViewsPlanDetailsSection.swift:85-88, :125-133; `plan-zone-footer`).
        TripZoneText.planFooter(zone, deviceZone, item.startAt, days, now, locale)?.let { footer ->
            BasicText(
                footer,
                Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 6.dp).testTag(PlanTags.ZONE_FOOTER),
                style = AppFont.app(13f).copy(color = ClearlistTheme.colors.textSecondary),
            )
        }
    }
}

@Composable
private fun DayRow(
    item: ListItem,
    days: List<String>,
    readOnly: Boolean,
    locale: Locale,
    actions: PlanActions,
) {
    val ideas = stringResource(R.string.stop_ideas)
    val options = listOf(ideas) + days.map { TripText.headerDate(it, locale) }
    // A plan on a day its stop no longer has reads as Ideas, as the picker's selection is nil there.
    val selected = item.dayDate?.let { days.indexOf(it) + 1 }?.takeIf { it > 0 } ?: 0
    PickerRow(stringResource(R.string.plan_day), options, selected, enabled = !readOnly, tag = PlanTags.DAY) { index ->
        actions.setDay(days.getOrNull(index - 1))
    }
}

@Composable
private fun TimeRows(
    item: ListItem,
    zone: ZoneId,
    accent: Color,
    readOnly: Boolean,
    locale: Locale,
    actions: PlanActions,
) {
    val start = item.startAt
    val use24Hour = DateFormat.is24HourFormat(LocalContext.current)
    LabelValueRow(
        Modifier
            .fillMaxWidth()
            .testTag(PlanTags.TIME_TOGGLE)
            .toggleable(
                value = start != null,
                enabled = !readOnly,
                role = Role.Switch,
                interactionSource = null,
                indication = null,
                onValueChange = actions.setTimed,
            ),
        label = { BasicText(stringResource(R.string.plan_time), style = systemText(systemLabels().primary)) },
    ) { IosSwitch(start != null, tint = accent) }
    if (start == null) return
    var picking by remember { mutableStateOf<PlanTime?>(null) }
    LabelValueRow(Modifier.fillMaxWidth(), lineHeight = DUE_BY_HEIGHT, label = { RowLabel(stringResource(R.string.plan_starts)) }) {
        Box(Modifier.testTag(PlanTags.STARTS)) {
            DuePill(ItemDetail.dueTimeText(start, zone, locale, use24Hour), enabled = !readOnly) { picking = PlanTime.STARTS }
        }
    }
    val lengths = listOf(R.string.plan_length_none, R.string.plan_length_end, R.string.plan_length_duration).map { stringResource(it) }
    val length =
        if (item.endAt != null) {
            1
        } else if (item.durationMinutes != null) {
            2
        } else {
            0
        }
    PickerRow(stringResource(R.string.plan_length), lengths, length, enabled = !readOnly, tag = PlanTags.LENGTH) { actions.setLength(it) }
    val end = item.endAt
    val minutes = item.durationMinutes
    if (end != null) {
        LabelValueRow(Modifier.fillMaxWidth(), lineHeight = DUE_BY_HEIGHT, label = { RowLabel(stringResource(R.string.plan_ends)) }) {
            Box(Modifier.testTag(PlanTags.ENDS)) {
                DuePill(ItemDetail.dueTimeText(end, zone, locale, use24Hour), enabled = !readOnly) { picking = PlanTime.ENDS }
            }
        }
    } else if (minutes != null) {
        DurationStepper(minutes, readOnly, actions.setDuration)
    }
    when (picking) {
        PlanTime.STARTS ->
            DueTimeDialog(start, zone, accent, use24Hour, onDismiss = { picking = null }) { hour, minute ->
                picking = null
                actions.setStart(hour * 60 + minute)
            }
        PlanTime.ENDS ->
            DueTimeDialog(end ?: start, zone, accent, use24Hour, onDismiss = { picking = null }) { hour, minute ->
                picking = null
                actions.setEnd(hour * 60 + minute)
            }
        null -> Unit
    }
}

private enum class PlanTime { STARTS, ENDS }

/** "Duration": 15-minute steps from 15 min to 24 h (iOS `Stepper(in: 15...1440, step: 15)`), read by TalkBack as an adjustable value. */
@Composable
private fun DurationStepper(
    minutes: Int,
    readOnly: Boolean,
    onChange: (Int) -> Unit,
) {
    val labels = systemLabels()
    val text = TripText.duration(minutes)
    val step: (Int) -> Unit = { delta -> onChange((minutes + delta).coerceIn(MIN_DURATION, MAX_DURATION)) }
    LabelValueRow(
        Modifier
            .fillMaxWidth()
            .testTag(PlanTags.DURATION)
            .semantics(mergeDescendants = true) {
                stateDescription = text
                progressBarRangeInfo =
                    ProgressBarRangeInfo(
                        minutes.toFloat(),
                        MIN_DURATION.toFloat()..MAX_DURATION.toFloat(),
                        (MAX_DURATION - MIN_DURATION) / STEP - 1,
                    )
                if (!readOnly) {
                    setProgress { target ->
                        onChange(((target / STEP).toInt() * STEP).coerceIn(MIN_DURATION, MAX_DURATION))
                        true
                    }
                }
            },
        label = { BasicText(text, style = systemText(labels.primary)) },
    ) {
        Row(Modifier.clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically) {
            StepperButton("minus.circle.fill", "", labels.secondary, enabled = !readOnly && minutes > MIN_DURATION) { step(-STEP) }
            StepperButton(
                "plus.circle.fill",
                "",
                ClearlistTheme.colors.accent,
                enabled = !readOnly && minutes < MAX_DURATION,
            ) { step(STEP) }
        }
    }
}

private const val STEP = 15
private const val MIN_DURATION = 15
private const val MAX_DURATION = 1440
private val DUE_BY_HEIGHT = 36.dp

@Composable
private fun PlaceRows(
    item: ListItem,
    readOnly: Boolean,
    actions: PlanActions,
    onFindPlace: (String) -> Unit,
) {
    val labels = systemLabels()
    val place = item.place
    val hint = stringResource(R.string.event_place_hint)
    if (place != null) {
        val spoken = listOfNotNull(place.name, place.address).filter { it.isNotEmpty() }.joinToString(", ")
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = MinTouch)
                .testTag(PlanTags.PLACE)
                .clickable(enabled = !readOnly, onClickLabel = hint, role = Role.Button) { onFindPlace(place.name) }
                .semantics { contentDescription = spoken },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol("mappin.and.ellipse", 17f, labels.secondary)
            Column(Modifier.weight(1f)) {
                BasicText(place.name, style = systemText(labels.primary))
                place.address?.takeIf { it.isNotEmpty() }?.let {
                    BasicText(it, style = appText(13f, labels.secondary), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (!readOnly) {
            BasicText(
                stringResource(R.string.plan_remove_place),
                Modifier
                    .heightIn(min = MinTouch)
                    .testTag(PlanTags.PLACE_REMOVE)
                    .clickable(role = Role.Button, onClick = actions.removePlace),
                style = systemText(ClearlistTheme.tokens.system.red),
            )
        }
    } else {
        val query = PlanEditing.notesQuery(item.notes)
        val title = if (query != null) stringResource(R.string.plan_find_query_on_map, query) else stringResource(R.string.plan_find_on_map)
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = MinTouch)
                .testTag(PlanTags.PLACE_SEARCH)
                .clickable(enabled = !readOnly, role = Role.Button) { onFindPlace(query.orEmpty()) },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol("magnifyingglass", 17f, ClearlistTheme.colors.accent)
            BasicText(title, style = systemText(ClearlistTheme.colors.accent))
        }
    }
}

@Composable
private fun BookingRow(
    item: ListItem,
    readOnly: Boolean,
    actions: PlanActions,
) {
    val labels = systemLabels()
    var text by rememberSaveable(item.id) { mutableStateOf(item.bookingRef.orEmpty()) }
    LabelValueRow(Modifier.fillMaxWidth(), label = { RowLabel(stringResource(R.string.plan_booking_ref)) }) {
        PlanTextField(
            text,
            stringResource(R.string.plan_booking_placeholder),
            PlanTags.BOOKING_REF,
            readOnly,
            Modifier.width(200.dp),
            KeyboardOptions(imeAction = ImeAction.Done),
            labels.primary,
        ) {
            text = it
            actions.setBookingRef(it)
        }
    }
}

@Composable
private fun CostRows(
    item: ListItem,
    state: ItemDetailState,
    readOnly: Boolean,
    locale: Locale,
    actions: PlanActions,
) {
    val labels = systemLabels()
    // The plan's own currency, else the last one used in this trip, else the app's (iOS `load`, :317-326).
    val used =
        remember(state.trip) {
            state.trip
                ?.items
                ?.values
                ?.flatten()
                .orEmpty()
                .filter { it.costMinor != null }
                .sortedByDescending { it.createdAt }
                .firstNotNullOfOrNull { it.currency }
        }
    var currency by rememberSaveable(item.id) { mutableStateOf(item.currency ?: used ?: state.currencyCode) }
    var text by rememberSaveable(item.id) {
        mutableStateOf(item.costMinor?.let { MinorUnitsText.plain(it, item.currency ?: used ?: state.currencyCode, locale) }.orEmpty())
    }
    LabelValueRow(Modifier.fillMaxWidth(), label = { RowLabel(stringResource(R.string.plan_cost)) }) {
        PlanTextField(
            text,
            stringResource(R.string.plan_cost_placeholder),
            PlanTags.COST,
            readOnly,
            Modifier.width(140.dp),
            KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
            labels.primary,
        ) {
            text = it
            actions.setCost(it, currency)
        }
    }
    val codes = remember { CurrencyCatalog.COMMON_CODES + CurrencyCatalog.ISO_CODES.filter { it !in CurrencyCatalog.COMMON_CODES } }
    PickerRow(
        stringResource(R.string.plan_currency),
        codes,
        codes.indexOf(currency),
        enabled = !readOnly,
        tag = PlanTags.CURRENCY,
    ) { index ->
        currency = codes[index]
        actions.setCost(text, currency)
    }
}

/** A trailing text field with a placeholder, as the Plan rows draw iOS's `TextField(…).multilineTextAlignment(.trailing)`. */
@Composable
private fun PlanTextField(
    text: String,
    placeholder: String,
    tag: String,
    readOnly: Boolean,
    modifier: Modifier,
    keyboard: KeyboardOptions,
    color: Color,
    onChange: (String) -> Unit,
) {
    val style = systemText(color).copy(textAlign = TextAlign.End)
    BasicTextField(
        text,
        { if (it != text) onChange(it) },
        modifier.testTag(tag),
        enabled = !readOnly,
        textStyle = style,
        singleLine = true,
        keyboardOptions = keyboard,
        cursorBrush = SolidColor(ClearlistTheme.colors.accent),
        decorationBox = { field ->
            Box(contentAlignment = Alignment.CenterEnd) {
                if (text.isEmpty()) {
                    BasicText(
                        placeholder,
                        Modifier.fillMaxWidth(),
                        style = systemText(ClearlistTheme.tokens.system.placeholder).copy(textAlign = TextAlign.End),
                        maxLines = 1,
                    )
                }
                field()
            }
        },
    )
}

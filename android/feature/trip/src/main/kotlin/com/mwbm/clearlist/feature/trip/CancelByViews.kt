package com.mwbm.clearlist.feature.trip

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormActionRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.featureslogic.CancelBy
import com.mwbm.clearlist.core.featureslogic.StoredCancelBy
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.cancelBy
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.platform.AskForNotifications
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

// A booking's cancel-by date on the plan's own page (ClearList V2 G1; iOS ViewsCancelByRow.swift): typed, changed or
// cleared, with its time zone. Nothing is written before Save.

/** The row's button; none where the person may only read the trip (iOS `CancelByRow.button`). */
internal fun cancelByButton(
    hasDate: Boolean,
    canEdit: Boolean,
): Int? =
    when {
        !canEdit -> null
        hasDate -> R.string.cancel_by_change
        else -> R.string.cancel_by_add
    }

@Composable
internal fun CancelByControl(
    item: ListItem,
    /** The zone the trip shows the plan in. */
    zone: ZoneId,
    now: Instant,
    actions: TripHubActions,
    canEdit: Boolean,
) {
    var editing by rememberSaveable(item.id) { mutableStateOf(false) }
    var said by remember(item.id) { mutableStateOf<Int?>(null) }
    var failed by remember(item.id) { mutableStateOf(false) }
    var ask by remember(item.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val stored = item.cancelBy
    val title = cancelByButton(stored != null, canEdit) ?: return
    HubAction(
        stringResource(title),
        "clock",
        "plan-cancel-by-edit",
    ) { editing = true }
    said?.let { id ->
        val words = stringResource(id)
        Box(
            Modifier.size(1.dp).semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = words
            },
        )
    }
    if (failed) SheetError(stringResource(R.string.trip_hub_save_failed))
    AskForNotifications(ask)
    if (editing) {
        CancelByEditor(stored, item.dayDate, zone, now, onDismiss = { editing = false }) { value ->
            scope.launch {
                val written = actions.saveCancelBy(item.id, value)
                failed = !written
                if (!written) return@launch
                said = if (value == null) R.string.cancel_by_cleared else R.string.cancel_by_saved
                if (value != null) ask = true
            }
        }
    }
}

private enum class CancelByPicking { DATE, TIME, ZONE }

/** "18:30" as minutes into the day. */
private fun minuteOfDay(time: String): Int = time.substringBefore(':').toInt() * 60 + time.substringAfter(':').toInt()

@Composable
internal fun CancelByEditor(
    stored: StoredCancelBy?,
    /** The plan's day, where the date starts. */
    day: String?,
    zone: ZoneId,
    now: Instant,
    onDismiss: () -> Unit,
    save: (StoredCancelBy?) -> Unit,
) {
    var date by rememberSaveable { mutableStateOf(stored?.by?.date ?: day ?: TripTime.localDate(now, zone)) }
    var hasTime by rememberSaveable { mutableStateOf(stored?.by?.time != null) }
    var minute by rememberSaveable { mutableStateOf(stored?.by?.time?.let(::minuteOfDay) ?: (18 * 60)) }
    var zoneName by rememberSaveable { mutableStateOf(stored?.by?.zone ?: zone.id) }
    var picking by rememberSaveable { mutableStateOf<CancelByPicking?>(null) }
    val words = rememberHubText()
    val clock = "%02d:%02d".format(Locale.ROOT, minute / 60, minute % 60)
    HubSheet(
        stringResource(R.string.cancel_by_title),
        leading = stringResource(R.string.trip_cancel),
        onDismiss = onDismiss,
        closeTag = "cancel-by-cancel",
        trailing = stringResource(R.string.trip_hub_save),
        trailingTag = "cancel-by-save",
        onTrailing = { close ->
            val value = CancelBy.parse(listOfNotNull(date, clock.takeIf { hasTime }, zoneName).joinToString(" "))
            if (value != null) save(StoredCancelBy(value))
            close()
        },
    ) { close ->
        val dateTitle = stringResource(R.string.cancel_by_date)
        val timeTitle = stringResource(R.string.cancel_by_time)
        val hasTimeTitle = stringResource(R.string.cancel_by_has_time)
        val zoneTitle = stringResource(R.string.cancel_by_zone)
        val clear = stringResource(R.string.cancel_by_clear)
        val red = ClearlistTheme.tokens.system.red
        val rows =
            listOfNotNull<@Composable (com.mwbm.clearlist.core.designsystem.component.FormRowPosition) -> Unit>(
                { position ->
                    FormActionRow(
                        position,
                        dateTitle,
                        { picking = CancelByPicking.DATE },
                        Modifier.testTag("cancel-by-date"),
                        value = words.day(date),
                    )
                },
                { position ->
                    FormToggleRow(position, hasTimeTitle, hasTime, { hasTime = it }, Modifier.testTag("cancel-by-time-toggle"))
                },
                if (hasTime) {
                    { position ->
                        FormActionRow(
                            position,
                            timeTitle,
                            { picking = CancelByPicking.TIME },
                            Modifier.testTag("cancel-by-time"),
                            value = clock,
                        )
                    }
                } else {
                    null
                },
                { position ->
                    FormActionRow(
                        position,
                        zoneTitle,
                        { picking = CancelByPicking.ZONE },
                        Modifier.testTag("cancel-by-zone"),
                        value = words.zoneName(zoneName),
                        chevron = true,
                    )
                },
            )
        val footer =
            stringResource(
                if (stored?.zoneAssumed == true) R.string.cancel_by_zone_assumed_note else R.string.cancel_by_reminds,
            )
        val sections = mutableListOf(FormSection(null, rows, footer = footer))
        if (stored != null) {
            sections +=
                FormSection(
                    null,
                    listOf { position ->
                        FormActionRow(
                            position,
                            clear,
                            {
                                save(null)
                                close()
                            },
                            Modifier.testTag("cancel-by-clear"),
                            titleStyle = formBody(red),
                        )
                    },
                )
        }
        FormSections(sections)
    }
    when (picking) {
        CancelByPicking.DATE -> CancelByDateDialog(date, { picking = null }) { date = it }
        CancelByPicking.TIME -> CancelByTimeDialog(minute, { picking = null }) { minute = it }
        CancelByPicking.ZONE -> CancelByZoneSheet(zoneName, { picking = null }) { zoneName = it }
        null -> Unit
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CancelByDateDialog(
    date: String,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    val start =
        TripTime
            .parseDay(date)
            ?.atStartOfDay(ZoneOffset.UTC)
            ?.toInstant()
            ?.toEpochMilli()
    val state = rememberDatePickerState(initialSelectedDateMillis = start)
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton({
                state.selectedDateMillis?.let { onPick(LocalDate.ofEpochDay(Math.floorDiv(it, DAY_MILLIS)).toString()) }
                onDismiss()
            }) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.trip_cancel)) } },
    ) { DatePicker(state) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CancelByTimeDialog(
    minute: Int,
    onDismiss: () -> Unit,
    onPick: (Int) -> Unit,
) {
    val state = rememberTimePickerState(minute / 60, minute % 60, DateFormat.is24HourFormat(LocalContext.current))
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton({
                onPick(state.hour * 60 + state.minute)
                onDismiss()
            }) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.trip_cancel)) } },
        text = { TimePicker(state) },
    )
}

/** Every zone a cancel-by date can be stored in. */
private val CANCEL_BY_ZONES: List<String> by lazy {
    ZoneId.getAvailableZoneIds().filter { it.contains('/') && CancelBy.parse("2027-01-01 $it") != null }.sorted()
}

@Composable
private fun CancelByZoneSheet(
    selected: String,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    var search by rememberSaveable { mutableStateOf("") }
    val zones = CANCEL_BY_ZONES.filter { search.isEmpty() || it.replace('_', ' ').contains(search, ignoreCase = true) }
    val title = stringResource(R.string.cancel_by_zone)
    val prompt = stringResource(R.string.cancel_by_search)
    HubSheet(
        title,
        leading = stringResource(R.string.trip_cancel),
        onDismiss = onDismiss,
        closeTag = "cancel-by-zone-cancel",
        body = { close ->
            val colors = ClearlistTheme.colors
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                BasicText(title, style = appText(17f, colors.text))
                BasicTextField(
                    value = search,
                    onValueChange = { search = it },
                    textStyle = appText(17f, colors.text),
                    cursorBrush = SolidColor(colors.accent),
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .background(colors.field, RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 12.dp)
                            .testTag("cancel-by-zone-search")
                            .semantics { contentDescription = prompt },
                )
                LazyColumn(Modifier.weight(1f)) {
                    items(zones) { name ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable(role = Role.RadioButton) {
                                    onPick(name)
                                    close()
                                }.semantics { this.selected = name == selected },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BasicText(name.replace('_', ' '), Modifier.weight(1f), style = appText(17f, colors.text))
                            if (name == selected) Symbol("checkmark", 17f, colors.accent)
                        }
                    }
                }
            }
        },
    ) {}
}

private const val DAY_MILLIS = 86_400_000L

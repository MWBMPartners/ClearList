package com.mwbm.clearlist.core.designsystem.component

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerColors
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerColors
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Material's date picker counts days as UTC midnights. */
public fun LocalDate.utcMillis(): Long = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

/**
 * Android's date picker, on [day]: OK hands [onPick] the day picked (null if none), Cancel and Back go to [onDismiss].
 * [accent] colours the two buttons' words.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
public fun ClearlistDatePickerDialog(
    day: LocalDate?,
    cancel: String,
    onDismiss: () -> Unit,
    onPick: (LocalDate?) -> Unit,
    accent: Color = Color.Unspecified,
    colors: DatePickerColors = DatePickerDefaults.colors(),
    selectable: SelectableDates = DatePickerDefaults.AllDates,
) {
    val state = rememberDatePickerState(initialSelectedDateMillis = day?.utcMillis(), selectableDates = selectable)
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton({ onPick(state.selectedDateMillis?.let { Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toLocalDate() }) }) {
                Text(stringResource(android.R.string.ok), color = accent)
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(cancel, color = accent) } },
    ) { DatePicker(state, colors = colors) }
}

/** The date picker's own colours in [accent]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
public fun accentDatePickerColors(accent: Color): DatePickerColors =
    DatePickerDefaults.colors(
        selectedDayContainerColor = accent,
        todayDateBorderColor = accent,
        todayContentColor = accent,
        selectedYearContainerColor = accent,
    )

/** Android's clock-face time picker, on the device's 12- or 24-hour clock unless [use24Hour] says. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
public fun ClearlistTimePickerDialog(
    hour: Int,
    minute: Int,
    cancel: String,
    onDismiss: () -> Unit,
    onPick: (Int, Int) -> Unit,
    accent: Color = Color.Unspecified,
    colors: TimePickerColors = TimePickerDefaults.colors(),
    use24Hour: Boolean = DateFormat.is24HourFormat(LocalContext.current),
) {
    val state = rememberTimePickerState(initialHour = hour, initialMinute = minute, is24Hour = use24Hour)
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton({ onPick(state.hour, state.minute) }) { Text(stringResource(android.R.string.ok), color = accent) } },
        dismissButton = { TextButton(onDismiss) { Text(cancel, color = accent) } },
        text = { TimePicker(state, colors = colors) },
    )
}

/** The time picker's own colours in [accent]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
public fun accentTimePickerColors(accent: Color): TimePickerColors =
    TimePickerDefaults.colors(
        selectorColor = accent,
        timeSelectorSelectedContainerColor = accent.copy(alpha = 0.16f),
        periodSelectorSelectedContainerColor = accent.copy(alpha = 0.16f),
    )

/** Android's typed time input, in a date picker's dialog. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
public fun ClearlistTimeInputDialog(
    hour: Int,
    minute: Int,
    cancel: String,
    accent: Color,
    onDismiss: () -> Unit,
    onPick: (Int, Int) -> Unit,
) {
    val state = rememberTimePickerState(initialHour = hour, initialMinute = minute)
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton({ onPick(state.hour, state.minute) }) { Text(stringResource(android.R.string.ok), color = accent) } },
        dismissButton = { TextButton(onDismiss) { Text(cancel, color = accent) } },
    ) { Box(Modifier.fillMaxWidth().padding(top = 24.dp), contentAlignment = Alignment.Center) { TimeInput(state) } }
}

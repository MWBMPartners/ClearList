package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.featureslogic.ItemDates
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.ReminderSettings
import java.util.Locale

// The reminders for items' dates (V2 A12, UNI-06; iOS ViewsWhenWhere.swift): a list's settings and one item's own.

/** A list's reminders, for this person on this phone. Off until turned on. Each change is handed to [onChange]. */
@Composable
public fun ListDateRemindersSheet(
    settings: ReminderSettings,
    notificationsOff: Boolean,
    onChange: (ReminderSettings) -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    ClearlistBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                stringResource(R.string.reminders_list_title),
                height = 56.dp,
                trailing = { BarText(stringResource(R.string.reminders_done), "reminders-done", onDismiss) },
            )
            Scrolling {
                val rows = mutableListOf<FormSection>()
                rows +=
                    FormSection(
                        null,
                        listOf { position ->
                            FormToggleRow(
                                position,
                                stringResource(R.string.reminders_list_on),
                                settings.on,
                                { onChange(settings.copy(on = it)) },
                                Modifier.testTag("reminders-on"),
                            )
                        },
                        footer = stringResource(R.string.reminders_list_footer),
                    )
                if (settings.on) {
                    if (notificationsOff) rows += offSection(onOpenSettings)
                    rows +=
                        timing(settings.daysBefore, settings.time) { days, time -> onChange(settings.copy(daysBefore = days, time = time)) }
                    rows +=
                        FormSection(
                            stringResource(R.string.reminders_which),
                            ItemDates.ROLES.map<ItemFacts.DateRole, @Composable (FormRowPosition) -> Unit> { role ->
                                { position ->
                                    FormToggleRow(position, stringResource(detailRole(role)), role.raw in settings.roles, { on ->
                                        onChange(settings.copy(roles = if (on) settings.roles + role.raw else settings.roles - role.raw))
                                    })
                                }
                            },
                        )
                    rows += followUps(settings, onChange)
                }
                FormSections(rows)
            }
        }
    }
}

/** One item's own choice, which wins over its list's. [save] gets on, then the days and time when on. */
@Composable
public fun ItemReminderSheet(
    startOn: Boolean,
    startDays: List<Int>,
    startTime: String,
    save: (Boolean, List<Int>, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var on by rememberSaveable { mutableStateOf(startOn) }
    var days by remember { mutableStateOf(startDays) }
    var time by rememberSaveable { mutableStateOf(startTime) }
    ClearlistBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                stringResource(R.string.reminders_item_title),
                height = 56.dp,
                leading = { BarText(stringResource(R.string.reminders_cancel), "reminders-cancel", onDismiss) },
                trailing = {
                    BarText(stringResource(R.string.reminders_save), "reminders-save") {
                        save(on, days, time)
                        onDismiss()
                    }
                },
            )
            Scrolling {
                val rows = mutableListOf<FormSection>()
                rows +=
                    FormSection(
                        null,
                        listOf { position ->
                            FormToggleRow(
                                position,
                                stringResource(R.string.reminders_item_on),
                                on,
                                { on = it },
                                Modifier.testTag("reminders-on"),
                            )
                        },
                    )
                if (on) {
                    rows +=
                        timing(days, time) { newDays, newTime ->
                            days = newDays
                            time = newTime
                        }
                }
                FormSections(rows)
            }
        }
    }
}

@Composable
private fun BarText(
    text: String,
    tag: String,
    onClick: () -> Unit,
) {
    SheetButton(text, appText(17f, ClearlistTheme.colors.accent, FontWeight.SemiBold), Modifier.testTag(tag), onClick = onClick)
}

@Composable
private fun Scrolling(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .navigationBarsPadding()
            .padding(bottom = 24.dp),
    ) { content() }
}

@Composable
private fun offSection(onOpenSettings: () -> Unit): FormSection {
    val open = stringResource(R.string.reminders_open_settings)
    return FormSection(
        null,
        listOf { position -> FormActionRow(position, open, onOpenSettings) },
        footer = stringResource(R.string.reminders_off_list),
    )
}

private val OFFERED = listOf(0, 1, 3, 7, 14, 30)
private const val MOST_OTHER = 365

@Composable
private fun daysWords(day: Int): String =
    when (day) {
        0 -> stringResource(R.string.reminders_on_day)
        1 -> stringResource(R.string.reminders_one_day)
        else -> stringResource(R.string.reminders_days, day)
    }

/** How many days before, and at what time. */
@Composable
private fun timing(
    days: List<Int>,
    time: String,
    onChange: (List<Int>, String) -> Unit,
): List<FormSection> {
    var other by rememberSaveable { mutableStateOf(2) }
    val shown = (OFFERED + days).distinct().sorted()
    val room = days.size < ItemDates.MAX_DAYS_BEFORE
    val rows: List<@Composable (FormRowPosition) -> Unit> =
        shown.map<Int, @Composable (FormRowPosition) -> Unit> { day ->
            { position: FormRowPosition ->
                FormToggleRow(
                    position,
                    daysWords(day),
                    day in days,
                    { on -> onChange(if (on) (days + day).sorted() else days - day, time) },
                    Modifier.testTag("reminder-days-$day"),
                    enabled = day in days || room,
                )
            }
        }
    val another: List<@Composable (FormRowPosition) -> Unit> =
        listOf(
            { position ->
                FormActionRow(position, stringResource(R.string.reminders_another, daysWords(other)), {
                    other = if (other >= MOST_OTHER) 2 else other + 1
                })
            },
            { position ->
                FormActionRow(
                    position,
                    stringResource(R.string.reminders_add, daysWords(other)),
                    { onChange((days + other).sorted(), time) },
                    enabled = other !in days && room,
                )
            },
        )
    return listOf(
        FormSection(stringResource(R.string.reminders_how_long), rows + another),
        FormSection(
            null,
            listOf { position -> TimeRow(position, stringResource(R.string.reminders_at), time) { onChange(days, it) } },
        ),
    )
}

@Composable
private fun followUps(
    settings: ReminderSettings,
    onChange: (ReminderSettings) -> Unit,
): FormSection {
    val names = listOf(R.string.reminders_followups_none, R.string.reminders_followups_once, R.string.reminders_followups_twice)
    val rows = mutableListOf<@Composable (FormRowPosition) -> Unit>()
    names.forEachIndexed { count, name ->
        rows.add { position ->
            FormActionRow(
                position,
                stringResource(name),
                { onChange(settings.copy(followUps = count)) },
                symbol = if (settings.followUps == count) "checkmark.circle.fill" else "circle",
                role = androidx.compose.ui.semantics.Role.RadioButton,
            )
        }
    }
    rows.add { position ->
        FormToggleRow(position, stringResource(R.string.reminders_quiet), settings.quietFrom != null, { on ->
            onChange(settings.copy(quietFrom = if (on) "22:00" else null, quietTo = if (on) "08:00" else null))
        })
    }
    if (settings.quietFrom != null) {
        rows.add { position ->
            TimeRow(position, stringResource(R.string.reminders_from), settings.quietFrom ?: "22:00") {
                onChange(settings.copy(quietFrom = it))
            }
        }
        rows.add { position ->
            TimeRow(position, stringResource(R.string.reminders_until), settings.quietTo ?: "08:00") {
                onChange(settings.copy(quietTo = it))
            }
        }
    }
    return FormSection(stringResource(R.string.reminders_followups), rows)
}

/** "HH:MM", picked with Material's time input. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeRow(
    position: FormRowPosition,
    title: String,
    time: String,
    onPick: (String) -> Unit,
) {
    var picking by remember { mutableStateOf(false) }
    FormActionRow(position, title, { picking = true }, value = time)
    if (!picking) return
    val accent = ClearlistTheme.colors.accent
    val state =
        rememberTimePickerState(
            initialHour = time.take(2).toIntOrNull() ?: 9,
            initialMinute = time.drop(3).toIntOrNull() ?: 0,
        )
    DatePickerDialog(
        onDismissRequest = { picking = false },
        confirmButton = {
            TextButton({
                onPick(String.format(Locale.ROOT, "%02d:%02d", state.hour, state.minute))
                picking = false
            }) { Text(stringResource(android.R.string.ok), color = accent) }
        },
        dismissButton = { TextButton({ picking = false }) { Text(stringResource(R.string.reminders_cancel), color = accent) } },
    ) { Box(Modifier.fillMaxWidth().padding(top = 24.dp), contentAlignment = Alignment.Center) { TimeInput(state) } }
}

/** A line of secondary words under a card. */
@Composable
public fun ReminderNote(
    text: String,
    modifier: Modifier = Modifier,
) {
    BasicText(text, modifier.testTag("reminder-state"), style = appText(13f, ClearlistTheme.colors.textSecondary))
}

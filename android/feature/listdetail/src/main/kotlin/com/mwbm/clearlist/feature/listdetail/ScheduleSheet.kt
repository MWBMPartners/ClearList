package com.mwbm.clearlist.feature.listdetail

import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.formTextStyle
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.ItemDetail
import com.mwbm.clearlist.core.featureslogic.ListSchedule
import com.mwbm.clearlist.core.featureslogic.ListScheduleForm
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.RecurrenceFrequency
import com.mwbm.clearlist.core.platform.AskForNotifications
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

/**
 * Schedule & Reminders (iOS `ListScheduleSheet`, ViewsListScheduleSheet.swift), from More: at the large detent, the
 * title with Done, then iOS 26's Form on the style's canvas. **Recurring Reset** (a personal list, or a shared list's
 * owner: it repeats for everyone): Repeat (Off, Daily, Weekly, Monthly), then On (Sun … Sat) or Day of Month (1 … 28),
 * and Time, with what a reset does underneath. **Completion Reminder**: "Remind Me to Finish", then Remind At (a time on
 * a recurring list, else a date and time), with when it alerts. Then where the alerts are delivered. Each change is
 * written at once ([onChange], as iOS binds the sheet to the list) and the list's notices follow it; turning a repeat or
 * the reminder on asks once to post notifications (iOS `requestAuthorizationIfNeeded`). Done, a drag or Back close it.
 */
@Composable
internal fun ScheduleSheet(
    list: ClearList,
    onChange: ((list: ClearList, now: Instant) -> ClearList) -> Unit,
    onDismiss: () -> Unit,
) {
    val zone = LocalZone.current()
    val now = LocalNow.current()
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Large))
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val close: () -> Unit = {
        scope.launch {
            sheet.hide()
            dismiss()
        }
    }
    // iOS asks for notifications as a repeat or the reminder is switched on.
    var asksForNotifications by rememberSaveable { mutableStateOf(false) }
    AskForNotifications(asksForNotifications)
    val colors = ClearlistTheme.colors
    val title = stringResource(R.string.schedule_title)
    LocalSheetWindow.current.Show(sheet, { dismiss() }, showsGrabber = false, containerColor = colors.canvas) {
        Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
            SheetBar(title, height = FORM_BAR_HEIGHT, centre = FORM_BAR_CENTRE, trailing = {
                SheetButton(stringResource(R.string.list_done), appText(17f, colors.text, FontWeight.SemiBold), onClick = close)
            })
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                FormSections(
                    scheduleSections(
                        list,
                        now,
                        zone,
                        onChange = onChange,
                        onArmed = { asksForNotifications = true },
                    ),
                )
                Spacer(Modifier.height(32.dp))
                val inPlace = LocalSheetsInPlace.current
                if (inPlace != null) {
                    Spacer(Modifier.height(inPlace.bottomInset))
                } else {
                    Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                }
            }
        }
    }
}

/** The sheet's sections, in iOS's order, each row only when iOS shows it. */
@Composable
private fun scheduleSections(
    list: ClearList,
    now: Instant,
    zone: ZoneId,
    onChange: ((list: ClearList, now: Instant) -> ClearList) -> Unit,
    onArmed: () -> Unit,
): List<FormSection> {
    val canRepeat = ListScheduleForm.canRepeat(list)
    val recurring = ListSchedule.isRecurring(list)
    return buildList {
        if (canRepeat) {
            add(
                FormSection(
                    stringResource(R.string.schedule_recurring),
                    buildList {
                        add { position ->
                            MenuPickerRow(
                                position,
                                stringResource(R.string.schedule_repeat),
                                RecurrenceFrequency.entries.map { frequencyLabel(it) },
                                RecurrenceFrequency.entries.indexOf(list.recurrence),
                            ) { index ->
                                val frequency = RecurrenceFrequency.entries[index]
                                if (frequency != RecurrenceFrequency.OFF) onArmed()
                                onChange { stored, at -> ListScheduleForm.repeating(stored, frequency, at) }
                            }
                        }
                        if (list.recurrence == RecurrenceFrequency.WEEKLY) {
                            add { position ->
                                MenuPickerRow(
                                    position,
                                    stringResource(R.string.schedule_on),
                                    stringArrayResource(R.array.schedule_weekdays).toList(),
                                    ListScheduleForm.weekday(list) - 1,
                                ) { index -> onChange { stored, _ -> stored.copy(recurrenceWeekday = index + 1) } }
                            }
                        } else if (list.recurrence == RecurrenceFrequency.MONTHLY) {
                            add { position ->
                                MenuPickerRow(
                                    position,
                                    stringResource(R.string.schedule_day_of_month),
                                    ListScheduleForm.daysOfMonth.map { it.toString() },
                                    ListScheduleForm.dayOfMonth(list) - 1,
                                ) { index -> onChange { stored, _ -> stored.copy(recurrenceDay = index + 1) } }
                            }
                        }
                        if (recurring) {
                            add { position ->
                                TimeRow(
                                    position,
                                    stringResource(R.string.schedule_time),
                                    list.recurrenceHour,
                                    list.recurrenceMinute,
                                    now,
                                    zone,
                                ) { hour, minute ->
                                    onChange { stored, _ -> stored.copy(recurrenceHour = hour, recurrenceMinute = minute) }
                                }
                            }
                        }
                    },
                    headerSymbol = "arrow.triangle.2.circlepath",
                    footer =
                        if (!recurring) {
                            null
                        } else {
                            stringResource(
                                if (list.isSharedRemotely) R.string.schedule_recurring_shared else R.string.schedule_recurring_personal,
                            )
                        },
                ),
            )
        }
        add(
            FormSection(
                stringResource(R.string.schedule_reminder),
                buildList {
                    add { position ->
                        FormToggleRow(position, stringResource(R.string.schedule_remind_me), list.reminderEnabled, { on ->
                            if (on) onArmed()
                            onChange { stored, at -> ListScheduleForm.reminding(stored, on, at, zone) }
                        })
                    }
                    if (list.reminderEnabled) {
                        val remindAt = stringResource(R.string.schedule_remind_at)
                        if (recurring) {
                            add { position ->
                                TimeRow(position, remindAt, list.reminderHour, list.reminderMinute, now, zone) { hour, minute ->
                                    onChange { stored, _ -> stored.copy(reminderHour = hour, reminderMinute = minute) }
                                }
                            }
                        } else {
                            add { position -> ReminderDateRow(position, remindAt, list, now, zone, onChange) }
                        }
                    }
                },
                headerSymbol = "bell.badge",
                footer = if (list.reminderEnabled) stringResource(R.string.schedule_reminder_footer) else null,
            ),
        )
        add(
            FormSection(
                null,
                listOf { position ->
                    FormRow(position) {
                        BasicText(
                            stringResource(if (canRepeat) R.string.schedule_note else R.string.schedule_note_member),
                            style = formTextStyle(AppTextStyle.FOOTNOTE, formSecondaryText()),
                        )
                    }
                },
            ),
        )
    }
}

/**
 * A Form picker in iOS 26's menu style ("Repeat", "On", "Day of Month"): the choice in the style's accent with ⌃⌄, a tap
 * opening the choices with the current one ticked. Picking the same again changes nothing, as iOS's picker doesn't call
 * its binding then.
 */
@Composable
private fun MenuPickerRow(
    position: FormRowPosition,
    title: String,
    choices: List<String>,
    selected: Int,
    onPick: (Int) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val accent = colors.accent
    var open by remember { mutableStateOf(false) }
    FormRow(
        position,
        Modifier
            .clickable(role = Role.DropdownList, onClickLabel = title) { open = true }
            .semantics(mergeDescendants = true) {},
    ) {
        BasicText(title, Modifier.weight(1f), style = formBody(colors.text))
        Box {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(choices.getOrElse(selected) { "" }, style = formBody(accent), maxLines = 1)
                Symbol("chevron.up.chevron.down", 13f, accent)
            }
            ContextMenu(
                open,
                onDismiss = { open = false },
                entries =
                    choices.mapIndexed { index, choice ->
                        MenuEntry(choice, null, checked = index == selected) { if (index != selected) onPick(index) }
                    },
            )
        }
    }
}

/** "Time" or "Remind At" on a recurring list (iOS `DatePicker(displayedComponents: .hourAndMinute)`): the time's capsule, opening Android's picker. */
@Composable
private fun TimeRow(
    position: FormRowPosition,
    title: String,
    hour: Int,
    minute: Int,
    now: Instant,
    zone: ZoneId,
    onPick: (hour: Int, minute: Int) -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    val use24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val accent = ClearlistTheme.colors.accent
    val shown = ListScheduleForm.timeOfDay(hour, minute, now, zone)
    var picking by remember { mutableStateOf(false) }
    FormRow(position, vertical = STARTS_ROW_PADDING) {
        BasicText(title, Modifier.weight(1f), style = formBody(ClearlistTheme.colors.text))
        PickerCapsule(ItemDetail.dueTimeText(shown, zone, locale, use24Hour), enabled = true) { picking = true }
    }
    if (picking) {
        EventTimeDialog(shown, zone, accent, use24Hour, onDismiss = { picking = false }) { pickedHour, pickedMinute ->
            picking = false
            if (pickedHour != hour || pickedMinute != minute) onPick(pickedHour, pickedMinute)
        }
    }
}

/**
 * "Remind At" for a one-time reminder (iOS `DatePicker(displayedComponents: [.date, .hourAndMinute])`): the date and
 * the time in their capsules, the list's date or an hour from now until one is picked (iOS stores nothing till then).
 */
@Composable
private fun ReminderDateRow(
    position: FormRowPosition,
    title: String,
    list: ClearList,
    now: Instant,
    zone: ZoneId,
    onChange: ((list: ClearList, now: Instant) -> ClearList) -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    val use24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val accent = ClearlistTheme.colors.accent
    val shown = ListScheduleForm.shownReminderDate(list, now)
    var picking by remember { mutableStateOf<StartsPart?>(null) }
    FormRow(position, vertical = STARTS_ROW_PADDING) {
        BasicText(title, Modifier.weight(1f), style = formBody(ClearlistTheme.colors.text))
        Row(horizontalArrangement = Arrangement.spacedBy(PICKER_GAP), verticalAlignment = Alignment.CenterVertically) {
            PickerCapsule(ItemDetail.dueDateText(shown, zone, locale), enabled = true) { picking = StartsPart.DATE }
            PickerCapsule(ItemDetail.dueTimeText(shown, zone, locale, use24Hour), enabled = true) { picking = StartsPart.TIME }
        }
    }
    when (picking) {
        StartsPart.DATE ->
            EventDateDialog(shown, zone, accent, onDismiss = { picking = null }) { day ->
                picking = null
                onChange { stored, at -> ListScheduleForm.reminderOn(stored, day, at, zone) }
            }
        StartsPart.TIME ->
            EventTimeDialog(shown, zone, accent, use24Hour, onDismiss = { picking = null }) { hour, minute ->
                picking = null
                onChange { stored, at -> ListScheduleForm.reminderAt(stored, hour, minute, at, zone) }
            }
        null -> Unit
    }
}

/** Repeat's choices in iOS's words (`RecurrenceFrequency.label`). */
@Composable
private fun frequencyLabel(frequency: RecurrenceFrequency): String =
    stringResource(
        when (frequency) {
            RecurrenceFrequency.OFF -> R.string.schedule_off
            RecurrenceFrequency.DAILY -> R.string.schedule_daily
            RecurrenceFrequency.WEEKLY -> R.string.schedule_weekly
            RecurrenceFrequency.MONTHLY -> R.string.schedule_monthly
        },
    )

package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.FormActionRow
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.component.rememberSheetClose
import com.mwbm.clearlist.core.featureslogic.DueText
import com.mwbm.clearlist.core.featureslogic.TripAiEditForm
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.network.TripAiChanges
import com.mwbm.clearlist.core.network.TripAiTaxonomy
import com.mwbm.clearlist.feature.listdetail.FORM_BAR_CENTRE
import com.mwbm.clearlist.feature.listdetail.FORM_BAR_HEIGHT
import kotlinx.coroutines.launch
import java.time.ZoneId

/** Which of the form's two times a time prompt is setting. */
private enum class TimeField { STARTS, ENDS }

/** Which picker's options are open. */
private enum class Picker { STOP, DAY, TRAVEL }

/**
 * The edit sheet of an AI suggestion (AI trips A2; iOS `TripAIDraftEditSheet`): name, stop, day, time and travel mode. Only what changed
 * is sent ([TripAiEditForm.changes]); what the server would refuse is said first ([TripAiEditForm.problem]) and Save stays off. [save]
 * sends the changes and answers true when the server took them (the sheet then closes).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TripAiEditSheet(
    initial: TripAiEditForm,
    onDismiss: () -> Unit,
    save: suspend (TripAiChanges) -> Boolean,
) {
    val colors = ClearlistTheme.colors
    var form by remember { mutableStateOf(initial) }
    var saving by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf<Picker?>(null) }
    var timeField by remember { mutableStateOf<TimeField?>(null) }
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Medium, SheetDetent.Large), LocalStopSheetDetent.current)
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val close = rememberSheetClose(sheet::hide, dismiss)
    val title = stringResource(R.string.trip_ai_edit_title)
    val locale = LocalLocale.current.platformLocale
    val use24Hour = rememberUse24Hour()
    val zone = form.stop?.zone ?: ZoneId.systemDefault()

    fun clock(minute: Int): String {
        val day = form.day ?: return ""
        val at = TripTime.instant(day, minute, zone) ?: return ""
        return DueText.time(at, zone, locale, use24Hour)
    }
    LocalSheetWindow.current.Show(sheet, { dismiss() }, showsGrabber = true, containerColor = colors.canvas) {
        Box(Modifier.testTag("trip-ai-edit-sheet")) {
            Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
                SheetBar(
                    title,
                    height = FORM_BAR_HEIGHT,
                    centre = FORM_BAR_CENTRE,
                    leading = {
                        SheetButton(
                            stringResource(R.string.trip_ai_cancel),
                            appText(17f, colors.text),
                            Modifier.testTag("trip-ai-edit-cancel"),
                        ) { close() }
                    },
                    trailing = {
                        SheetButton(
                            stringResource(R.string.trip_ai_save),
                            appText(17f, colors.text, FontWeight.SemiBold),
                            enabled = form.changes != null && !saving,
                            modifier = Modifier.testTag("trip-ai-edit-save"),
                        ) {
                            val changes = form.changes ?: return@SheetButton
                            saving = true
                            scope.launch {
                                val ok = save(changes)
                                saving = false
                                if (ok) close()
                            }
                        }
                    },
                )
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).imePadding()) {
                    FormSections(
                        listOf(
                            fieldsSection(form, { form = it }, picker, {
                                picker =
                                    if (picker ==
                                        it
                                    ) {
                                        null
                                    } else {
                                        it
                                    }
                            }, ::clock) { timeField = it },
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
            timeField?.let { field ->
                val minute = if (field == TimeField.STARTS) form.startMinute else form.endMinute
                val state = rememberTimePickerState(minute / 60, minute % 60, use24Hour)
                Prompt(
                    stringResource(if (field == TimeField.STARTS) R.string.trip_ai_field_starts else R.string.trip_ai_field_ends),
                    onDismiss = { timeField = null },
                    buttons = {
                        PromptButton(stringResource(R.string.trip_ai_cancel), { timeField = null }, bold = true)
                        PromptButton(
                            stringResource(R.string.trip_ai_ok),
                            {
                                val picked = state.hour * 60 + state.minute
                                form = if (field == TimeField.STARTS) form.copy(startMinute = picked) else form.copy(endMinute = picked)
                                timeField = null
                            },
                            Modifier.testTag("trip-ai-edit-time-ok"),
                        )
                    },
                ) { TimePicker(state) }
            }
        }
    }
}

/** The form's one section: name, stop, day, "Set a Time", the two times and the travel mode, footed by what's wrong (and the votes note). */
@Composable
private fun fieldsSection(
    form: TripAiEditForm,
    onForm: (TripAiEditForm) -> Unit,
    picker: Picker?,
    toggle: (Picker) -> Unit,
    clock: (Int) -> String,
    pickTime: (TimeField) -> Unit,
): FormSection {
    val colors = ClearlistTheme.colors
    val namePrompt = stringResource(R.string.trip_ai_field_name)
    val noDay = stringResource(R.string.trip_ai_no_day)
    val problem =
        form.problem?.let {
            stringResource(
                when (it) {
                    TripAiEditForm.Problem.NAME -> R.string.trip_ai_problem_name
                    TripAiEditForm.Problem.ENDS -> R.string.trip_ai_problem_ends
                    TripAiEditForm.Problem.TOO_LONG -> R.string.trip_ai_problem_long
                    TripAiEditForm.Problem.DAY -> R.string.trip_ai_problem_day
                },
            )
        }
    val votesNote =
        if (form.original.pollOpen || form.original.interested + form.original.notInterested > 0) {
            stringResource(R.string.trip_ai_edit_note)
        } else {
            null
        }
    val rows = ArrayList<@Composable (FormRowPosition) -> Unit>()
    rows.add { position ->
        FormRow(position) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (form.name.isEmpty()) BasicText(namePrompt, style = formBody(formSecondaryText()), maxLines = 1)
                BasicTextField(
                    form.name,
                    { onForm(form.copy(name = it)) },
                    Modifier.fillMaxWidth().testTag("trip-ai-edit-name"),
                    textStyle = formBody(colors.text),
                    cursorBrush = SolidColor(colors.accent),
                )
            }
        }
    }
    if (form.stops.size > 1) {
        rows.addAll(
            pickerRows(
                stringResource(R.string.trip_ai_field_stop),
                form.stop?.name.orEmpty(),
                picker == Picker.STOP,
                { toggle(Picker.STOP) },
                "trip-ai-edit-stop",
                form.stops.map { Triple(it.id.toString(), it.name, it.id == form.stopId) },
            ) { id ->
                form.stops.firstOrNull { it.id.toString() == id }?.let { onForm(form.withStop(it.id)) }
                toggle(Picker.STOP)
            },
        )
    }
    val days = form.stop?.days.orEmpty()
    rows.addAll(
        pickerRows(
            stringResource(R.string.trip_ai_field_day),
            form.day?.let { TripText.headerDate(it) } ?: noDay,
            picker == Picker.DAY,
            { toggle(Picker.DAY) },
            "trip-ai-edit-day",
            listOf(Triple("", noDay, form.day == null)) + days.map { Triple(it, TripText.headerDate(it), it == form.day) },
        ) { id ->
            onForm(form.copy(day = id.ifEmpty { null }))
            toggle(Picker.DAY)
        },
    )
    if (form.day != null) {
        rows.add { position ->
            FormToggleRow(
                position,
                stringResource(R.string.trip_ai_field_timed),
                form.timed,
                { onForm(form.copy(timed = it)) },
                Modifier.testTag("trip-ai-edit-timed"),
            )
        }
    }
    if (form.timed && form.day != null) {
        rows.add { position ->
            FormActionRow(
                position,
                stringResource(R.string.trip_ai_field_starts),
                { pickTime(TimeField.STARTS) },
                Modifier.testTag("trip-ai-edit-starts"),
                value = clock(form.startMinute),
            )
        }
        rows.add { position ->
            FormActionRow(
                position,
                stringResource(R.string.trip_ai_field_ends),
                { pickTime(TimeField.ENDS) },
                Modifier.testTag("trip-ai-edit-ends"),
                value = clock(form.endMinute),
            )
        }
    }
    val modes = TripAiTaxonomy.travelModes.map { Triple(it, travelModeName(it), it == form.travelMode) }
    rows.addAll(
        pickerRows(
            stringResource(R.string.trip_ai_field_travel),
            travelModeName(form.travelMode),
            picker == Picker.TRAVEL,
            { toggle(Picker.TRAVEL) },
            "trip-ai-edit-travel",
            modes,
        ) { id ->
            onForm(form.copy(travelMode = id))
            toggle(Picker.TRAVEL)
        },
    )
    return FormSection(
        header = null,
        rows = rows,
        footer = problem ?: votesNote,
        footerContent =
            if (problem != null || votesNote != null) {
                {
                    problem?.let {
                        BasicText(it, Modifier.testTag("trip-ai-edit-problem"), style = appText(13f, WarningText.color()))
                    }
                    votesNote?.let { BasicText(it, Modifier.testTag("trip-ai-edit-note"), style = appText(13f, formSecondaryText())) }
                }
            } else {
                null
            },
    )
}

@Composable
private fun travelModeName(id: String): String =
    when (id) {
        "walk" -> stringResource(R.string.trip_ai_travel_walk)
        "drive" -> stringResource(R.string.trip_ai_travel_drive)
        "transit" -> stringResource(R.string.trip_ai_travel_transit)
        else -> id
    }

/** A row showing the choice and, opened, a row per option (id, words, chosen) with a tick on the chosen one. */
@Composable
internal fun pickerRows(
    title: String,
    value: String,
    open: Boolean,
    onToggle: () -> Unit,
    tag: String,
    options: List<Triple<String, String, Boolean>>,
    onPick: (String) -> Unit,
): List<@Composable (FormRowPosition) -> Unit> {
    val colors = ClearlistTheme.colors
    return buildList {
        add { position -> FormActionRow(position, title, onToggle, Modifier.testTag(tag), value = value, chevron = true) }
        if (open) {
            options.forEach { (id, words, chosen) ->
                add { position ->
                    FormRow(
                        position,
                        Modifier
                            .clickable(role = Role.RadioButton) { onPick(id) }
                            .semantics { selected = chosen }
                            .testTag("$tag-$id"),
                    ) {
                        BasicText(words, Modifier.weight(1f), style = formBody(colors.text))
                        if (chosen) Symbol("checkmark", 17f, colors.accent)
                    }
                }
            }
        }
    }
}

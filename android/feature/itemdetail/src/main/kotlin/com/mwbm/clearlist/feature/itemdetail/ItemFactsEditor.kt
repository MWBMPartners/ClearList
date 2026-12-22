package com.mwbm.clearlist.feature.itemdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberDatePickerState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.PillChip
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.detailRole
import com.mwbm.clearlist.core.designsystem.component.detailStatus
import com.mwbm.clearlist.core.designsystem.component.detailWriting
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.ItemDetailsLayout
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import com.mwbm.clearlist.core.designsystem.R as DesignR

/** Test tags of the detail editor. */
internal object DetailEditorTags {
    const val NAME = "detail-name"
    const val VALUE = "detail-value"
    const val SAVE = "detail-save"
    const val REMOVE = "detail-remove"
    const val CONFIRM = "detail-confirm"
    const val MOVE_UP = "detail-move-up"
    const val MOVE_DOWN = "detail-move-down"
}

/**
 * "Add Detail" and "Edit Detail" (A12): the name, the kind of value (guessed from what is typed until one is picked) and
 * the value. Nothing is kept without Save. [basis] is null or false where there is nothing to agree to.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DetailEditor(
    draft: DetailDraft,
    names: List<ItemDetailsLayout.Label>,
    basis: Boolean?,
    accent: Color,
    locale: Locale,
    save: (DetailDraft) -> Boolean,
    change: (String, DetailChange) -> Unit,
    onDismiss: () -> Unit,
    /** Whether this detail can go up, and down, among the others. */
    moves: Pair<Boolean, Boolean> = false to false,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Large))
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val close: () -> Unit = {
        scope.launch {
            sheet.hide()
            dismiss()
        }
    }
    var state by remember { mutableStateOf(draft) }
    val adding = draft.part == null
    // The kind follows what is typed until the person picks one.
    var picked by remember { mutableStateOf(!adding) }
    var refused by remember { mutableStateOf(false) }
    val yes = stringResource(DesignR.string.details_yes)
    val no = stringResource(DesignR.string.details_no)
    val writing = remember(locale, draft.currency, yes, no) { detailWriting(locale, draft.currency, yes, no) }

    fun update(next: DetailDraft) {
        state = next
        refused = false
    }

    fun commit() {
        val ready = if (picked) state else state.guessed(writing, locale)
        if (save(ready)) close() else refused = true
    }

    LocalSheetWindow.current.Show(sheet, onDismiss, showsGrabber = true, containerColor = colors.canvas) {
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                stringResource(if (adding) R.string.details_add else R.string.details_edit),
                EDITOR_BAR_HEIGHT,
                leading = { SheetButton(stringResource(R.string.details_cancel), appText(17f, accent), onClick = close) },
                trailing = {
                    SheetButton(
                        stringResource(R.string.details_save),
                        appText(17f, accent, FontWeight.SemiBold),
                        Modifier.testTag(DetailEditorTags.SAVE),
                        onClick = ::commit,
                    )
                },
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (state.named) {
                    Field(stringResource(R.string.details_name), state.name, DetailEditorTags.NAME, accent) {
                        update(state.copy(name = it))
                    }
                    if (adding && state.name.isBlank() && names.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            names.forEach { suggestion ->
                                PillChip(
                                    suggestion.label,
                                    {
                                        update(state.copy(name = suggestion.label))
                                        suggestion.kind?.takeIf { it in ADDED_KINDS }?.let {
                                            update(state.copy(name = suggestion.label, kind = it))
                                            picked = true
                                        }
                                    },
                                    accent = accent,
                                )
                            }
                        }
                    }
                }
                val shownKind = if (picked) state.kind else state.guessed(writing, locale).kind
                if (adding) {
                    Chips(ADDED_KINDS, shownKind, accent, { stringResource(kindName(it)) }) { kind ->
                        val day = (state.guessed(writing, locale).day ?: state.day)?.take(10)
                        update(state.copy(kind = kind, day = day?.takeIf { ItemFacts.When.moment(it) != null }))
                        picked = true
                    }
                }
                val widget = if (picked) state.kind else "text"
                when (widget) {
                    "flag" -> Chips(listOf(true, false), state.flag, accent, { if (it) yes else no }) { update(state.copy(flag = it)) }
                    "date" -> {
                        DateValue(state.day, accent, locale) { update(state.copy(day = it)) }
                        TimeValue(state.time, accent) { update(state.copy(time = it)) }
                    }
                    "status" ->
                        Chips(ItemFacts.Status.entries, state.status, accent, { stringResource(detailStatus(it)) }) {
                            update(state.copy(status = it))
                        }
                    else ->
                        Field(
                            stringResource(R.string.details_value),
                            state.text,
                            DetailEditorTags.VALUE,
                            accent,
                            keyboard = if (widget == "number" || widget == "money") KeyboardType.Decimal else KeyboardType.Text,
                        ) { update(state.copy(text = it)) }
                }
                if (picked && state.kind == "number") {
                    Field(stringResource(R.string.details_unit), state.unit, "detail-unit", accent) { update(state.copy(unit = it)) }
                }
                if (picked && state.kind == "money") {
                    Field(stringResource(R.string.details_currency), state.currency, "detail-currency", accent) {
                        update(state.copy(currency = it))
                    }
                }
                // A date's role decides whether it can remind: a date field has none.
                if (shownKind == "date" && (adding || draft.part.startsWith("dates:"))) {
                    Chips(DATE_ROLES, state.role, accent, { stringResource(detailRole(it)) }) { update(state.copy(role = it)) }
                }
                if (refused) {
                    BasicText(stringResource(R.string.details_invalid), style = AppFont.app(15f).copy(color = tokens.system.red))
                }
                val part = draft.part
                if (part != null && basis == true) {
                    Plain(stringResource(R.string.details_confirm), accent, DetailEditorTags.CONFIRM) {
                        change(part, DetailChange.CONFIRM)
                        close()
                    }
                }
                if (part != null && moves.first) {
                    Plain(stringResource(R.string.details_move_up), accent, DetailEditorTags.MOVE_UP) {
                        change(part, DetailChange.MOVE_UP)
                        close()
                    }
                }
                if (part != null && moves.second) {
                    Plain(stringResource(R.string.details_move_down), accent, DetailEditorTags.MOVE_DOWN) {
                        change(part, DetailChange.MOVE_DOWN)
                        close()
                    }
                }
                if (part != null) {
                    Plain(stringResource(R.string.details_remove), tokens.system.red, DetailEditorTags.REMOVE) {
                        change(part, DetailChange.REMOVE)
                        close()
                    }
                }
            }
        }
    }
}

private val EDITOR_BAR_HEIGHT = 60.dp

/** A date the person adds by hand with no role is a plain date. */
private val DATE_ROLES: List<ItemFacts.DateRole?> = listOf(null) + ItemFacts.DateRole.entries.filter { it != ItemFacts.DateRole.UNKNOWN }

private fun kindName(kind: String): Int =
    when (kind) {
        "number" -> R.string.details_kind_number
        "money" -> R.string.details_kind_money
        "flag" -> R.string.details_kind_flag
        "date" -> R.string.details_kind_date
        "link" -> R.string.details_kind_link
        "place" -> R.string.details_kind_place
        else -> R.string.details_kind_text
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Chips(
    all: List<T>,
    chosen: T,
    accent: Color,
    words: @Composable (T) -> String,
    onPick: (T) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        all.forEach { PillChip(words(it), { onPick(it) }, accent = accent, selected = it == chosen) }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    tag: String,
    accent: Color,
    keyboard: KeyboardType = KeyboardType.Text,
    onChange: (String) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BasicText(label, style = AppFont.app(13f).copy(color = tokens.colors.textSecondary))
        BasicTextField(
            value,
            onChange,
            Modifier
                .fillMaxWidth()
                .heightIn(min = MinTouch)
                .background(tokens.colors.field, RoundedCornerShape(tokens.metrics.fieldRadius))
                .testTag(tag)
                .semantics { contentDescription = label }
                .padding(12.dp),
            textStyle = appText(16f, tokens.colors.text),
            keyboardOptions = KeyboardOptions(keyboardType = keyboard),
            cursorBrush = SolidColor(accent),
        )
    }
}

@Composable
private fun Plain(
    words: String,
    color: Color,
    tag: String,
    onClick: () -> Unit,
) {
    PillChip(words, onClick, Modifier.testTag(tag), accent = color)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateValue(
    day: String?,
    accent: Color,
    locale: Locale,
    onPick: (String) -> Unit,
) {
    var picking by remember { mutableStateOf(false) }
    val date = day?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    val words =
        date?.let { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(it) }
            ?: stringResource(R.string.details_choose_date)
    PillChip(words, { picking = true }, Modifier.testTag(DetailEditorTags.VALUE), accent = accent)
    if (!picking) return
    val state =
        rememberDatePickerState(initialSelectedDateMillis = date?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli())
    DatePickerDialog(
        onDismissRequest = { picking = false },
        confirmButton = {
            TextButton({
                state.selectedDateMillis?.let {
                    onPick(
                        Instant
                            .ofEpochMilli(it)
                            .atZone(ZoneOffset.UTC)
                            .toLocalDate()
                            .toString(),
                    )
                }
                picking = false
            }) { Text(stringResource(android.R.string.ok), color = accent) }
        },
        dismissButton = { TextButton({ picking = false }) { Text(stringResource(R.string.details_cancel), color = accent) } },
    ) { DatePicker(state) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeValue(
    time: String?,
    accent: Color,
    onPick: (String) -> Unit,
) {
    var picking by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PillChip(time?.ifEmpty { null } ?: stringResource(R.string.details_add_time), { picking = true }, accent = accent)
        if (!time.isNullOrEmpty()) PillChip(stringResource(R.string.details_no_time), { onPick("") }, accent = accent)
    }
    if (!picking) return
    val state =
        rememberTimePickerState(
            initialHour = time?.take(2)?.toIntOrNull() ?: 12,
            initialMinute = time?.drop(3)?.toIntOrNull() ?: 0,
        )
    DatePickerDialog(
        onDismissRequest = { picking = false },
        confirmButton = {
            TextButton({
                onPick(String.format(Locale.ROOT, "%02d:%02d", state.hour, state.minute))
                picking = false
            }) { Text(stringResource(android.R.string.ok), color = accent) }
        },
        dismissButton = { TextButton({ picking = false }) { Text(stringResource(R.string.details_cancel), color = accent) } },
    ) { Box(Modifier.fillMaxWidth().padding(top = 24.dp), contentAlignment = Alignment.Center) { TimeInput(state) } }
}

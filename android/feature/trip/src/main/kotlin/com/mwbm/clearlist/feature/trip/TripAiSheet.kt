package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.AccentButton
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.featureslogic.TripAiPreferenceDraft
import com.mwbm.clearlist.core.featureslogic.TripAiRunResult
import com.mwbm.clearlist.core.featureslogic.TripAiScopeKind
import com.mwbm.clearlist.core.featureslogic.TripAiScopeProblem
import com.mwbm.clearlist.core.featureslogic.TripAiSheetRules
import com.mwbm.clearlist.core.featureslogic.TripAiSheetStep
import com.mwbm.clearlist.core.featureslogic.TripAiSnapshot
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.network.TripAiConsentMode
import com.mwbm.clearlist.core.network.TripAiMode
import com.mwbm.clearlist.core.network.TripAiTaxonomy
import com.mwbm.clearlist.core.network.TripAiText
import com.mwbm.clearlist.feature.listdetail.FORM_BAR_CENTRE
import com.mwbm.clearlist.feature.listdetail.FORM_BAR_HEIGHT
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration

// The Suggest Itinerary sheet (AI trips A3; iOS ViewsTripAISheet.swift `TripAISheet`): scope, consent, questions, progress and done, each
// step a small composable of its own over [TripAiSheetModel]. Every word is `strings.xml` (copied from `TripAIText`, pinned by
// `TripAiSheetSourcesTest`) or `TripAiText`'s by-id and sentence words. Every control is 48 dp tall at least and works at font scale 2:
// the sheet's one big action, Generate Suggestions, is a full-width button under the form rather than a bar button, where the
// words would crowd Cancel at the largest size. Names of stops, places and plans render verbatim (BasicText of a String, never markup).

/**
 * What the Suggest Itinerary sheet needs of the app: the AI source, the trip as a snapshot, whether changes are unsent, a member's name,
 * and somewhere to run the server steps so closing the sheet doesn't cancel them (iOS's `Task`s outlive the sheet).
 */
internal class TripAiSheetPorts(
    val source: TripAiSource,
    val snapshot: () -> TripAiSnapshot.Snapshot,
    val hasUnsent: () -> Boolean = { false },
    val memberName: (UUID) -> String? = { null },
    val launch: (suspend () -> Unit) -> Unit,
    val now: () -> Instant = Instant::now,
    val pollInterval: Duration = TripAiSheetModel.PROGRESS_INTERVAL,
)

/**
 * The sheet for [trip], opened at [openedAt] (a stop, or null on the trip itself). [lists] changes when the trip's stops or plans do (the
 * person fixed a stop's dates: iOS reads the trip again when the editor closes). [onFixStop] opens that stop's editor over the sheet.
 */
@Composable
internal fun TripAiSheetHost(
    ports: TripAiSheetPorts,
    trip: UUID,
    openedAt: UUID?,
    lists: Any,
    onFixStop: (UUID) -> Unit,
    onDismiss: () -> Unit,
) {
    val model =
        remember(trip) {
            TripAiSheetModel(trip, openedAt, ports.source, ports.snapshot, ports.hasUnsent, ports.memberName, ports.now, ports.pollInterval)
        }
    LaunchedEffect(model) { model.follow() }
    // The trip's own changes (a stop given dates) are read again; the first composition is the model's own read.
    var firstLists by remember { mutableStateOf(true) }
    LaunchedEffect(lists) {
        if (firstLists) {
            firstLists = false
        } else if (model.step == TripAiSheetStep.SCOPE) {
            model.refreshTrip()
        }
    }
    TripAiSheet(model, ports.launch, onFixStop, onDismiss)
}

@Composable
internal fun TripAiSheet(
    model: TripAiSheetModel,
    launch: (suspend () -> Unit) -> Unit,
    onFixStop: (UUID) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Large), SheetDetent.Large)
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    var previewing by remember { mutableStateOf(false) }
    val title = stringResource(R.string.ai_sheet_title)
    // Closing during the consent or the questions cancels the questionnaire so it can't block the trip's other admins; the server step
    // runs apart from the sheet.
    val close: () -> Unit = {
        launch { model.abandon() }
        scope.launch {
            sheet.hide()
            dismiss()
        }
    }
    val dragged: () -> Unit = {
        launch { model.abandon() }
        dismiss()
    }
    LocalSheetWindow.current.Show(sheet, dragged, showsGrabber = false, containerColor = colors.canvas) {
        Column(Modifier.fillMaxSize().semantics { paneTitle = title }.testTag("trip-ai-sheet")) {
            val step = model.step
            SheetBar(
                if (previewing) stringResource(R.string.ai_sheet_preview_title) else title,
                height = FORM_BAR_HEIGHT,
                centre = FORM_BAR_CENTRE,
                leading = {
                    when {
                        previewing ->
                            SheetButton(
                                stringResource(R.string.ai_sheet_back),
                                appText(17f, colors.text),
                                Modifier.heightIn(min = MinTouch).testTag("trip-ai-preview-back"),
                            ) { previewing = false }
                        step == TripAiSheetStep.SCOPE || step == TripAiSheetStep.CONSENT || step == TripAiSheetStep.QUESTIONS ->
                            SheetButton(
                                stringResource(R.string.trip_ai_cancel),
                                appText(17f, colors.text),
                                Modifier.heightIn(min = MinTouch).testTag("trip-ai-cancel"),
                            ) { close() }
                        else -> Unit
                    }
                },
                trailing = {
                    when {
                        previewing -> Unit
                        step == TripAiSheetStep.SCOPE ->
                            SheetButton(
                                stringResource(R.string.ai_sheet_next),
                                appText(17f, colors.text, FontWeight.SemiBold),
                                enabled = model.canContinue,
                                modifier = Modifier.heightIn(min = MinTouch).testTag("trip-ai-next"),
                            ) { launch { model.next() } }
                        step == TripAiSheetStep.PROGRESS || step == TripAiSheetStep.DONE ->
                            SheetButton(
                                stringResource(R.string.ai_sheet_done),
                                appText(17f, colors.text, FontWeight.SemiBold),
                                Modifier.heightIn(min = MinTouch).testTag("trip-ai-done"),
                            ) { close() }
                        else -> Unit
                    }
                },
            )
            Box(Modifier.weight(1f)) {
                when {
                    previewing -> TripAiDataPreview(model)
                    step == TripAiSheetStep.SCOPE -> TripAiScopeStep(model, onFixStop)
                    step == TripAiSheetStep.CONSENT -> TripAiConsentStep(model, launch) { previewing = true }
                    step == TripAiSheetStep.QUESTIONS -> TripAiQuestionsStep(model, launch)
                    step == TripAiSheetStep.PROGRESS -> TripAiProgressStep(model, launch)
                    else -> TripAiDoneStep(model, launch)
                }
            }
            val inPlace = LocalSheetsInPlace.current
            if (inPlace != null) {
                Spacer(Modifier.height(inPlace.bottomInset))
            } else {
                Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
            }
        }
    }
}

// Shared pieces

/** The indicator of a choice: a circle with a tick (one of several) or a box with a tick (any of several). */
@Composable
private fun ChoiceMark(
    on: Boolean,
    multiple: Boolean,
) {
    val colors = ClearlistTheme.colors
    if (!multiple) {
        Symbol(if (on) "checkmark.circle.fill" else "circle", 22f, if (on) colors.accent else colors.textSecondary)
    } else {
        Box(
            Modifier
                .size(22.dp)
                .then(
                    if (on) {
                        Modifier.background(colors.accentFill, RoundedCornerShape(5.dp))
                    } else {
                        Modifier.border(BorderStroke(1.5.dp, colors.textSecondary), RoundedCornerShape(5.dp))
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (on) Symbol("checkmark", 14f, colors.onAccentFill)
        }
    }
}

/** A full-width choice row, 48 dp tall at least, with its mark; [detail] is a warning line under the title. */
@Composable
private fun ChoiceRow(
    position: FormRowPosition,
    title: String,
    isOn: Boolean,
    tag: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    enabled: Boolean = true,
    multiple: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    FormRow(
        position,
        modifier
            .heightIn(min = MinTouch)
            .clickable(enabled = enabled, role = if (multiple) Role.Checkbox else Role.RadioButton, onClick = onClick)
            .semantics { selected = isOn }
            .testTag(tag),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(title, style = formBody(if (enabled) colors.text else formSecondaryText()))
            if (detail != null) BasicText(detail, style = appText(13f, WarningText.color()))
        }
        Spacer(Modifier.size(8.dp))
        ChoiceMark(isOn, multiple)
    }
}

/** A full-width bordered button, 48 dp tall at least: iOS's `.bordered` (Always Allow for This Trip, Cancel Generation). */
@Composable
private fun OutlineButton(
    title: String,
    tag: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val tint = if (destructive) ClearlistTheme.tokens.system.red else colors.accent
    val shape = RoundedCornerShape(MinTouch)
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = MinTouch)
            .border(BorderStroke(1.dp, tint.copy(alpha = if (enabled) 0.6f else 0.25f)), shape)
            .clip(shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            title,
            style = formBody(if (enabled) tint else formSecondaryText(), FontWeight.SemiBold).copy(textAlign = TextAlign.Center),
        )
    }
}

@Composable
private fun FailureText(
    text: String?,
    modifier: Modifier = Modifier,
) {
    if (text != null) BasicText(text, modifier.testTag("trip-ai-failure"), style = appText(14f, WarningText.color()))
}

/** A row of plain text in a form's section. */
@Composable
private fun TextRow(
    position: FormRowPosition,
    text: String,
    tag: String,
    color: Color,
    size: Float = 15f,
) {
    FormRow(position, Modifier.testTag(tag)) { BasicText(text, Modifier.weight(1f), style = appText(size, color)) }
}

// Scope

@Composable
private fun TripAiScopeStep(
    model: TripAiSheetModel,
    onFixStop: (UUID) -> Unit,
) {
    // The wait for unsent changes ends by itself: the trip's sync state is looked at every couple of seconds.
    LaunchedEffect(model) {
        while (isActive && model.step == TripAiSheetStep.SCOPE) {
            delay(TripAiSheetModel.SYNC_INTERVAL)
            model.refreshSync()
        }
    }
    var dayPickerOpen by remember { mutableStateOf(false) }
    val colors = ClearlistTheme.colors
    val warning = WarningText.color()
    val problem = model.problem
    val tooLong = (problem as? TripAiScopeProblem.TooManyDays)?.takeIf { model.kind == TripAiScopeKind.WHOLE_TRIP }
    val sections = ArrayList<FormSection>()
    val kinds = model.scopeKinds
    sections +=
        FormSection(
            header = stringResource(R.string.ai_sheet_scope_title),
            rows =
                kinds.map { kind ->
                    { position: FormRowPosition ->
                        ChoiceRow(
                            position,
                            stringResource(kindTitle(kind)),
                            isOn = model.kind == kind,
                            tag = "trip-ai-scope-${kind.raw}",
                            detail =
                                if (kind == TripAiScopeKind.WHOLE_TRIP &&
                                    tooLong != null
                                ) {
                                    TripAiText.scopeWholeTripTooLong(tooLong.count)
                                } else {
                                    null
                                },
                        ) { model.kind = kind }
                    }
                },
        )
    if (model.kind == TripAiScopeKind.THIS_DAY) {
        val days = model.planner.tripDays
        val prompt = stringResource(R.string.ai_sheet_scope_day_prompt)
        sections +=
            FormSection(
                header = null,
                rows =
                    pickerRows(
                        prompt,
                        model.day?.let { TripText.longDate(it) }.orEmpty(),
                        dayPickerOpen,
                        { dayPickerOpen = !dayPickerOpen },
                        "trip-ai-day-picker",
                        days.map { Triple(it, TripText.longDate(it), it == model.day) },
                    ) { picked ->
                        model.day = picked
                        dayPickerOpen = false
                    },
            )
    }
    if (model.kind == TripAiScopeKind.SELECTED_DAYS) {
        sections +=
            FormSection(
                header = stringResource(R.string.ai_sheet_scope_days_header),
                rows =
                    model.planner.tripDays.map { day ->
                        { position: FormRowPosition ->
                            ChoiceRow(
                                position,
                                TripText.longDate(day),
                                isOn = day in model.selectedDays,
                                tag = "trip-ai-day-$day",
                                enabled = model.planner.canSelect(day, model.selectedDays),
                                multiple = true,
                            ) { model.toggle(day) }
                        }
                    },
                footer = stringResource(R.string.ai_sheet_scope_too_many_days),
            )
    }
    val stops = model.incompleteStops
    if (stops.isNotEmpty()) {
        sections +=
            FormSection(
                header = stringResource(R.string.ai_sheet_fix_stops_title),
                rows =
                    stops.map { id ->
                        { position: FormRowPosition ->
                            val name = model.planner.name(id)
                            val fix = stringResource(R.string.ai_sheet_fix_stop)
                            FormRow(position) {
                                BasicText(name, Modifier.weight(1f), style = formBody(colors.text))
                                Spacer(Modifier.size(8.dp))
                                BasicText(
                                    fix,
                                    Modifier
                                        .heightIn(min = MinTouch)
                                        .widthIn(min = MinTouch)
                                        .clickable(role = Role.Button) { onFixStop(id) }
                                        .semantics { contentDescription = "$fix, $name" }
                                        .testTag("trip-ai-fix-stop")
                                        .padding(vertical = 12.dp),
                                    style = formBody(colors.accent),
                                )
                            }
                        }
                    },
                footer = stringResource(R.string.ai_sheet_fix_stops_detail),
            )
    } else if (problem != null && problem != TripAiScopeProblem.NothingChosen) {
        sections +=
            FormSection(
                header = null,
                rows = listOf { position -> TextRow(position, TripAiSheetRules.message(problem), "trip-ai-scope-problem", warning, 14f) },
            )
    }
    model.failure?.let { text ->
        sections += FormSection(header = null, rows = listOf { position -> TextRow(position, text, "trip-ai-failure", warning, 14f) })
    }
    if (model.waitingToSync) {
        val waiting = stringResource(R.string.ai_sheet_waiting_to_sync)
        sections +=
            FormSection(
                header = null,
                rows =
                    listOf { position ->
                        FormRow(
                            position,
                            Modifier.heightIn(min = MinTouch).semantics(mergeDescendants = true) {}.testTag("trip-ai-waiting"),
                        ) {
                            CircularProgressIndicator(Modifier.size(20.dp), color = colors.accent, strokeWidth = 2.dp)
                            Spacer(Modifier.size(12.dp))
                            BasicText(waiting, Modifier.weight(1f), style = formBody(colors.text))
                        }
                    },
                footer = stringResource(R.string.ai_sheet_syncing_note),
            )
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) { FormSections(sections) }
}

private fun kindTitle(kind: TripAiScopeKind): Int =
    when (kind) {
        TripAiScopeKind.WHOLE_TRIP -> R.string.ai_sheet_scope_whole_trip
        TripAiScopeKind.THIS_STOP -> R.string.ai_sheet_scope_this_stop
        TripAiScopeKind.THIS_DAY -> R.string.ai_sheet_scope_this_day
        TripAiScopeKind.SELECTED_DAYS -> R.string.ai_sheet_scope_selected_days
    }

// Consent

@Composable
private fun TripAiConsentStep(
    model: TripAiSheetModel,
    launch: (suspend () -> Unit) -> Unit,
    onViewData: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Symbol("sparkles", 34f, colors.accent)
        BasicText(
            stringResource(R.string.ai_sheet_consent_title),
            Modifier.semantics { heading() },
            style = appText(22f, colors.text, FontWeight.Bold),
        )
        BasicText(stringResource(R.string.ai_sheet_consent_body), style = appText(16f, colors.text))
        if (model.state?.mode == TripAiMode.SHARED) {
            BasicText(stringResource(R.string.ai_sheet_consent_shared_note), style = appText(15f, colors.text))
        }
        BasicText(stringResource(R.string.ai_sheet_consent_retention), style = appText(14f, colors.textSecondary))
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = MinTouch)
                .clickable(role = Role.Button, onClick = onViewData)
                .testTag("trip-ai-view-data"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol("list.bullet.rectangle", 17f, colors.accent)
            BasicText(stringResource(R.string.ai_sheet_view_data), Modifier.weight(1f), style = formBody(colors.accent))
            Symbol("chevron.right", 15f, colors.textSecondary)
        }
        FailureText(model.failure)
        AccentButton(
            stringResource(R.string.ai_sheet_allow_once),
            { launch { model.allow(TripAiConsentMode.ONCE) } },
            Modifier.heightIn(min = MinTouch).testTag("trip-ai-allow-once"),
            enabled = !model.working,
        )
        OutlineButton(
            stringResource(R.string.ai_sheet_always_allow),
            "trip-ai-allow-always",
            enabled = !model.working,
        ) { launch { model.allow(TripAiConsentMode.ALWAYS) } }
    }
}

/** "View Data Being Shared": exactly what the upload carries, in words. */
@Composable
private fun TripAiDataPreview(model: TripAiSheetModel) {
    val colors = ClearlistTheme.colors
    val rows = TripAiSnapshot.preview(model.snapshot, model.trip)
    val trip = stringResource(R.string.ai_sheet_preview_trip)
    val stop = stringResource(R.string.ai_sheet_preview_stop)
    val plan = stringResource(R.string.ai_sheet_preview_plan)
    val empty = stringResource(R.string.ai_sheet_preview_empty)
    val section =
        FormSection(
            header = null,
            rows =
                if (rows.isEmpty()) {
                    listOf { position -> TextRow(position, empty, "trip-ai-preview-empty", colors.text, 17f) }
                } else {
                    rows.map { row ->
                        { position: FormRowPosition ->
                            val word =
                                when (row.kind) {
                                    TripAiSnapshot.PreviewRow.Kind.TRIP -> trip
                                    TripAiSnapshot.PreviewRow.Kind.STOP -> stop
                                    TripAiSnapshot.PreviewRow.Kind.PLAN -> plan
                                }
                            FormRow(
                                position,
                                Modifier
                                    .heightIn(min = MinTouch)
                                    .semantics(mergeDescendants = true) {
                                        contentDescription = "$word, ${row.title}"
                                        row.detail?.let { stateDescription = it }
                                    },
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    BasicText(row.title, style = appText(16f, colors.text, FontWeight.Medium))
                                    row.detail?.let { BasicText(it, style = appText(13f, colors.textSecondary)) }
                                }
                            }
                        }
                    }
                },
            footer = stringResource(R.string.ai_sheet_preview_note),
        )
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp)
            .testTag("trip-ai-preview"),
    ) {
        FormSections(listOf(section))
    }
}

// Questions

@Composable
private fun TripAiQuestionsStep(
    model: TripAiSheetModel,
    launch: (suspend () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf<String?>(null) }
    val colors = ClearlistTheme.colors
    val answers = model.answers
    val sections = ArrayList<FormSection>()
    sections +=
        FormSection(
            header = stringResource(R.string.ai_sheet_q_interests),
            rows =
                model.questions?.interests.orEmpty().map { id ->
                    { position: FormRowPosition ->
                        ChoiceRow(position, TripAiText.interest(id), id in answers.interests, "trip-ai-interest-$id", multiple = true) {
                            model.answers = model.answers.toggleInterest(id)
                        }
                    }
                },
            footer = if (answers.interests.isEmpty()) stringResource(R.string.ai_sheet_q_need_interest) else null,
        )
    sections +=
        FormSection(
            header = stringResource(R.string.ai_sheet_q_transport),
            rows =
                TripAiTaxonomy.transports.map { id ->
                    { position: FormRowPosition ->
                        ChoiceRow(position, TripAiText.transport(id), id in answers.transport, "trip-ai-transport-$id", multiple = true) {
                            model.answers = model.answers.toggleTransport(id)
                        }
                    }
                },
        )
    val toggle = { key: String -> open = if (open == key) null else key }
    sections +=
        FormSection(
            header = null,
            rows =
                pickerRows(
                    stringResource(R.string.ai_sheet_q_pace),
                    TripAiText.pace(answers.pace),
                    open == "pace",
                    { toggle("pace") },
                    "trip-ai-pace",
                    TripAiTaxonomy.paces.map { Triple(it, TripAiText.pace(it), it == answers.pace) },
                ) { picked ->
                    model.answers = model.answers.copy(pace = picked)
                    open = null
                } +
                    pickerRows(
                        stringResource(R.string.ai_sheet_q_budget),
                        TripAiText.budget(answers.budget),
                        open == "budget",
                        { toggle("budget") },
                        "trip-ai-budget",
                        TripAiTaxonomy.budgets.map { Triple(it, TripAiText.budget(it), it == answers.budget) },
                    ) { picked ->
                        model.answers = model.answers.copy(budget = picked)
                        open = null
                    },
        )
    val startLabel = stringResource(R.string.ai_sheet_q_hours_start)
    val endLabel = stringResource(R.string.ai_sheet_q_hours_end)
    sections +=
        FormSection(
            header = stringResource(R.string.ai_sheet_q_hours),
            rows =
                listOf(
                    { position ->
                        StepperRow(
                            position,
                            startLabel,
                            TripAiText.hour(answers.startHour),
                            "trip-ai-start-hour",
                            canDecrease = answers.startHour > TripAiPreferenceDraft.START_HOURS.first,
                            canIncrease = answers.startHour < TripAiPreferenceDraft.START_HOURS.last,
                            onDecrease = { model.answers = model.answers.withStartHour(answers.startHour - 1) },
                            onIncrease = { model.answers = model.answers.withStartHour(answers.startHour + 1) },
                        )
                    },
                    { position ->
                        StepperRow(
                            position,
                            endLabel,
                            TripAiText.hour(answers.endHour),
                            "trip-ai-end-hour",
                            canDecrease = answers.endHour > answers.endHours.first,
                            canIncrease = answers.endHour < answers.endHours.last,
                            onDecrease = { model.answers = model.answers.withEndHour(answers.endHour - 1) },
                            onIncrease = { model.answers = model.answers.withEndHour(answers.endHour + 1) },
                        )
                    },
                ),
        )
    val walking = stringResource(R.string.ai_sheet_q_walking)
    val walkNone = stringResource(R.string.ai_sheet_q_walk_none)
    sections +=
        FormSection(
            header = null,
            rows =
                listOf { position ->
                    StepperRow(
                        position,
                        walking,
                        if (answers.maxWalkMinutes == 0) walkNone else TripAiText.walkMinutes(answers.maxWalkMinutes),
                        "trip-ai-walking",
                        canDecrease = answers.maxWalkMinutes > 0,
                        canIncrease = answers.maxWalkMinutes < 240,
                        onDecrease = { model.answers = model.answers.withMaxWalk(answers.maxWalkMinutes - 15) },
                        onIncrease = { model.answers = model.answers.withMaxWalk(answers.maxWalkMinutes + 15) },
                    )
                },
        )
    sections +=
        FormSection(
            header = stringResource(R.string.ai_sheet_q_avoid),
            rows =
                model.questions?.avoid.orEmpty().map { id ->
                    { position: FormRowPosition ->
                        ChoiceRow(position, TripAiText.avoid(id), id in answers.avoid, "trip-ai-avoid-$id", multiple = true) {
                            model.answers = model.answers.toggleAvoid(id)
                        }
                    }
                },
        )
    sections +=
        FormSection(
            header = stringResource(R.string.ai_sheet_q_needs),
            rows =
                listOf(
                    { position ->
                        FormToggleRow(
                            position,
                            stringResource(R.string.ai_sheet_needs_children),
                            answers.children,
                            { model.answers = model.answers.copy(children = it) },
                            Modifier.testTag("trip-ai-needs-children"),
                        )
                    },
                    { position ->
                        FormToggleRow(
                            position,
                            stringResource(R.string.ai_sheet_needs_step_free),
                            answers.stepFree,
                            { model.answers = model.answers.copy(stepFree = it) },
                            Modifier.testTag("trip-ai-needs-step-free"),
                        )
                    },
                    { position ->
                        FormToggleRow(
                            position,
                            stringResource(R.string.ai_sheet_needs_meals),
                            answers.meals,
                            { model.answers = model.answers.copy(meals = it) },
                            Modifier.testTag("trip-ai-needs-meals"),
                        )
                    },
                ),
        )
    // Regenerating: the drafts this run would replace are listed before Generate.
    val drafts = model.replacements
    if (drafts.isNotEmpty()) {
        sections +=
            FormSection(
                header = null,
                rows =
                    listOf<@Composable (FormRowPosition) -> Unit>(
                        { position ->
                            FormToggleRow(
                                position,
                                stringResource(R.string.ai_sheet_replace),
                                model.replace,
                                { model.replace = it },
                                Modifier.testTag("trip-ai-replace"),
                            )
                        },
                    ) +
                        (
                            if (model.replace) {
                                drafts.map { draft ->
                                    { position: FormRowPosition ->
                                        FormRow(position, Modifier.heightIn(min = MinTouch)) {
                                            BasicText(draft.name, Modifier.weight(1f), style = appText(15f, colors.text))
                                        }
                                    }
                                }
                            } else {
                                emptyList()
                            }
                        ),
                footer = stringResource(R.string.ai_sheet_replace_note),
            )
    }
    model.failure?.let { text ->
        sections +=
            FormSection(header = null, rows = listOf { position -> TextRow(position, text, "trip-ai-failure", WarningText.color(), 14f) })
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        FormSections(sections)
        Spacer(Modifier.height(24.dp))
        Box(Modifier.padding(horizontal = 16.dp)) {
            AccentButton(
                stringResource(R.string.ai_sheet_start),
                { launch { model.generate() } },
                Modifier.heightIn(min = MinTouch).testTag("trip-ai-start"),
                symbol = "sparkles",
                enabled = answers.canGenerate && !model.working,
            )
        }
    }
}

/** A stepper's row (iOS `Stepper`): the title and its value, and a minus and a plus 48 dp square. */
@Composable
private fun StepperRow(
    position: FormRowPosition,
    title: String,
    value: String,
    tag: String,
    canDecrease: Boolean,
    canIncrease: Boolean,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    FormRow(position, Modifier.heightIn(min = MinTouch).testTag(tag)) {
        Column(
            Modifier
                .weight(1f)
                .clearAndSetSemantics { contentDescription = "$title, $value" },
        ) {
            BasicText(title, style = formBody(colors.text))
            BasicText(value, Modifier.testTag("$tag-value"), style = appText(15f, colors.textSecondary))
        }
        StepperButton("−", canDecrease, "$tag-minus", "$title −", onDecrease)
        StepperButton("+", canIncrease, "$tag-plus", "$title +", onIncrease)
    }
}

@Composable
private fun StepperButton(
    text: String,
    enabled: Boolean,
    tag: String,
    description: String,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Box(
        Modifier
            .size(MinTouch)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(text, style = appText(24f, if (enabled) colors.accent else formSecondaryText(), FontWeight.Medium))
    }
}

// Progress

@Composable
private fun TripAiProgressStep(
    model: TripAiSheetModel,
    launch: (suspend () -> Unit) -> Unit,
) {
    LaunchedEffect(model) { model.watch() }
    val colors = ClearlistTheme.colors
    val stages = listOf("model", "places", "schedule", "publish")
    val current =
        model.state
            ?.run
            ?.stage
            ?.let(stages::indexOf)
            ?.takeIf { it >= 0 } ?: -1
    val doneWord = stringResource(R.string.ai_sheet_stage_done)
    val currentWord = stringResource(R.string.ai_sheet_stage_current)
    val waitingWord = stringResource(R.string.ai_sheet_stage_waiting)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (model.runner != null) {
            Row(
                Modifier.heightIn(min = MinTouch).semantics(mergeDescendants = true) {}.testTag("trip-ai-other-run"),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(24.dp), color = colors.accent, strokeWidth = 2.5.dp)
                BasicText(model.otherRunText, style = appText(18f, colors.text, FontWeight.SemiBold))
            }
        } else {
            stages.forEachIndexed { index, stage ->
                val phase =
                    if (index < current) {
                        0
                    } else if (index == current || (current == -1 && index == 0)) {
                        1
                    } else {
                        2
                    }
                Row(
                    Modifier
                        .heightIn(min = MinTouch)
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {
                            stateDescription =
                                when (phase) {
                                    0 -> doneWord
                                    1 -> currentWord
                                    else -> waitingWord
                                }
                            if (phase == 1) liveRegion = LiveRegionMode.Polite
                        }.testTag("trip-ai-stage-$stage"),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                        when (phase) {
                            0 -> Symbol("checkmark.circle.fill", 24f, colors.accent)
                            1 -> CircularProgressIndicator(Modifier.size(22.dp), color = colors.accent, strokeWidth = 2.5.dp)
                            else -> Symbol("circle", 24f, colors.textSecondary)
                        }
                    }
                    BasicText(
                        TripAiText.stage(stage),
                        style = appText(17f, colors.text, if (phase == 1) FontWeight.SemiBold else FontWeight.Normal),
                    )
                }
            }
        }
        BasicText(stringResource(R.string.ai_sheet_progress_note), style = appText(14f, colors.textSecondary))
        FailureText(model.failure)
        OutlineButton(
            stringResource(R.string.ai_sheet_cancel_generation),
            "trip-ai-cancel-generation",
            enabled = !model.working,
            destructive = true,
        ) { launch { model.cancelGeneration() } }
    }
}

// Done

@Composable
private fun TripAiDoneStep(
    model: TripAiSheetModel,
    launch: (suspend () -> Unit) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val result = model.result
    val ready = result is TripAiRunResult.Ready
    val headline =
        when (result) {
            is TripAiRunResult.Ready -> TripAiText.suggestionsReady(result.count)
            TripAiRunResult.Cancelled -> TripAiText.runError("cancelled")
            is TripAiRunResult.Failed -> result.text
            null -> ""
        }
    val tint = if (ready) colors.accent else WarningText.color()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Symbol(
            when (result) {
                is TripAiRunResult.Ready -> "checkmark.circle.fill"
                TripAiRunResult.Cancelled -> "xmark.circle"
                else -> "exclamationmark.triangle"
            },
            44f,
            tint,
        )
        BasicText(
            headline,
            Modifier.testTag("trip-ai-result"),
            style = appText(20f, colors.text, FontWeight.Bold).copy(textAlign = TextAlign.Center),
        )
        if (ready) {
            BasicText(
                stringResource(R.string.ai_sheet_ready_note),
                style = appText(15f, colors.textSecondary).copy(textAlign = TextAlign.Center),
            )
        }
        FailureText(model.failure)
        if (result is TripAiRunResult.Failed) {
            AccentButton(
                stringResource(R.string.ai_sheet_try_again),
                { launch { model.retry() } },
                Modifier.widthIn(min = 160.dp).heightIn(min = MinTouch).testTag("trip-ai-try-again"),
                enabled = !model.working,
            )
        }
    }
}

package com.mwbm.clearlist.feature.trip

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormActionRow
import com.mwbm.clearlist.core.designsystem.component.FormRow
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
import com.mwbm.clearlist.core.designsystem.component.formTextStyle
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.ItemDetail
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.feature.listdetail.EventDateDialog
import com.mwbm.clearlist.feature.listdetail.FORM_BAR_CENTRE
import com.mwbm.clearlist.feature.listdetail.FORM_BAR_HEIGHT
import com.mwbm.clearlist.feature.listdetail.PICKER_GAP
import com.mwbm.clearlist.feature.listdetail.PickerCapsule
import com.mwbm.clearlist.feature.listdetail.PlaceSearchPage
import com.mwbm.clearlist.feature.listdetail.STARTS_ROW_PADDING
import kotlinx.coroutines.launch
import java.time.DateTimeException
import java.time.ZoneId

/** Add a stop under [parent], or edit [node] (a stop, or the trip itself) (iOS `StopDetailsMode`, ViewsStopDetailsSheet.swift:14-17). */
internal sealed interface StopDetailsMode {
    data class Add(
        val parent: ClearList,
    ) : StopDetailsMode

    data class Edit(
        val node: ClearList,
    ) : StopDetailsMode
}

/** The form as it opens: iOS `StopDetailsSheet.load` (:162-182). */
internal data class StopFormStart(
    val name: String,
    val place: Place?,
    val hasDates: Boolean,
    val firstDay: String,
    val lastDay: String,
) {
    companion object {
        fun of(
            mode: StopDetailsMode,
            state: TripState,
        ): StopFormStart {
            val zone = baseZone(mode, state)
            val today = TripTime.localDate(state.now, zone)
            return when (mode) {
                is StopDetailsMode.Edit -> {
                    val days = state.days(mode.node)
                    val first = days.firstOrNull() ?: today
                    StopFormStart(
                        mode.node.name,
                        com.mwbm.clearlist.core.featureslogic.EventPlace
                            .effective(mode.node),
                        days.isNotEmpty(),
                        first,
                        days.lastOrNull() ?: first,
                    )
                }
                is StopDetailsMode.Add -> {
                    val siblings = state.children(mode.parent.id)
                    val parentDays = state.days(mode.parent)
                    val first = siblings.lastOrNull()?.let { state.days(it).lastOrNull() } ?: parentDays.firstOrNull() ?: today
                    var last = TripTime.parseDay(first)?.plusDays(2)?.toString() ?: first
                    val parentLast = parentDays.lastOrNull()
                    if (parentLast != null && parentLast >= first && last > parentLast) last = parentLast
                    StopFormStart("", null, true, first, last)
                }
            }
        }

        fun baseZone(
            mode: StopDetailsMode,
            state: TripState,
        ): ZoneId =
            when (mode) {
                is StopDetailsMode.Edit -> state.zone(mode.node)
                is StopDetailsMode.Add -> state.zone(mode.parent)
            }
    }
}

/**
 * Stop Details (iOS `StopDetailsSheet`, ViewsStopDetailsSheet.swift:27-160; `stop-details-sheet`): a name (`stop-name`), a place
 * (M4's picker; `stop-place`, `stop-place-remove`), and first and last day (`stop-first-day`, `stop-last-day`), stored at local noon
 * in the place's zone; a stop can have no dates (`stop-dates-toggle`). Cancel, and Add or Done (`stop-save`).
 */
@Composable
internal fun StopDetailsSheet(
    mode: StopDetailsMode,
    state: TripState,
    onSave: (StopForm) -> Unit,
    onDismiss: () -> Unit,
    placeQuery: (String) -> Unit,
    resolvePlace: suspend (PlaceSearch.Suggestion) -> Place?,
    initialDetent: SheetDetent = LocalStopSheetDetent.current,
) {
    val opened = remember { StopFormStart.of(mode, state) }
    var name by rememberSaveable { mutableStateOf(opened.name) }
    var place by remember { mutableStateOf(opened.place) }
    var hasDates by rememberSaveable { mutableStateOf(opened.hasDates) }
    var firstDay by rememberSaveable { mutableStateOf(opened.firstDay) }
    var lastDay by rememberSaveable { mutableStateOf(opened.lastDay) }
    var searching by rememberSaveable { mutableStateOf(false) }
    val editing = mode as? StopDetailsMode.Edit
    // The zone the dates read in: the picked place's, else the node's / parent's.
    val zone = zoneOf(place?.timeZoneId) ?: StopFormStart.baseZone(mode, state)
    val canSave = editing != null || name.isNotBlank() || place != null
    val title =
        stringResource(
            when {
                editing == null -> R.string.trip_add_stop
                editing.node.isStop -> R.string.stop_details
                else -> R.string.trip_details
            },
        )
    val colors = ClearlistTheme.colors
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Medium, SheetDetent.Large), initialDetent)
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val close: () -> Unit = {
        scope.launch {
            sheet.hide()
            dismiss()
        }
    }
    LocalSheetWindow.current.Show(sheet, { dismiss() }, showsGrabber = true, containerColor = colors.canvas) {
        BackHandler(enabled = searching) { searching = false }
        Box(Modifier.testTag("stop-details-sheet")) {
            if (searching) {
                PlaceSearchPage(
                    state.placeSearch,
                    initialQuery = place?.name ?: name,
                    onQuery = placeQuery,
                    onResolve = resolvePlace,
                    onPicked = { picked ->
                        place = picked
                        if (name.isBlank()) name = picked.name
                        searching = false
                    },
                    onBack = { searching = false },
                    backLabel = stringResource(R.string.trip_cancel),
                )
            } else {
                Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
                    SheetBar(
                        title,
                        height = FORM_BAR_HEIGHT,
                        centre = FORM_BAR_CENTRE,
                        leading = { SheetButton(stringResource(R.string.trip_cancel), appText(17f, colors.text)) { close() } },
                        trailing = {
                            SheetButton(
                                stringResource(if (editing == null) R.string.stop_add else R.string.trip_reorder_done),
                                appText(17f, colors.text, FontWeight.SemiBold),
                                enabled = canSave,
                                modifier = Modifier.testTag("stop-save"),
                            ) {
                                onSave(StopForm(name, place, firstDay.takeIf { hasDates }, lastDay.takeIf { hasDates }))
                                close()
                            }
                        },
                    )
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).imePadding()) {
                        FormSections(
                            sections(
                                name,
                                { name = it },
                                place,
                                state.canFindPlace,
                                { searching = true },
                                { place = null },
                                hasDates,
                                { hasDates = it },
                                firstDay,
                                lastDay,
                                zone,
                                onFirst = {
                                    firstDay = it
                                    if (lastDay < it) lastDay = it
                                },
                                onLast = { lastDay = it },
                            ),
                        )
                        Spacer(Modifier.height(32.dp))
                        val inPlace = LocalSheetsInPlace.current
                        if (inPlace !=
                            null
                        ) {
                            Spacer(Modifier.height(inPlace.bottomInset))
                        } else {
                            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun sections(
    name: String,
    onName: (String) -> Unit,
    place: Place?,
    canFindPlace: Boolean,
    onFind: () -> Unit,
    onRemovePlace: () -> Unit,
    hasDates: Boolean,
    onHasDates: (Boolean) -> Unit,
    firstDay: String,
    lastDay: String,
    zone: ZoneId,
    onFirst: (String) -> Unit,
    onLast: (String) -> Unit,
): List<FormSection> {
    val colors = ClearlistTheme.colors
    val namePrompt = stringResource(R.string.stop_name)
    return listOf(
        FormSection(
            null,
            listOf { position ->
                FormRow(position) {
                    Box(Modifier.weight(1f).testTag("stop-name"), contentAlignment = Alignment.CenterStart) {
                        if (name.isEmpty()) BasicText(namePrompt, style = formBody(formSecondaryText()), maxLines = 1)
                        BasicTextField(
                            name,
                            onName,
                            textStyle = formBody(colors.text),
                            cursorBrush = SolidColor(colors.accent),
                            singleLine = true,
                        )
                    }
                }
            },
        ),
        FormSection(
            stringResource(R.string.stop_place),
            buildList {
                if (place != null) {
                    add { position -> PickedPlaceRow(position, place, canFindPlace, onFind) }
                    add { position ->
                        FormActionRow(
                            position,
                            stringResource(R.string.event_remove_place),
                            onClick = onRemovePlace,
                            modifier = Modifier.testTag("stop-place-remove"),
                        )
                    }
                } else {
                    add { position ->
                        FormActionRow(
                            position,
                            stringResource(R.string.event_find_on_map),
                            onClick = onFind,
                            enabled = canFindPlace,
                            modifier = Modifier.testTag("stop-place"),
                            symbol = "magnifyingglass",
                        )
                    }
                }
            },
        ),
        FormSection(
            null,
            buildList {
                add { position ->
                    FormToggleRow(
                        position,
                        stringResource(R.string.stop_dates_toggle),
                        hasDates,
                        onHasDates,
                        Modifier.testTag("stop-dates-toggle"),
                    )
                }
                if (hasDates) {
                    add { position ->
                        DayRow(position, stringResource(R.string.stop_first_day), firstDay, zone, "stop-first-day", null, onFirst)
                    }
                    add { position ->
                        DayRow(position, stringResource(R.string.stop_last_day), lastDay, zone, "stop-last-day", firstDay, onLast)
                    }
                }
            },
        ),
    )
}

/** A date row (iOS `DatePicker(displayedComponents: .date)`): the title and the day in a capsule, which opens Android's date picker. */
@Composable
private fun DayRow(
    position: com.mwbm.clearlist.core.designsystem.component.FormRowPosition,
    title: String,
    day: String,
    zone: ZoneId,
    tag: String,
    notBefore: String?,
    onPick: (String) -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    val instant = TripTime.noon(day, zone) ?: java.time.Instant.now()
    var picking by remember { mutableStateOf(false) }
    FormRow(position, Modifier.testTag(tag), vertical = STARTS_ROW_PADDING) {
        BasicText(title, Modifier.weight(1f), style = formBody(ClearlistTheme.colors.text))
        Row(horizontalArrangement = Arrangement.spacedBy(PICKER_GAP), verticalAlignment = Alignment.CenterVertically) {
            PickerCapsule(ItemDetail.dueDateText(instant, zone, locale), true) { picking = true }
        }
    }
    if (picking) {
        val min = notBefore?.let(TripTime::parseDay)
        EventDateDialog(
            instant,
            zone,
            ClearlistTheme.colors.accent,
            onDismiss = { picking = false },
            selectable = min?.let { it..it.plusYears(MAX_YEARS) },
        ) { picked ->
            picking = false
            onPick(picked.toString())
        }
    }
}

/** The picked place's row: its name and address; tapping it opens Find a Place (iOS `placeSection`, :113-136). */
@Composable
private fun PickedPlaceRow(
    position: com.mwbm.clearlist.core.designsystem.component.FormRowPosition,
    place: Place,
    enabled: Boolean,
    onOpen: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val label = listOfNotNull(place.name, place.address).filter { it.isNotEmpty() }.joinToString(", ")
    val hint = stringResource(R.string.event_place_hint)
    FormRow(
        position,
        Modifier
            .testTag("stop-place")
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = hint, onClick = onOpen)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                onClick(hint) {
                    onOpen()
                    true
                }
            },
    ) {
        Symbol("mappin.and.ellipse", 17f, formSecondaryText())
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(place.name, style = formBody(colors.text))
            place.address?.takeIf { it.isNotEmpty() }?.let {
                BasicText(
                    it,
                    style = formTextStyle(AppTextStyle.FOOTNOTE, formSecondaryText()),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun zoneOf(id: String?): ZoneId? =
    id?.let {
        try {
            ZoneId.of(it)
        } catch (_: DateTimeException) {
            null
        }
    }

private const val MAX_YEARS = 10L
private const val DISABLED_ALPHA = 0.5f

/** Whether the device shows 24-hour times. */
@Composable
internal fun rememberUse24Hour(): Boolean = DateFormat.is24HourFormat(androidx.compose.ui.platform.LocalContext.current)

/** The detent Stop Details opens at (iOS `presentationDetents([.medium, .large])`); a test or screenshot may open it taller. */
internal val LocalStopSheetDetent = androidx.compose.runtime.staticCompositionLocalOf<SheetDetent> { SheetDetent.Medium }

package com.mwbm.clearlist.feature.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.data.inbox.InboxChoiceModel
import com.mwbm.clearlist.core.data.inbox.InboxChoiceOutcome
import com.mwbm.clearlist.core.data.inbox.InboxProviders
import com.mwbm.clearlist.core.data.inbox.InboxReasons
import com.mwbm.clearlist.core.data.inbox.calendarOutcome
import com.mwbm.clearlist.core.data.inbox.calendarStays
import com.mwbm.clearlist.core.data.inbox.handedBack
import com.mwbm.clearlist.core.data.inbox.plansPayload
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.IosSwitch
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.featureslogic.CalendarDraft
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationContainer
import com.mwbm.clearlist.core.featureslogic.DestinationSuggest
import com.mwbm.clearlist.core.featureslogic.InboxBasisInput
import com.mwbm.clearlist.core.featureslogic.InboxBasisText
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import com.mwbm.clearlist.core.sync.string
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.text.Collator
import java.util.UUID

// Where a Smart Inbox item is saved (iOS ViewsInboxDestination.swift; API_CONTRACT §15, A10, F7 "suggest, don't decide"):
// the item's type and who it is from, the suggested place with one reason (a dashed card that says "Suggested", never
// grey alone), one tap to accept it, a picker to change it, and what became of a choice.

public fun inboxTypeTag(id: String): String = "inbox-type-$id"

public fun inboxProviderTag(id: String): String = "inbox-provider-$id"

public fun inboxAskedAgainTag(id: String): String = "inbox-asked-again-$id"

public fun inboxSuggestionTag(id: String): String = "inbox-suggestion-$id"

public fun inboxReasonTag(id: String): String = "inbox-reason-$id"

public fun inboxSaveToTag(id: String): String = "inbox-save-to-$id"

public fun inboxChangeTag(id: String): String = "inbox-change-$id"

public fun inboxNewListTag(id: String): String = "inbox-new-list-$id"

public fun inboxSavedToTag(id: String): String = "inbox-saved-to-$id"

public fun inboxCalendarStatusTag(id: String): String = "inbox-calendar-status-$id"

public fun inboxAddCalendarTag(id: String): String = "inbox-add-calendar-$id"

public fun inboxNotNowTag(id: String): String = "inbox-not-now-$id"

public fun inboxFinishHereTag(id: String): String = "inbox-finish-here-$id"

public fun inboxCalendarStaysTag(id: String): String = "inbox-calendar-stays-$id"

public fun inboxPickerPlaceTag(list: String): String = "inbox-picker-place-$list"

public const val INBOX_PICKER_TAG: String = "inbox-picker"
public const val INBOX_PICKER_CALENDAR_TAG: String = "inbox-picker-calendar"
public const val INBOX_PICKER_NONE_TAG: String = "inbox-picker-none"
public const val INBOX_PICKER_NEW_TRIP_TAG: String = "inbox-picker-new-trip"
public const val INBOX_PICKER_NEW_LIST_TAG: String = "inbox-picker-new-list"
public const val INBOX_PICKER_LIST_NAME_TAG: String = "inbox-picker-list-name"
public const val INBOX_PICKER_SAVE_TAG: String = "inbox-picker-save"
public const val INBOX_PICKER_CANCEL_TAG: String = "inbox-picker-cancel"
public const val INBOX_PICKER_SEARCH_TAG: String = "inbox-picker-search"
public const val INBOX_FILED_BY_ITSELF_TAG: String = "inbox-filed-by-itself"

/** The picker's choice of a list still to be made; never sent. */
private const val NEW_LIST = "newList"

/** Search shows past this many places. */
private const val SEARCH_AFTER = 8

/** What a person picked: a suggestion never replaces it. */
internal data class InboxPicked(
    val destination: Destination,
    val inGroup: UUID? = null,
)

/**
 * A proposed item whose place the person chooses: the type and who it is from, the suggestion, one tap to accept it, and the
 * picker. [extra] is the row's other buttons (Edit, Dismiss).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InboxChooser(
    action: InboxActionRow,
    host: InboxHost,
    ui: RowUi,
    /** What the model is rebuilt for: the levels and the places may have changed. */
    refreshKey: Any,
    ruleNote: String?,
    correction: () -> Result<kotlinx.serialization.json.JsonElement?>,
    finish: (InboxChoiceOutcome) -> Unit,
    calendar: InboxCalendar? = null,
    extra: @Composable () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val id = action.id.lowercase()
    var madeLists by remember { mutableStateOf(0) }
    val model by produceState<InboxChoiceModel?>(null, action.id, action.version, refreshKey, madeLists) {
        value = host.choiceModel(action)
    }
    var showPicker by remember { mutableStateOf(false) }
    var pickNewList by remember { mutableStateOf(false) }
    val loaded = model
    val again = action.handedBack
    // A choice that didn't go through is still theirs.
    LaunchedEffect(action.id, action.version) {
        if (again != null && (again.reason == "cancelled" || again.reason == "failed") && ui.picked[action.id] == null) {
            ui.picked[action.id] = InboxPicked(again.destination)
        }
    }
    val save: (Destination, UUID?) -> Unit = { destination, inGroup ->
        if (destination.calendar) calendar?.tapped(action.id)
        correction()
            .onSuccess { payload ->
                scope.launch {
                    ui.working = true
                    val offered =
                        model
                            ?.suggestions
                            .orEmpty()
                            .map { it.id }
                    val outcome = host.choose(action, destination, inGroup, payload)
                    // No list was offered, or the person chose one that wasn't: the one time the switch is suggested (A13).
                    if (action.kind == "item.save" && outcome is InboxChoiceOutcome.Done && destination.id !in offered.filterNotNull()) {
                        host.noteListMiss()
                    }
                    finish(outcome)
                    ui.working = false
                }
            }.onFailure { ui.note = it.message }
    }
    // The list is made, stays the picked place and is chosen as any other, so another try never makes a second one (§22).
    val make: (String, Boolean) -> Unit = make@{ name, inCalendar ->
        correction().onFailure {
            ui.note = it.message
            return@make
        }
        scope.launch {
            ui.working = true
            val list = host.makeList(name, action.kind == "list.add_items")
            ui.working = false
            if (list == null) return@launch
            val destination = Destination(inCalendar, "list", list)
            ui.picked[action.id] = InboxPicked(destination)
            madeLists++
            save(destination, null)
        }
    }
    val pick: (Boolean) -> Unit = { newList ->
        pickNewList = newList
        showPicker = true
    }
    if (loaded == null) {
        Buttons { extra() }
        return
    }
    val type = loaded.details?.type?.takeIf { it != "notSure" } ?: fallbackType(action.kind)
    BasicText(
        stringResource(InboxDestinationText.typeLabel(type, loaded.details?.subtype)),
        Modifier.testTag(inboxTypeTag(id)),
        style = appText(15f, colors.text, FontWeight.SemiBold),
    )
    loaded.details?.let { details ->
        InboxDestinationText.providerLine(context, details)?.let {
            BasicText(it, Modifier.testTag(inboxProviderTag(id)), style = appText(13f, colors.textSecondary))
        }
        InboxDestinationText.cancelByLine(context, details)?.let { BasicText(it, style = appText(13f, colors.textSecondary)) }
    }
    if (again != null) {
        BasicText(
            stringResource(InboxDestinationText.askedAgain(again.reason)),
            Modifier.testTag(inboxAskedAgainTag(id)),
            style = appText(13f, WarningText.color()),
        )
    }
    val picked = ui.picked[action.id]
    val shown = picked?.destination ?: loaded.suggestion?.destination
    if (shown != null) {
        val reason =
            if (picked == null) {
                InboxReasons.one(action.match, ruleNote, loaded.suggestion, loaded.shape)?.let { InboxDestinationText.reason(context, it) }
            } else {
                null
            }
        val basis = if (picked == null) basisWords(action, loaded, shown, ruleNote) else null
        SuggestionCard(id, picked == null, loaded.title(context, shown), reason, basis)
        if (shown.calendar && calendar != null) InboxCalendarClashLine(action, calendar) { host.calendarDrafts(action) }
    }
    Buttons {
        if (shown != null) {
            val title = loaded.title(context, shown)
            val makes = shown.kind == "newTrip"
            val spoken = stringResource(if (makes) R.string.inbox_make_new_trip_to else R.string.inbox_save_to, title)
            PillButton(
                stringResource(if (makes) R.string.inbox_make_new_trip else R.string.inbox_save),
                // Only a suggestion the engine would preselect is the standout button.
                prominent = picked != null || loaded.preselect,
                enabled = !ui.working,
                tag = inboxSaveToTag(id),
                minHeight = 48.dp,
                label = spoken,
                onClick = { save(shown, picked?.inGroup) },
            )
            PillButton(
                stringResource(R.string.inbox_change),
                prominent = false,
                enabled = !ui.working,
                tag = inboxChangeTag(id),
                minHeight = 48.dp,
                onClick = { pick(false) },
            )
        } else {
            PillButton(
                stringResource(R.string.inbox_choose_where),
                prominent = true,
                enabled = !ui.working,
                tag = inboxChangeTag(id),
                minHeight = 48.dp,
                onClick = { pick(false) },
            )
            PillButton(
                stringResource(R.string.inbox_new_list),
                prominent = false,
                enabled = !ui.working,
                tag = inboxNewListTag(id),
                minHeight = 48.dp,
                onClick = { pick(true) },
            )
        }
        extra()
    }
    if (showPicker) {
        InboxDestinationPickerSheet(
            loaded,
            start = if (pickNewList) Destination(false, NEW_LIST, null) else shown,
            onMake = { name, inCalendar ->
                showPicker = false
                make(name, inCalendar)
            },
            onSave = { destination ->
                showPicker = false
                ui.picked[action.id] = InboxPicked(destination)
                save(destination, null)
            },
            onDismiss = { showPicker = false },
        )
    }
}

/** What the shown reason rests on, in the item's own words (iOS `basisWords`). */
private fun basisWords(
    action: InboxActionRow,
    model: InboxChoiceModel,
    shown: Destination,
    ruleNote: String?,
): String? {
    val suggestion = model.suggestion?.takeIf { it.destination == shown } ?: return null
    val rule = (action.match as? JsonObject)?.get("rule") as? JsonObject
    val origin = rule.string("origin")
    // The same order as the one reason shown (`InboxReasons.one`).
    val ruled = (origin == "explicit" || (origin == "learned" && suggestion.reason != "learned")) && ruleNote != null
    val plan = ((action.plansPayload as? JsonObject)?.get("plans") as? JsonArray)?.firstOrNull() as? JsonObject
    val start = model.details?.shapeInput?.start
    return InboxBasisText.words(
        InboxBasisInput(
            reason = if (ruled) "rule" else suggestion.reason,
            by = suggestion.by,
            field = suggestion.field,
            title = plan.string("title") ?: (action.payload as? JsonObject).string("title"),
            place = plan.string("place"),
            sender = model.details?.provider?.let(InboxProviders::name) ?: model.sender,
            date = start?.date?.let(InboxDestinationText::day),
            time = start?.time,
            ruleLabel = rule.string("label"),
            quotes = model.details?.quotes?.get(action.id.lowercase()),
        ),
    )
}

private fun fallbackType(kind: String): String =
    when (kind) {
        "list.add_link" -> "link"
        "list.add_items" -> "shopping"
        "trip.add_plans" -> "travel"
        else -> "notSure"
    }

private fun InboxChoiceModel.title(
    context: android.content.Context,
    destination: Destination,
): String = InboxDestinationText.title(context, destination, name(destination.id), newTripName)

/** Buttons side by side, wrapping when the text is too large for that. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Buttons(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

/** The place, in a card whose outline is dashed while it is only a suggestion; the words say which it is too. */
@Composable
internal fun SuggestionCard(
    id: String,
    suggested: Boolean,
    title: String,
    reason: String?,
    /** The item's own words the reason rests on. */
    basis: String?,
) {
    val colors = ClearlistTheme.colors
    val outline = colors.textSecondary
    val radius = ClearlistTheme.metrics.cardRadius
    Column(
        Modifier
            .fillMaxWidth()
            .drawBehind {
                val dash = if (suggested) PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())) else null
                drawRoundRect(outline, cornerRadius = CornerRadius(radius.toPx()), style = Stroke(1.dp.toPx(), pathEffect = dash))
            }.padding(10.dp)
            .semantics(mergeDescendants = true) {}
            .testTag(inboxSuggestionTag(id)),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Symbol(if (suggested) "sparkles" else "checkmark.circle", 12f, colors.textSecondary)
            BasicText(
                stringResource(if (suggested) R.string.inbox_suggested else R.string.inbox_your_choice),
                style = appText(12f, colors.textSecondary, FontWeight.SemiBold),
            )
        }
        BasicText(title, style = appText(17f, colors.text, FontWeight.SemiBold))
        if (reason != null) BasicText(reason, Modifier.testTag(inboxReasonTag(id)), style = appText(13f, colors.textSecondary))
        if (basis != null) {
            BasicText(
                stringResource(R.string.inbox_basis, basis),
                Modifier.testTag("inbox-basis-$id"),
                style = appText(13f, colors.textSecondary),
            )
        }
    }
}

/** The calendar, a list, group, project or trip, or the calendar and one of those. */
@Composable
internal fun InboxDestinationPickerSheet(
    model: InboxChoiceModel,
    start: Destination?,
    onSave: (Destination) -> Unit,
    onDismiss: () -> Unit,
    newName: String? = null,
    onMake: (String, Boolean) -> Unit = { _, _ -> },
) {
    val sheet = rememberClearlistSheetState()
    ClearlistBottomSheet(onDismissRequest = onDismiss, state = sheet, containerColor = ClearlistTheme.colors.canvas) {
        InboxDestinationPicker(model, start, onSave, onDismiss, newName, onMake)
    }
}

@Composable
internal fun InboxDestinationPicker(
    model: InboxChoiceModel,
    start: Destination?,
    onSave: (Destination) -> Unit,
    onCancel: () -> Unit,
    /** What a new list could be called, when the reading gave a name. */
    newName: String? = null,
    /** The name of the list to make first, and whether the calendar is chosen too. */
    onMake: (String, Boolean) -> Unit = { _, _ -> },
) {
    val colors = ClearlistTheme.colors
    // Where the person asked to be asked, nothing starts chosen, the calendar included (§15.5).
    var calendar by remember { mutableStateOf(start?.calendar ?: (model.level != "ask" && model.calendarAvailable)) }
    var choice by remember { mutableStateOf(start?.kind?.let { it to start.id }) }
    var search by remember { mutableStateOf("") }
    var listName by remember { mutableStateOf(newName.orEmpty()) }
    val eligible = remember(model) { DestinationSuggest.eligible(model.containers).filter { model.takesTrips || it.kind != "trip" } }
    val naming = choice?.first == NEW_LIST
    val ready = (calendar || choice != null) && !(naming && listName.isBlank())
    val destination = if (ready) Destination(calendar, choice?.first, choice?.second) else null
    val collator = remember { Collator.getInstance() }
    val byName = Comparator<DestinationContainer> { a, b -> collator.compare(a.name, b.name) }

    fun matches(container: DestinationContainer): Boolean =
        search.isEmpty() || (model.name(container.id) ?: container.name).contains(search, ignoreCase = true)

    val groupIds = eligible.filter { it.kind == "group" }.map { it.id }.toSet()

    fun matching(kind: String): List<DestinationContainer> =
        eligible
            .filter { it.kind == kind && (kind != "list" || it.groupId !in groupIds) && matches(it) }
            .sortedWith(byName)

    fun inside(group: String): List<DestinationContainer> =
        eligible.filter { it.kind == "list" && it.groupId == group && matches(it) }.sortedWith(byName)

    val suggested =
        if (search.isNotEmpty() || model.level == "ask") {
            emptyList()
        } else {
            model.suggestions
                .mapNotNull { it.id }
                .distinct()
                .mapNotNull { found -> eligible.firstOrNull { it.id == found } }
        }
    val groups = eligible.filter { it.kind == "group" && (matches(it) || inside(it.id).isNotEmpty()) }.sortedWith(byName)
    val select: (String?, String?) -> Unit = { kind, id -> choice = kind?.let { it to id } }

    Column(Modifier.fillMaxSize().imePadding().testTag(INBOX_PICKER_TAG)) {
        SheetBar(
            title = stringResource(R.string.inbox_save_to_title),
            height = 64.dp,
            leading = {
                SheetButton(
                    stringResource(R.string.inbox_cancel),
                    appText(17f, colors.text),
                    Modifier.heightIn(min = 48.dp).testTag(INBOX_PICKER_CANCEL_TAG),
                    onClick = onCancel,
                )
            },
            trailing = {
                SheetButton(
                    stringResource(
                        when (choice?.first) {
                            "newTrip" -> R.string.inbox_make_trip
                            NEW_LIST -> R.string.inbox_make_list
                            else -> R.string.inbox_save
                        },
                    ),
                    appText(17f, if (destination != null) colors.text else colors.textSecondary, FontWeight.SemiBold),
                    Modifier.heightIn(min = 48.dp).testTag(INBOX_PICKER_SAVE_TAG),
                    enabled = destination != null,
                    onClick = { destination?.let { if (naming) onMake(listName.trim(), calendar) else onSave(it) } },
                )
            },
        )
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
            if (eligible.size > SEARCH_AFTER) {
                item(key = "search") {
                    PickerField(search, stringResource(R.string.inbox_search), INBOX_PICKER_SEARCH_TAG) { search = it }
                }
            }
            if (model.calendarAvailable) {
                item(key = "calendar") { CalendarRow(calendar) { calendar = it } }
            }
            if (search.isEmpty()) {
                if (model.calendarAvailable) {
                    item(key = "none") {
                        PlaceRow(stringResource(R.string.inbox_no_list_or_trip), null, calendar && choice == null, INBOX_PICKER_NONE_TAG) {
                            select(null, null)
                        }
                    }
                }
                if (model.dated) {
                    item(key = "new-trip") {
                        val name = model.newTripName
                        PlaceRow(
                            if (name == null) {
                                stringResource(R.string.inbox_new_trip)
                            } else {
                                stringResource(R.string.inbox_new_trip_named, name)
                            },
                            null,
                            choice?.first == "newTrip",
                            INBOX_PICKER_NEW_TRIP_TAG,
                        ) { select("newTrip", null) }
                    }
                }
            }
            // While searching, the row takes the words searched for, unless a place already has them.
            if (search.isEmpty() || naming || model.containers.none { it.name.equals(search, ignoreCase = true) }) {
                item(key = "new-list") {
                    val label =
                        if (search.isEmpty() || naming) {
                            stringResource(R.string.inbox_new_list)
                        } else {
                            stringResource(R.string.inbox_new_list_named, search)
                        }
                    PlaceRow(label, null, naming, INBOX_PICKER_NEW_LIST_TAG) {
                        if (search.isNotEmpty()) listName = search
                        select(NEW_LIST, null)
                    }
                }
                if (naming) {
                    item(key = "list-name") {
                        PickerField(listName, stringResource(R.string.inbox_list_name), INBOX_PICKER_LIST_NAME_TAG) { listName = it }
                    }
                }
            }
            section("suggested", R.string.inbox_suggested, suggested, model, choice?.second, select)
            section("lists", R.string.inbox_places_lists, matching("list"), model, choice?.second, select)
            if (groups.isNotEmpty()) {
                item(key = "header-groups") { PickerHeader(stringResource(R.string.inbox_places_groups)) }
                for (group in groups) {
                    item(key = "group-${group.id}") {
                        Place(group, group.name, choice?.second == group.id, select = select)
                    }
                    items(inside(group.id), key = { "inside-${it.id}" }) {
                        Place(it, it.name, choice?.second == it.id, Modifier.padding(start = 20.dp), select)
                    }
                }
            }
            section("projects", R.string.inbox_places_projects, matching("project"), model, choice?.second, select)
            section("trips", R.string.inbox_places_trips, matching("trip"), model, choice?.second, select)
        }
    }
}

private fun LazyListScope.section(
    key: String,
    title: Int,
    containers: List<DestinationContainer>,
    model: InboxChoiceModel,
    chosen: String?,
    select: (String?, String?) -> Unit,
) {
    if (containers.isEmpty()) return
    item(key = "header-$key") { PickerHeader(stringResource(title)) }
    // A suggested place is listed again below, so a row's tag is only given to the listing of its kind.
    items(containers, key = { "$key-${it.id}" }) {
        Place(it, model.name(it.id) ?: it.name, chosen == it.id, select = select, tagged = key != "suggested")
    }
}

@Composable
private fun PickerHeader(text: String) {
    StyleSectionTitle(text, Modifier.padding(top = 17.dp, bottom = 8.dp))
}

@Composable
private fun Place(
    container: DestinationContainer,
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    select: (String?, String?) -> Unit,
    tagged: Boolean = true,
) {
    PlaceRow(
        label,
        if (container.shared) stringResource(R.string.inbox_shared_note) else null,
        selected,
        if (tagged) inboxPickerPlaceTag(Ids.parse(container.id)?.toString()?.lowercase() ?: container.id) else null,
        modifier,
    ) { select(container.kind, container.id) }
}

@Composable
private fun PlaceRow(
    label: String,
    note: String?,
    selected: Boolean,
    tag: String?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .then(if (tag == null) Modifier else Modifier.testTag(tag))
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(label, style = appText(17f, colors.text))
            if (note != null) BasicText(note, style = appText(13f, colors.textSecondary))
        }
        if (selected) Symbol("checkmark", 17f, colors.accent)
    }
}

@Composable
private fun CalendarRow(
    on: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val colors = ClearlistTheme.colors
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(on, role = Role.Switch, onValueChange = onChange)
                .testTag(INBOX_PICKER_CALENDAR_TAG),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol("calendar", 17f, colors.text)
            BasicText(stringResource(R.string.inbox_phone_calendar), Modifier.weight(1f), style = appText(17f, colors.text))
            IosSwitch(on)
        }
        BasicText(stringResource(R.string.inbox_calendar_check), style = appText(13f, colors.textSecondary))
    }
}

@Composable
private fun PickerField(
    value: String,
    hint: String,
    tag: String,
    onChange: (String) -> Unit,
) {
    val colors = ClearlistTheme.colors
    // Where a style's field colour is the sheet's own (Native light, Soft), the field takes the card colour to be seen.
    val fill = if (colors.field == colors.canvas) colors.surface else colors.field
    BasicTextField(
        value = value,
        onValueChange = onChange,
        textStyle = appText(17f, colors.text),
        cursorBrush = SolidColor(colors.accent),
        singleLine = true,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .background(fill, RoundedCornerShape(ClearlistTheme.metrics.fieldRadius))
                .padding(horizontal = 12.dp, vertical = 12.dp)
                .semantics { contentDescription = hint }
                .testTag(tag),
        decorationBox = { field ->
            Box {
                if (value.isEmpty()) BasicText(hint, style = appText(17f, colors.textSecondary))
                field()
            }
        },
    )
}

/** What became of a choice: where it went, the calendar, and what Undo can't take back. */
@Composable
internal fun InboxChosen(
    action: InboxActionRow,
    destination: Destination,
    host: InboxHost,
    ui: RowUi,
    finish: (InboxChoiceOutcome) -> Unit,
    showCalendar: (String, List<CalendarDraft>) -> Unit,
    calendar: InboxCalendar? = null,
) {
    val colors = ClearlistTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val id = action.id.lowercase()
    val name by produceState<String?>(null, destination.id) { value = destination.id?.let { host.placeName(it) } }
    val place = InboxDestinationText.title(context, destination, name)
    val run: (suspend () -> InboxChoiceOutcome) -> Unit = { work ->
        scope.launch {
            ui.working = true
            finish(work())
            ui.working = false
        }
    }
    BasicText(
        stringResource(if (action.state == "applied") R.string.inbox_saved_to else R.string.inbox_saving_to, place),
        Modifier.testTag(inboxSavedToTag(id)),
        style = appText(15f, colors.text),
    )
    val secondary = appText(13f, colors.textSecondary)
    if (action.state == "applying" && !host.isClaimedHere(action)) {
        if (host.claimRanOut(action)) {
            PillButton(
                stringResource(R.string.inbox_finish_here),
                prominent = false,
                enabled = !ui.working,
                tag = inboxFinishHereTag(id),
                minHeight = 48.dp,
                onClick = { run { host.resume(action) } },
            )
        } else {
            BasicText(stringResource(R.string.inbox_added_elsewhere), style = secondary)
        }
    } else if (destination.calendar) {
        // What this phone knows it added, which may be more than the outcome says (A9).
        val added = remember(action.id, calendar?.revision) { calendar?.added(action.id).orEmpty() }
        val entries = if (added.isEmpty()) 0 else host.calendarDrafts(action).size
        val status =
            if (added.isEmpty()) InboxDestinationText.calendarStatus(action.calendarOutcome) else R.string.inbox_calendar_saved
        BasicText(stringResource(status), Modifier.testTag(inboxCalendarStatusTag(id)), style = secondary)
        val inCalendar = added.size
        if (action.calendarOutcome != "saved" && (inCalendar == 0 || inCalendar < entries)) {
            if (calendar != null) InboxCalendarClashLine(action, calendar) { host.calendarDrafts(action) }
            Buttons {
                PillButton(
                    stringResource(R.string.inbox_add_to_calendar),
                    prominent = false,
                    enabled = !ui.working,
                    tag = inboxAddCalendarTag(id),
                    minHeight = 48.dp,
                    onClick = {
                        calendar?.tapped(action.id)
                        // A choice left from before is checked again first (§15.3).
                        if (action.state == "applying") {
                            run { host.resume(action) }
                        } else {
                            showCalendar(action.id, host.calendarDrafts(action))
                        }
                    },
                )
                if (action.state == "applying" && destination.kind == null) {
                    PillButton(
                        stringResource(R.string.inbox_not_now),
                        prominent = false,
                        enabled = !ui.working,
                        tag = inboxNotNowTag(id),
                        minHeight = 48.dp,
                        onClick = { run { host.giveUp(action) } },
                    )
                }
            }
        }
    } else if (action.state == "applying") {
        BasicText(stringResource(R.string.inbox_adding), style = secondary)
    }
    // Not where every entry has its own Undo here.
    val undoable = calendar?.added(action.id).orEmpty()
    if (action.state == "applied" && action.calendarStays && (undoable.isEmpty() || undoable.size < host.calendarDrafts(action).size)) {
        BasicText(stringResource(R.string.inbox_calendar_stays), Modifier.testTag(inboxCalendarStaysTag(id)), style = secondary)
    }
}

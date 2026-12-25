package com.mwbm.clearlist.feature.inbox

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.BuiltInNames
import com.mwbm.clearlist.core.data.CaptureLocationStore
import com.mwbm.clearlist.core.data.detailBuiltIns
import com.mwbm.clearlist.core.data.inbox.ITEM_SAVE_KIND
import com.mwbm.clearlist.core.data.inbox.InboxChoiceModel
import com.mwbm.clearlist.core.data.inbox.InboxChoiceOutcome
import com.mwbm.clearlist.core.data.inbox.InboxDetailPart
import com.mwbm.clearlist.core.data.inbox.InboxDetailRules
import com.mwbm.clearlist.core.data.inbox.InboxDetailTarget
import com.mwbm.clearlist.core.data.inbox.InboxHome
import com.mwbm.clearlist.core.data.inbox.InboxHomes
import com.mwbm.clearlist.core.data.inbox.InboxItemPayloads
import com.mwbm.clearlist.core.data.inbox.InboxItemSave
import com.mwbm.clearlist.core.data.inbox.InboxReason
import com.mwbm.clearlist.core.data.inbox.InboxRow
import com.mwbm.clearlist.core.data.inbox.InboxSaveModel
import com.mwbm.clearlist.core.data.inbox.handedBack
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.DetailWords
import com.mwbm.clearlist.core.designsystem.component.PillChip
import com.mwbm.clearlist.core.designsystem.component.ReadingOffers
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.detailValue
import com.mwbm.clearlist.core.designsystem.component.detailWords
import com.mwbm.clearlist.core.designsystem.component.detailWriting
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationContainer
import com.mwbm.clearlist.core.featureslogic.DestinationLearning
import com.mwbm.clearlist.core.featureslogic.DestinationSuggestion
import com.mwbm.clearlist.core.featureslogic.ItemDetailsLayout
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.MinorUnitsText
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale
import java.util.UUID
import kotlin.math.ceil
import com.mwbm.clearlist.core.designsystem.R as DesignR

/** Test tags of the two item proposals. */
internal object InboxItemTags {
    const val NAME = "inbox-item-name"
    const val NOTE = "inbox-item-note"
    const val VALUE = "inbox-item-value"
    const val KEEP = "inbox-item-keep"
    const val ACCEPT = "inbox-item-accept"
    const val DISMISS = "inbox-item-dismiss"

    fun placeTag(id: String): String = "inbox-item-place-$id"

    fun part(part: String): String = "inbox-item-part-$part"
}

internal val InboxActionRow.isItemAction: Boolean get() = kind.startsWith("item.")

/** Places offered before "Show all". */
private const val PLACES_SHOWN = 6

/**
 * `item.save` and `item.set_details` (API_CONTRACT §19.5, §19.6): always reviewed, nothing saved without a tap. Everything
 * read from the capture is shown as plain text.
 */
@Composable
internal fun InboxItemCard(
    action: InboxActionRow,
    row: InboxRow,
    host: InboxHost,
    ui: RowUi,
    canChoose: Boolean,
    finish: (InboxChoiceOutcome) -> Unit,
    onDismiss: () -> Unit,
    onUndo: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Column(
        Modifier.fillMaxWidth().styledCard().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (action.state) {
            "proposed" -> {
                action.handedBack?.let {
                    Note(InboxDestinationText.problem(androidx.compose.ui.platform.LocalContext.current, askedAgain(it.reason)))
                }
                if (!canChoose) Note(stringResource(R.string.inbox_choosing_unavailable))
                if (action.kind == ITEM_SAVE_KIND) {
                    SaveProposal(action, row, host, ui, canChoose, finish, onDismiss)
                } else {
                    DetailsProposal(action, host, ui, canChoose, finish, onDismiss)
                }
            }
            "approved", "applying" -> BasicText(stringResource(R.string.inbox_adding), style = appText(13f, colors.textSecondary))
            "applied" -> {
                BasicText(stringResource(R.string.item_action_saved), style = appText(15f, colors.text))
                PillButton(
                    stringResource(R.string.inbox_undo),
                    prominent = false,
                    enabled = !ui.working,
                    tag = inboxUndoTag(action.id.lowercase()),
                    minHeight = MinTouch,
                    onClick = onUndo,
                )
            }
        }
    }
}

private fun askedAgain(reason: String) =
    com.mwbm.clearlist.core.data.inbox.InboxChoiceProblem
        .AskedAgain(reason)

@Composable
private fun Note(text: String) {
    BasicText(text, style = appText(13f, WarningText.color()))
}

@Composable
private fun Heading(text: String) {
    BasicText(text, Modifier.semantics { heading() }, style = appText(15f, ClearlistTheme.colors.text, FontWeight.SemiBold))
}

@Composable
private fun Words(words: DetailWords) {
    val colors = ClearlistTheme.colors
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        BasicText(words.label, style = appText(13f, colors.textSecondary))
        BasicText(words.value, style = appText(15f, colors.text))
        words.mark?.let { Mark(stringResource(it)) }
    }
}

@Composable
private fun Mark(text: String) {
    val colors = ClearlistTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Symbol("sparkles", 11f, colors.textSecondary)
        BasicText(text, style = appText(12f, colors.textSecondary))
    }
}

@Composable
private fun DismissButton(
    action: InboxActionRow,
    ui: RowUi,
    onDismiss: () -> Unit,
) {
    PillButton(
        stringResource(R.string.item_action_dismiss),
        prominent = false,
        enabled = !ui.working,
        tag = InboxItemTags.DISMISS + "-" + action.id.lowercase(),
        minHeight = MinTouch,
        onClick = onDismiss,
    )
}

@Composable
private fun SaveProposal(
    action: InboxActionRow,
    row: InboxRow,
    host: InboxHost,
    ui: RowUi,
    canChoose: Boolean,
    finish: (InboxChoiceOutcome) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val locale = LocalConfiguration.current.locales[0]
    val save = remember(action.payload) { InboxItemPayloads.save(action.payload) }
    if (save == null) {
        Note(stringResource(R.string.item_action_unreadable))
        DismissButton(action, ui, onDismiss)
        return
    }
    var name by rememberSaveable(action.id) { mutableStateOf(save.title.orEmpty()) }
    var note by rememberSaveable(action.id) { mutableStateOf(save.note.orEmpty()) }
    var showAll by rememberSaveable(action.id) { mutableStateOf(false) }
    var model by remember(action.id) { mutableStateOf<InboxSaveModel?>(null) }
    var madeLists by remember(action.id) { mutableStateOf(0) }
    var showPicker by remember { mutableStateOf(false) }
    var pickNewList by remember { mutableStateOf(false) }
    LaunchedEffect(host, action.id, madeLists) { model = host.saveModel(action) }
    val read = remember(action.payload) { ItemFacts.read(save.facts.toString()) }
    val proposed = (read as? ItemFacts.Reading.Facts)?.facts
    // What the person changed; a part taken out is absent, a value retyped is theirs.
    var edited by remember(action.id) { mutableStateOf(proposed) }
    var editing by remember(action.id) { mutableStateOf<String?>(null) }

    if (save.title == null) Heading(stringResource(R.string.item_action_not_sure))
    TextBox(stringResource(R.string.item_action_name), name, InboxItemTags.NAME) { name = it }
    TextBox(stringResource(R.string.item_action_note), note, InboxItemTags.NOTE) { note = it }
    if (read == ItemFacts.Reading.Newer) Note(stringResource(DesignR.string.details_newer_version))
    val yes = stringResource(DesignR.string.details_yes)
    val no = stringResource(DesignR.string.details_no)
    val currency = host.currency()
    val priceName = stringResource(R.string.item_action_price)
    edited?.let { facts ->
        for (words in detailWords(facts, locale)) {
            EditableDetail(
                words,
                open = editing == words.part,
                canRetype = words.part.startsWith("fields:"),
                onOpen = { editing = if (editing == words.part) null else words.part },
                onRemove = {
                    edited = facts.remove(words.part)
                    editing = null
                },
                offers = {
                    ReadingOffers(
                        facts,
                        words.part,
                        currency,
                        locale,
                        null,
                        onReading = { other -> facts.choose(words.part, other)?.let { edited = it } },
                        onCurrency = { price ->
                            val id = words.part.substringAfter(':')
                            facts.setField(words.label, price, id)?.let { edited = it }
                        },
                    )
                },
                onRetype = { text ->
                    retyped(facts, words.part, text, detailWriting(locale, currency, yes, no), locale)?.let { edited = it }
                    editing = null
                },
            )
        }
    }

    val places = model?.places.orEmpty().sortedBy { if (it.id.lowercase() == row.originId) 0 else 1 }
    val keptName = stringResource(R.string.item_action_kept)

    fun choose(
        destination: Destination,
        isPlan: Boolean,
    ) {
        val title = name.trim()
        if (!canChoose || ui.working || title.isEmpty()) return
        scope.launch {
            ui.working = true
            host.setHomes(action, InboxHomes(currency, emptyList(), keptName, priceName))
            val changed = edited.takeIf { it != proposed }
            finish(host.choose(action, destination, null, corrected(action.payload, save, title, note.trim(), changed)))
            ui.working = false
        }
    }

    // As the other items' cards do (§22): the list is made, stays the picked place and is chosen as any other.
    fun make(listName: String) {
        if (!canChoose || ui.working || name.isBlank()) return
        ui.working = true
        scope.launch {
            val list = host.makeList(listName, grocery = false)
            ui.working = false
            if (list == null) return@launch
            val destination = Destination(false, "list", list)
            ui.picked[action.id] = InboxPicked(destination)
            madeLists++
            choose(destination, false)
        }
    }

    fun pick(newList: Boolean) {
        pickNewList = newList
        showPicker = true
    }

    CapturePlaceRow(action, save.itemId, host)
    model?.missing?.takeIf { it.isNotEmpty() }?.let {
        Note(stringResource(R.string.item_action_not_shown, it.joinToString(", ")))
    }
    model?.contradictions?.forEach { BasicText(it, style = appText(13f, WarningText.color())) }

    Heading(stringResource(R.string.item_action_save_to))
    if (name.isBlank()) BasicText(stringResource(R.string.item_action_name_first), style = appText(13f, colors.textSecondary))
    val picked = ui.picked[action.id]?.destination
    val newList = model?.newList?.takeIf { picked == null }
    // A list to make, or the one already picked, stands alone: the other places are behind Change….
    val carded = picked != null || newList != null
    if (carded) {
        val id = action.id.lowercase()
        val title =
            if (newList != null) {
                stringResource(R.string.inbox_new_list_suggested, newList)
            } else {
                places.firstOrNull { it.id == picked?.id }?.name.orEmpty()
            }
        SuggestionCard(id, picked == null, title, newList?.let { stringResource(R.string.inbox_none_fit) }, null)
        Buttons {
            val enabled = canChoose && !ui.working && name.isNotBlank()
            PillButton(
                stringResource(if (newList != null) R.string.inbox_make_new_list else R.string.inbox_save),
                prominent = picked != null,
                enabled = enabled,
                tag = inboxSaveToTag(id),
                minHeight = MinTouch,
                label =
                    if (newList != null) {
                        stringResource(R.string.inbox_make_new_list_to, newList)
                    } else {
                        stringResource(R.string.inbox_save_to, title)
                    },
                onClick = {
                    if (newList != null) {
                        make(newList)
                    } else if (picked != null) {
                        choose(picked, places.isTrip(picked.id))
                    }
                },
            )
            PillButton(
                stringResource(R.string.inbox_change),
                prominent = false,
                enabled = !ui.working,
                tag = inboxChangeTag(id),
                minHeight = MinTouch,
                onClick = { pick(false) },
            )
        }
    }
    val suggested = if (carded) emptyList() else model?.suggestions.orEmpty()
    if (!carded && model?.close == true) BasicText(stringResource(R.string.item_action_close), style = appText(13f, colors.textSecondary))
    suggested.forEachIndexed { index, suggestion ->
        val place = places.firstOrNull { it.id == suggestion.id } ?: return@forEachIndexed
        val marked = index == 0 && model?.preselect == true
        PlaceRow(place.name, why(context, suggestion), InboxItemTags.placeTag(place.id), marked) {
            choose(suggestion.destination, place.kind == "trip")
        }
    }
    val others = if (carded) emptyList() else places.filter { place -> suggested.none { it.id == place.id } }
    if (showAll || suggested.isEmpty()) {
        for (place in if (showAll) others else others.take(PLACES_SHOWN)) {
            PlaceRow(place.name, null, InboxItemTags.placeTag(place.id)) {
                choose(
                    Destination(false, place.kind, place.id),
                    place.kind == "trip",
                )
            }
        }
    }
    if (!showAll && (others.size > PLACES_SHOWN || (suggested.isNotEmpty() && others.isNotEmpty()))) {
        PillChip(stringResource(R.string.item_action_more), { showAll = true }, Modifier.heightIn(min = MinTouch))
    }
    // Beside the whole list of places: none may fit.
    if (!carded && (showAll || suggested.isEmpty() || others.isEmpty())) {
        PlaceRow(stringResource(R.string.inbox_new_list), null, inboxNewListTag(action.id.lowercase())) { pick(true) }
    }
    PlaceRow(
        keptName,
        stringResource(R.string.item_action_kept_why),
        InboxItemTags.KEEP,
    ) { choose(Destination(false, "keep", null), false) }
    DismissButton(action, ui, onDismiss)
    val loaded = model
    if (showPicker && loaded != null) {
        InboxDestinationPickerSheet(
            InboxChoiceModel(
                details = null,
                dated = false,
                containers = loaded.places,
                level = null,
                calendarAvailable = false,
                newTripName = null,
                shape = null,
                suggestions = loaded.suggestions,
                preselect = false,
                takesTrips = true,
            ),
            start = if (pickNewList) Destination(false, "newList", null) else picked,
            onSave = { destination ->
                showPicker = false
                ui.picked[action.id] = InboxPicked(destination)
                choose(destination, loaded.places.isTrip(destination.id))
            },
            onDismiss = { showPicker = false },
            newName = loaded.newList,
            onMake = { listName, _ ->
                showPicker = false
                make(listName)
            },
        )
    }
}

private fun List<DestinationContainer>.isTrip(id: String?): Boolean = any { it.id == id && it.kind == "trip" }

@Composable
private fun TextBox(
    label: String,
    value: String,
    tag: String,
    onChange: (String) -> Unit,
) {
    val colors = ClearlistTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BasicText(label, style = appText(13f, colors.textSecondary))
        BasicTextField(
            value,
            onChange,
            Modifier
                .fillMaxWidth()
                .heightIn(min = MinTouch)
                .background(colors.field, RoundedCornerShape(ClearlistTheme.tokens.metrics.fieldRadius))
                .testTag(tag)
                .semantics { contentDescription = label }
                .padding(12.dp),
            textStyle = appText(17f, colors.text),
            cursorBrush = SolidColor(colors.accent),
        )
    }
}

/** A place to save to, with why it is offered. */
@Composable
private fun PlaceRow(
    name: String,
    why: String?,
    tag: String,
    marked: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val radius = ClearlistTheme.tokens.metrics.fieldRadius
    val outline = colors.textSecondary
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MinTouch)
            .testTag(tag)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {}
            // Dashed as every suggestion is, so it isn't told apart by grey alone.
            .then(
                if (!marked) {
                    Modifier
                } else {
                    Modifier.drawBehind {
                        val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
                        drawRoundRect(outline, cornerRadius = CornerRadius(radius.toPx()), style = Stroke(1.dp.toPx(), pathEffect = dash))
                    }
                },
            ).padding(vertical = 6.dp, horizontal = if (marked) 8.dp else 0.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("plus", 15f, colors.accent)
        Column(Modifier.weight(1f)) {
            if (marked) Mark(stringResource(R.string.item_action_suggested))
            BasicText(name, style = appText(16f, colors.text))
            why?.let { BasicText(it, style = appText(12f, colors.textSecondary)) }
        }
    }
}

private fun why(
    context: Context,
    suggestion: DestinationSuggestion,
): String =
    when (suggestion.reason) {
        "startedHere" -> context.getString(R.string.item_reason_started)
        "rule" -> context.getString(R.string.item_reason_rule)
        "related" -> context.getString(R.string.item_reason_related)
        "purpose" -> context.getString(R.string.item_reason_purpose, suggestion.words.orEmpty().joinToString(", "))
        "fits" -> context.getString(if (suggestion.by == "well") R.string.item_reason_fits else R.string.item_reason_fits_loosely)
        "means" -> context.getString(R.string.item_reason_means)
        "learned" ->
            if (suggestion.by == "what" || suggestion.by == "concept") {
                context.getString(R.string.item_reason_learned, (suggestion.count ?: DestinationLearning.THRESHOLD).toString())
            } else {
                InboxDestinationText.reason(context, InboxReason.Suggestion(suggestion, null))
            }
        else -> InboxDestinationText.reason(context, InboxReason.Suggestion(suggestion, null))
    }

@Composable
private fun EditableDetail(
    words: DetailWords,
    open: Boolean,
    canRetype: Boolean,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
    onRetype: (String) -> Unit,
    offers: @Composable () -> Unit,
) {
    val edit = stringResource(R.string.item_action_edit)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = edit, onClick = onOpen)) { Words(words) }
        offers()
        if (open) {
            var text by remember(words.part) { mutableStateOf(words.value) }
            if (canRetype) TextBox(words.label, text, InboxItemTags.VALUE) { text = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (canRetype) {
                    PillChip(
                        stringResource(R.string.item_action_keep_value),
                        { onRetype(text) },
                        Modifier.heightIn(min = MinTouch),
                    )
                }
                PillChip(stringResource(R.string.item_action_remove), onRemove, Modifier.heightIn(min = MinTouch))
            }
        }
    }
}

/** [facts] with the field [part] holding what was typed, as the person's own; null when it can't be kept. */
internal fun retyped(
    facts: ItemFacts,
    part: String,
    text: String,
    writing: ItemDetailsLayout.Writing,
    locale: Locale,
): ItemFacts? {
    val field = facts.fields.firstOrNull { "fields:${it.id}" == part } ?: return null
    val old = field.value
    val money = (old as? ItemFacts.Value.Money)?.let { MinorUnitsText.parseExact(text.trim(), it.currency, locale) }
    val value =
        when {
            money != null -> ItemFacts.Value.Money(money, old.currency, old.per)
            old is ItemFacts.Value.Text -> ItemFacts.Value.Text(text.trim())
            else -> ItemDetailsLayout.guessKind(text, writing)
        } ?: return null
    return facts.setField(field.label, value, field.id)
}

private fun builtInNames(context: Context) =
    BuiltInNames(
        price = context.getString(R.string.item_action_price),
        link = context.getString(DesignR.string.details_link),
        notes = context.getString(R.string.item_action_note),
        place = context.getString(DesignR.string.details_place),
    )

/** The correction to send: null when nothing was changed. */
internal fun corrected(
    payload: JsonElement,
    save: InboxItemSave,
    name: String,
    note: String,
    facts: ItemFacts?,
): JsonElement? {
    if (name == save.title && note == save.note.orEmpty() && facts == null) return null
    val body = payload as? JsonObject ?: return null
    val out = body.toMutableMap()
    out["title"] = JsonPrimitive(name)
    if (note.isEmpty()) out.remove("note") else out["note"] = JsonPrimitive(note)
    if (facts != null) {
        val stored = facts.stored?.let { Json.parseToJsonElement(it) } as? JsonObject
        val source = save.facts["source"]
        if (stored != null) out["facts"] = JsonObject(if (source == null) stored else stored + ("source" to source))
    }
    return JsonObject(out)
}

/** `item.set_details` with only the accepted parts, every one with `old` (§19.6). */
internal fun acceptedDetails(
    payload: JsonElement,
    accepted: List<InboxDetailPart>,
): JsonElement {
    val body = payload as? JsonObject ?: JsonObject(emptyMap())
    return JsonObject(
        body +
            (
                "parts" to
                    JsonArray(
                        accepted.map {
                            JsonObject(mapOf("part" to JsonPrimitive(it.part), "new" to it.new, "old" to (it.old ?: JsonNull)))
                        },
                    )
            ),
    )
}

/** What a part says, read the same way the item's page reads it. */
@Composable
private fun partWords(
    part: InboxDetailPart,
    value: JsonElement,
): DetailWords? {
    val facts =
        JsonObject(
            mapOf(
                "v" to JsonPrimitive(ItemFacts.VERSION),
                part.part to if (part.isEntry) JsonArray(listOf(value)) else value,
            ),
        )
    val read = ItemFacts.read(facts.toString()) as? ItemFacts.Reading.Facts ?: return null
    return detailWords(read.facts, LocalConfiguration.current.locales[0]).firstOrNull()
}

@Composable
private fun DetailsProposal(
    action: InboxActionRow,
    host: InboxHost,
    ui: RowUi,
    canChoose: Boolean,
    finish: (InboxChoiceOutcome) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val scope = rememberCoroutineScope()
    val details = remember(action.payload) { InboxItemPayloads.details(action.payload) }
    var target by remember(action.id) { mutableStateOf<InboxDetailTarget?>(null) }
    var looked by remember(action.id) { mutableStateOf(false) }
    // Read again after a refusal (`stale_details`), which leaves a note: both values are then shown as they are now.
    LaunchedEffect(host, action.id, action.version, ui.note, ui.working) {
        target = details?.let { host.detailTarget(it.item) }
        looked = true
    }
    val picked = remember(action.id) { mutableStateMapOf<String, Boolean>() }
    if (details == null) {
        Note(stringResource(R.string.item_action_unreadable))
        DismissButton(action, ui, onDismiss)
        return
    }
    if (!looked) return
    val found = target
    if (found == null) {
        Note(stringResource(R.string.item_action_gone))
        DismissButton(action, ui, onDismiss)
        return
    }
    Heading(stringResource(R.string.item_action_details_for, found.name))
    val codes = host.codeLinks()
    val offers =
        InboxDetailRules.offers(
            details.parts.map { it.copy(new = InboxDetailRules.markCodeLinks(it.new, codes)) },
            found.facts,
        )
    if (offers == null) {
        Note(stringResource(DesignR.string.details_newer_version))
        DismissButton(action, ui, onDismiss)
        return
    }
    if (offers.isEmpty()) {
        BasicText(stringResource(R.string.item_action_nothing_new), style = appText(15f, colors.text))
        DismissButton(action, ui, onDismiss)
        return
    }
    val context = LocalContext.current
    val currency = host.currency()
    val builtIns = found.item?.detailBuiltIns(builtInNames(context), currency, found.isPlan).orEmpty()
    val locale = LocalConfiguration.current.locales[0]
    val chosen = mutableListOf<InboxDetailPart>()
    val homes = mutableListOf<InboxHome>()
    for (offer in offers) {
        val key = offer.part + ((offer.new as? JsonObject)?.get("id")?.toString() ?: "")
        // What would replace something is never chosen beforehand.
        val own = ownPlaceOf(offer, builtIns)
        // The item already says this in a place of its own.
        if (own?.second == "same") continue
        val current = own?.let { (slot, has) -> builtIns.firstOrNull { it.slot == slot && has == "differs" }?.value }
        val on = picked[key] ?: (offer.old == null && current == null)
        val new = partWords(offer, offer.new) ?: continue
        if (on) {
            chosen += offer
            val entry = ((offer.new as? JsonObject)?.get("id") as? JsonPrimitive)?.content
            if (own != null && entry != null) homes += InboxHome(entry, offer.part, own.first.raw, current?.toString())
        }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = MinTouch)
                .testTag(InboxItemTags.part(offer.part))
                .toggleable(on, role = Role.Checkbox) { picked[key] = it },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol(if (on) "checkmark.circle.fill" else "circle", 20f, if (on) colors.accent else colors.textSecondary)
            Column(Modifier.weight(1f)) {
                BasicText(new.label, style = appText(13f, colors.textSecondary))
                BasicText(stringResource(R.string.item_action_new, new.value), style = appText(15f, colors.text))
                new.mark?.let { Mark(stringResource(it)) }
                current?.let {
                    val label = builtIns.first { place -> place.slot == own.first }.label
                    val words =
                        ItemFacts()
                            .setField(label, it)
                            ?.fields
                            ?.firstOrNull()
                            ?.let { field ->
                                detailValue(field, locale)
                            }.orEmpty()
                    BasicText(stringResource(R.string.item_action_now, words), style = appText(15f, colors.text))
                    BasicText(stringResource(R.string.item_action_yours), style = appText(12f, colors.textSecondary))
                }
                offer.old?.let { old ->
                    partWords(offer, old)?.let {
                        BasicText(stringResource(R.string.item_action_now, it.value), style = appText(15f, colors.text))
                    }
                    if (offer.replacesTheirs) {
                        BasicText(stringResource(R.string.item_action_yours), style = appText(12f, colors.textSecondary))
                    }
                }
            }
        }
    }
    if (!found.editable) Note(stringResource(R.string.item_action_view_only))
    PillButton(
        stringResource(R.string.item_action_add),
        prominent = true,
        enabled = canChoose && found.editable && !ui.working && chosen.isNotEmpty(),
        tag = InboxItemTags.ACCEPT,
        minHeight = MinTouch,
        onClick = {
            scope.launch {
                ui.working = true
                val destination = Destination(false, "item", details.item.toString())
                host.setHomes(action, InboxHomes(currency, homes.toList()))
                finish(host.choose(action, destination, null, acceptedDetails(action.payload, chosen)))
                ui.working = false
            }
        },
    )
    DismissButton(action, ui, onDismiss)
}

/** The item's own place for a proposed field or link, and what is in it (nothing, same or differs). */
private fun ownPlaceOf(
    offer: InboxDetailPart,
    builtIns: List<ItemDetailsLayout.BuiltIn>,
): Pair<ItemDetailsLayout.Slot, String>? {
    val facts =
        JsonObject(mapOf("v" to JsonPrimitive(ItemFacts.VERSION), offer.part to JsonArray(listOf(offer.new))))
    val read = (ItemFacts.read(facts.toString()) as? ItemFacts.Reading.Facts)?.facts ?: return null
    val field =
        when (offer.part) {
            "fields" -> read.fields.firstOrNull()
            "links" ->
                // A code's address is only ever a detail, never taken for the item's own link.
                read.links.firstOrNull()?.takeIf { it.from != ItemFacts.LinkOrigin.CODE }?.let { link ->
                    val label = builtIns.firstOrNull { it.slot == ItemDetailsLayout.Slot.LINK }?.label ?: return null
                    ItemFacts().setField(label, ItemFacts.Value.Link(link.url))?.fields?.firstOrNull()
                }
            else -> null
        } ?: return null
    val placed = ItemDetailsLayout.placedAs(field, builtIns)
    val slot = placed.slot?.takeIf { it != ItemDetailsLayout.Slot.NOTES } ?: return null
    return slot to placed.has
}

/** Where the capture's photo was taken, before its item is saved: kept unless turned off (iOS `InboxCapturePlaceRow`). */
@Composable
private fun CapturePlaceRow(
    action: InboxActionRow,
    item: UUID,
    host: InboxHost,
) {
    var record by remember(action.id) { mutableStateOf<CaptureLocationStore.Record?>(null) }
    var keep by rememberSaveable(action.id) { mutableStateOf(true) }
    LaunchedEffect(action.id) {
        // The position may still be arriving.
        repeat(PLACE_TRIES) {
            record = host.capturePlace(action, item)
            if (record != null) return@LaunchedEffect
            delay(1_000)
        }
    }
    val found = record ?: return
    val colors = ClearlistTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MinTouch)
            .testTag("capture-place-keep")
            .toggleable(keep, role = Role.Switch) {
                keep = it
                host.keepCapturePlace(found, it)
            },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            BasicText(stringResource(R.string.capture_place_keep), style = appText(15f, colors.text))
            val metres = ceil(found.fix.accuracy).toInt().toString()
            BasicText(stringResource(R.string.capture_place_detail, metres), style = appText(12f, colors.textSecondary))
        }
        Symbol(if (keep) "checkmark.circle.fill" else "circle", 20f, if (keep) colors.accent else colors.textSecondary)
    }
}

private const val PLACE_TRIES = 10

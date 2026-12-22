package com.mwbm.clearlist.feature.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.inbox.ITEM_SAVE_KIND
import com.mwbm.clearlist.core.data.inbox.InboxChoiceOutcome
import com.mwbm.clearlist.core.data.inbox.InboxDetailPart
import com.mwbm.clearlist.core.data.inbox.InboxDetailRules
import com.mwbm.clearlist.core.data.inbox.InboxDetailTarget
import com.mwbm.clearlist.core.data.inbox.InboxItemPayloads
import com.mwbm.clearlist.core.data.inbox.InboxRow
import com.mwbm.clearlist.core.data.inbox.handedBack
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.DetailWords
import com.mwbm.clearlist.core.designsystem.component.PillChip
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.detailWords
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationContainer
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.mwbm.clearlist.core.designsystem.R as DesignR

/** Test tags of the two item proposals. */
internal object InboxItemTags {
    const val NAME = "inbox-item-name"
    const val ACCEPT = "inbox-item-accept"
    const val DISMISS = "inbox-item-dismiss"

    fun place(id: String): String = "inbox-item-place-$id"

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

private fun askedAgain(reason: String) = com.mwbm.clearlist.core.data.inbox.InboxChoiceProblem.AskedAgain(reason)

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

@OptIn(ExperimentalLayoutApi::class)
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
    val scope = rememberCoroutineScope()
    val locale = LocalConfiguration.current.locales[0]
    val save = remember(action.payload) { InboxItemPayloads.save(action.payload) }
    if (save == null) {
        Note(stringResource(R.string.item_action_unreadable))
        DismissButton(action, ui, onDismiss)
        return
    }
    var name by rememberSaveable(action.id) { mutableStateOf(save.title.orEmpty()) }
    var showAll by rememberSaveable(action.id) { mutableStateOf(false) }
    var places by remember(action.id) { mutableStateOf<List<DestinationContainer>>(emptyList()) }
    LaunchedEffect(host, action.id) {
        val open = host.learnedPlaces().filter { it.editable && !it.archived && it.kind in PLACE_KINDS }
        // Where the capture was started comes first, only if it can still be added to (§19.4).
        places = open.sortedBy { if (it.id.lowercase() == row.originId) 0 else 1 }
    }
    if (save.title == null) Heading(stringResource(R.string.item_action_not_sure))
    val label = stringResource(R.string.item_action_name)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BasicText(label, style = appText(13f, colors.textSecondary))
        BasicTextField(
            name,
            { name = it },
            Modifier
                .fillMaxWidth()
                .heightIn(min = MinTouch)
                .background(colors.field, RoundedCornerShape(ClearlistTheme.tokens.metrics.fieldRadius))
                .testTag(InboxItemTags.NAME)
                .semantics { contentDescription = label }
                .padding(12.dp),
            textStyle = appText(17f, colors.text),
            cursorBrush = SolidColor(colors.accent),
        )
    }
    save.note?.let { BasicText(it, style = appText(15f, colors.text)) }
    when (val facts = ItemFacts.read(JsonObject(save.facts - "source").toString())) {
        is ItemFacts.Reading.Facts -> for (words in detailWords(facts.facts, locale)) Words(words)
        ItemFacts.Reading.Newer -> Note(stringResource(DesignR.string.details_newer_version))
        else -> Unit
    }
    Heading(stringResource(R.string.item_action_save_to))
    if (name.isBlank()) BasicText(stringResource(R.string.item_action_name_first), style = appText(13f, colors.textSecondary))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (place in if (showAll) places else places.take(PLACES_SHOWN)) {
            PillChip(place.name, {
                val title = name.trim()
                if (canChoose && !ui.working && title.isNotEmpty()) {
                    scope.launch {
                        ui.working = true
                        finish(host.choose(action, Destination(false, place.kind, place.id), null, renamed(action.payload, save.title, title)))
                        ui.working = false
                    }
                }
            }, Modifier.heightIn(min = MinTouch).testTag(InboxItemTags.place(place.id)))
        }
        if (!showAll && places.size > PLACES_SHOWN) {
            PillChip(stringResource(R.string.item_action_more), { showAll = true }, Modifier.heightIn(min = MinTouch))
        }
    }
    DismissButton(action, ui, onDismiss)
}

private val PLACE_KINDS = setOf("list", "project", "trip")

/** The correction to send: null when the name is the one proposed. */
internal fun renamed(
    payload: JsonElement,
    proposed: String?,
    name: String,
): JsonElement? {
    if (name == proposed) return null
    val body = payload as? JsonObject ?: return null
    return JsonObject(body + ("title" to JsonPrimitive(name)))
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
                    kotlinx.serialization.json.JsonArray(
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
                part.part to if (part.isEntry) kotlinx.serialization.json.JsonArray(listOf(value)) else value,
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
    val chosen = mutableListOf<InboxDetailPart>()
    for (offer in offers) {
        val key = offer.part + ((offer.new as? JsonObject)?.get("id")?.toString() ?: "")
        // A value the person set stays unless they pick the new one.
        val on = picked[key] ?: !offer.replacesTheirs
        val new = partWords(offer, offer.new) ?: continue
        if (on) chosen += offer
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
                finish(host.choose(action, destination, null, acceptedDetails(action.payload, chosen)))
                ui.working = false
            }
        },
    )
    DismissButton(action, ui, onDismiss)
}

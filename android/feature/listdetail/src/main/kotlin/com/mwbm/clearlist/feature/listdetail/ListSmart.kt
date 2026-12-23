package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.ListExtras
import com.mwbm.clearlist.core.data.WhenWhere
import com.mwbm.clearlist.core.data.suggestedPurpose
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.PillChip
import com.mwbm.clearlist.core.designsystem.component.SharedPartsSheet
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.ListDetailChoice
import com.mwbm.clearlist.core.featureslogic.ListDetailFilter
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.coroutines.launch
import java.util.UUID

/** "What this list is for": written, or a suggestion accepted; where it came from shows, and it can be taken away. */
@Composable
internal fun PurposeSheet(
    list: ClearList,
    items: List<ListItem>,
    extras: ListExtras,
    /** The list's lock and what was learned of it (A13), under the rest; the screen's, since it has its own view model. */
    access: @Composable () -> Unit = {},
    /** The AI may see this list, so these words go with its name (A13): say so. */
    isSeenByAi: Boolean = false,
    onDismiss: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Large))
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val close: () -> Unit = {
        scope.launch {
            sheet.hide()
            dismiss()
        }
    }
    val readOnly = list.isSharedViewer
    var text by remember { mutableStateOf(list.purpose.orEmpty()) }
    var suggested by remember { mutableStateOf(extras.purposeWasSuggested(list)) }
    // What was there before a suggestion was taken with one tap, for Undo.
    var before by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val suggestion = remember(items) { suggestedPurpose(items) }
    val title = stringResource(R.string.purpose_title)
    val example = stringResource(R.string.purpose_example)
    LocalSheetWindow.current.Show(sheet, onDismiss, showsGrabber = true, containerColor = colors.canvas) {
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                title,
                60.dp,
                leading = { SheetButton(stringResource(R.string.purpose_cancel), appText(17f, colors.accent), onClick = close) },
                trailing = {
                    if (!readOnly) {
                        SheetButton(
                            stringResource(R.string.purpose_save),
                            appText(17f, colors.accent),
                            onClick = {
                                scope.launch { extras.setPurpose(list, text, suggested) }
                                close()
                            },
                        )
                    }
                },
            )
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BasicTextField(
                    text,
                    {
                        text = it.take(280)
                        suggested = false
                        before = null
                    },
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = MinTouch)
                        .background(colors.field, RoundedCornerShape(ClearlistTheme.tokens.metrics.fieldRadius))
                        .testTag("list-purpose")
                        .semantics { contentDescription = title }
                        .padding(12.dp),
                    readOnly = readOnly,
                    textStyle = appText(17f, colors.text),
                    cursorBrush = SolidColor(colors.accent),
                    decorationBox = { field ->
                        Box {
                            if (text.isEmpty()) BasicText(example, style = appText(17f, colors.textTertiary))
                            field()
                        }
                    },
                )
                if (text.isNotEmpty()) {
                    val source =
                        when {
                            suggested -> R.string.purpose_from_contents
                            list.isSharedRemotely -> R.string.purpose_for_shared
                            else -> R.string.purpose_from_you
                        }
                    BasicText(stringResource(source), style = appText(13f, colors.textSecondary))
                    before?.let { (old, wasSuggested) ->
                        PillChip(stringResource(R.string.cluster_undo), {
                            text = old
                            suggested = wasSuggested
                            before = null
                            scope.launch { extras.setPurpose(list, old, wasSuggested) }
                        }, Modifier.heightIn(min = MinTouch).testTag("list-purpose-undo"))
                    }
                    if (!readOnly) {
                        PillChip(stringResource(R.string.purpose_remove), {
                            text = ""
                            suggested = false
                            before = null
                        }, Modifier.heightIn(min = MinTouch))
                    }
                } else if (!readOnly && suggestion != null) {
                    BasicText(stringResource(R.string.purpose_suggestion), style = appText(13f, colors.textSecondary))
                    PillChip(suggestion, {
                        before = text to suggested
                        text = suggestion
                        suggested = true
                        scope.launch { extras.setPurpose(list, suggestion, true) }
                    }, Modifier.heightIn(min = MinTouch).testTag("list-purpose-suggestion"))
                }
                val note =
                    when {
                        !isSeenByAi ->
                            stringResource(if (list.isSharedRemotely) R.string.purpose_note_shared else R.string.purpose_note)
                        list.isSharedRemotely ->
                            stringResource(R.string.purpose_note_seen) + " " + stringResource(R.string.purpose_note_seen_everyone)
                        else -> stringResource(R.string.purpose_note_seen)
                    }
                BasicText(note, style = appText(13f, colors.textSecondary))
                access()
            }
        }
    }
}

/** The kept list's own state: what moved last, a move to a shared list waiting for approval, and what is suggested. */
internal class KeptModel(
    private val extras: ListExtras,
) {
    class Sharing(
        val item: ListItem,
        val target: ClearList,
    )

    private class Done(
        val place: String,
        val undo: suspend () -> Unit,
    )

    var sharing by mutableStateOf<Sharing?>(null)
    var cluster by mutableStateOf<ListExtras.Cluster?>(null)

    /** Where each item most likely goes: only what the filing rules would preselect. */
    var best by mutableStateOf<Map<UUID, ClearList>>(emptyMap())
    var targets by mutableStateOf<Map<UUID, List<ClearList>>>(emptyMap())
    private var done by mutableStateOf<Done?>(null)
    val movedTo: String? get() = done?.place

    suspend fun refresh(
        list: ClearList,
        items: List<ListItem>,
    ) {
        targets = items.associate { it.id to extras.targets(list, it) }
        best = extras.best(list)
        cluster = extras.cluster(list)
    }

    suspend fun move(
        item: ListItem,
        from: ClearList,
        to: ClearList,
        keep: Set<String> = emptySet(),
    ) {
        val move = extras.move(item, from, to, keep) ?: return
        done = Done(to.name) { extras.undo(move) }
    }

    suspend fun makeList(
        kept: ClearList,
        chosen: ListExtras.Cluster,
    ) {
        val made = extras.makeList(kept, chosen)
        done = Done(made.list.name) { extras.undoList(made) }
        cluster = null
    }

    fun refuse(chosen: ListExtras.Cluster) {
        extras.dismiss(chosen)
        cluster = null
    }

    suspend fun undo() {
        val last = done ?: return
        done = null
        last.undo()
    }
}

/** The top of "Kept for later": the Undo of the last move, and one suggestion of a list. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun KeptSection(
    kept: ClearList,
    items: List<ListItem>,
    model: KeptModel,
) {
    val colors = ClearlistTheme.colors
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    LaunchedEffect(kept.id, items) { model.refresh(kept, items.filter { !it.isChecked }) }
    model.sharing?.let { sharing ->
        val facts = (ItemFacts.read(sharing.item.factsJson) as? ItemFacts.Reading.Facts)?.facts ?: ItemFacts()
        SharedPartsSheet(
            sharing.item.name,
            facts,
            sharing.target.name,
            stringResource(R.string.kept_move_confirm),
            { keep -> scope.launch { model.move(sharing.item, kept, sharing.target, keep) } },
        ) { model.sharing = null }
    }
    model.movedTo?.let { place ->
        val moved = stringResource(R.string.cluster_made, place)
        LaunchedEffect(moved) {
            @Suppress("DEPRECATION")
            view.announceForAccessibility(moved)
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .styledCard()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BasicText(moved, Modifier.weight(1f), style = appText(15f, colors.text))
            PillChip(stringResource(R.string.cluster_undo), { scope.launch { model.undo() } }, Modifier.heightIn(min = MinTouch))
        }
    }
    val found = model.cluster ?: return
    var name by remember(found.key) { mutableStateOf(found.shared.replaceFirstChar { it.uppercase() }) }
    var left by remember(found.key) { mutableStateOf(emptySet<UUID>()) }
    val members = found.items.filter { it.id !in left }
    if (members.isEmpty()) return
    val nameLabel = stringResource(R.string.cluster_name)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .styledCard()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(stringResource(R.string.cluster_offer, found.shared), style = appText(15f, colors.text))
        BasicTextField(
            name,
            { name = it },
            Modifier
                .fillMaxWidth()
                .heightIn(min = MinTouch)
                .background(colors.field, RoundedCornerShape(ClearlistTheme.tokens.metrics.fieldRadius))
                .testTag("cluster-name")
                .semantics { contentDescription = nameLabel }
                .padding(12.dp),
            textStyle = appText(17f, colors.text),
            cursorBrush = SolidColor(colors.accent),
        )
        members.forEach { member ->
            val leave = stringResource(R.string.cluster_leave_out, member.name)
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText(member.name, Modifier.weight(1f), style = appText(15f, colors.text))
                Box(
                    Modifier
                        .size(MinTouch)
                        .clickable(role = Role.Button) { left = left + member.id }
                        .semantics { contentDescription = leave },
                    contentAlignment = Alignment.Center,
                ) { Symbol("minus.circle", 18f, colors.textSecondary) }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PillChip(stringResource(R.string.cluster_make), {
                if (name.isNotBlank()) {
                    scope.launch { model.makeList(kept, found.copy(shared = name.trim(), items = members)) }
                }
            }, Modifier.heightIn(min = MinTouch))
            PillChip(stringResource(R.string.cluster_no), { model.refuse(found) }, Modifier.heightIn(min = MinTouch))
        }
    }
}

/** Under a kept item: the suggested place in one tap, and every other. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun KeptMoveBar(
    kept: ClearList,
    item: ListItem,
    model: KeptModel,
) {
    val scope = rememberCoroutineScope()
    var choosing by remember(item.id) { mutableStateOf(false) }
    val targets = model.targets[item.id].orEmpty()
    if (targets.isEmpty()) return
    val best = targets.firstOrNull { it.id == model.best[item.id]?.id }

    fun move(target: ClearList) {
        choosing = false
        // Others would see it, so what goes is shown first.
        if (target.isSharedRemotely) {
            model.sharing = KeptModel.Sharing(item, target)
        } else {
            scope.launch { model.move(item, kept, target) }
        }
    }
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (best != null) {
            val spoken = stringResource(R.string.kept_move_suggested, item.name, best.name)
            PillChip(
                stringResource(R.string.kept_move_to, best.name),
                { move(best) },
                Modifier.heightIn(min = MinTouch).testTag("kept-move-to-${item.name}").semantics { contentDescription = spoken },
            )
        }
        val spoken = stringResource(R.string.kept_move_spoken, item.name)
        PillChip(
            stringResource(R.string.kept_move),
            { choosing = !choosing },
            Modifier.heightIn(min = MinTouch).testTag("kept-move-${item.name}").semantics { contentDescription = spoken },
        )
        if (choosing) {
            targets.forEach { target ->
                val name = if (target.isSharedRemotely) stringResource(R.string.kept_shared, target.name) else target.name
                PillChip(name, { move(target) }, Modifier.heightIn(min = MinTouch))
            }
        }
    }
}

/** Given by the screen that has a view model, only while V2 is on. */
internal class ListSmartEntry(
    val extras: ListExtras,
    val whenWhere: WhenWhere,
    val editReminders: () -> Unit,
    val editPurpose: () -> Unit,
) {
    val kept: KeptModel = KeptModel(extras)

    private val detailRows = mutableStateMapOf<UUID, List<String>>()

    fun detailRows(list: UUID): List<String> = detailRows[list] ?: extras.detailRows(list)

    fun toggleDetailRow(
        list: UUID,
        name: String,
    ) {
        detailRows[list] = extras.toggleDetailRow(list, name)
    }

    private val choices = mutableStateMapOf<UUID, ListDetailChoice>()
    private val filters = mutableStateMapOf<UUID, ListDetailFilter>()

    /** The list's order by a detail; the rows chosen are [detailRows]. */
    fun detailChoice(list: UUID): ListDetailChoice = choices[list] ?: extras.detailChoice(list)

    fun sortByDetail(
        list: UUID,
        sort: String?,
        descending: Boolean,
    ) {
        extras.setDetailSort(list, sort, descending)
        choices[list] = extras.detailChoice(list)
    }

    /** What the list is narrowed to, while the screen lasts. */
    fun detailFilter(list: UUID): ListDetailFilter? = filters[list]

    fun setDetailFilter(
        list: UUID,
        filter: ListDetailFilter?,
    ) {
        if (filter == null) filters.remove(list) else filters[list] = filter
    }

    /** "Show as Usual". */
    fun showAsUsual(list: UUID) {
        extras.resetDetails(list)
        detailRows[list] = emptyList()
        choices[list] = ListDetailChoice()
        filters.remove(list)
    }
}

internal val LocalListSmart = staticCompositionLocalOf<ListSmartEntry?> { null }

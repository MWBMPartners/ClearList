package com.mwbm.clearlist.feature.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.catalog.ItemEmoji
import com.mwbm.clearlist.core.catalog.ListIcon
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.Rgb
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.ClearlistSheetState
import com.mwbm.clearlist.core.designsystem.component.CrossOutFade
import com.mwbm.clearlist.core.designsystem.component.ItemPicture
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.SwipeAction
import com.mwbm.clearlist.core.designsystem.component.SwipeActionsRow
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.ToastVisibility
import com.mwbm.clearlist.core.designsystem.component.UndoBar
import com.mwbm.clearlist.core.designsystem.component.abbreviatedRelativeText
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.component.rememberHighContrastText
import com.mwbm.clearlist.core.designsystem.component.rememberItemPictures
import com.mwbm.clearlist.core.designsystem.component.rememberSheetClose
import com.mwbm.clearlist.core.designsystem.component.systemSheetBackground
import com.mwbm.clearlist.core.designsystem.currentLocale
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.designsystem.rememberMediumDate
import com.mwbm.clearlist.core.featureslogic.ArchiveRow
import com.mwbm.clearlist.core.featureslogic.ArchivedEntry
import com.mwbm.clearlist.core.featureslogic.ArchivedListDetail
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.RelativeAge
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.ListType
import kotlinx.coroutines.launch
import java.time.ZoneId
import com.mwbm.clearlist.feature.groups.R as GroupsR

// The Archive sheet (iOS `ArchivedListsView`, ViewsArchivedListsView.swift) and the read-only view it pushes (iOS
// `ArchivedListDetailView`, ViewsArchivedListDetailView.swift), measured against docs/ios-reference/components/archive-*.

/** The Archive sheet's heights (iOS `.presentationDetents([.medium, .large])`): it opens at medium. */
internal val ArchiveDetents: List<SheetDetent> = listOf(SheetDetent.Medium, SheetDetent.Large)

/** An archived list's row in the Archive sheet (iOS `archived-{name}`, inventory §6). */
public fun archivedTag(name: String): String = "archived-$name"

/** The tag of an archived list's Restore pill, for tests (iOS gives it none). */
internal fun archivedRestoreTag(name: String): String = "archived-restore-$name"

/**
 * The Archive sheet over Home: this account's archived lists, newest first, each with its counts, reason, age and a
 * Restore pill; a swipe right restores, a swipe left deletes with Home's six-second Undo (the Undo bar shows here,
 * over the archive, while it's open). Tapping a list pushes its read-only view, which closes by itself once the list
 * leaves the archive; its own Restore opens the list, the sheet closing first. Done, a drag down, the dim or Back close
 * the sheet; [onDismiss] runs once it has gone.
 * [initialOpened] opens a list's view at once, for screenshots.
 */
@Composable
internal fun ArchiveSheet(
    state: HomeState,
    actions: HomeActions,
    onDismiss: () -> Unit,
    sheetState: ClearlistSheetState = rememberClearlistSheetState(ArchiveDetents),
    initialOpened: ListKey? = null,
) {
    var opened by remember { mutableStateOf(initialOpened) }
    val entry = opened?.let { state.archive.entry(it) }
    // Restored or deleted, here or elsewhere: a list that leaves the archive pops back (ViewsArchivedListsView.swift:59-62).
    LaunchedEffect(opened, entry) { if (opened != null && entry == null) opened = null }
    val scope = rememberCoroutineScope()
    val haptics = rememberClearlistHaptics()
    val close = rememberSheetClose(sheetState::hide, onDismiss)
    // iOS `restore`: an open list again, with the success haptic; deleting plays the deleter's medium one.
    val restore = { list: ClearList ->
        haptics(ClearlistHaptic.SUCCESS)
        actions.onRestore(list)
    }
    val delete = { list: ClearList ->
        haptics(ClearlistHaptic.MEDIUM)
        actions.onDelete(list)
    }
    // F3 §17 (iOS `onOpen`): Restore in a list's read-only view opens the list once it's back among Home's lists, the
    // archive closing first; a refused restore leaves it here. The row's Restore keeps the archive open.
    var opening by remember { mutableStateOf<ListKey?>(null) }
    val restored = opening?.let { key -> state.content.lists.firstOrNull { it.key == key } }
    LaunchedEffect(restored) {
        val list = restored ?: return@LaunchedEffect
        opening = null
        scope.launch {
            sheetState.hide()
            onDismiss()
            actions.onOpenList(list)
        }
    }
    // The list draws on the style's canvas (iOS `styledList`); the empty state and the read-only view on the sheet's own.
    val container = if (entry == null && !state.archive.isEmpty) ClearlistTheme.colors.canvas else systemSheetBackground()
    ClearlistBottomSheet(onDismissRequest = onDismiss, state = sheetState, containerColor = container) {
        BackHandler(enabled = opened != null) {
            opened = null
            opening = null
        }
        AnimatedContent(
            targetState = entry,
            transitionSpec = {
                // A push from the trailing edge, as a navigation stack does; back slides the other way.
                val forward = targetState != null
                slideInHorizontally(tween(PUSH_MILLIS)) { if (forward) it else -it / 3 } togetherWith
                    slideOutHorizontally(tween(PUSH_MILLIS)) { if (forward) -it / 3 else it }
            },
            contentKey = { it?.list?.key },
            label = "archive push",
        ) { shown ->
            if (shown == null) {
                ArchiveListContent(
                    state,
                    onDone = close,
                    // A trip opens as its own screens over the lists, read-only; the archive closes behind it.
                    onOpen = { list ->
                        if (list.isItinerary) {
                            close()
                            actions.onOpenArchivedTrip(list.id)
                        } else {
                            opened = list.key
                        }
                    },
                    onRestore = restore,
                    onDelete = delete,
                )
            } else {
                ArchivedListContent(
                    shown,
                    state,
                    actions,
                    onBack = {
                        opened = null
                        opening = null
                    },
                    onRestore = {
                        opening = shown.list.key
                        restore(shown.restores)
                    },
                    onDelete = {
                        opening = null
                        delete(shown.list)
                    },
                )
            }
        }
        // On the sheet rather than its first screen, so it also shows over a list's view (ViewsArchivedListsView.swift:57-58).
        ArchiveUndoBar(state, actions.onUndoDelete, Modifier.align(Alignment.BottomCenter))
    }
}

/** Done (top right), then "Archive" as a large title, then the lists (or "Nothing Archived"). */
@Composable
private fun ArchiveListContent(
    state: HomeState,
    onDone: () -> Unit,
    onOpen: (ClearList) -> Unit,
    onRestore: (ClearList) -> Unit,
    onDelete: (ClearList) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val title = stringResource(R.string.archive_title)
    val entries = state.archive.entries
    Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
        SheetBar {
            // iOS `.confirmationAction`: Done on the right, as every other sheet has it.
            GlassCapsule(stringResource(R.string.archive_done), onDone, Modifier.align(Alignment.CenterEnd).padding(end = 16.dp))
        }
        BasicText(
            title,
            Modifier.padding(start = 16.dp, end = 16.dp, top = LARGE_TITLE_TOP).semantics { heading() },
            style = appText(34f, colors.text, FontWeight.Bold),
            maxLines = 1,
        )
        if (entries.isEmpty()) {
            ArchiveEmptyState(Modifier.weight(1f))
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = footPadding()) {
                item(key = "header", contentType = "header") {
                    BasicText(
                        pluralStringResource(R.plurals.archive_count, entries.size, entries.size).uppercase(currentLocale()),
                        Modifier.padding(start = 16.dp, end = 16.dp, top = HEADER_TOP, bottom = HEADER_BOTTOM).semantics { heading() },
                        style = appText(12f, colors.textSecondary, FontWeight.SemiBold).copy(letterSpacing = 0.5.sp),
                        maxLines = 1,
                    )
                }
                items(
                    state.archive.rows,
                    key = {
                        when (it) {
                            is ArchiveRow.Header -> "group-${it.group.id}"
                            is ArchiveRow.Line ->
                                it.entry.list.key
                                    .toString()
                        }
                    },
                    contentType = { if (it is ArchiveRow.Header) "group" else "archived" },
                ) { row ->
                    when (row) {
                        is ArchiveRow.Header -> ArchivedGroupHeading(row.group)
                        is ArchiveRow.Line -> ArchivedRow(row.entry, row.nested, state, onOpen, onRestore, onDelete)
                    }
                }
            }
        }
    }
}

/**
 * An archived list (ViewsArchivedListsView.swift:91-182): its kind's icon on its colour at 10%, the name, "{n} items"
 * and the reason, "Archived {age}", and a Restore pill. Swipe right to restore (green), left to delete (red, with
 * Undo); both are TalkBack actions too. Tapping it shows its items (`archived-{name}`).
 */
@Composable
private fun ArchivedRow(
    entry: ArchivedEntry,
    nested: Boolean,
    state: HomeState,
    onOpen: (ClearList) -> Unit,
    onRestore: (ClearList) -> Unit,
    onDelete: (ClearList) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val list = entry.list
    val accent = tokens.listBaseColor(list.accentColorHex)
    // The list's colour as text (`ListColors.ink`): its base shade is 2.4–4.4:1 on white for light colours.
    val ink = tokens.listColors(list.accentColorHex).ink
    // Crossed-out items aren't counted (ViewsArchivedListsView.swift, design §7 archive summaries).
    val total = entry.stats.countedCount
    val restoreLabel = stringResource(R.string.archive_restore)
    // A group holds no items to show, and a list read as archived through its group is restored and deleted with the group (D16).
    val restoreWhat = entry.restores
    SwipeActionsRow(
        Modifier.fillMaxWidth().testTag(archivedTag(list.name)),
        leading = listOf(SwipeAction(restoreLabel, "arrow.uturn.left", tokens.system.green) { onRestore(restoreWhat) }),
        trailing =
            if (entry.through != null) {
                emptyList()
            } else {
                listOf(SwipeAction(stringResource(R.string.home_delete), "trash", tokens.system.red) { onDelete(list) })
            },
        onClick = if (list.isGroup) null else ({ onOpen(list) }),
        onClickLabel = if (list.isGroup) null else stringResource(R.string.archive_row_hint),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(colors.canvas)
                .padding(
                    start = if (nested) 16.dp + NESTED_INDENT else 16.dp,
                    end = 16.dp,
                    top = ROW_VERTICAL_PADDING,
                    bottom = ROW_VERTICAL_PADDING,
                ),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(48.dp).background(accent.copy(alpha = 0.10f), RoundedCornerShape(11.dp)),
                contentAlignment = Alignment.Center,
            ) { Symbol(ListIcon.symbol(list.emoji, list.listType), 20f, accent.copy(alpha = 0.8f)) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                BasicText(
                    list.name,
                    style = appText(15f, colors.text, FontWeight.SemiBold),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    BasicText(
                        when {
                            entry.memberCount != null ->
                                pluralStringResource(GroupsR.plurals.groups_list_count, entry.memberCount!!, entry.memberCount!!)
                            total == 0 -> stringResource(R.string.archive_no_items)
                            else -> pluralStringResource(R.plurals.home_items, total, total)
                        },
                        style = appText(13f, colors.textSecondary),
                        maxLines = 1,
                    )
                    list.archiveReason?.let { reason ->
                        BasicText("·", Modifier.clearAndSetSemantics {}, style = appText(13f, colors.textTertiary))
                        ArchiveReasonBadge(reason, accent, ink)
                    }
                }
                BasicText(
                    when {
                        entry.through != null -> stringResource(R.string.archive_comes_back_with_group)
                        list.isGroup -> stringResource(R.string.archive_group)
                        else ->
                            stringResource(
                                R.string.archive_archived,
                                abbreviatedRelativeText(RelativeAge.of(list.updatedAt, state.now), currentLocale()),
                            )
                    },
                    style = appText(11f, colors.textSecondary),
                    maxLines = 1,
                )
            }
            // The pill stays small; its tap target is 48 dp tall (iOS `.frame(minHeight: 44)`).
            Box(
                Modifier
                    .testTag(archivedRestoreTag(list.name))
                    .heightIn(min = 48.dp)
                    .clickable(interactionSource = null, indication = null, role = Role.Button) { onRestore(restoreWhat) },
                contentAlignment = Alignment.Center,
            ) {
                val restoreNamed = stringResource(R.string.archive_restore_named, list.name)
                BasicText(
                    restoreLabel,
                    Modifier
                        .background(accent.copy(alpha = 0.1f), StyleMetrics.Capsule)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        // Each row's button says whose it is: "Restore" 12 times in a swipe through the Archive was no help.
                        .semantics { contentDescription = restoreNamed },
                    style = appText(13f, ink, FontWeight.SemiBold),
                    maxLines = 1,
                )
            }
        }
    }
}

/** A group's name over its archived lists (docs/groups/DESIGN.md D16): the group isn't archived, so it has no row of its own here. */
@Composable
private fun ArchivedGroupHeading(group: ClearList) {
    val colors = ClearlistTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = HEADER_TOP, bottom = 2.dp)
            .semantics(mergeDescendants = true) { heading() }
            .testTag("archived-group-${group.name}"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("folder", 13f, colors.textSecondary)
        BasicText(
            group.name,
            style = appText(13f, colors.textSecondary, FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * An archived list's reason ("Seasonal") on its colour, the words in its [ink] (iOS `ArchiveReasonBadge`): the base
 * shade at 80% was under 3:1 for light colours.
 */
@Composable
private fun ArchiveReasonBadge(
    reason: String,
    color: Color,
    ink: Color,
) {
    BasicText(
        reason,
        Modifier.background(color.copy(alpha = 0.08f), StyleMetrics.Capsule).padding(horizontal = 6.dp, vertical = 2.dp),
        style = appText(12f, ink, FontWeight.Medium),
        maxLines = 1,
    )
}

/**
 * Nothing Archived (iOS `ContentUnavailableView`, ViewsArchivedListsView.swift:188-191): the archive box, the title
 * and what to do, centred, as the read-only view's "No Items" and the app's other empty states draw it.
 */
@Composable
private fun ArchiveEmptyState(modifier: Modifier) {
    val colors = ClearlistTheme.colors
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Symbol("archivebox", 44f, colors.textSecondary)
        Spacer(Modifier.height(14.dp))
        BasicText(
            stringResource(R.string.archive_empty_title),
            Modifier.semantics { heading() },
            style = appText(22f, colors.text, FontWeight.Bold).copy(textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(4.dp))
        BasicText(
            stringResource(R.string.archive_empty_message),
            style = appText(15f, colors.textSecondary).copy(textAlign = TextAlign.Center),
        )
    }
}

/**
 * An archived list, read-only (iOS `ArchivedListDetailView`): back, its name inline, Delete and Restore; then the
 * summary, the reason and the day it was archived, then its items as it was left, grouped by aisle in the list's
 * store order. Nothing on it can be ticked or edited.
 */
@Composable
private fun ArchivedListContent(
    entry: ArchivedEntry,
    state: HomeState,
    actions: HomeActions,
    onBack: () -> Unit,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val list = entry.list
    val accent = tokens.listBaseColor(list.accentColorHex)
    // The list's colour as text (`ListColors.ink`): its base shade is 2.4–4.4:1 on white for light colours.
    val ink = tokens.listColors(list.accentColorHex).ink
    val locale = currentLocale()
    val dates = rememberMediumDate(locale)
    val density = LocalDensity.current
    // Loaded once, as the iOS view's `.task` does: the learned route for the list's store and the person's emoji.
    var learned by remember(list.key) { mutableStateOf<LearnedStoreLayout?>(null) }
    var remembered by remember(list.key) { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(list.key) {
        learned = actions.learnedLayout(list)
        remembered = actions.rememberedEmoji()
    }
    val sections = remember(entry.stats.items, learned) { ArchivedListDetail.sections(entry.stats.items, learned) }
    Column(Modifier.fillMaxSize().semantics { paneTitle = list.name }) {
        SheetBar {
            GlassCircle(stringResource(R.string.archive_back), onBack, Modifier.align(Alignment.CenterStart).padding(start = 16.dp)) {
                Image(
                    painterResource(R.drawable.ic_archive_back),
                    contentDescription = null,
                    modifier = Modifier.size(32.dp),
                    colorFilter = ColorFilter.tint(colors.text),
                )
            }
            // Centred in the bar, kept clear of the wider trailing group on both sides (a long name is cut short).
            var trailing by remember { mutableIntStateOf(0) }
            val clearance = maxOf(with(density) { trailing.toDp() }, BAR_BUTTON_HEIGHT + 16.dp) + 8.dp
            BasicText(
                list.name,
                Modifier.align(Alignment.Center).padding(horizontal = clearance).semantics { heading() },
                style = appText(17f, colors.text, FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            DetailActions(
                onDelete,
                onRestore,
                canDelete = entry.through == null,
                modifier =
                    Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 16.dp)
                        .onSizeChanged { trailing = it.width + with(density) { 16.dp.roundToPx() } },
            )
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = footPadding()) {
            item(key = "summary", contentType = "summary") {
                Column(
                    Modifier
                        .padding(horizontal = DETAIL_INSET, vertical = 11.dp)
                        .semantics(mergeDescendants = true) {},
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ArchivedListDetail.summary(entry.stats, state.currencyCode, locale)?.let {
                        BasicText(it, style = appText(15f, colors.text, FontWeight.SemiBold))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        list.archiveReason?.let { ArchiveReasonBadge(it, accent, ink) }
                        BasicText(
                            stringResource(
                                R.string.archive_archived,
                                dates.format(list.updatedAt.atZone(ZoneId.systemDefault())),
                            ),
                            style = appText(13f, colors.textSecondary),
                        )
                    }
                }
            }
            if (sections.isEmpty()) {
                item(key = "empty", contentType = "empty") { NoItems() }
            }
            for (section in sections) {
                item(key = "section-${section.category.raw}", contentType = "title") {
                    StyleSectionTitle(
                        section.category.displayName,
                        Modifier.padding(start = DETAIL_INSET, end = DETAIL_INSET, top = 16.dp, bottom = 4.dp),
                    )
                }
                items(section.items, key = { it.id.toString() }, contentType = { "item" }) { item ->
                    ArchivedItemRow(item, list.listType, accent, remembered, state.currencyCode)
                }
            }
        }
    }
}

/**
 * An item as the list was left (ViewsArchivedListDetailView.swift:133-184): its picture (faded once collected), name
 * (struck through once collected), amount and price, and a circle or tick; on its aisle's colour at 5% (2% once
 * collected). TalkBack reads "Milk, 2 L, £1.50" and "Collected" or "Not collected"; nothing responds to taps.
 */
@Composable
private fun ArchivedItemRow(
    item: ListItem,
    type: ListType,
    accent: Color,
    remembered: Map<String, String>,
    currencyCode: String,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val details = ArchivedListDetail.details(item, currencyCode, currentLocale())
    val label = (listOf(item.name) + details).joinToString(", ")
    val state =
        stringResource(
            when {
                item.isChecked -> R.string.archive_collected
                item.isCrossedOut -> R.string.archive_crossed_out
                else -> R.string.archive_not_collected
            },
        )
    // Crossed out: struck through and faded, still in the list (iOS `ArchivedItemRow.fade`, :127-153).
    val fade = CrossOutFade.alpha(item.isCrossedOut, rememberHighContrastText())
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .fillMaxWidth()
            .background(Rgb.fromHex(item.category.colorHex).toColor().copy(alpha = if (item.isChecked) 0.02f else 0.05f), shape)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .clearAndSetSemantics {
                contentDescription = label
                stateDescription = state
            },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val emoji = ItemEmoji.shown(item.emoji, item.name, remembered)
        val picture = rememberItemPictures().shown(emoji, item.name, item.category, type)
        ItemPicture(picture?.emoji, picture?.drawing, 30f, Modifier.alpha(if (item.isChecked) 0.45f else fade))
        Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                item.name,
                Modifier.alpha(fade),
                style =
                    appText(17f, if (item.isChecked) colors.textSecondary else colors.text, FontWeight.SemiBold)
                        .copy(textDecoration = if (item.isChecked || item.isCrossedOut) TextDecoration.LineThrough else null),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (details.isNotEmpty()) {
                BasicText(details.joinToString(" · "), Modifier.alpha(fade), style = appText(13f, colors.textSecondary))
            }
        }
        Symbol(if (item.isChecked) "checkmark.circle.fill" else "circle", 22f, if (item.isChecked) accent else tokens.system.gray4)
    }
}

/** `ContentUnavailableView("No Items", systemImage: "tray")`. */
@Composable
private fun NoItems() {
    val colors = ClearlistTheme.colors
    Column(
        Modifier.fillMaxWidth().padding(vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Symbol("tray", 44f, colors.textSecondary)
        BasicText(
            stringResource(R.string.archive_no_items_title),
            Modifier.semantics { heading() },
            style = appText(22f, colors.text, FontWeight.Bold),
        )
    }
}

/** The read-only view's trailing toolbar group: Delete (destructive, red) and Restore, on one glass capsule as iOS 26 groups them. */
@Composable
private fun DetailActions(
    onDelete: () -> Unit,
    onRestore: () -> Unit,
    canDelete: Boolean,
    modifier: Modifier,
) {
    val tokens = ClearlistTheme.tokens
    val shape = StyleMetrics.Capsule
    Row(modifier.height(BAR_BUTTON_HEIGHT).sheetGlass(shape).clip(shape), verticalAlignment = Alignment.CenterVertically) {
        val delete = stringResource(R.string.home_delete)
        // A list read as archived through its group is deleted with the group, not alone (D16).
        if (canDelete) {
            Box(
                Modifier
                    .size(BAR_BUTTON_HEIGHT)
                    .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onDelete)
                    .semantics { contentDescription = delete },
                contentAlignment = Alignment.Center,
            ) { Symbol("trash", 17f, tokens.system.red) }
        }
        BasicText(
            stringResource(R.string.archive_restore),
            Modifier
                .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onRestore)
                .padding(start = 4.dp, end = 16.dp, top = 11.dp, bottom = 11.dp),
            style = appText(17f, tokens.colors.text),
            maxLines = 1,
        )
    }
}

/** The sheet's navigation bar: 44 tall, 16 below the sheet's top, as iOS 26 sets a sheet's toolbar. */
@Composable
private fun SheetBar(content: @Composable BoxScope.() -> Unit) {
    Box(Modifier.fillMaxWidth().padding(top = 16.dp).height(BAR_BUTTON_HEIGHT), content = content)
}

/** A text button on iOS 26's glass capsule (Done). */
@Composable
private fun GlassCapsule(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val shape = StyleMetrics.Capsule
    BasicText(
        text,
        modifier
            .height(BAR_BUTTON_HEIGHT)
            .sheetGlass(shape)
            .clip(shape)
            .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        style = appText(17f, ClearlistTheme.colors.text),
        maxLines = 1,
    )
}

/** An icon button on iOS 26's glass circle (back). */
@Composable
private fun GlassCircle(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier
            .size(BAR_BUTTON_HEIGHT)
            .sheetGlass(CircleShape)
            .clip(CircleShape)
            .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { content() }
}

/**
 * iOS 26's glass on a sheet's toolbar, flat: a shade darker than the canvas behind it with a soft shadow in light
 * mode, a lifted grey with a faint rim in dark (measured from docs/ios-reference/components/archive-*).
 */
@Composable
private fun Modifier.sheetGlass(shape: Shape): Modifier {
    val tokens = ClearlistTheme.tokens
    return if (tokens.darkMode) {
        background(Color(0xFF1C1C1E), shape).border(1.dp, Color.White.copy(alpha = 0.08f), shape)
    } else {
        dropShadow(shape, Shadow(radius = 10.dp, color = Color.Black.copy(alpha = 0.06f), offset = DpOffset(0.dp, 2.dp)))
            .background(lerp(tokens.colors.canvas, Color.Black, 0.04f), shape)
    }
}

/** Home's Undo bar, over the sheet's foot while a deletion waits. */
@Composable
private fun ArchiveUndoBar(
    state: HomeState,
    onUndo: () -> Unit,
    modifier: Modifier,
) {
    val pending = state.pendingDelete
    var shown by remember { mutableStateOf(pending) }
    if (pending != null) shown = pending
    ToastVisibility(
        pending != null,
        modifier.padding(horizontal = 16.dp).padding(bottom = UNDO_BAR_PADDING + footInset()),
        listDeletion = true,
    ) { shown?.let { UndoBar(it.message, onUndo) } }
}

/** Room below the content for the navigation bar (or, drawn in place, the inset standing in for it). */
@Composable
private fun footPadding(): PaddingValues = PaddingValues(bottom = footInset() + 16.dp)

@Composable
private fun footInset(): Dp =
    LocalSheetsInPlace.current?.bottomInset ?: WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

private const val PUSH_MILLIS = 350
private val BAR_BUTTON_HEIGHT = 44.dp
private val LARGE_TITLE_TOP = 10.dp
private val HEADER_TOP = 17.dp
private val HEADER_BOTTOM = 9.5.dp
private val ROW_VERTICAL_PADDING = 10.dp

/** How far a list under a group's line sits in from it. */
private val NESTED_INDENT = 20.dp
private val DETAIL_INSET = 20.dp

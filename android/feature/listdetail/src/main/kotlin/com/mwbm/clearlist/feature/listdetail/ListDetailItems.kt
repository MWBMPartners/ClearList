package com.mwbm.clearlist.feature.listdetail

import android.icu.text.ListFormatter
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.mwbm.clearlist.core.catalog.ItemEmoji
import com.mwbm.clearlist.core.catalog.ListIcon
import com.mwbm.clearlist.core.common.LinkUrl
import com.mwbm.clearlist.core.common.QuantityFormat
import com.mwbm.clearlist.core.data.ListExtras
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.ItemLinkChip
import com.mwbm.clearlist.core.designsystem.component.ItemPictures
import com.mwbm.clearlist.core.designsystem.component.ItemRow
import com.mwbm.clearlist.core.designsystem.component.ItemRowText
import com.mwbm.clearlist.core.designsystem.component.ItemSecondLine
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.SwipeAction
import com.mwbm.clearlist.core.designsystem.component.SwipeActionsRow
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.detailStatus
import com.mwbm.clearlist.core.designsystem.component.detailValue
import com.mwbm.clearlist.core.designsystem.component.rememberItemPictures
import com.mwbm.clearlist.core.designsystem.component.rememberLinkIcon
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.designsystem.motion.ClearlistDurations
import com.mwbm.clearlist.core.designsystem.motion.ClearlistEasing
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.DueText
import com.mwbm.clearlist.core.featureslogic.ItemDates
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.ItemRules
import com.mwbm.clearlist.core.featureslogic.ItemSection
import com.mwbm.clearlist.core.featureslogic.ListDetailChoice
import com.mwbm.clearlist.core.featureslogic.ListDetailContent
import com.mwbm.clearlist.core.featureslogic.ListDetailFilter
import com.mwbm.clearlist.core.featureslogic.ListDetails
import com.mwbm.clearlist.core.featureslogic.TickOutcome
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.CrossOutGesture
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.network.LinkPreview
import com.mwbm.clearlist.core.network.ReviewAction
import com.mwbm.clearlist.core.platform.openLink
import com.mwbm.clearlist.core.sync.ItemAttribution
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import com.mwbm.clearlist.core.designsystem.R as DesignR
import com.mwbm.clearlist.feature.groups.R as PendingR

/** A row's place in its section, for Soft's cards (iOS `RowPosition`). */
internal typealias RowPosition = FormRowPosition

/** One row of the item list, in order (iOS's plain `List` rows: titles are rows, not sticky headers). */
@Immutable
internal sealed interface ListEntry {
    val key: Any

    data class FilterEmpty(
        val kind: ListDetailContent.FilterEmpty,
    ) : ListEntry {
        override val key: Any get() = "filter-empty"
    }

    data class SectionTitle(
        val category: AisleCategory,
        val count: Int,
    ) : ListEntry {
        override val key: Any get() = "title-${category.raw}"
    }

    data class Item(
        val item: ListItem,
        val position: RowPosition,
    ) : ListEntry {
        override val key: Any get() = item.id
    }

    /** A run of items sorted by a detail; the aisles give way to these. */
    data class RunTitle(
        val index: Int,
        val title: ListDetails.Title,
    ) : ListEntry {
        override val key: Any get() = "run-$index"
    }

    /** A filter hides some items; one tap shows them all. */
    data object ShowingSome : ListEntry {
        override val key: Any get() = "showing-some"
    }

    /** An aisle being reordered: its rows together, so one can be dragged among the others. */
    data class Reorder(
        val section: ItemSection,
    ) : ListEntry {
        override val key: Any get() = "reorder-${section.category.raw}"
    }

    data class CollectedTitle(
        val count: Int,
    ) : ListEntry {
        override val key: Any get() = "collected"
    }

    /** What has passed or expired, folded away (V2). */
    data class PassedTitle(
        val count: Int,
    ) : ListEntry {
        override val key: Any get() = "passed"
    }

    /** Breathing room above the add bar. */
    data object BottomSpace : ListEntry {
        override val key: Any get() = "bottom"
    }

    companion object {
        /** The rows iOS's `normalListContent` and `collectedSection` draw (ViewsListDetailView.swift:853-907). */
        fun of(
            content: ListDetailContent,
            collectedExpanded: Boolean,
            reordering: Boolean,
            passed: Set<UUID> = emptySet(),
            passedExpanded: Boolean = false,
            order: DetailOrder? = null,
        ): List<ListEntry> =
            buildList {
                content.filterEmpty?.let { add(FilterEmpty(it)) }
                val folded = if (reordering) emptySet() else passed
                // While rows are dragged they are all there, in their aisles.
                val detail = order.takeUnless { reordering }
                val shown = { item: ListItem -> detail?.shows(item) != false }
                if (detail?.isFiltering == true) add(ShowingSome)
                val sorted = detail?.runs(content.sections.flatMap { it.items }.filter { it.id !in folded && shown(it) })
                sorted?.forEachIndexed { run, (title, items) ->
                    add(RunTitle(run, title))
                    items.forEachIndexed { index, item -> add(Item(item, RowPosition.of(index, items.size))) }
                }
                for (all in if (sorted == null) content.sections else emptyList()) {
                    val section = all.copy(items = all.items.filter { it.id !in folded && shown(it) })
                    if (section.items.isEmpty()) continue
                    // The aisle's count leaves crossed-out rows out (iOS `CategorySectionHeader(count:)`, design §6).
                    add(SectionTitle(section.category, section.items.count { !it.isCrossedOut }))
                    if (reordering) {
                        add(Reorder(section))
                    } else {
                        section.items.forEachIndexed { index, item -> add(Item(item, RowPosition.of(index, section.items.size))) }
                    }
                }
                val past = content.sections.flatMap { it.items }.filter { it.id in folded && shown(it) }
                if (past.isNotEmpty()) {
                    add(PassedTitle(past.size))
                    if (passedExpanded) past.forEachIndexed { index, item -> add(Item(item, RowPosition.of(index, past.size))) }
                }
                val collected = content.collected.filter(shown)
                if (collected.isNotEmpty()) {
                    add(CollectedTitle(collected.size))
                    if (collectedExpanded) {
                        collected.forEachIndexed { index, item -> add(Item(item, RowPosition.of(index, collected.size))) }
                    }
                }
                add(BottomSpace)
            }
    }
}

/**
 * The list's content as its item rows read it, their own items apart: rows take this and their [RowLook], never the
 * screen's whole state or [ListDetailContent], nor the list itself (a tick moves on its `updatedAt`), so a toast, a
 * keystroke in Find a Place or the weather leaves them as they are, and an item that changes draws its own row again,
 * not the others. Made from the content, whose people list is never changed.
 */
@Immutable
internal data class RowsContent(
    /** The list's colour: the checkboxes. */
    val accentColorHex: String,
    /** A shared list: "Added 5 min ago", who collected it. */
    val isShared: Boolean,
    /** A to-do list's menu says "I'll Do It". */
    val listType: ListType,
    /** What the rows sit on ([rowsBackground]). */
    val background: Color,
    /** A view-only copy ([ListDetailContent.isReadOnly]): no ticking, swipes or writes from the menus. */
    val isReadOnly: Boolean,
    /** Everyone the menus give items to, the user first (the [ListDetailContent.roster]'s people). */
    val people: List<AssignablePerson>,
    val offersAssigning: Boolean,
    /** Open rows show the person button. */
    val showsControls: Boolean,
    val isReordering: Boolean,
    val crossOutGesture: CrossOutGesture,
    /** The item rules for this person: what the menus and swipes offer, and which ticks show as waiting (docs/groups/DESIGN.md D20, D32). */
    val rules: ItemRulesUi,
    /** The phone's language and 24-hour setting, read for the whole list rather than by each row. */
    val locale: Locale,
    val use24Hour: Boolean,
) {
    companion object {
        fun of(
            content: ListDetailContent,
            state: ListDetailState,
            background: Color,
            locale: Locale,
            use24Hour: Boolean,
        ): RowsContent =
            RowsContent(
                accentColorHex = content.list.accentColorHex,
                isShared = content.list.isSharedRemotely,
                listType = content.list.listType,
                background = background,
                isReadOnly = content.isReadOnly,
                people = content.roster.people,
                offersAssigning = content.roster.offersAssigning,
                showsControls = content.roster.showsControls,
                isReordering = state.isReordering,
                crossOutGesture = state.crossOutGesture,
                rules = state.itemRules,
                locale = locale,
                use24Hour = use24Hour,
            )
    }
}

/** What one item's row shows besides the item: read from the screen's state for that item alone. */
@Immutable
internal data class RowLook(
    /** The emoji the row shows, if any ([ItemEmoji.shown]). */
    val emoji: String?,
    /** Else the drawing for its name, if it has one. */
    val drawing: String?,
    /** Whose it is, if anyone's. */
    val assignee: AssignablePerson?,
    /** The camera badge. */
    val hasPhoto: Boolean,
    /** A collaborator just changed it: the glow. */
    val isNew: Boolean,
    /** Its link's cached favicon. */
    val linkIcon: LinkPreview.Icon?,
    /**
     * The list's minute ([rememberMinute]) for an open row whose words read the clock: its age on a shared list, its due
     * date ("Overdue" once passed). Each new minute draws it again, and it reads the time afresh; null for the others.
     */
    val minute: Instant?,
) {
    companion object {
        fun of(
            item: ListItem,
            content: ListDetailContent,
            state: ListDetailState,
            minute: Instant,
            pictures: ItemPictures,
        ): RowLook {
            val emoji = ItemEmoji.shown(item.emoji, item.name, state.rememberedEmoji)
            val picture = pictures.shown(emoji, item.name, item.category, content.list.listType)
            return RowLook(
                emoji = picture?.emoji,
                drawing = picture?.drawing,
                assignee = content.assignee(item),
                hasPhoto = item.id in state.itemIdsWithPhotos,
                isNew = item.id in state.recentlyChanged,
                linkIcon = item.link?.let { state.linkPreviews[it] }?.icon,
                minute = minute.takeIf { !item.isChecked && (content.list.isSharedRemotely || item.dueDate != null) },
            )
        }
    }
}

/**
 * The screen's clock ([LocalNow]) read at each new minute: what makes "Added 5 min. ago" and "Overdue" move on while
 * nothing else changes. A clock that stands still (the screenshots') never moves it. The wait stops while the screen
 * is stopped (and `delay` doesn't count deep sleep), so each start reads the clock again before waiting: a list left
 * open while the phone slept is right as soon as it shows (review 5), as CountdownPill does.
 */
@Composable
private fun rememberMinute(): Instant {
    val clock = LocalNow.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val first = remember(clock) { clock() }
    val minute by produceState(first, clock, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            value = clock()
            while (true) {
                delay(MINUTE_MILLIS - clock().toEpochMilli() % MINUTE_MILLIS)
                value = clock()
            }
        }
    }
    return minute
}

/**
 * The items (iOS `listContent`, ViewsListDetailView.swift:733-896): aisle sections in store order, each titled
 * with its count, then the collapsible Collected group, on a plain list. Rows are [ItemRow]s: tap the checkbox to
 * tick (confetti and a haptic), swipe right to collect or restore, long-press for a menu; in edit mode each aisle's
 * rows drag among themselves.
 */
@Composable
internal fun ItemsList(
    state: ListDetailState,
    content: ListDetailContent,
    entries: List<ListEntry>,
    actions: ListDetailActions,
    listState: LazyListState,
    onRequestClear: () -> Unit,
    modifier: Modifier = Modifier,
    onSomeoneElse: (ListItem) -> Unit = {},
    passedExpanded: Boolean = false,
    onTogglePassed: () -> Unit = {},
) {
    val locale = LocalConfiguration.current.locales[0]
    // Read as the list draws, so a change of the 24-hour setting shows with the screen's next change, as it did per row.
    val use24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val rowsContent = RowsContent.of(content, state, rowsBackground(content.list), locale, use24Hour)
    val minute = rememberMinute()
    val pictures = rememberItemPictures()
    // "Kept for later" offers moving each thing out, under its row (V2 A12).
    val smart = LocalListSmart.current
    val kept = smart?.kept?.takeIf { !content.isReadOnly && smart.extras.isKept(content.list) }
    // "Also in …" under a row whose item shows in another list too (V2 A12).
    val places by remember(smart) { smart?.extras?.placeLines() ?: flowOf(emptyMap()) }.collectAsState(emptyMap())
    val placeLines = places.mapValues { placeLine(it.value) }
    val rows = RowDetails(smart, smart?.detailRows(content.list.id).orEmpty(), state.currencyCode)
    CompositionLocalProvider(LocalPlaceLines provides placeLines, LocalRowDetails provides rows) {
        LazyColumn(modifier.fillMaxSize(), state = listState) {
            for (entry in entries) {
                item(entry.key, contentType = entry::class) {
                    val animated = Modifier.animateItem()
                    when (entry) {
                        is ListEntry.FilterEmpty -> FilterEmptyText(entry.kind)
                        is ListEntry.RunTitle -> TitleChrome(animated) { StyleSectionTitle(runTitle(entry.title)) }
                        ListEntry.ShowingSome ->
                            SomeHidden(animated) { smart?.setDetailFilter(content.list.id, null) }
                        is ListEntry.SectionTitle ->
                            TitleChrome(animated) { StyleSectionTitle(entry.category.displayName, detail = "${entry.count}") }
                        is ListEntry.Item -> {
                            val look = RowLook.of(entry.item, content, state, minute, pictures)
                            if (kept != null && !entry.item.isChecked) {
                                Column(animated) {
                                    ItemEntry(entry.item, entry.position, rowsContent, look, actions, onSomeoneElse)
                                    KeptMoveBar(content.list, entry.item, kept)
                                }
                            } else {
                                ItemEntry(entry.item, entry.position, rowsContent, look, actions, onSomeoneElse, animated)
                            }
                        }
                        is ListEntry.Reorder -> {
                            val viewport = remember(listState, entry.key) { ReorderViewport(listState, entry.key) }
                            val look = { item: ListItem -> RowLook.of(item, content, state, minute, pictures) }
                            ReorderableSection(entry.section, rowsContent, look, actions, viewport, animated)
                        }
                        is ListEntry.PassedTitle ->
                            TitleChrome(animated, touchable = true) { PassedHeader(entry.count, passedExpanded, onTogglePassed) }
                        is ListEntry.CollectedTitle ->
                            TitleChrome(animated, touchable = true) {
                                CollectedHeader(
                                    entry.count,
                                    state.isCollectedExpanded,
                                    onToggle = { actions.setCollectedExpanded(!state.isCollectedExpanded) },
                                    onClear = onRequestClear.takeIf { content.offersClearInCollected },
                                )
                            }
                        ListEntry.BottomSpace -> Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
    }
}

/** "Some items are hidden. Show All": the whole row is the button. */
@Composable
private fun SomeHidden(
    modifier: Modifier,
    onShowAll: () -> Unit,
) {
    val accent = ClearlistTheme.tokens.colors.accent
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = MinTouch)
            .clickable(role = Role.Button, onClick = onShowAll)
            .testTag("list-details-showing-some")
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("line.3.horizontal.decrease.circle", 14f, accent)
        BasicText(stringResource(R.string.details_some_hidden), style = appText(14f, accent, FontWeight.Medium))
    }
}

/** iOS `ListDetails.runs`' headings. */
@Composable
private fun runTitle(title: ListDetails.Title): String =
    when (title) {
        is ListDetails.Title.Status -> stringResource(detailStatus(title.status))
        ListDetails.Title.ByDate -> stringResource(R.string.detail_by_date_run)
        ListDetails.Title.NoDate -> stringResource(R.string.detail_no_date)
        is ListDetails.Title.Without -> stringResource(R.string.detail_without, title.name)
        is ListDetails.Title.Field -> listOfNotNull(title.name, title.unit, title.per?.let { "/ $it" }).joinToString(" ")
    }

private val LocalPlaceLines = compositionLocalOf<Map<UUID, String>> { emptyMap() }

private data class RowDetails(
    val smart: ListSmartEntry? = null,
    val chosen: List<String> = emptyList(),
    val currency: String = "",
)

private val LocalRowDetails = compositionLocalOf { RowDetails() }

/** The row's further line: the chosen details, then where else the item is (iOS `joinedDetailLine`). */
@Composable
private fun detailLine(
    item: ListItem,
    locale: Locale,
): String? {
    val rows = LocalRowDetails.current
    val priceName = stringResource(R.string.rows_price_name)
    val details =
        rows.smart
            ?.extras
            ?.rowFields(item, rows.chosen, priceName, rows.currency)
            .orEmpty()
            .map { "${it.label}: ${detailValue(it, locale)}" }
    return (details + listOfNotNull(LocalPlaceLines.current[item.id])).joinToString(" · ").ifEmpty { null }
}

/** iOS `ItemPlaces.Places.line`. */
@Composable
private fun placeLine(places: ListExtras.Places): String =
    places.keptIn?.let { stringResource(R.string.places_kept_in, it) }
        ?: stringResource(R.string.places_also_in, ListFormatter.getInstance(LocalConfiguration.current.locales[0]).format(places.alsoIn))

/**
 * A section title row (iOS `DetailTitleChrome`): 16 above, 4 below (Ledger 0), centred in a row at least 52 tall.
 * [touchable] leaves the space above and below to the content ([titlePadding]), whose buttons then take the row's height
 * to touch (M14a).
 */
@Composable
private fun TitleChrome(
    modifier: Modifier = Modifier,
    touchable: Boolean = false,
    content: @Composable () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val inset = tokens.metrics.listDetail.sectionTitleInset
    val vertical = if (touchable) PaddingValues(0.dp) else titlePadding()
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = LIST_ROW_MIN_HEIGHT)
            .padding(start = inset, end = inset)
            .padding(vertical),
        contentAlignment = Alignment.CenterStart,
    ) { content() }
}

/** A section title's space above and below, inside its row. */
@Composable
@ReadOnlyComposable
private fun titlePadding(): PaddingValues =
    PaddingValues(top = 16.dp, bottom = if (ClearlistTheme.tokens.style == ClearlistStyle.LEDGER) 0.dp else 4.dp)

/**
 * "COLLECTED 3 ⌄" and the red Clear (iOS `CollectedSectionHeader`, ViewsListDetailView.swift:2269-2314): tapping the
 * title opens or closes the group; Clear asks first ([onClear] null for viewers and templates).
 */
@Composable
internal fun CollectedHeader(
    count: Int,
    isExpanded: Boolean,
    onToggle: () -> Unit,
    onClear: (() -> Unit)?,
) {
    val tokens = ClearlistTheme.tokens
    val red = tokens.system.red
    val toggleLabel = stringResource(if (isExpanded) R.string.collected_hide else R.string.collected_show)
    val value = stringResource(R.string.collected_value, count)
    // The row's own space above and below the title is the toggle's to touch: 52 tall, not the title's 15 (M14a).
    val padding = titlePadding()
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier
                .weight(1f)
                .heightIn(min = LIST_ROW_MIN_HEIGHT)
                .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onToggle)
                .semantics(mergeDescendants = true) {
                    contentDescription = toggleLabel
                    stateDescription = value
                    // The group's title is this button's face, so the button is the heading TalkBack finds.
                    heading()
                }.padding(padding),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StyleSectionTitle(stringResource(R.string.collected_title), Modifier.weight(1f), detail = "$count", labelledByParent = true)
            Symbol(if (isExpanded) "chevron.up" else "chevron.down", 11f, tokens.colors.textSecondary)
        }
        if (onClear != null) {
            val label = pluralStringResource(R.plurals.collected_clear_label, count, count)
            // The pill drawn where it was, its target at least 48 dp (iOS: 44 pt), taking in the row's space above and below
            // it as the title's does: the first collected row, just below, would otherwise take Compose's reach. Destructive
            // by its colour, on no tint (red on the red tint was 3.1:1).
            Box(
                Modifier
                    .sizeIn(minWidth = MinTouch, minHeight = MinTouch)
                    .clickable(interactionSource = null, indication = ripple(bounded = false), role = Role.Button, onClick = onClear)
                    .semantics { contentDescription = label }
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                // The pill's word is its face; TalkBack reads the button's label once ("Clear 3 collected items").
                BasicText(
                    stringResource(R.string.collected_clear),
                    Modifier.semantics { hideFromAccessibility() }.padding(horizontal = 10.dp, vertical = 4.dp),
                    style = appText(12f, red, FontWeight.SemiBold),
                )
            }
        }
    }
}

/** "Everything is someone's." / "Nothing here yet. Items added now go to them." */
@Composable
private fun FilterEmptyText(kind: ListDetailContent.FilterEmpty) {
    BasicText(
        stringResource(if (kind == ListDetailContent.FilterEmpty.NOBODY) R.string.filter_empty_nobody else R.string.filter_empty_person),
        Modifier.fillMaxWidth().padding(vertical = 32.dp),
        style = AppFont.app(AppTextStyle.SUBHEADLINE).copy(color = ClearlistTheme.colors.textSecondary, textAlign = TextAlign.Center),
    )
}

/**
 * One item (iOS `itemRow`, ViewsListDetailView.swift:911-1020) in its row chrome: swipe right to collect or restore
 * (green or blue, a medium haptic), left to delete with the Undo toast (red, a warning haptic), long-press for View
 * Details (M7f), Collect or Uncollect, Who's Getting It (its own menu, as iOS's submenu) and Delete; an open
 * item's person button where items can be given out ([AssignButton]). A view-only copy offers none of them.
 */
@Composable
private fun ItemEntry(
    item: ListItem,
    position: RowPosition,
    content: RowsContent,
    look: RowLook,
    actions: ListDetailActions,
    onSomeoneElse: (ListItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = ClearlistTheme.tokens
    val system = tokens.system
    val haptics = rememberClearlistHaptics()
    val canEdit = !content.isReadOnly
    // The item rules (docs/groups/DESIGN.md D20, D32): what this person can't do isn't offered; the server decides again.
    val enforced = content.rules.enforced
    val actor = content.rules.actor
    val rules = content.rules.rules
    val pending = item.isTickPending || item.id in content.rules.optimisticPending
    val ticking = if (enforced) ItemRules.tick(item, actor, rules) else TickOutcome.ALLOWED
    val canTick =
        canEdit && !pending && if (item.isChecked) !enforced || ItemRules.canUntick(item, actor, rules) else ticking != TickOutcome.REFUSED
    val canRemove = !enforced || ItemRules.canRemove(item, actor, rules)
    val canReview = enforced && pending && item.isTickPending && ItemRules.canReview(actor) && actions.onReviewTicks != null
    val canWithdraw = enforced && ItemRules.canWithdraw(item, actor) && actions.onReviewTicks != null
    // Edit mode moves rows; the Collected group's rows don't swipe meanwhile either.
    val swipes = canEdit && !content.isReordering
    val collect = stringResource(if (item.isChecked) R.string.swipe_uncollect else R.string.swipe_collect)
    val toggle = {
        haptics(ClearlistHaptic.MEDIUM)
        actions.toggle(item.id)
    }
    val approveLabel = stringResource(PendingR.string.pending_approve)
    val rejectLabel = stringResource(PendingR.string.pending_reject)
    val withdrawLabel = stringResource(PendingR.string.pending_withdraw)
    val approve = { actions.onReviewTicks?.invoke(listOf(item.id), ReviewAction.CONFIRM) ?: Unit }
    val reject = { actions.onReviewTicks?.invoke(listOf(item.id), ReviewAction.REJECT) ?: Unit }
    val withdraw = { actions.onReviewTicks?.invoke(listOf(item.id), ReviewAction.WITHDRAW) ?: Unit }
    val leading =
        when {
            swipes && canReview -> listOf(SwipeAction(approveLabel, "checkmark.circle.fill", system.green, approve))
            swipes && canTick ->
                listOf(
                    SwipeAction(
                        collect,
                        if (item.isChecked) "arrow.uturn.backward" else "checkmark.circle.fill",
                        if (item.isChecked) system.blue else system.green,
                        toggle,
                    ),
                )
            else -> emptyList()
        }
    // Deleting goes at once, with the warning haptic and the Undo toast (iOS `deleteWithUndo`).
    val delete =
        actions.onDeleteItem?.takeIf { canEdit && canRemove }?.let { onDelete ->
            { if (onDelete(item)) haptics(ClearlistHaptic.WARNING) }
        }
    val deleteLabel = stringResource(R.string.swipe_delete)
    val trailing =
        if (swipes && canReview) {
            listOf(SwipeAction(rejectLabel, "xmark.circle.fill", system.red, reject))
        } else {
            delete?.takeIf { swipes }?.let { listOf(SwipeAction(deleteLabel, "trash", system.red, it)) }.orEmpty()
        }
    // Giving it out plays the light haptic (iOS `assign`).
    val assign: (AssignablePerson?) -> Unit = { person ->
        haptics(ClearlistHaptic.LIGHT)
        actions.assign(item.id, person)
    }
    val someoneElse = { onSomeoneElse(item) }
    // "Open Link" for a viewer too (iOS context menu and accessibility action, ViewsListDetailView.swift:871-875, :901-905).
    val context = LocalContext.current
    val openLinkLabel = stringResource(R.string.menu_open_link)
    val openLink = item.link?.takeIf { LinkUrl.displayHost(it) != null }?.let { link -> { context.openLink(link) } }
    // Cross Out / Restore: an editor's, on an unchecked item (iOS `canCrossOut`, ViewsListDetailView.swift:987-991, :951-955).
    val canCrossOut =
        canEdit &&
            !item.isChecked &&
            !pending &&
            (
                !enforced ||
                    if (item.isCrossedOut) ItemRules.canRestoreCrossOut(item, actor, rules) else ItemRules.canCrossOut(item, actor, rules)
            )
    val crossOut = {
        haptics(ClearlistHaptic.LIGHT)
        actions.toggleCrossOut(item.id)
    }
    val crossOutLabel = stringResource(if (item.isCrossedOut) R.string.menu_restore_crossed_out else R.string.menu_cross_out)
    val whosGettingIt = stringResource(R.string.menu_whos_getting_it)
    var assigning by remember { mutableStateOf(false) }
    val assignMenu =
        if (assigning &&
            canEdit &&
            content.offersAssigning
        ) {
            assignEntries(item, content, assign, someoneElse)
        } else {
            emptyList()
        }
    val menu =
        if (assignMenu.isNotEmpty()) {
            listOf(MenuEntry(whosGettingIt, "chevron.up") { assigning = false }) + assignMenu
        } else {
            buildList {
                actions.onOpenItem?.let { open -> add(MenuEntry(stringResource(R.string.menu_view_details), "info.circle") { open(item) }) }
                // Rename, right after View Details, on every item of a list that isn't view-only (ViewsListDetailView.swift:983-987).
                actions.onRenameItem?.takeIf { !content.isReadOnly }?.let { rename ->
                    add(MenuEntry(stringResource(R.string.menu_rename), "pencil") { rename(item) })
                }
                if (canWithdraw) add(MenuEntry(withdrawLabel, "arrow.uturn.backward", onClick = withdraw))
                if (canReview) {
                    add(MenuEntry(approveLabel, "checkmark.circle", onClick = approve))
                    add(MenuEntry(rejectLabel, "xmark.circle", onClick = reject))
                }
                if (canEdit && canTick) {
                    add(
                        MenuEntry(
                            stringResource(if (item.isChecked) R.string.menu_mark_uncollected else R.string.menu_mark_collected),
                            if (item.isChecked) "circle" else "checkmark.circle",
                            onClick = toggle,
                        ),
                    )
                }
                if (canCrossOut) {
                    add(MenuEntry(crossOutLabel, if (item.isCrossedOut) "arrow.uturn.backward" else "strikethrough", onClick = crossOut))
                }
                openLink?.let { open -> add(MenuEntry(openLinkLabel, "safari") { open() }) }
                if (canEdit && content.offersAssigning && !item.isCrossedOut) {
                    add(MenuEntry(whosGettingIt, "person.crop.circle") { assigning = true })
                }
                delete?.let { add(MenuEntry(deleteLabel, "trash", destructive = true, divided = true, onClick = it)) }
            }
        }
    var menuOpen by remember { mutableStateOf(false) }
    val open = actions.onOpenItem
    // Double Tap mode: only an unchecked item an editor can change, outside edit mode, waits for a second tap (iOS `usesDoubleTap`,
    // ViewsListDetailView.swift:1763); anything else opens at once.
    val doubleTapCrossesOut =
        open != null && canCrossOut && content.crossOutGesture == CrossOutGesture.DOUBLE_TAP && !content.isReordering
    // One block of TalkBack actions, Cross Out / Restore then Open Link (iOS `CrossOutRowAccessibility`).
    val accessibilityActions =
        buildList {
            if (canCrossOut) add(CustomAccessibilityAction(crossOutLabel) { true.also { crossOut() } })
            openLink?.let { open -> add(CustomAccessibilityAction(openLinkLabel) { true.also { open() } }) }
        }
    val crossedOutState = stringResource(DesignR.string.item_crossed_out).takeIf { item.isCrossedOut }
    Box(modifier) {
        SwipeActionsRow(
            Modifier.longPressMenu(menu.isNotEmpty()) { menuOpen = true },
            leading = leading,
            trailing = trailing,
            onClick = open?.let { { it(item) } },
            // VoiceOver reads the row as "Milk, details" (ViewsListDetailView.swift:948), its checkbox apart.
            contentDescription = open?.let { stringResource(R.string.row_details, item.name) },
            extraActions = accessibilityActions,
            onDoubleClick = crossOut.takeIf { doubleTapCrossesOut },
            stateDescription = crossedOutState,
        ) {
            RowChrome(position, content.background, look) {
                ItemRowFor(item, content, look, onToggle = { if (canEdit) actions.toggle(item.id) }, labelledByRow = open != null) {
                    if (canEdit &&
                        content.showsControls &&
                        !item.isChecked &&
                        !item.isCrossedOut
                    ) {
                        AssignButton(item, look.assignee, content, assign, someoneElse)
                    }
                }
            }
        }
        ContextMenu(
            menuOpen,
            onDismiss = {
                menuOpen = false
                assigning = false
            },
            entries = menu,
            closesOnPick = { entry -> entry.title != whosGettingIt },
        )
    }
}

/**
 * The design system's [ItemRow] for [item]: its emoji, amount, photo badge, second line, Compact's meta and the glow.
 * [labelledByRow]: the row around it reads "Milk, details" in place of its words.
 */
@Composable
internal fun ItemRowFor(
    item: ListItem,
    content: RowsContent,
    look: RowLook,
    onToggle: () -> Unit,
    labelledByRow: Boolean = false,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val style = ClearlistTheme.style
    val now = LocalNow.current()
    val assignee = look.assignee
    val locale = content.locale
    val zone = LocalZone.current()
    val due = item.dueDate
    // "Added 5 min ago" shows only on a shared list (ItemSecondLine), so only a shared list's rows format it.
    val addedText =
        if (content.isShared) {
            val relative =
                DateUtils
                    .getRelativeTimeSpanString(
                        item.createdAt.toEpochMilli(),
                        now.toEpochMilli(),
                        DateUtils.MINUTE_IN_MILLIS,
                        DateUtils.FORMAT_ABBREV_RELATIVE,
                    ).toString()
            ItemAttribution.addedText(relative, item.addedBy, isShared = true)
        } else {
            null
        }
    val context = LocalContext.current
    val link = item.link
    val host = link?.let(LinkUrl::displayHost)
    val iconSource = look.linkIcon
    // The page's cached favicon, decoded off the main thread at 14 dp and kept in LinkIcons; a row never touches the network for it.
    val icon = rememberLinkIcon(iconSource?.base64, 14) { iconSource?.bytes() }
    // A tick waiting for an admin shows as a dashed ring with a clock and "Waiting for approval · name" (docs/groups/DESIGN.md D33).
    val pending = item.isTickPending || item.id in content.rules.optimisticPending
    val waiting =
        if (pending) {
            item.tickPendingName?.takeIf { it.isNotBlank() }?.let { stringResource(PendingR.string.pending_waiting_by, it) }
                ?: stringResource(PendingR.string.pending_waiting)
        } else {
            null
        }
    ItemRow(
        name = item.name,
        isChecked = item.isChecked && !pending,
        listColorHex = content.accentColorHex,
        onToggle = onToggle,
        isPending = pending,
        emoji = look.emoji,
        drawing = look.drawing,
        quantityText = QuantityFormat.text(item.quantity, item.unit, locale),
        hasPhoto = look.hasPhoto,
        secondLine =
            waiting?.let { ItemSecondLine.Waiting(it) } ?: ItemSecondLine.of(
                style,
                item.isChecked,
                assignee = assignee,
                dueText = due?.let { DueText.text(it, now, zone, locale, content.use24Hour) },
                isOverdue = due != null && due < now,
                notes = item.notes,
                recipeSource = item.recipeSource,
                checkedBy = item.checkedBy,
                isShared = content.isShared,
                addedText = addedText,
                isCrossedOut = item.isCrossedOut,
                crossedOutBy = item.crossedOutBy,
            ),
        compactMeta = ItemRowText.compactMeta(content.isShared, item.isChecked, item.addedBy, item.createdAt, now),
        isMine = assignee?.isMe == true,
        isCrossedOut = item.isCrossedOut,
        isNewFromCollaborator = look.isNew,
        labelledByRow = labelledByRow,
        link = if (link != null && host != null) ItemLinkChip(host, icon) { context.openLink(link) } else null,
        assignControl = trailing,
        detail = detailLine(item, locale),
    )
}

/**
 * An item row's insets, background and separators (iOS `DetailRowChrome`, ViewsListDetailView.swift:2283-2313):
 * hairlines in Native, Ledger and Tint from the name to the trailing edge, a card per section in Soft with 1 dp lines
 * across, none in Compact. The background keeps a swiped row's buttons behind it.
 */
@Composable
internal fun RowChrome(
    position: RowPosition,
    /** What the rows sit on ([rowsBackground]). */
    background: Color,
    /** The separator starts after the row's picture. */
    look: RowLook,
    row: @Composable () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val metrics = tokens.metrics
    val side = metrics.listDetail.rowSideInset
    val separator = colors.separator
    val card = metrics.listDetail.groupedCardInset
    if (card != null) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = card)
                .background(colors.surface, position.shape(metrics.cardRadius))
                .padding(horizontal = side - card)
                .drawBehind {
                    if (position.hasRowBelow) drawRect(separator, Offset(0f, size.height - 1.dp.toPx()), size.copy(height = 1.dp.toPx()))
                },
        ) { row() }
        return
    }
    // The separator starts where the name does: after the checkbox, and the picture if one shows (a wide emoji is its own width).
    val measurer = rememberTextMeasurer()
    val emojiStyle = AppFont.app(metrics.itemRow.pictureSize * 0.8f)
    val pictureSize =
        with(LocalDensity.current) {
            metrics.itemRow.pictureSize.sp
                .toPx()
        }
    val pictureWidth =
        look.emoji?.let {
            maxOf(
                pictureSize,
                measurer
                    .measure(it, emojiStyle)
                    .size.width
                    .toFloat(),
            )
        }
            ?: pictureSize.takeIf { look.drawing != null }
    Box(
        Modifier
            .fillMaxWidth()
            .background(background)
            .padding(horizontal = side)
            .drawBehind {
                if (metrics.listDetail.rowSeparators && position.hasRowBelow) {
                    val gap = metrics.itemRow.spacing.toPx()
                    val start = metrics.checkbox.hitWidth.toPx() + gap + (pictureWidth?.let { it + gap } ?: 0f)
                    val hairline = HAIRLINE.toPx()
                    drawRect(separator, Offset(start, size.height - hairline), size.copy(width = size.width - start, height = hairline))
                }
            },
    ) { row() }
}

/**
 * An aisle in edit mode (iOS `.onMove` in `EditMode.active`): its rows with a grip at the trailing edge; dragging
 * one moves it among the aisle's others, scrolling the list ([viewport]) near its top or bottom edge, and dropping it
 * reorders the aisle ([ListDetailActions.reorder] with the ids as shown, as iOS's `ListViewSafety.reorder` takes
 * them). TalkBack offers Move Up and Move Down on each grip.
 */
@Composable
private fun ReorderableSection(
    section: ItemSection,
    content: RowsContent,
    look: (ListItem) -> RowLook,
    actions: ListDetailActions,
    viewport: ReorderViewport,
    modifier: Modifier = Modifier,
) {
    ReorderColumn(
        ids = section.items.map { it.id },
        onMove = { shown, from, to -> actions.reorder(section.category, shown, from, to) },
        modifier = modifier,
        viewport = viewport,
    ) { index, position, handle ->
        val item = section.items[index]
        val rowLook = look(item)
        RowChrome(RowPosition.of(position, section.items.size), content.background, rowLook) {
            ItemRowFor(item, content, rowLook, onToggle = { actions.toggle(item.id) }) { handle(item.name) }
        }
    }
}

/**
 * The empty list (iOS `emptyState`, ViewsListDetailView.swift:802-829): the list kind's symbol bobbing, "Your list is
 * empty", "Tap below to start adding items" and an arrow down to the add bar, which a view-only copy has neither of.
 */
@Composable
internal fun EmptyState(
    content: ListDetailContent,
    modifier: Modifier = Modifier,
    animate: Boolean = true,
) {
    val colors = ClearlistTheme.colors
    val accent = listAccent(content.list)
    val bob =
        if (animate) {
            val transition = rememberInfiniteTransition(label = "empty list")
            transition.animateFloat(
                0f,
                -8f,
                infiniteRepeatable(tween(ClearlistDurations.EMPTY_LIST_BOB, easing = ClearlistEasing.EaseInOut), RepeatMode.Reverse),
                label = "bob",
            )
        } else {
            null
        }
    // Where the whole message doesn't fit (a short screen with the keyboard up), it scrolls; where it fits, the
    // spacers share the height as before (iOS `ViewThatFits`, ViewsListDetailView.swift:486).
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Symbol(
                ListIcon.symbol(content.list.emoji, content.list.listType),
                56f,
                accent,
                Modifier.graphicsLayer { translationY = (bob?.value ?: 0f) * density },
            )
            BasicText(stringResource(R.string.empty_title), style = appText(22f, colors.text, FontWeight.Bold))
            // A view-only member has no add bar below to point at.
            if (!content.isReadOnly) {
                BasicText(
                    stringResource(R.string.empty_message),
                    style = appText(15f, colors.textSecondary).copy(textAlign = TextAlign.Center),
                )
                Symbol("arrow.down", 22f, accent)
            }
        }
        Spacer(Modifier.weight(2f))
    }
}

/**
 * iOS 26's minimum plain-list row height, which section titles take (measured on the references: the Groceries
 * capture's "DAIRY & EGGS", Milk and "COLLECTED" rows sit 52 pt apart).
 */
internal val LIST_ROW_MIN_HEIGHT = 52.dp

/** UIKit's separator: one pixel at 3×. */
private val HAIRLINE = (1f / 3f).dp

private const val MINUTE_MILLIS = 60_000L

/** What has passed or expired today. Worked out; nothing about an item is changed (iOS `ItemReminders.passed`). */
internal fun passedItems(
    content: ListDetailContent,
    /** A plain row's item's details ([ListExtras.keptFacts]). */
    kept: Map<UUID, String>,
): Set<UUID> {
    val now = Instant.now().epochSecond
    val zone = ZoneId.systemDefault()
    return content.sections
        .flatMap { it.items }
        .filter { item ->
            val facts = (ItemFacts.read(kept[item.id] ?: item.factsJson) as? ItemFacts.Reading.Facts)?.facts
            facts != null && ItemDates.state(facts, now, zone).state != "open"
        }.mapTo(HashSet()) { it.id }
}

@Composable
private fun PassedHeader(
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val state = stringResource(if (expanded) R.string.passed_expanded else R.string.passed_collapsed)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clickable(role = Role.Button, onClick = onToggle)
            .testTag("list-passed")
            .semantics(mergeDescendants = true) { stateDescription = state },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StyleSectionTitle(stringResource(R.string.passed_title, count))
        Symbol(if (expanded) "chevron.down" else "chevron.forward", 13f, ClearlistTheme.colors.textSecondary)
    }
}

/** The list's items as the chosen detail orders and narrows them (V2 A12). */
internal class DetailOrder(
    private val facts: (ListItem) -> ItemFacts,
    private val choice: ListDetailChoice,
    private val filter: ListDetailFilter?,
    private val today: Int,
) {
    val isFiltering: Boolean get() = filter != null

    fun shows(item: ListItem): Boolean = filter == null || ListDetails.matches(facts(item), filter, today)

    /** The runs of [items]; null in the list's own order. */
    fun runs(items: List<ListItem>): List<Pair<ListDetails.Title, List<ListItem>>>? {
        val sort = choice.sort ?: return null
        return ListDetails.runs(items.map(facts), sort, choice.descending).map { run -> run.title to run.items.map { items[it] } }
    }
}

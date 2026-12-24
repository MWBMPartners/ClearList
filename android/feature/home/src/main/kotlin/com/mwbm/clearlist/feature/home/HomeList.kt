package com.mwbm.clearlist.feature.home

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.Rgb
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.ListMarker
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.SwipeAction
import com.mwbm.clearlist.core.designsystem.component.SwipeActionsRow
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.designsystem.motion.ClearlistDurations
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import com.mwbm.clearlist.core.featureslogic.InsightsSearch
import com.mwbm.clearlist.core.featureslogic.ItemMatch
import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/** The prompts a row's actions open (the screen shows them): the archive reason, Rename List, Clear Collected, Start List. */
internal interface HomeRequests {
    fun archive(list: ClearList)

    fun rename(list: ClearList)

    fun clearCollected(list: ClearList)

    fun startFromTemplate(template: ClearList)

    fun moveToGroup(list: ClearList)

    fun removeFromGroup(list: ClearList)
}

/**
 * The lists (ViewsHomeView.swift `listContent`): the style's header (not while searching), Pinned, Lists ("All Lists" in
 * Soft), Templates and the search's "Items in Lists", each titled the style's way, then breathing room above the
 * bottom bar. [appeared] remembers which rows have played their entrance, by list id. [topCards] are the cards above the
 * lists when they scroll with them (large text), hidden while searching.
 */
@Composable
internal fun HomeListContent(
    state: HomeState,
    actions: HomeActions,
    appeared: SnapshotStateMap<UUID, Boolean>,
    requests: HomeRequests,
    quickAdd: QuickAddState,
    modifier: Modifier = Modifier,
    topCards: (@Composable () -> Unit)? = null,
) {
    val style = ClearlistTheme.style
    val sections = state.content.sections
    val tidied = state.tidied
    val pinned = tidied?.pinned ?: sections.pinned
    val regular = tidied?.regular ?: sections.regular
    val quiet = tidied?.quiet.orEmpty()
    var showsQuiet by rememberSaveable { mutableStateOf(false) }
    val searching = state.query.isNotEmpty()
    val pinnedTitle = stringResource(R.string.home_section_pinned)
    val listsTitle = stringResource(if (style == ClearlistStyle.SOFT) R.string.home_section_all_lists else R.string.home_section_lists)
    val templatesTitle = stringResource(R.string.home_section_templates)
    val matchesTitle = stringResource(R.string.home_section_item_matches)
    val openDetail = stringResource(R.string.home_open_count, state.content.openTotals.remaining)
    // Only Compact highlights the quick-add target.
    val highlighted = if (style == ClearlistStyle.COMPACT) quickAdd.target?.id else null
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(top = listTopPadding(style), bottom = 16.dp)) {
        if (!searching && topCards != null) item(key = "top-cards", contentType = "top-cards") { Column { topCards() } }
        if (!searching) item(key = "header", contentType = "header") { HomeHeader(state.content.openTotals, state.now, quickAdd) }

        state.suggestion?.let { suggestion ->
            item(key = "folder-suggestion", contentType = "suggestion") { FolderSuggestionCard(suggestion, tidied!!.entries, actions) }
        }
        if (tidied != null && tidied.filters.isNotEmpty()) {
            item(key = "filters", contentType = "filters") { ListFilterRow(tidied.filters, tidied.filter, actions.onChooseFilter) }
        }

        if (findsInsights(state.query, actions)) {
            item(key = "search-insights", contentType = "insights") { InsightsSearchRow(sideInset(style), actions.onShowInsights!!) }
        }

        if (pinned.isNotEmpty()) {
            sectionTitle("pinned", pinnedTitle, style, detail = openDetail.takeIf { style == ClearlistStyle.COMPACT && !searching })
            if (style == ClearlistStyle.SOFT) {
                item(key = "pinned-grid", contentType = "grid") { SoftPinnedGrid(pinned, state, actions, requests) }
            } else {
                rows("pinned", pinned, state, actions, appeared, requests, highlighted, positionOffset = 0)
            }
        }
        if (regular.isNotEmpty() || style == ClearlistStyle.COMPACT) {
            // Native titles Lists only under pinned lists.
            if (pinned.isNotEmpty() || style != ClearlistStyle.NATIVE) sectionTitle("lists", listsTitle, style)
            rows(
                "lists",
                regular,
                state,
                actions,
                appeared,
                requests,
                highlighted,
                positionOffset = pinned.size,
            )
            if (style == ClearlistStyle.COMPACT && !searching) {
                item(key = "compact-new-list", contentType = "new-list") { CompactNewListRow(actions.onNewList) }
            }
        }
        if (quiet.isNotEmpty()) {
            item(key = "quiet", contentType = "quiet") { QuietListsButton(quiet.size, showsQuiet) { showsQuiet = !showsQuiet } }
            if (showsQuiet) rows("quiet", quiet, state, actions, appeared, requests, highlighted, positionOffset = 0)
        }
        if (sections.templates.isNotEmpty()) {
            sectionTitle("templates", templatesTitle, style)
            itemsIndexed(sections.templates, key = {
                _,
                it,
                ->
                "template-${it.key}"
            }, contentType = { _, _ -> "template" }) { index, template ->
                TemplateRow(template, index, sections.templates.size, state, actions, requests)
            }
        }
        if (sections.itemMatches.isNotEmpty()) {
            sectionTitle("matches", matchesTitle, style)
            itemsIndexed(sections.itemMatches, key = {
                _,
                it,
                ->
                "match-${it.list.key}"
            }, contentType = { _, _ -> "match" }) { index, match ->
                ItemMatchRow(match, index, sections.itemMatches.size, actions)
            }
        }
    }
}

/** Whether this search is looking for Insights (iOS `findsInsights`). */
internal fun findsInsights(
    query: String,
    actions: HomeActions,
): Boolean = actions.onShowInsights != null && InsightsSearch.matches(query)

/** The row a search for Insights finds (iOS `search-insights`). */
@Composable
private fun InsightsSearchRow(
    side: Dp,
    onOpen: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Row(
        Modifier
            .padding(horizontal = side, vertical = 6.dp)
            .fillMaxWidth()
            .styledCard()
            .clickable(role = Role.Button, onClick = onOpen)
            .testTag("search-insights")
            .heightIn(min = 48.dp)
            .padding(horizontal = 14.dp)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("chart.bar", 16f, colors.accent)
        BasicText(stringResource(R.string.home_search_insights), style = appText(16f, colors.text, FontWeight.Medium))
    }
}

/** How far rows sit from the screen's edges (iOS `HomeView.sideInset`). */
internal fun sideInset(style: ClearlistStyle): Dp =
    when (style) {
        ClearlistStyle.NATIVE, ClearlistStyle.TINT -> 16.dp
        ClearlistStyle.LEDGER -> 24.dp
        ClearlistStyle.SOFT -> 20.dp
        ClearlistStyle.COMPACT -> 8.dp
    }

/** The space a list leaves above its first row: an inset-grouped list's top margin, a plain list's (measured on iOS 26). */
private fun listTopPadding(style: ClearlistStyle): Dp = if (style == ClearlistStyle.NATIVE) 15.dp else 14.dp

/**
 * iOS 26's least height for a list row, measured on the Lists screen (Compact's 48 pt rows sit 52 apart): shorter rows
 * (section titles, Compact's rows) are padded to it, their content centred.
 */
internal val LIST_ROW_MIN_HEIGHT: Dp = 52.dp

/**
 * A section's title (ViewsHomeView.swift:1006-1034): a grouped-list header in Native, an ordinary first row elsewhere
 * (Ledger 20 above, the others 14 above and 6 below; Compact's 12 further in). Tint's Pinned and Lists go untitled.
 */
private fun LazyListScope.sectionTitle(
    key: String,
    title: String,
    style: ClearlistStyle,
    detail: String? = null,
) {
    if (style == ClearlistStyle.TINT && (key == "pinned" || key == "lists")) return
    item(key = "title-$key", contentType = "title") {
        val side = sideInset(style) + if (style == ClearlistStyle.COMPACT) 12.dp else 0.dp
        when (style) {
            ClearlistStyle.NATIVE ->
                StyleSectionTitle(
                    title,
                    Modifier.padding(start = 32.dp, end = 32.dp, top = 28.dp, bottom = 9.dp),
                    detail,
                )
            else ->
                Box(Modifier.fillMaxWidth().heightIn(min = LIST_ROW_MIN_HEIGHT), contentAlignment = Alignment.CenterStart) {
                    val vertical =
                        if (style == ClearlistStyle.LEDGER) Modifier.padding(top = 20.dp) else Modifier.padding(top = 14.dp, bottom = 6.dp)
                    StyleSectionTitle(title, Modifier.padding(horizontal = side).then(vertical), detail)
                }
        }
    }
}

private fun LazyListScope.rows(
    key: String,
    lists: List<ClearList>,
    state: HomeState,
    actions: HomeActions,
    appeared: SnapshotStateMap<UUID, Boolean>,
    requests: HomeRequests,
    highlighted: UUID?,
    positionOffset: Int,
) {
    itemsIndexed(lists, key = { _, it -> "$key-${it.key}" }, contentType = { _, _ -> "list" }) { index, list ->
        ListRow(list, index, lists.size, positionOffset + index, state, actions, appeared, requests, list.id == highlighted)
    }
}

/** Where a row sits in a group drawn as one card (iOS `RowPosition`): its top corners round first, its bottom ones last. */
internal fun rowShape(
    index: Int,
    count: Int,
    radius: Dp,
): Shape {
    val top = if (index == 0) radius else 0.dp
    val bottom = if (index == count - 1) radius else 0.dp
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

/** iOS 26's inset-grouped cell corner, measured on the Lists screen (circular here; iOS's is continuous). */
private val GROUPED_RADIUS = 22.dp

/**
 * A row's insets, background and separator in each style (iOS `HomeRowChrome`, ViewsHomeView.swift):
 * Native a grouped card's surface with an inset separator; Ledger a hairline across the content; Tint 5 above and
 * below; Soft the grouped card's surface; Compact bare. Returns the outer padding, the swiped part's shape and fill,
 * and what to draw between rows.
 */
internal class RowChrome(
    val outer: Modifier,
    val shape: Shape,
    val fill: Color,
    /** The separator under the row: its start and end insets, or none. */
    val separator: Pair<Dp, Dp>?,
    val separatorColor: Color,
)

@Composable
internal fun rowChrome(
    index: Int,
    count: Int,
    markerWidth: Dp,
): RowChrome {
    val tokens = ClearlistTheme.tokens
    val style = tokens.style
    val side = sideInset(style)
    val last = index == count - 1
    return when (style) {
        ClearlistStyle.NATIVE ->
            RowChrome(
                Modifier.padding(horizontal = side),
                rowShape(index, count, GROUPED_RADIUS),
                tokens.colors.surface,
                (16.dp + markerWidth + 12.dp to 16.dp).takeIf { !last },
                tokens.colors.separator,
            )
        ClearlistStyle.LEDGER ->
            RowChrome(
                Modifier.padding(horizontal = side),
                RectangleShape,
                Color.Transparent,
                (0.dp to 0.dp).takeIf { !last },
                tokens.colors.separator,
            )
        ClearlistStyle.TINT ->
            RowChrome(
                Modifier.padding(horizontal = side, vertical = 5.dp),
                RoundedCornerShape(tokens.metrics.cardRadius),
                Color.Transparent,
                null,
                tokens.colors.separator,
            )
        ClearlistStyle.SOFT ->
            RowChrome(
                Modifier.padding(horizontal = side),
                rowShape(index, count, tokens.metrics.cardRadius),
                tokens.colors.surface,
                null,
                tokens.colors.separator,
            )
        ClearlistStyle.COMPACT ->
            RowChrome(
                Modifier.padding(horizontal = side),
                RoundedCornerShape(tokens.metrics.cardRadius),
                Color.Transparent,
                null,
                tokens.colors.separator,
            )
    }
}

/** A row's inner insets inside its chrome (Native's grouped-cell margins; the other rows pad themselves). */
internal fun Modifier.innerPadding(style: ClearlistStyle): Modifier =
    if (style ==
        ClearlistStyle.NATIVE
    ) {
        padding(horizontal = 16.dp)
    } else {
        this
    }

/**
 * A list's row (ViewsHomeView.swift:1169-1245): opens the list (`list-{name}`), fades and rises into place once
 * (staggered by its place on screen), shrinks while pressed, and offers its actions: swipe right for Pin and Lock,
 * left for Delete (with Undo) and Archive (never on a permanent list), a long press for the menu.
 */
@Composable
internal fun ListRow(
    list: ClearList,
    index: Int,
    count: Int,
    position: Int,
    state: HomeState,
    actions: HomeActions,
    appeared: SnapshotStateMap<UUID, Boolean>,
    requests: HomeRequests,
    isHighlighted: Boolean,
) {
    val style = ClearlistTheme.style
    var menuOpen by remember { mutableStateOf(false) }
    val system = ClearlistTheme.tokens.system
    val source = remember { MutableInteractionSource() }
    val chrome = rowChrome(index, count, markerWidth = 30.dp)
    val leading =
        buildList {
            add(
                if (list.isPinned) {
                    SwipeAction(stringResource(R.string.home_unpin), "pin.slash.fill", system.gray) { actions.onTogglePin(list) }
                } else {
                    SwipeAction(stringResource(R.string.home_pin), "pin.fill", system.orange) { actions.onTogglePin(list) }
                },
            )
            if (!list.isSharedViewer) {
                add(
                    SwipeAction(
                        stringResource(if (list.isPermanent) R.string.home_remove_permanent else R.string.home_make_permanent),
                        if (list.isPermanent) "lock.open.fill" else "lock.fill",
                        system.teal,
                    ) { actions.onTogglePermanent(list) },
                )
            }
        }
    val trailing =
        if (list.isPermanent) {
            emptyList()
        } else {
            listOf(
                SwipeAction(stringResource(R.string.home_delete), "trash", system.red) { actions.onDelete(list) },
                SwipeAction(stringResource(R.string.home_archive), "archivebox", ARCHIVE_GREY) { requests.archive(list) },
            )
        }
    Entrance(list.id, position, appeared) { entrance ->
        Box(chrome.outer.then(entrance)) {
            SwipeActionsRow(
                Modifier
                    .clip(chrome.shape)
                    .testTag(listTag(list.name)),
                leading = leading,
                trailing = trailing,
                onClick = { actions.onOpenList(list) },
                onLongClick = { menuOpen = true },
                interactionSource = source,
            ) {
                Box(
                    Modifier
                        .background(chrome.fill, chrome.shape)
                        .separator(chrome)
                        .then(if (style == ClearlistStyle.COMPACT) Modifier.heightIn(min = LIST_ROW_MIN_HEIGHT) else Modifier),
                    contentAlignment = Alignment.Center,
                ) {
                    HomeListRow(
                        state.summary(list),
                        state.now,
                        Modifier.cardPress(source).innerPadding(style),
                        isHighlighted = isHighlighted,
                        showsDivider = style == ClearlistStyle.SOFT && index < count - 1,
                    )
                }
            }
            ListMenu(menuOpen, { menuOpen = false }, list, state, actions, requests)
        }
    }
}

/** Draws the chrome's separator along the row's foot. */
internal fun Modifier.separator(chrome: RowChrome): Modifier {
    val (start, end) = chrome.separator ?: return this
    return drawBehind {
        val y = size.height - 0.5.dp.toPx()
        drawLine(chrome.separatorColor, Offset(start.toPx(), y), Offset(size.width - end.toPx(), y), strokeWidth = 1.dp.toPx())
    }
}

/**
 * The entrance (ViewsHomeView.swift:1192-1201): a row first shown fades in and rises 16 pt on the row-entrance spring,
 * `min(position, 6) × 0.055 s` after appearing; once per list, so scrolling back or a re-sort doesn't replay it.
 */
@Composable
private fun Entrance(
    id: UUID,
    position: Int,
    appeared: SnapshotStateMap<UUID, Boolean>,
    content: @Composable (Modifier) -> Unit,
) {
    val seen = appeared[id] == true
    val progress = remember(id) { Animatable(if (seen) 1f else 0f) }
    LaunchedEffect(id) {
        if (appeared[id] == true) return@LaunchedEffect
        appeared[id] = true
        delay(minOf(position, ClearlistDurations.ROW_ENTRANCE_MAX_STEPS).toLong() * ClearlistDurations.ROW_ENTRANCE_STAGGER)
        launch { progress.animateTo(1f, ClearlistMotion.rowEntrance()) }
    }
    content(
        Modifier.graphicsLayer {
            val p = progress.value
            alpha = p.coerceIn(0f, 1f)
            translationY = (1f - p) * 16.dp.toPx()
        },
    )
}

/** Soft's pinned lists: cards two to a row, 12 apart (long-press for the list's actions; no swipe, as on iOS). */
@Composable
private fun SoftPinnedGrid(
    pinned: List<ClearList>,
    state: HomeState,
    actions: HomeActions,
    requests: HomeRequests,
) {
    Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (pair in pinned.chunked(2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (list in pair) {
                    val source = remember(list.id) { MutableInteractionSource() }
                    var menuOpen by remember(list.id) { mutableStateOf(false) }
                    Box(Modifier.weight(1f)) {
                        Box(
                            Modifier
                                .testTag(listTag(list.name))
                                .combinedClickable(
                                    interactionSource = source,
                                    indication = null,
                                    role = Role.Button,
                                    onLongClick = { menuOpen = true },
                                    onClick = { actions.onOpenList(list) },
                                ),
                        ) { HomeListRow(state.summary(list), state.now, Modifier.cardPress(source), asCard = true) }
                        ListMenu(menuOpen, { menuOpen = false }, list, state, actions, requests)
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** Compact's New list at the foot of its lists (ViewsHomeView.swift:1075-1090), `new-list`. */
@Composable
private fun CompactNewListRow(onNewList: () -> Unit) {
    val colors = ClearlistTheme.colors
    Row(
        Modifier
            .padding(horizontal = 8.dp)
            .fillMaxWidth()
            .heightIn(min = LIST_ROW_MIN_HEIGHT)
            .testTag(NEW_LIST_TAG)
            .clickable(role = Role.Button, onClick = onNewList)
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(LABEL_TITLE_GAP),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(LABEL_ICON_WIDTH), contentAlignment = Alignment.Center) { Symbol("plus", 17f, colors.textTertiary) }
        BasicText(stringResource(R.string.new_list_label), style = appText(15f, colors.textTertiary, FontWeight.SemiBold))
    }
}

/**
 * A template (ViewsHomeView.swift:1313-1392): its marker, name and item count, and "+ Use" (the list's ink on its
 * wash; Ledger's text on the field). Tapping starts a list from it; swipe left deletes it with Undo; a long press
 * offers its menu. TalkBack reads "Start a list from {name}".
 */
@Composable
private fun TemplateRow(
    template: ClearList,
    index: Int,
    count: Int,
    state: HomeState,
    actions: HomeActions,
    requests: HomeRequests,
) {
    val tokens = ClearlistTheme.tokens
    val style = tokens.style
    val colors = tokens.listColors(template.accentColorHex)
    var menuOpen by remember { mutableStateOf(false) }
    val chrome = rowChrome(index, count, markerWidth = if (style == ClearlistStyle.NATIVE) 34.dp else 0.dp)
    val source = remember { MutableInteractionSource() }
    val total = state.content.stats(template).totalCount
    val label = stringResource(R.string.home_start_from_template_label, template.name)
    Box(chrome.outer) {
        SwipeActionsRow(
            Modifier
                .clip(chrome.shape)
                .semantics { contentDescription = label },
            trailing = listOf(SwipeAction(stringResource(R.string.home_delete), "trash", tokens.system.red) { actions.onDelete(template) }),
            onClick = { requests.startFromTemplate(template) },
            onLongClick = { menuOpen = true },
            interactionSource = source,
        ) {
            Box(Modifier.background(chrome.fill, chrome.shape).separator(chrome)) {
                Row(
                    Modifier
                        .cardPress(source)
                        .innerPadding(style)
                        .fillMaxWidth()
                        .padding(vertical = 10.dp)
                        .padding(horizontal = if (style == ClearlistStyle.NATIVE || style == ClearlistStyle.LEDGER) 0.dp else 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ListMarker(template.accentColorHex, template.emoji, template.listType, size = 34.dp)
                    Column(Modifier.weight(1f).padding(end = 20.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        BasicText(
                            template.name,
                            style = appText(15f, tokens.colors.text, FontWeight.SemiBold),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        BasicText(
                            pluralStringResource(R.plurals.home_items, total, total),
                            style = appText(12f, tokens.colors.textSecondary),
                        )
                    }
                    val ledger = style == ClearlistStyle.LEDGER
                    val ink = if (ledger) tokens.colors.text else colors.ink
                    Row(
                        Modifier
                            .background(if (ledger) tokens.colors.field else colors.wash, StyleMetrics.Capsule)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Symbol("plus", 12f, ink)
                        BasicText(stringResource(R.string.home_start_list), style = appText(12f, ink, FontWeight.SemiBold))
                    }
                }
            }
        }
        TemplateMenu(menuOpen, { menuOpen = false }, template, actions, requests)
    }
}

/**
 * A list holding items that match the search when its name doesn't (ViewsHomeView.swift:1097-1149): its marker and
 * name, up to three matching items as capsules on the list's wash, then "+N"; opens the list (`list-{name}`).
 */
@Composable
private fun ItemMatchRow(
    match: ItemMatch,
    index: Int,
    count: Int,
    actions: HomeActions,
) {
    val tokens = ClearlistTheme.tokens
    val style = tokens.style
    val list = match.list
    val colors = tokens.listColors(list.accentColorHex)
    val chrome = rowChrome(index, count, markerWidth = if (style == ClearlistStyle.NATIVE) 34.dp else 0.dp)
    val source = remember { MutableInteractionSource() }
    Box(
        chrome.outer
            .clip(chrome.shape)
            .background(chrome.fill, chrome.shape)
            .separator(chrome)
            .testTag(listTag(list.name))
            .clickable(source, indication = null, role = Role.Button) { actions.onOpenList(list) },
    ) {
        Row(
            Modifier
                .cardPress(source)
                .innerPadding(style)
                .fillMaxWidth()
                .padding(vertical = 10.dp)
                .padding(horizontal = if (style == ClearlistStyle.NATIVE || style == ClearlistStyle.LEDGER) 0.dp else 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ListMarker(list.accentColorHex, list.emoji, list.listType, size = 34.dp)
            Column(Modifier.weight(1f).padding(end = 20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                // Two lines for a name of several words, as the list's own row (HomeListRow's Name).
                BasicText(
                    list.name,
                    style = appText(14f, tokens.colors.textSecondary, FontWeight.SemiBold),
                    maxLines = if (list.name.trim().any { it.isWhitespace() }) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    for (item in match.shownItems) {
                        BasicText(
                            item.name,
                            Modifier
                                .weight(
                                    1f,
                                    fill = false,
                                ).background(colors.wash, StyleMetrics.Capsule)
                                .padding(horizontal = 7.dp, vertical = 3.dp),
                            style = appText(13f, tokens.colors.text, FontWeight.Medium),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    match.moreText?.let { BasicText(it, style = appText(12f, tokens.colors.textSecondary)) }
                }
            }
            Symbol("chevron.right", 12f, tokens.colors.textTertiary)
        }
    }
}

/** Archive's swipe colour (`Color(hex: "#636366")`). */
private val ARCHIVE_GREY = Rgb.fromHex("#636366").toColor()

/**
 * SwiftUI `Label` in a list row at 15 pt: its icon centred in a column about 24 pt wide, the title 16 pt after it
 * (measured on the Lists screen: the plus centred 12 pt in, "New list" 40 pt in).
 */
private val LABEL_ICON_WIDTH = 24.dp
private val LABEL_TITLE_GAP = 16.dp

package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.catalog.SuggestionBank
import com.mwbm.clearlist.core.catalog.SuggestionBankItem
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.ClearlistSheetLayout
import com.mwbm.clearlist.core.designsystem.component.ClearlistSheetState
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.featureslogic.AddPanel
import com.mwbm.clearlist.core.model.ListType
import kotlinx.coroutines.launch

/** Which of the add panel's sheets is up. */
internal sealed interface AddSheet {
    /** Quick Add's More: every bank item for the list's kind. */
    data object More : AddSheet

    /** Bulk Add, for the names a paste brought, each chosen to begin with. */
    data class Bulk(
        val names: List<String>,
        val chosen: List<Boolean> = names.map { true },
    ) : AddSheet
}

/**
 * Where the add panel's sheets show: a [ClearlistBottomSheet] window in the app. Tests and screenshots draw them in
 * place over the screen instead ([inPlaceSheetWindow]): Robolectric never lets a text field in a dialog window settle.
 */
internal fun interface SheetWindow {
    @Composable
    fun Show(
        state: ClearlistSheetState,
        onDismiss: () -> Unit,
        content: @Composable BoxScope.() -> Unit,
    )
}

private val DialogSheetWindow =
    SheetWindow { state, onDismiss, content -> ClearlistBottomSheet(onDismiss, state = state, content = content) }

/** The sheet drawn where it's composed, sliding up below a [topInset] standing in for the status bar. */
internal fun inPlaceSheetWindow(topInset: Dp = 0.dp): SheetWindow =
    SheetWindow { state, onDismiss, content ->
        val inset = with(LocalDensity.current) { topInset.toPx() }
        // A frame first, so the layout has measured the window the sheet slides up in.
        LaunchedEffect(state) {
            withFrameNanos {}
            state.animateTo(state.currentDetent)
        }
        ClearlistSheetLayout(state, onDismiss, topInset = inset, content = content)
    }

internal val LocalSheetWindow: ProvidableCompositionLocal<SheetWindow> = staticCompositionLocalOf { DialogSheetWindow }

/** A large sheet (iOS's `.sheet` with no detents) that slides away before [onDismiss] runs, from its own buttons too. */
@Composable
private fun LargeSheet(
    onDismiss: () -> Unit,
    content: @Composable BoxScope.(close: () -> Unit) -> Unit,
) {
    val state = rememberClearlistSheetState(listOf(SheetDetent.Large))
    val scope = rememberCoroutineScope()
    val close: () -> Unit = {
        scope.launch {
            state.hide()
            onDismiss()
        }
    }
    LocalSheetWindow.current.Show(state, onDismiss) { content(close) }
}

/**
 * Quick Add's More (iOS `QuickAddMoreSheet`, ViewsComponentsQuickAddChips.swift:140-258): "All Grocery / Shopping
 * Items" with Done, the learned "Your Items", this month's "Seasonal" and the bank by aisle as inset-grouped
 * sections, and "Search items…" at the foot. A row adds the item (or one more of it, if it's on the list) once,
 * ticking with the success haptic.
 */
@Composable
internal fun QuickAddMoreSheet(
    listType: ListType,
    sections: List<SuggestionBank.Section>,
    accent: Color,
    onAdd: (SuggestionBankItem) -> Unit,
    onDismiss: () -> Unit,
) {
    val haptics = rememberClearlistHaptics()
    var search by rememberSaveable { mutableStateOf("") }
    var added by rememberSaveable { mutableStateOf(emptySet<String>()) }
    val shown = remember(sections, search) { AddPanel.filteredSections(sections, search) }
    LargeSheet(onDismiss) { close ->
        Column(Modifier.fillMaxSize()) {
            SheetBar(stringResource(R.string.more_title, listType.displayName), trailing = {
                SheetButton(stringResource(R.string.list_done), accent, FontWeight.SemiBold, onClick = close)
            })
            LazyColumn(Modifier.weight(1f).testTag(MORE_LIST_TAG), contentPadding = PaddingValues(bottom = 96.dp)) {
                shown.forEachIndexed { index, section ->
                    groupedSection(section.subcategory, index == 0, section.items.map { it.subcategory + "/" + it.id }) { position, row ->
                        val item = section.items[row]
                        val isAdded = item.name.lowercase() in added
                        MoreRow(item, isAdded, accent, position) {
                            if (!isAdded) {
                                onAdd(item)
                                added = added + item.name.lowercase()
                                haptics(ClearlistHaptic.SUCCESS)
                            }
                        }
                    }
                }
            }
        }
        SearchField(search, { search = it }, Modifier.align(Alignment.BottomCenter))
    }
}

/** A row of the More sheet: the name (secondary once added), "Seasonal" with a leaf, and ⊕ turning into a tick. */
@Composable
private fun MoreRow(
    item: SuggestionBankItem,
    isAdded: Boolean,
    accent: Color,
    position: RowPosition,
    onClick: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    GroupedRow(
        position,
        Modifier
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { selected = isAdded },
    ) {
        Column(Modifier.weight(1f).padding(vertical = ROW_TEXT_PADDING), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                item.name,
                style = appText(16f, if (isAdded) colors.textSecondary else colors.text, FontWeight.Medium),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.isSeasonal) {
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Symbol("leaf.fill", 9f, tokens.system.orange)
                    BasicText(stringResource(R.string.more_seasonal), style = appText(11f, tokens.system.orange))
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Symbol(if (isAdded) "checkmark.circle.fill" else "plus.circle", 20f, accent)
    }
}

/**
 * Bulk Add (iOS `BulkAddSheet`, ViewsListDetailView.swift:2722-2791), for a paste of several items: "DETECTED
 * ITEMS", each name with a circle to leave it out (struck through), Cancel and "Add N" (off at none).
 */
@Composable
internal fun BulkAddSheet(
    request: AddSheet.Bulk,
    accent: Color,
    onAdd: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val names = request.names
    val selected = remember(request) { mutableStateListOf(*Array(names.size) { request.chosen.getOrElse(it) { true } }) }
    val count = selected.count { it }
    val header = stringResource(R.string.bulk_header)
    LargeSheet(onDismiss) { close ->
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                stringResource(R.string.bulk_title),
                leading = { SheetButton(stringResource(R.string.cancel), colors.accent, FontWeight.Normal, onClick = close) },
                trailing = {
                    SheetButton(stringResource(R.string.bulk_add, count), colors.accent, FontWeight.SemiBold, enabled = count > 0) {
                        onAdd(names.filterIndexed { index, _ -> selected[index] })
                        close()
                    }
                },
            )
            LazyColumn(Modifier.weight(1f)) {
                groupedSection(header, first = true, keys = names.indices.toList(), headerStyle = HeaderStyle.CAPS) { position, index ->
                    BulkRow(names[index], selected[index], accent, position) { selected[index] = !selected[index] }
                }
            }
        }
    }
}

/** A Bulk Add row: the circle (the list's colour when chosen) reads the name; the name is capitalised. */
@Composable
private fun BulkRow(
    name: String,
    isSelected: Boolean,
    accent: Color,
    position: RowPosition,
    onToggle: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    GroupedRow(position) {
        Box(
            Modifier
                .clip(StyleMetrics.Capsule)
                .selectable(isSelected, role = Role.Button, onClick = onToggle)
                .semantics { contentDescription = name },
            contentAlignment = Alignment.Center,
        ) { Symbol(if (isSelected) "checkmark.circle.fill" else "circle", 22f, if (isSelected) accent else colors.textSecondary) }
        Spacer(Modifier.width(12.dp))
        BasicText(
            AddPanel.bulkDisplayName(name),
            // The circle reads the name (iOS `accessibilityHidden(true)`).
            Modifier.weight(1f).padding(vertical = ROW_TEXT_PADDING).clearAndSetSemantics {},
            style =
                appText(16f, if (isSelected) colors.text else colors.textSecondary)
                    .copy(textDecoration = if (isSelected) null else TextDecoration.LineThrough),
        )
    }
}

/** How a grouped section titles itself. */
private enum class HeaderStyle {
    /** iOS 26's inset-grouped header: body size, regular, in the text colour ("Seasonal"). */
    PLAIN,

    /** Bulk Add's own "DETECTED ITEMS": 11 semibold, tracked 0.6. */
    CAPS,
}

/**
 * An inset-grouped section (iOS 26 `.insetGrouped` with `styledRow`): the title, then its rows on one card 16 in
 * from the sides with 26 corners, the surface (Tint's field grey), separated by hairlines 16 in from the card's edges.
 */
private fun LazyListScope.groupedSection(
    title: String,
    first: Boolean,
    keys: List<Any>,
    headerStyle: HeaderStyle = HeaderStyle.PLAIN,
    row: @Composable (position: RowPosition, index: Int) -> Unit,
) {
    item(key = "header-$title", contentType = "header") {
        val colors = ClearlistTheme.colors
        val style =
            when (headerStyle) {
                HeaderStyle.PLAIN -> appText(17f, colors.text)
                HeaderStyle.CAPS -> appText(11f, colors.text, FontWeight.SemiBold, tracking = 0.6f)
            }
        BasicText(
            title,
            Modifier
                .fillMaxWidth()
                .padding(start = GROUPED_TEXT_INSET, end = GROUPED_TEXT_INSET, top = if (first) 4.dp else 29.dp, bottom = 9.dp)
                .semantics { heading() },
            style = style,
        )
    }
    keys.forEachIndexed { index, key ->
        item(key = key, contentType = "row") { row(RowPosition.of(index, keys.size), index) }
    }
}

/**
 * A row on a grouped section's card: at least 52 tall, its content 16 in, a hairline below unless it's the last.
 * The text pads itself 15 above and below ([ROW_TEXT_PADDING]); the trailing glyph doesn't add to the height.
 */
@Composable
private fun GroupedRow(
    position: RowPosition,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val fill = if (tokens.style == ClearlistStyle.TINT) colors.field else colors.surface
    val separator = colors.separator
    val shape = position.shape(GROUPED_RADIUS)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = GROUPED_CARD_INSET)
            .clip(shape)
            .background(fill, shape)
            .then(modifier)
            .drawBehind {
                if (position.hasRowBelow) {
                    val inset = GROUPED_CARD_INSET.toPx()
                    val hairline = (1f / 3f).dp.toPx()
                    drawRect(separator, Offset(inset, size.height - hairline), size.copy(width = size.width - 2 * inset, height = hairline))
                }
            }.heightIn(min = 52.dp)
            .padding(horizontal = GROUPED_CARD_INSET),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/**
 * A sheet's navigation bar (iOS 26 inline title in a sheet's `NavigationStack`): glass buttons 16 in, the title
 * centred between them, or from the leading edge when it's too long to centre.
 */
@Composable
private fun SheetBar(
    title: String,
    leading: (@Composable () -> Unit)? = null,
    trailing: @Composable () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Layout(
        content = {
            Box { leading?.invoke() }
            BasicText(
                title,
                Modifier.semantics { heading() },
                style = appText(17f, colors.text, FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box { trailing() }
        },
        modifier = Modifier.fillMaxWidth().height(SHEET_BAR_HEIGHT).padding(horizontal = 16.dp),
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val start = measurables[0].measure(loose)
        val end = measurables[2].measure(loose)
        val gap = 8.dp.roundToPx()
        val leadingEdge = if (start.width > 0) start.width + gap else 0
        val trailingEdge = constraints.maxWidth - if (end.width > 0) end.width + gap else 0
        val text = measurables[1].measure(loose.copy(maxWidth = (trailingEdge - leadingEdge).coerceAtLeast(0)))
        // Centred only when it fits between equal margins on both sides, as UIKit's inline title does; "All
        // Grocery / Shopping Items" beside Done starts at the leading edge (docs/ios-reference/components/more-*).
        val margin = maxOf(leadingEdge, constraints.maxWidth - trailingEdge)
        val centred = (constraints.maxWidth - text.width) / 2
        val x = if (text.width <= constraints.maxWidth - 2 * margin) centred else leadingEdge
        layout(constraints.maxWidth, constraints.maxHeight) {
            val middle = constraints.maxHeight / 2
            start.place(0, middle - start.height / 2)
            text.place(x, middle - text.height / 2)
            end.place(constraints.maxWidth - end.width, middle - end.height / 2)
        }
    }
}

/** A sheet bar's text button on iOS 26's glass capsule, 44 tall. */
@Composable
private fun SheetButton(
    text: String,
    color: Color,
    weight: FontWeight,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val shape = StyleMetrics.Capsule
    Box(
        Modifier
            .height(44.dp)
            .glass(shape)
            .clip(shape)
            .clickable(enabled = enabled, interactionSource = null, indication = ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 15.dp),
        contentAlignment = Alignment.Center,
    ) { BasicText(text, style = appText(17f, if (enabled) color else colors.textTertiary, weight), maxLines = 1) }
}

/**
 * iOS 26's search field at the foot of a sheet (`.searchable`): a glass capsule 28 in from the sides over a fade of
 * the list behind it, with the magnifying glass and "Search items…".
 */
@Composable
private fun SearchField(
    text: String,
    onTextChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val canvas = colors.canvas
    Box(
        modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(0f to canvas.copy(alpha = 0f), 0.45f to canvas.copy(alpha = 0.85f), 1f to canvas))
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            .padding(start = 28.dp, end = 28.dp, top = 24.dp, bottom = 8.dp),
    ) {
        val shape = StyleMetrics.Capsule
        BasicTextField(
            text,
            onTextChange,
            Modifier
                .fillMaxWidth()
                .height(48.dp)
                .glass(shape)
                .testTag(SEARCH_TAG),
            textStyle = appText(17f, colors.text),
            singleLine = true,
            cursorBrush = SolidColor(colors.accent),
            decorationBox = { field ->
                Row(Modifier.padding(start = 16.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Symbol("magnifyingglass", 17f, colors.textSecondary)
                    Spacer(Modifier.width(9.dp))
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (text.isEmpty()) {
                            BasicText(
                                stringResource(R.string.more_search),
                                style = appText(17f, tokens.system.placeholder),
                                maxLines = 1,
                            )
                        }
                        field()
                    }
                }
            },
        )
    }
}

/** The More sheet's list and search field, for tests. */
internal const val MORE_LIST_TAG: String = "quick-add-more"
internal const val SEARCH_TAG: String = "quick-add-search"

private val SHEET_BAR_HEIGHT = 76.dp
private val GROUPED_CARD_INSET = 16.dp
private val GROUPED_TEXT_INSET = 32.dp
private val GROUPED_RADIUS = 26.dp
private val ROW_TEXT_PADDING = 15.dp

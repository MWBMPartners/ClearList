package com.mwbm.clearlist.feature.home

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.StyleIconButton
import com.mwbm.clearlist.core.designsystem.component.tactile
import com.mwbm.clearlist.core.designsystem.icon.SymbolIcon
import com.mwbm.clearlist.core.designsystem.motion.ClearlistDurations
import com.mwbm.clearlist.core.designsystem.motion.ClearlistEasing
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.R as DesignR

// The parts of the Lists screen around its lists: the toolbar, the search field, Native's large title and New List
// button, the empty state and "No results" (ViewsHomeView.swift:278-384, 783-799, 1605-1657).

/** iOS's identifiers (inventory §6): a list's row and New list. */
public fun listTag(name: String): String = "list-$name"

public const val NEW_LIST_TAG: String = "new-list"

/** The search field's tag (iOS `.searchable` has no identifier; tests find the field by it). */
internal const val SEARCH_TAG: String = "home-search"

/** The search field's clear button's tag (UIKit's has no identifier either). */
internal const val SEARCH_CLEAR_TAG: String = "home-search-clear"

/**
 * An SF Symbol set at [pointSize] beside text (SwiftUI `Image(systemName:).font(.app(size:))`): Material Symbols fill
 * about four fifths of their box, so the box is a quarter larger than the point size, and follows the font scale as
 * the design system's own symbols do (ComponentSupport.kt `symbolSize`).
 */
@Composable
@ReadOnlyComposable
internal fun symbolBox(
    pointSize: Float,
    scales: Boolean = true,
): Dp {
    val box = pointSize * 1.25f
    return if (scales) with(LocalDensity.current) { box.sp.toDp() } else box.dp
}

@Composable
internal fun Symbol(
    name: String,
    pointSize: Float,
    tint: Color,
    modifier: Modifier = Modifier,
    scales: Boolean = true,
    contentDescription: String? = null,
) = SymbolIcon(name, contentDescription, tint, modifier, symbolBox(pointSize, scales))

/** `Font.app(size:weight:)` in [color]. */
@Composable
@ReadOnlyComposable
internal fun appText(
    size: Float,
    color: Color,
    weight: FontWeight = FontWeight.Normal,
): TextStyle = AppFont.app(size, weight).copy(color = color)

/** `Font.appNumber(size:weight:)` in [color]. */
@Composable
@ReadOnlyComposable
internal fun numberText(
    size: Float,
    color: Color,
    weight: FontWeight = FontWeight.Normal,
): TextStyle = AppFont.appNumber(size, weight).copy(color = color)

/**
 * iOS `cardStyle()` (UtilitiesTheme.swift:76-101): the style's card behind [this] (Tint's field grey, else the
 * surface), clipped to the card radius; Ledger and Compact add a hairline border.
 */
@Composable
internal fun Modifier.homeCard(): Modifier {
    val tokens = ClearlistTheme.tokens
    val card = tokens.metrics.card
    return this
        .clip(card.shape)
        .background(card.fill, card.shape)
        .then(card.border?.let { Modifier.border(1.dp, it, card.shape) } ?: Modifier)
}

/** iOS `CardPressStyle` (ViewsHomeView.swift:1465-1471): rows shrink to 97% while pressed, easing in and out over 0.12 s. */
@Composable
internal fun Modifier.cardPress(source: InteractionSource): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) ClearlistDurations.ROW_PRESS_SCALE else 1f,
        tween(ClearlistDurations.ROW_PRESS, easing = ClearlistEasing.EaseInOut),
        label = "row press",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * The toolbar row (ViewsHomeView.swift:282-350): Ledger's "Clearlist" and Compact's "Lists" at the leading edge; at
 * the trailing edge Compact's New list, the archive (only with archived lists; Compact adds a dot) and Settings.
 * Native groups its two buttons in one bar-coloured capsule, as iOS 26 groups toolbar buttons; the others are the
 * style's header buttons, 20 apart. Under the status bar, 44 tall, as a navigation bar's buttons are.
 */
@Composable
internal fun HomeTopBar(
    archivedCount: Int,
    onNewList: () -> Unit,
    onShowArchive: () -> Unit,
    onShowSettings: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val style = tokens.style
    val colors = tokens.colors
    val archiveLabel = stringResource(R.string.home_archived_lists, archivedCount)
    val settingsLabel = stringResource(R.string.home_settings)
    Row(
        Modifier
            .statusBarsPadding()
            .fillMaxWidth()
            .height(TOOLBAR_HEIGHT)
            .padding(start = 20.dp, end = if (style == ClearlistStyle.NATIVE) 16.dp else 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tokens.metrics.home.toolbarTitle?.let { title ->
            // Ledger's title is the app's name, set once in the design system.
            val text = stringResource(if (style == ClearlistStyle.LEDGER) DesignR.string.app_name else R.string.home_title)
            BasicText(
                text,
                Modifier.semantics { heading() },
                style = AppFont.app(title.size, title.weight).copy(color = colors.text),
                maxLines = 1,
            )
        }
        Spacer(Modifier.weight(1f))
        if (style == ClearlistStyle.NATIVE) {
            NativeToolbarGroup(archivedCount, archiveLabel, settingsLabel, onShowArchive, onShowSettings)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(TOOLBAR_SPACING), verticalAlignment = Alignment.CenterVertically) {
                if (style == ClearlistStyle.COMPACT) {
                    StyleIconButton("plus", stringResource(R.string.new_list_label), onNewList, Modifier.testTag(NEW_LIST_TAG))
                }
                if (archivedCount > 0) {
                    StyleIconButton("archivebox", archiveLabel, onShowArchive, badge = style == ClearlistStyle.COMPACT)
                }
                StyleIconButton("slider.horizontal.3", settingsLabel, onShowSettings)
            }
        }
    }
}

/** Native's archive and Settings in one glass capsule, drawn in the bar's colour with a soft shadow; icons in the text colour. */
@Composable
private fun NativeToolbarGroup(
    archivedCount: Int,
    archiveLabel: String,
    settingsLabel: String,
    onShowArchive: () -> Unit,
    onShowSettings: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val shape: Shape = StyleMetrics.Capsule
    Row(
        Modifier
            .height(TOOLBAR_HEIGHT)
            .dropShadow(shape, Shadow(radius = 10.dp, color = Color.Black.copy(alpha = 0.08f), offset = DpOffset(0.dp, 2.dp)))
            .background(colors.surface, shape)
            .padding(horizontal = if (archivedCount > 0) 4.dp else 0.dp),
        horizontalArrangement = Arrangement.spacedBy(13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (archivedCount > 0) NativeToolbarButton("archivebox", archiveLabel, onShowArchive)
        NativeToolbarButton("slider.horizontal.3", settingsLabel, onShowSettings)
    }
}

@Composable
private fun NativeToolbarButton(
    symbol: String,
    label: String,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(TOOLBAR_HEIGHT)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Symbol(symbol, 17f, ClearlistTheme.colors.text) }
}

/** Native's large title, "Lists", under the toolbar (`.navigationBarTitleDisplayMode(.large)`). */
@Composable
internal fun NativeLargeTitle() {
    BasicText(
        stringResource(R.string.home_title),
        Modifier
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 9.dp)
            .semantics { heading() },
        style = appText(34f, ClearlistTheme.colors.text, FontWeight.Bold),
        maxLines = 1,
    )
}

/**
 * The search field (`.searchable(prompt: "Search lists and items")`): iOS 26's capsule, the canvas a shade darker
 * (lighter in dark mode), a magnifying glass, the prompt in the secondary text colour; while editing something typed,
 * the system field's clear button, and the keyboard's Search key ends the editing, as UIKit's search field does.
 */
@Composable
internal fun HomeSearchField(
    query: String,
    onSearch: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    var editing by remember { mutableStateOf(false) }
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val fill =
        if (tokens.darkMode) {
            Color.White
                .copy(
                    alpha = 0.125f,
                ).compositeOver(colors.canvas)
        } else {
            Color.Black.copy(alpha = 0.075f).compositeOver(colors.canvas)
        }
    val textStyle = appText(17f, colors.text)
    BasicTextField(
        value = query,
        onValueChange = onSearch,
        singleLine = true,
        textStyle = textStyle,
        cursorBrush = SolidColor(colors.accent),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
        modifier =
            modifier
                .padding(horizontal = 16.dp)
                .fillMaxWidth()
                .height(SEARCH_HEIGHT)
                .onFocusChanged { editing = it.isFocused }
                .testTag(SEARCH_TAG),
        decorationBox = { field ->
            Row(
                Modifier.fillMaxSize().background(fill, StyleMetrics.Capsule).padding(start = 13.dp, end = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Symbol("magnifyingglass", 17f, colors.textSecondary)
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        BasicText(
                            stringResource(R.string.home_search_prompt),
                            style = textStyle.copy(color = colors.textSecondary),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    field()
                }
                // UIKit's search field shows it while editing (`clearButtonMode` `.whileEditing`).
                if (editing && query.isNotEmpty()) {
                    Symbol(
                        "xmark.circle.fill",
                        17f,
                        colors.textSecondary,
                        Modifier.clickable(role = Role.Button) { onSearch("") }.testTag(SEARCH_CLEAR_TAG),
                        contentDescription = stringResource(R.string.home_search_clear),
                    )
                }
            }
        },
    )
}

/**
 * Native's New List button over the system tab bar, once there are lists (ViewsHomeView.swift:356-379): a 26 pt
 * accent circle with a plus, "New List" in the accent, on the canvas.
 */
@Composable
internal fun NativeNewListButton(onNewList: () -> Unit) {
    val colors = ClearlistTheme.colors
    val source = remember { MutableInteractionSource() }
    Row(Modifier.fillMaxWidth().background(colors.canvas).padding(horizontal = 20.dp, vertical = 4.dp)) {
        Row(
            Modifier
                .heightIn(min = 44.dp)
                .testTag(NEW_LIST_TAG)
                .tactile(source)
                .clickable(source, ripple(bounded = false), role = Role.Button, onClick = onNewList),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(26.dp).background(colors.accentFill, CircleShape), contentAlignment = Alignment.Center) {
                Symbol("plus", 13f, colors.onAccentFill, scales = false)
            }
            BasicText(stringResource(R.string.home_new_list_native), style = appText(17f, colors.accent, FontWeight.SemiBold))
        }
    }
}

/**
 * No lists at all (iOS `EmptyStateView`, ViewsHomeView.swift:1607-1657): 📋 bobbing 6 pt on a 110 pt surface circle,
 * "No lists yet", the prompt, and a "Create a list" capsule in the call-to-action colour (`new-list`).
 */
@Composable
internal fun HomeEmptyState(
    onCreateList: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    val bob by rememberInfiniteTransition(label = "empty bob").animateFloat(
        0f,
        -6f,
        infiniteRepeatable(tween(ClearlistDurations.EMPTY_HOME_BOB, easing = ClearlistEasing.EaseInOut), RepeatMode.Reverse),
        label = "empty bob offset",
    )
    val source = remember { MutableInteractionSource() }
    Column(modifier.fillMaxSize().padding(horizontal = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        Box(Modifier.size(110.dp).background(colors.surface, CircleShape), contentAlignment = Alignment.Center) {
            BasicText("📋", Modifier.offset { IntOffset(0, bob.dp.roundToPx()) }, style = appText(56f, colors.text))
        }
        Spacer(Modifier.height(24.dp))
        BasicText(stringResource(R.string.home_empty_title), style = appText(24f, colors.text, FontWeight.Bold))
        Spacer(Modifier.height(8.dp))
        BasicText(
            stringResource(R.string.home_empty_message),
            style = appText(15f, colors.textSecondary).copy(textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(32.dp))
        Row(
            Modifier
                .testTag(NEW_LIST_TAG)
                .tactile(source)
                .clip(StyleMetrics.Capsule)
                .background(colors.cta, StyleMetrics.Capsule)
                .clickable(source, ripple(), role = Role.Button, onClick = onCreateList)
                .padding(horizontal = 28.dp, vertical = 15.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol("plus", 16f, colors.onCta)
            BasicText(stringResource(R.string.home_create_list), style = appText(16f, colors.onCta, FontWeight.SemiBold))
        }
        Spacer(Modifier.weight(2f))
    }
}

/** A search with nothing found (ViewsHomeView.swift:785-799): a thin magnifying glass, the query and a hint, a little above centre. */
@Composable
internal fun HomeNoResults(
    query: String,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    Column(
        modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(1f))
        Symbol("magnifyingglass", 40f, colors.textSecondary)
        BasicText(
            stringResource(R.string.home_no_results_title, query),
            Modifier.padding(horizontal = 16.dp),
            style = appText(17f, colors.text, FontWeight.SemiBold).copy(textAlign = TextAlign.Center),
        )
        BasicText(stringResource(R.string.home_no_results_message), style = appText(14f, colors.textSecondary))
        Spacer(Modifier.weight(2f))
    }
}

/** How far the Undo bar sits above the screen's foot (ViewsComponentsListDeletionUndo.swift:96-98). */
internal val UNDO_BAR_PADDING: Dp = 12.dp

private val TOOLBAR_HEIGHT = 44.dp
private val TOOLBAR_SPACING = 20.dp
private val SEARCH_HEIGHT = 44.dp

/** Space between the toolbar and the search field in the inline styles. */
internal val SEARCH_TOP_GAP: Dp = 11.dp

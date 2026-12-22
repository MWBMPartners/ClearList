package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.TabBarKind
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics

/** The tabs (iOS `ShellTab`, UtilitiesShellTab.swift): V1 shows Lists and Analytics, ClearList V2 Home, Lists and Groups. */
public enum class ClearlistTab(
    @param:StringRes public val title: Int,
    /** The style bars' icon (ViewsComponentsStyleKit.swift:21). */
    public val symbol: String,
    /** The system bar's icon (ContentView.swift:70-82). */
    public val systemSymbol: String,
) {
    LISTS(R.string.tab_lists, "list.bullet", "list.bullet"),
    ANALYTICS(R.string.tab_analytics, "chart.bar", "chart.bar.fill"),
    HOME(R.string.tab_home, "house", "house.fill"),
    GROUPS(R.string.tab_groups, "person.2", "person.2.fill"),
    ;

    public companion object {
        public val V1: List<ClearlistTab> = listOf(LISTS, ANALYTICS)
        public val V2: List<ClearlistTab> = listOf(HOME, LISTS, GROUPS)
    }
}

/**
 * The bottom bar with the app's [tabs] (V1's two unless the V2 shell passes its own), drawn the style's way (iOS `StyleTabBar`,
 * ViewsComponentsStyleKit.swift:17-216, as in docs/ios-reference/styles/lists-*.png): Ledger's underlined words
 * and black New list capsule, Tint's full-width New list over small tabs, Soft's pill beside a round plus,
 * Compact's segmented track. Native keeps the platform's bar, as iOS keeps the system tab bar: a Material
 * navigation bar in the style's colours. [onNewList] adds New list (`new-list`) where the design has it, on the
 * Lists tab. Changing tab plays a light haptic. The bar sits on the canvas, which reaches under the navigation bar.
 */
@Composable
public fun StyleTabBar(
    selection: ClearlistTab,
    onSelect: (ClearlistTab) -> Unit,
    modifier: Modifier = Modifier,
    onNewList: (() -> Unit)? = null,
    tabs: List<ClearlistTab> = ClearlistTab.V1,
) {
    val tokens = ClearlistTheme.tokens
    val haptics = rememberClearlistHaptics()
    val select: (ClearlistTab) -> Unit = { tab ->
        if (tab != selection) {
            haptics(ClearlistHaptic.LIGHT)
            onSelect(tab)
        }
    }
    if (tokens.metrics.tabBar.kind == TabBarKind.SYSTEM) {
        SystemTabBar(tabs, selection, select, modifier)
        return
    }
    Box(modifier.background(tokens.colors.canvas).navigationBarsPadding()) {
        when (tokens.metrics.tabBar.kind) {
            TabBarKind.LEDGER -> LedgerBar(tabs, selection, select, onNewList)
            TabBarKind.TINT -> TintBar(tabs, selection, select, onNewList)
            TabBarKind.SOFT -> SoftBar(tabs, selection, select, onNewList)
            TabBarKind.COMPACT -> CompactBar(tabs, selection, select)
            TabBarKind.SYSTEM -> Unit
        }
    }
}

@Composable
private fun SystemTabBar(
    tabs: List<ClearlistTab>,
    selection: ClearlistTab,
    onSelect: (ClearlistTab) -> Unit,
    modifier: Modifier,
) {
    val colors = ClearlistTheme.colors
    NavigationBar(modifier, containerColor = colors.surface) {
        tabs.forEach { tab ->
            NavigationBarItem(
                selected = tab == selection,
                onClick = { onSelect(tab) },
                icon = { Symbol(tab.systemSymbol, 20f, if (tab == selection) colors.onSelection else colors.textSecondary) },
                label = { Text(stringResource(tab.title)) },
            )
        }
    }
}

/**
 * Whether the bar makes room for large text: only V2's three tabs need it (V1's two are drawn as ever), from the sizes
 * iOS calls accessibility sizes. Icons go above their words, and New list on a line of its own.
 */
@Composable
private fun stacked(tabs: List<ClearlistTab>): Boolean = tabs.size > 2 && LocalDensity.current.fontScale >= STACKED_FONT_SCALE

/** A tab's icon beside its word, or above it when [stacked]. */
@Composable
private fun TabLabel(
    stacked: Boolean,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    if (stacked) {
        Column(
            modifier.padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { content() }
    } else {
        Row(
            modifier,
            horizontalArrangement = Arrangement.spacedBy(LABEL_ICON_SPACING, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) { content() }
    }
}

/** Underlined text tabs on the left, the black New list capsule on the right. */
@Composable
private fun LedgerBar(
    tabs: List<ClearlistTab>,
    selection: ClearlistTab,
    onSelect: (ClearlistTab) -> Unit,
    onNewList: (() -> Unit)?,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val bar = tokens.metrics.tabBar
    val words: @Composable () -> Unit = {
        Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(bar.tabSpacing)) {
            tabs.forEach { tab ->
                val selected = tab == selection
                val color = if (selected) colors.text else colors.textSecondary
                Tab(tab, selected, onSelect) {
                    BasicText(
                        stringResource(tab.title),
                        Modifier
                            .padding(vertical = 12.dp)
                            .drawBehind {
                                // A 2 dp rule 4 dp above the padded tab's foot: 8 dp under the text.
                                if (selected) {
                                    drawRect(colors.text, Offset(0f, size.height + 8.dp.toPx()), Size(size.width, 2.dp.toPx()))
                                }
                            },
                        style = appText(bar.tab.size, color, if (selected) bar.selectedTabWeight else bar.tab.weight),
                    )
                }
            }
        }
    }
    val newListButton: @Composable () -> Unit = {
        if (onNewList != null) {
            NewListButton(onNewList, StyleMetrics.Capsule, colors.cta) {
                Row(
                    Modifier
                        .heightIn(min = bar.newListHeight)
                        .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(LABEL_ICON_SPACING),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val newList = checkNotNull(bar.newList)
                    Symbol("plus", newList.size, colors.onCta)
                    BasicText(stringResource(R.string.new_list), style = newList.style(colors.onCta))
                }
            }
        }
    }
    val inset = Modifier.fillMaxWidth().padding(horizontal = bar.horizontalPadding, vertical = bar.verticalPadding)
    if (stacked(tabs)) {
        Column(inset, horizontalAlignment = Alignment.End) {
            newListButton()
            Box(Modifier.fillMaxWidth()) { words() }
        }
    } else {
        Row(inset, verticalAlignment = Alignment.CenterVertically) {
            words()
            Spacer(Modifier.weight(1f))
            newListButton()
        }
    }
}

/** A full-width New list capsule, small tabs centred below it. */
@Composable
private fun TintBar(
    tabs: List<ClearlistTab>,
    selection: ClearlistTab,
    onSelect: (ClearlistTab) -> Unit,
    onNewList: (() -> Unit)?,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val bar = tokens.metrics.tabBar
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = bar.horizontalPadding, end = bar.horizontalPadding, top = bar.verticalPadding),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (onNewList != null) {
            NewListButton(onNewList, StyleMetrics.Capsule, colors.cta, Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().height(bar.newListHeight),
                    horizontalArrangement = Arrangement.spacedBy(LABEL_ICON_SPACING, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val newList = checkNotNull(bar.newList)
                    Symbol("plus", newList.size, colors.onCta)
                    BasicText(stringResource(R.string.new_list), style = newList.style(colors.onCta))
                }
            }
        }
        val stacked = stacked(tabs)
        Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(if (stacked) 0.dp else bar.tabSpacing)) {
            tabs.forEach { tab ->
                val selected = tab == selection
                val color = if (selected) colors.text else colors.textSecondary
                Tab(tab, selected, onSelect, if (stacked) Modifier.weight(1f) else Modifier) {
                    TabLabel(
                        stacked,
                        // V2's three tabs are 48 dp to touch; V1's two stay as iOS draws them.
                        Modifier.heightIn(min = if (tabs.size > 2) maxOf(bar.tabHeight, MIN_TAB_HEIGHT) else bar.tabHeight),
                    ) {
                        Symbol(tab.symbol, bar.tab.size, color)
                        BasicText(
                            stringResource(tab.title),
                            style = appText(bar.tab.size, color, if (selected) bar.selectedTabWeight else bar.tab.weight),
                        )
                    }
                }
            }
        }
    }
}

/** A surface pill of two tabs beside a round New list button. */
@Composable
private fun SoftBar(
    tabs: List<ClearlistTab>,
    selection: ClearlistTab,
    onSelect: (ClearlistTab) -> Unit,
    onNewList: (() -> Unit)?,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val bar = tokens.metrics.tabBar
    val pill = checkNotNull(bar.trackShape)
    val track: @Composable (Modifier) -> Unit = { modifier ->
        Row(
            modifier
                .heightIn(min = bar.trackHeight)
                .height(IntrinsicSize.Min)
                .background(colors.surface, pill)
                .padding(bar.trackPadding)
                .selectableGroup(),
        ) {
            tabs.forEach { tab ->
                val selected = tab == selection
                Tab(tab, selected, onSelect, Modifier.weight(1f).fillMaxHeight(), checkNotNull(bar.selectionShape)) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .fillMaxHeight()
                            .background(if (selected) colors.selection else Color.Transparent, checkNotNull(bar.selectionShape)),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(
                            stringResource(tab.title),
                            style =
                                appText(
                                    bar.tab.size,
                                    if (selected) colors.onSelection else colors.textSecondary,
                                    if (selected) bar.selectedTabWeight else bar.tab.weight,
                                ),
                        )
                    }
                }
            }
        }
    }
    val newListButton: @Composable () -> Unit = {
        if (onNewList != null) {
            val label = stringResource(R.string.new_list)
            NewListButton(onNewList, CircleShape, colors.accentFill, Modifier.semantics { contentDescription = label }) {
                Box(Modifier.size(bar.newListHeight), contentAlignment = Alignment.Center) {
                    Symbol("plus", checkNotNull(bar.newList).size, colors.onAccentFill, scales = false)
                }
            }
        }
    }
    val inset = Modifier.fillMaxWidth().padding(vertical = bar.verticalPadding)
    if (stacked(tabs)) {
        // The pill takes the width the words need; New list goes above it.
        Column(
            inset.padding(horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.End,
        ) {
            newListButton()
            track(Modifier.fillMaxWidth())
        }
    } else {
        Row(
            inset.padding(horizontal = bar.horizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Beside a rail the bar has no tabs, only New list: no empty pill.
            if (tabs.isEmpty()) Spacer(Modifier.weight(1f)) else track(Modifier.weight(1f))
            newListButton()
        }
    }
}

/** A segmented track of icon-and-label tabs. */
@Composable
private fun CompactBar(
    tabs: List<ClearlistTab>,
    selection: ClearlistTab,
    onSelect: (ClearlistTab) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val bar = tokens.metrics.tabBar
    val segment = checkNotNull(bar.selectionShape)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = bar.horizontalPadding, vertical = bar.verticalPadding)
            .background(colors.field, checkNotNull(bar.trackShape))
            .padding(bar.trackPadding)
            .selectableGroup(),
    ) {
        val stacked = stacked(tabs)
        tabs.forEach { tab ->
            val selected = tab == selection
            val color = if (selected) colors.onSelection else colors.textTertiary
            Tab(tab, selected, onSelect, Modifier.weight(1f), segment) {
                TabLabel(
                    stacked,
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = bar.tabHeight)
                        .then(
                            if (selected) {
                                Modifier
                                    .dropShadow(segment, Shadow(1.dp, Color.Black.copy(alpha = 0.08f), offset = DpOffset(0.dp, 1.dp)))
                                    .background(colors.selection, segment)
                            } else {
                                Modifier
                            },
                        ),
                ) {
                    Symbol(tab.symbol, bar.tab.size, color)
                    BasicText(stringResource(tab.title), style = appText(bar.tab.size, color, bar.tab.weight))
                }
            }
        }
    }
}

/** One tab: selectable with the tab role (TalkBack reads its title and whether it's selected). */
@Composable
private fun Tab(
    tab: ClearlistTab,
    selected: Boolean,
    onSelect: (ClearlistTab) -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape? = null,
    content: @Composable () -> Unit,
) {
    Box(
        modifier
            .then(if (shape != null) Modifier.clip(shape) else Modifier)
            .selectable(
                selected = selected,
                interactionSource = null,
                indication = ripple(),
                role = Role.Tab,
                onClick = { onSelect(tab) },
            ),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** New list: `.tactile` with a ripple, `new-list` as on iOS. */
@Composable
private fun NewListButton(
    onClick: () -> Unit,
    shape: Shape,
    fill: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier
            .testTag("new-list")
            .tactile(source)
            .clip(shape)
            .background(fill, shape)
            .clickable(source, ripple(), role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

private val MIN_TAB_HEIGHT = 48.dp
private const val STACKED_FONT_SCALE = 1.5f

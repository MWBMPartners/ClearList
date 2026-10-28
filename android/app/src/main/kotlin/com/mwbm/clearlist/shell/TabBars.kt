package com.mwbm.clearlist.shell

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.R
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.TabBarKind
import com.mwbm.clearlist.core.designsystem.TextToken
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.designsystem.icon.SymbolIcon
import com.mwbm.clearlist.core.designsystem.type.AppFont

/** iOS's New list button identifier (ViewsComponentsStyleKit.swift:177; inventory §6). */
const val NEW_LIST_TAG = "new-list"

/**
 * Native's tab bar: the system one, which iOS shows on every screen of both tabs (ContentView.swift:58-73). A
 * Material navigation bar in the style's colours. Tapping the selected tab returns it to its first screen, as the
 * iOS system tab bar does.
 */
@Composable
fun SystemTabBar(
    selected: ShellTab,
    onSelect: (ShellTab) -> Unit,
    onReselect: (ShellTab) -> Unit,
) {
    val colors = ClearlistTheme.colors
    NavigationBar(containerColor = colors.surface) {
        for (tab in ShellTab.entries) {
            val isSelected = tab == selected
            NavigationBarItem(
                selected = isSelected,
                onClick = { if (isSelected) onReselect(tab) else onSelect(tab) },
                icon = {
                    SymbolIcon(tab.systemSymbol, contentDescription = null, tint = if (isSelected) colors.accent else colors.textSecondary)
                },
                label = { Text(stringResource(tab.title), style = AppFont.app(10f, FontWeight.Medium)) },
                colors =
                    NavigationBarItemDefaults.colors(
                        selectedTextColor = colors.accent,
                        unselectedTextColor = colors.textSecondary,
                        // iOS's system bar marks the selected tab with a faint pill behind its tinted icon.
                        indicatorColor = colors.accent.copy(alpha = 0.12f),
                    ),
            )
        }
    }
}

/**
 * The tab bar Ledger, Tint, Soft and Compact draw on each tab's first screen (iOS `StyleTabBar`,
 * ViewsComponentsStyleKit.swift:16-180; inventory §3.8), with New list where the style puts it. A placeholder on
 * the M6a tokens: M6b's `StyleTabBar` replaces it. [onNewList] null hides New list (Analytics, Compact, no lists).
 */
@Composable
fun StyleTabBarPlaceholder(
    selected: ShellTab,
    onSelect: (ShellTab) -> Unit,
    onNewList: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val tokens = ClearlistTheme.tokens
    val bar = tokens.metrics.tabBar
    val haptics = rememberClearlistHaptics()
    val select = { tab: ShellTab ->
        // ViewsComponentsStyleKit.swift:157-163: nothing happens for the tab already showing.
        if (tab != selected) {
            haptics(ClearlistHaptic.LIGHT)
            onSelect(tab)
        }
    }
    // The bar's canvas runs under the system navigation bar (ViewsComponentsStyleKit.swift:33).
    Box(modifier.fillMaxWidth().background(tokens.colors.canvas).navigationBarsPadding()) {
        when (bar.kind) {
            TabBarKind.SYSTEM -> Unit
            TabBarKind.LEDGER -> LedgerBar(selected, select, onNewList)
            TabBarKind.TINT -> TintBar(selected, select, onNewList)
            TabBarKind.SOFT -> SoftBar(selected, select, onNewList)
            TabBarKind.COMPACT -> CompactBar(selected, select)
        }
    }
}

/** Underlined text tabs on the left, a New list capsule on the right (ViewsComponentsStyleKit.swift:36-66). */
@Composable
private fun LedgerBar(
    selected: ShellTab,
    onSelect: (ShellTab) -> Unit,
    onNewList: (() -> Unit)?,
) {
    val colors = ClearlistTheme.colors
    val bar = ClearlistTheme.metrics.tabBar
    Row(
        Modifier.fillMaxWidth().padding(horizontal = bar.horizontalPadding, vertical = bar.verticalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(bar.tabSpacing)) {
            for (tab in ShellTab.entries) {
                val isSelected = tab == selected
                val ink = if (isSelected) colors.text else colors.textSecondary
                TabButton(tab, isSelected, onSelect) {
                    BasicText(
                        stringResource(tab.title),
                        style = text(bar.tab, if (isSelected) bar.selectedTabWeight else bar.tab.weight, ink),
                        modifier =
                            Modifier
                                .drawBehind {
                                    if (isSelected) {
                                        // A 2 pt rule whose bottom is 4 pt above the padded label's (iOS `.offset(y: -4)`).
                                        val y = size.height - 4.dp.toPx() - 1.dp.toPx()
                                        drawLine(ink, Offset(0f, y), Offset(size.width, y), strokeWidth = 2.dp.toPx())
                                    }
                                }.padding(vertical = 12.dp),
                    )
                }
            }
        }
        Spacer(Modifier.weight(1f))
        if (onNewList != null) {
            NewListButton(onNewList, Modifier.height(bar.newListHeight)) {
                Row(
                    Modifier.background(colors.cta, StyleMetrics.Capsule).fillMaxHeight().padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) { NewListLabel(bar.newList!!, colors.onCta) }
            }
        }
    }
}

/** A full-width New list capsule, small tabs centred below it (ViewsComponentsStyleKit.swift:68-95). */
@Composable
private fun TintBar(
    selected: ShellTab,
    onSelect: (ShellTab) -> Unit,
    onNewList: (() -> Unit)?,
) {
    val colors = ClearlistTheme.colors
    val bar = ClearlistTheme.metrics.tabBar
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = bar.horizontalPadding, end = bar.horizontalPadding, top = bar.verticalPadding),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (onNewList != null) {
            NewListButton(onNewList, Modifier.fillMaxWidth().height(bar.newListHeight)) {
                Row(
                    Modifier.fillMaxWidth().fillMaxHeight().background(colors.cta, StyleMetrics.Capsule),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) { NewListLabel(bar.newList!!, colors.onCta) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(bar.tabSpacing)) {
            for (tab in ShellTab.entries) {
                val isSelected = tab == selected
                val weight = if (isSelected) bar.selectedTabWeight else bar.tab.weight
                TabButton(tab, isSelected, onSelect, Modifier.height(bar.tabHeight)) {
                    IconLabel(tab, text(bar.tab, weight, if (isSelected) colors.text else colors.textSecondary))
                }
            }
        }
    }
}

/** A pill of two tabs beside a round New list button (ViewsComponentsStyleKit.swift:97-130). */
@Composable
private fun SoftBar(
    selected: ShellTab,
    onSelect: (ShellTab) -> Unit,
    onNewList: (() -> Unit)?,
) {
    val colors = ClearlistTheme.colors
    val bar = ClearlistTheme.metrics.tabBar
    Row(
        Modifier.fillMaxWidth().padding(horizontal = bar.horizontalPadding, vertical = bar.verticalPadding),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .weight(1f)
                .height(bar.trackHeight)
                .background(colors.surface, bar.trackShape ?: StyleMetrics.Capsule)
                .padding(bar.trackPadding),
        ) {
            for (tab in ShellTab.entries) {
                val isSelected = tab == selected
                TabButton(
                    tab,
                    isSelected,
                    onSelect,
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .background(
                            if (isSelected) colors.selection else Color.Transparent,
                            bar.selectionShape ?: StyleMetrics.Capsule,
                        ),
                ) {
                    val weight = if (isSelected) bar.selectedTabWeight else bar.tab.weight
                    val ink = if (isSelected) colors.onSelection else colors.textSecondary
                    BasicText(stringResource(tab.title), style = text(bar.tab, weight, ink))
                }
            }
        }
        if (onNewList != null) {
            val label = stringResource(R.string.new_list)
            NewListButton(onNewList, Modifier.size(bar.newListHeight).semantics { contentDescription = label }) {
                Box(Modifier.size(bar.newListHeight).background(colors.accentFill, CircleShape), contentAlignment = Alignment.Center) {
                    SymbolIcon("plus", contentDescription = null, tint = colors.onAccentFill, size = bar.newList!!.size.dp)
                }
            }
        }
    }
}

/** A segmented track of icon-and-label tabs, without New list (ViewsComponentsStyleKit.swift:132-155). */
@Composable
private fun CompactBar(
    selected: ShellTab,
    onSelect: (ShellTab) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val bar = ClearlistTheme.metrics.tabBar
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = bar.horizontalPadding, vertical = bar.verticalPadding)
            .background(colors.field, RoundedCornerShape(14.dp))
            .padding(bar.trackPadding),
    ) {
        for (tab in ShellTab.entries) {
            val isSelected = tab == selected
            val segment = RoundedCornerShape(10.dp)
            TabButton(
                tab,
                isSelected,
                onSelect,
                Modifier
                    .weight(1f)
                    .height(bar.tabHeight)
                    .then(
                        if (isSelected) {
                            Modifier.shadow(1.dp, segment, ambientColor = SHADOW, spotColor = SHADOW).background(colors.selection, segment)
                        } else {
                            Modifier
                        },
                    ),
            ) {
                IconLabel(tab, text(bar.tab, bar.selectedTabWeight, if (isSelected) colors.onSelection else colors.textTertiary))
            }
        }
    }
}

/** iOS `.shadow(color: .black.opacity(0.08), radius: 1, y: 1)` on Compact's selected segment. */
private val SHADOW = Color.Black.copy(alpha = 0.08f)

/** A tab: its label, the selected state and the tab role for TalkBack (ViewsComponentsStyleKit.swift:157-170). */
@Composable
private fun TabButton(
    tab: ShellTab,
    isSelected: Boolean,
    onSelect: (ShellTab) -> Unit,
    modifier: Modifier = Modifier,
    label: @Composable () -> Unit,
) {
    Box(
        modifier
            .semantics {
                selected = isSelected
                role = Role.Tab
            }.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onSelect(tab) },
        contentAlignment = Alignment.Center,
    ) { label() }
}

/** SwiftUI `Label`: the tab's icon, then its title. */
@Composable
private fun IconLabel(
    tab: ShellTab,
    style: TextStyle,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SymbolIcon(tab.styleSymbol, contentDescription = null, tint = style.color, size = style.fontSize.value.dp)
        BasicText(stringResource(tab.title), style = style)
    }
}

@Composable
private fun NewListButton(
    onClick: () -> Unit,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier
            .testTag(NEW_LIST_TAG)
            .clip(StyleMetrics.Capsule)
            .semantics { role = Role.Button }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** "＋ New list" (`Label("New list", systemImage: "plus")`). */
@Composable
private fun NewListLabel(
    token: TextToken,
    ink: Color,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SymbolIcon("plus", contentDescription = null, tint = ink, size = token.size.dp)
        BasicText(stringResource(R.string.new_list), style = text(token, token.weight, ink))
    }
}

/** A token's text in the style's typeface, in [ink]. */
@Composable
private fun text(
    token: TextToken,
    weight: FontWeight,
    ink: Color,
): TextStyle = AppFont.app(token.size, weight).copy(color = ink, letterSpacing = token.tracking.sp)

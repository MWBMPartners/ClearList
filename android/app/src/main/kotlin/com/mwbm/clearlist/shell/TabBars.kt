package com.mwbm.clearlist.shell

import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ClearlistTab
import com.mwbm.clearlist.core.designsystem.icon.SymbolIcon
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.ShellTab

/**
 * Native's tab bar: the system one, which iOS shows on every screen of each tab (ContentView.swift:67-84). A
 * Material navigation bar in the style's colours. Tapping the selected tab returns it to its first screen, as the
 * iOS system tab bar does.
 */
@Composable
fun SystemTabBar(
    selected: ShellTab,
    onSelect: (ShellTab) -> Unit,
    onReselect: (ShellTab) -> Unit,
    tabs: List<ShellTab> = ShellTab.BAR,
) {
    val colors = ClearlistTheme.colors
    NavigationBar(containerColor = colors.surface) {
        for (tab in tabs) {
            val isSelected = tab == selected
            NavigationBarItem(
                selected = isSelected,
                onClick = { if (isSelected) onReselect(tab) else onSelect(tab) },
                icon = {
                    SymbolIcon(
                        tab.styleTab.systemSymbol,
                        contentDescription = null,
                        tint = if (isSelected) colors.accent else colors.textSecondary,
                    )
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

/** The window width from which V2's tabs stand down the leading edge (Material's first breakpoint past phones upright). */
val RAIL_MIN_WIDTH = 600.dp

/** The widest V2's screens are drawn beside the rail, as its Home and Groups hold their own content to. */
val RAIL_CONTENT_WIDTH = 720.dp

/**
 * V2's tabs down the leading edge of a wide window (tablets, unfolded phones, phones on their side), in every style, in
 * place of the bar along the bottom. iOS stands its bars down the side only where the system does (iPhone Duo,
 * ViewsComponentsVerticalBars.swift); Android has no such system bars, so this is Material's rail in the style's colours.
 */
@Composable
fun ShellRail(
    selected: ShellTab,
    onSelect: (ShellTab) -> Unit,
    onReselect: (ShellTab) -> Unit,
    tabs: List<ShellTab>,
) {
    val colors = ClearlistTheme.colors
    val native = ClearlistTheme.metrics.usesSystemTabBar
    NavigationRail(Modifier.testTag("tab-rail"), containerColor = colors.surface) {
        for (tab in tabs) {
            val isSelected = tab == selected
            val tint = if (isSelected) colors.accent else colors.textSecondary
            NavigationRailItem(
                selected = isSelected,
                onClick = { if (isSelected) onReselect(tab) else onSelect(tab) },
                icon = {
                    SymbolIcon(
                        if (native) tab.styleTab.systemSymbol else tab.styleTab.symbol,
                        contentDescription = null,
                        tint = tint,
                    )
                },
                label = { Text(stringResource(tab.title), style = AppFont.app(12f, FontWeight.Medium)) },
                colors =
                    NavigationRailItemDefaults.colors(
                        selectedTextColor = colors.accent,
                        unselectedTextColor = colors.textSecondary,
                        indicatorColor = colors.accent.copy(alpha = 0.12f),
                    ),
            )
        }
    }
}

/** The design system's tab for a shell tab, and back (the style tab bars take M6b's `ClearlistTab`). */
val ShellTab.styleTab: ClearlistTab
    get() =
        when (this) {
            ShellTab.LISTS -> ClearlistTab.LISTS
            ShellTab.ANALYTICS -> ClearlistTab.ANALYTICS
            ShellTab.HOME -> ClearlistTab.HOME
            ShellTab.GROUPS -> ClearlistTab.GROUPS
        }

fun shellTab(tab: ClearlistTab): ShellTab = ShellTab.entries.first { it.styleTab == tab }

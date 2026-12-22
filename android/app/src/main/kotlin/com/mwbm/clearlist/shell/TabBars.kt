package com.mwbm.clearlist.shell

import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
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
    tabs: List<ShellTab> = ShellTab.V1,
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

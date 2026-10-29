package com.mwbm.clearlist.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.mwbm.clearlist.core.designsystem.ClearlistTheme

// The screens the shell hosts, empty until their milestones draw them. Each tab's first screen carries the style tab
// bar, as iOS draws it on the tab's root (ContentView.swift:64-69, ViewsHomeView.swift:355-384); pushed screens don't.

/** Home's stand-in where the shell is shown on its own (its tests); the app shows `:feature:home`'s `HomeScreen`. */
@Composable
fun HomePlaceholder(tabBar: @Composable () -> Unit) = TabRoot(tabBar)

/** Analytics' stand-in where the shell is shown on its own (its tests); the app shows `:feature:analytics`' `AnalyticsScreen`. */
@Composable
fun AnalyticsPlaceholder(tabBar: @Composable () -> Unit) = TabRoot(tabBar)

/** A list pushed on the Lists tab (M7, iOS `ListDetailView`). */
@Composable
fun ListPlaceholder() = Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas))

/** A pushed Analytics screen's stand-in in the shell's own tests; the app shows Receipts and a receipt (M11a). */
@Composable
fun ReceiptsPlaceholder() = Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas))

@Composable
private fun TabRoot(tabBar: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
        Box(Modifier.weight(1f).fillMaxWidth())
        tabBar()
    }
}

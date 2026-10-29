package com.mwbm.clearlist.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.R
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.designsystem.type.FontDesign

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

/**
 * The sign-in screen the app opens on when nobody is signed in and local-only use wasn't chosen (iOS
 * `AuthView(isAppGate: true)`, ViewsAuthView.swift:91-170): its title, and "Continue without signing in". The app
 * mark, the feature rows and the sign-in buttons come with sign-in (M8).
 */
@Composable
fun SignInGatePlaceholder(onContinueWithoutSigningIn: () -> Unit) {
    val colors = ClearlistTheme.colors
    Box(Modifier.fillMaxSize().background(colors.canvas).safeDrawingPadding(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 440.dp).padding(horizontal = 28.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(32.dp),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                BasicText(
                    stringResource(R.string.app_name),
                    style = AppFont.app(AppTextStyle.LARGE_TITLE, FontWeight.Bold, FontDesign.ROUNDED).copy(color = colors.text),
                    modifier = Modifier.semantics { heading() },
                )
                BasicText(
                    stringResource(R.string.auth_subtitle),
                    style = AppFont.app(AppTextStyle.SUBHEADLINE).copy(color = colors.textSecondary, textAlign = TextAlign.Center),
                )
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .semantics { role = Role.Button }
                    .clickable(onClick = onContinueWithoutSigningIn),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    stringResource(R.string.auth_continue_without_signing_in),
                    style =
                        AppFont
                            .app(AppTextStyle.SUBHEADLINE, FontWeight.Medium)
                            .copy(color = colors.textSecondary, textAlign = TextAlign.Center),
                )
            }
        }
    }
}

package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

/**
 * A screen over everything, the sheet included (iOS presents the camera picker over the scanner): a full-screen dialog
 * window of its own with no dim or window animation, its bars' icons light (the camera is dark). Back asks [onBack].
 * Under the design system's in-place sheets (tests and screenshots, [LocalSheetsInPlace]) it's drawn where it's composed.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
public fun FullScreen(
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    if (LocalSheetsInPlace.current != null) {
        Box(Modifier.fillMaxSize()) { content() }
        return
    }
    Dialog(
        onDismissRequest = onBack,
        properties =
            DialogProperties(
                dismissOnBackPress = true,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
    ) {
        val view = LocalView.current
        val window = (view.parent as? DialogWindowProvider)?.window
        DisposableEffect(window) {
            window?.let {
                it.setDimAmount(0f)
                WindowCompat.getInsetsController(it, view).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            }
            onDispose {}
        }
        // A dialog is a composition of its own: its testTags reach UI Automator as resource ids too.
        Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) { content() }
    }
}

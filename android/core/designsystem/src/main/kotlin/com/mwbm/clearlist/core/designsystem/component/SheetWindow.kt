package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Where a screen's sheets show: a [ClearlistBottomSheet] window in the app. Tests and screenshots draw them in place
 * over the screen instead ([inPlaceSheetWindow]): Robolectric never lets a text field in a dialog window settle.
 * Screens read it from [LocalSheetWindow]; the arguments are [ClearlistBottomSheet]'s.
 */
public fun interface SheetWindow {
    @Composable
    public fun Show(
        state: ClearlistSheetState,
        onDismiss: () -> Unit,
        showsGrabber: Boolean,
        containerColor: Color,
        content: @Composable BoxScope.() -> Unit,
    )
}

private val DialogSheetWindow =
    SheetWindow { state, onDismiss, showsGrabber, containerColor, content ->
        ClearlistBottomSheet(onDismiss, state = state, showsGrabber = showsGrabber, containerColor = containerColor, content = content)
    }

/** The sheet drawn where it's composed, sliding up below a [topInset] standing in for the status bar. */
public fun inPlaceSheetWindow(topInset: Dp = 0.dp): SheetWindow =
    SheetWindow { state, onDismiss, showsGrabber, containerColor, content ->
        val inset = with(LocalDensity.current) { topInset.toPx() }
        // A frame first, so the layout has measured the window the sheet slides up in.
        LaunchedEffect(state) {
            withFrameNanos {}
            state.animateTo(state.currentDetent)
        }
        ClearlistSheetLayout(
            state,
            onDismiss,
            showsGrabber = showsGrabber,
            containerColor = containerColor,
            topInset = inset,
            content = content,
        )
    }

/** The window sheets show in: [ClearlistBottomSheet]'s dialog, unless a test provides [inPlaceSheetWindow]. */
public val LocalSheetWindow: ProvidableCompositionLocal<SheetWindow> = staticCompositionLocalOf { DialogSheetWindow }

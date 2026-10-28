package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Where a screen's sheets show, for screens whose tests need to say so: in the app a [ClearlistBottomSheet] (its
 * dialog window, or in place under [LocalSheetsInPlace]). Tests and screenshots draw them in place over the screen
 * instead ([inPlaceSheetWindow]), or wrap that in a popup over the whole window, as Robolectric never lets a text
 * field in a dialog window settle. Screens read it from [LocalSheetWindow]; the arguments are [ClearlistBottomSheet]'s.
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

/**
 * The sheet drawn where it's composed, sliding up below a [topInset] standing in for the status bar: the design
 * system's one in-place sheet ([LocalSheetsInPlace]).
 */
public fun inPlaceSheetWindow(topInset: Dp = 0.dp): SheetWindow =
    SheetWindow { state, onDismiss, showsGrabber, containerColor, content ->
        CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = topInset)) {
            ClearlistBottomSheet(onDismiss, state = state, showsGrabber = showsGrabber, containerColor = containerColor, content = content)
        }
    }

/** The window sheets show in: [ClearlistBottomSheet]'s, unless a test provides [inPlaceSheetWindow]. */
public val LocalSheetWindow: ProvidableCompositionLocal<SheetWindow> = staticCompositionLocalOf { DialogSheetWindow }

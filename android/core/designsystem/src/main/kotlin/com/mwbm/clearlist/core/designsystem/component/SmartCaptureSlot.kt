package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.mwbm.clearlist.core.model.CaptureOrigin

/**
 * ClearList V2's camera and add button (A12, UNI-01; iOS `SmartCaptureButton`, ViewsSmartCapture.swift), for a screen whose
 * module knows nothing of the Smart Inbox: the app fills the slot while V2 is on.
 */
public interface SmartCaptureSlot {
    /** The button and what it opens. [origin] is where the capture is started; [titled] puts words beside the icon. */
    @Composable
    public fun Button(
        origin: CaptureOrigin?,
        titled: Boolean,
        modifier: Modifier,
    )
}

/** Null with V2 off (and in tests and previews), so a V1 screen is as it was. */
public val LocalSmartCapture: ProvidableCompositionLocal<SmartCaptureSlot?> = staticCompositionLocalOf { null }

/** [LocalSmartCapture]'s button, or nothing. */
@Composable
public fun SmartCapture(
    origin: CaptureOrigin?,
    modifier: Modifier = Modifier,
    titled: Boolean = false,
) {
    LocalSmartCapture.current?.Button(origin, titled, modifier)
}

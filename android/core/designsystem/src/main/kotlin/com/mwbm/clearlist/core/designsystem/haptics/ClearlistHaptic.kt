package com.mwbm.clearlist.core.designsystem.haptics

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/**
 * The five haptics iOS plays (iOS `HapticFeedback`, UtilitiesExtensions.swift:165-172: impact light and medium,
 * notification success, warning and error) and the Android feedback each becomes (inventory §3.13). Android
 * plays them only when the person has touch feedback on, as iOS follows its System Haptics switch.
 */
public enum class ClearlistHaptic {
    /** Tab switch, style pick, archive, assign, person filter, mark as template, unchecking an item. */
    LIGHT,

    /** Checking an item, deleting a list, shake, swipe-to-confirm in shopping mode. */
    MEDIUM,

    /** Adding items, creating from a template, clearing collected, restoring, receipts saved, countdown done. */
    SUCCESS,

    /** Swiping an item away. */
    WARNING,

    /** Dictation failing. */
    ERROR,
    ;

    /** The [HapticFeedbackConstants] value on [sdkInt]: CONFIRM and REJECT arrived in API 30. */
    public fun feedbackConstant(sdkInt: Int = Build.VERSION.SDK_INT): Int =
        when (this) {
            LIGHT -> HapticFeedbackConstants.CLOCK_TICK
            MEDIUM -> HapticFeedbackConstants.CONTEXT_CLICK
            SUCCESS -> if (sdkInt >= Build.VERSION_CODES.R) CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY
            WARNING, ERROR -> if (sdkInt >= Build.VERSION_CODES.R) REJECT else HapticFeedbackConstants.LONG_PRESS
        }

    private companion object {
        // HapticFeedbackConstants.CONFIRM and REJECT (API 30), by value so older releases never look them up.
        const val CONFIRM = 16
        const val REJECT = 17
    }
}

/** Plays [haptic] from this view; false if the system didn't. */
public fun View.perform(haptic: ClearlistHaptic): Boolean = performHapticFeedback(haptic.feedbackConstant())

/** A function that plays a [ClearlistHaptic] from the current view. */
@Composable
public fun rememberClearlistHaptics(): (ClearlistHaptic) -> Unit {
    val view = LocalView.current
    return remember(view) { { haptic: ClearlistHaptic -> view.perform(haptic) } }
}

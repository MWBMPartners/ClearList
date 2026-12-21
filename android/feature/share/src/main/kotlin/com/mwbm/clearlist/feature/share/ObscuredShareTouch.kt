package com.mwbm.clearlist.feature.share

import android.view.MotionEvent

/**
 * A touch while this window is covered, fully or in part. The Save button consumes it and does not confirm
 * (the same guard as the deep-link Confirm button).
 */
internal fun obscuredShareTouch(flags: Int): Boolean {
    val mask = MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
    return flags and mask != 0
}

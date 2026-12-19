package com.mwbm.clearlist.widget

import android.view.View
import android.view.ViewTreeObserver
import com.mwbm.clearlist.testing.screenshot.MainLooper

/**
 * Waits until [root] has been drawn once more. The looper is paused, so a frame comes only when the looper has run its
 * traversal; a capture made before that reads the window as it last drew it, a blank page, on some runs and not others.
 */
internal fun awaitDrawn(root: View) {
    var drawn = false
    val listener = ViewTreeObserver.OnDrawListener { drawn = true }
    root.viewTreeObserver.addOnDrawListener(listener)
    try {
        root.invalidate()
        MainLooper.waitFor("the widgets to be drawn") { drawn }
    } finally {
        root.viewTreeObserver.removeOnDrawListener(listener)
    }
}

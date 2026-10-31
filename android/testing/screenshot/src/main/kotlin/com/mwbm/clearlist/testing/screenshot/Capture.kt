package com.mwbm.clearlist.testing.screenshot

import android.os.Build
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage

/** Shows [content] once its window has drawn it ([awaitWindowsDrawn]). */
public fun ComposeContentTestRule.setContentForCapture(content: @Composable () -> Unit) {
    setContent(content)
    awaitWindowsDrawn()
}

/** Captures the root window to [path] once it shows what Compose has now ([awaitWindowsDrawn]). */
public fun ComposeTestRule.captureRoot(path: String) {
    awaitWindowsDrawn()
    onRoot().captureRoboImage(path)
}

/** Captures the whole screen to [path], with any dialog's or menu's window over it, once every window shows what Compose has now. */
@OptIn(ExperimentalRoborazziApi::class)
public fun ComposeTestRule.captureScreen(path: String) {
    awaitWindowsDrawn()
    captureScreenRoboImage(path)
}

/**
 * Draws every window again and waits until it has committed a frame of what Compose has now. At API 37 Robolectric
 * draws windows for real, on HWUI's render thread, and a capture copies the frame a window last committed to its
 * surface. HWUI can leave a window's newest frame uncommitted until the window draws another, and then the capture
 * copies the one before, however long the test waits. Home's rows enter by animating layer properties on the test's
 * clock, which draws no window frame, so the capture's own frame was the first since the window opened; when it was
 * left uncommitted, Soft's "All lists" card came out as invisible as its entrance starts (M6b's undrawn windows fit
 * this too). So a frame that hasn't committed within a few milliseconds is followed by another, which commits it.
 */
public fun ComposeTestRule.awaitWindowsDrawn() {
    val views = onAllNodes(isRoot()).fetchSemanticsNodes().map { (it.root as ViewRootForTest).view }
    for (view in views) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) awaitFrameCommitted(view) else drawAgain(view)
    }
}

@RequiresApi(Build.VERSION_CODES.Q)
private fun ComposeTestRule.awaitFrameCommitted(view: View) {
    var committed = false
    val deadline = System.nanoTime() + DRAWN_TIMEOUT_NANOS
    while (!committed) {
        check(System.nanoTime() < deadline) { "A window committed no frame within ${DRAWN_TIMEOUT_NANOS / 1_000_000} ms" }
        runOnUiThread {
            view.viewTreeObserver.registerFrameCommitCallback { committed = true }
            view.invalidate()
        }
        val next = System.nanoTime() + COMMIT_WAIT_NANOS
        while (!committed && System.nanoTime() < next) {
            waitForIdle()
            if (!committed) Thread.sleep(1)
        }
    }
}

/** Before API 29 there's no frame-commit callback: the window is only drawn again (screenshots run at the target SDK). */
private fun ComposeTestRule.drawAgain(view: View) {
    runOnUiThread { view.invalidate() }
    waitForIdle()
}

/** How long a frame gets to commit (it takes a millisecond or two) before the window draws another. */
private const val COMMIT_WAIT_NANOS = 20_000_000L
private const val DRAWN_TIMEOUT_NANOS = 5_000_000_000L

package com.mwbm.clearlist.wear

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.wear.compose.material3.TimeSource
import androidx.wear.compose.material3.TimeText
import com.mwbm.clearlist.core.wear.WatchState
import com.mwbm.clearlist.testing.screenshot.captureScreen
import com.mwbm.clearlist.wear.ui.WatchApp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

/**
 * The watch's screens on a large round watch (227 dp, Wear OS's "Large Round") and a square one (180 dp, "Square"),
 * src/test/screenshots/watch/<screen>-<round|square>.png, beside iOS's Apple Watch Series 11 46 mm references,
 * docs/ios-reference/watch/<screen>.png (tools/ios_gallery_watch.patch: the same lists, 19:02 on the clock). `check`
 * compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WatchScreenshotTest(
    private val shape: String,
) {
    @get:Rule
    val compose = createComposeRule()

    private val clock =
        object : TimeSource {
            @Composable
            override fun currentTime(): String = "19:02"
        }

    private fun capture(
        screen: String,
        state: WatchState,
        open: String? = null,
    ) {
        RuntimeEnvironment.setQualifiers(
            if (shape == "round") {
                "w227dp-h227dp-small-notlong-round-watch-xhdpi-keyshidden-nonav"
            } else {
                "w180dp-h180dp-small-notlong-notround-watch-xhdpi-keyshidden-nonav"
            },
        )
        compose.setContent {
            WatchApp(
                state = state,
                onToggle = { _, _ -> },
                onDismissError = {},
                openList = open,
                animate = false,
                timeText = { TimeText(timeSource = clock) },
            )
        }
        compose.waitForIdle()
        compose.captureScreen("src/test/screenshots/watch/$screen-$shape.png")
    }

    /** iOS `home`: Groceries featured, then Other Lists. */
    @Test
    fun home() = capture("home", WatchGallery.state())

    /** iOS `home-empty`. */
    @Test
    fun homeEmpty() = capture("home-empty", WatchState())

    /** iOS `detail`: 2 of 5. */
    @Test
    fun detail() = capture("detail", WatchGallery.state(), WatchGallery.GROCERIES)

    /** iOS `detail-done`: All Done! over Collected (5). */
    @Test
    fun detailDone() = capture("detail-done", WatchGallery.state(done = true), WatchGallery.GROCERIES)

    /** iOS `detail-readonly`: a view-only list's rows, dimmed. */
    @Test
    fun detailReadOnly() = capture("detail-readonly", WatchGallery.state(readOnly = true), WatchGallery.GROCERIES)

    /** iOS `detail-offline`: no phone link, the rows dimmed. */
    @Test
    fun detailOffline() = capture("detail-offline", WatchGallery.state(ready = false), WatchGallery.GROCERIES)

    /** iOS `alert`: Couldn't Sync Changes. */
    @Test
    fun alert() = capture("alert", WatchGallery.state(error = "This list is read-only. Open ClearList to refresh your access."))

    /** iOS `notfound`. */
    @Test
    fun notFound() = capture("notfound", WatchGallery.state(), "gone")

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun shapes(): List<Array<Any>> = listOf(arrayOf("round"), arrayOf("square"))
    }
}

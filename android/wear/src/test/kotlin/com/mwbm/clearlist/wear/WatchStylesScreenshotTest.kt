package com.mwbm.clearlist.wear

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.TimeSource
import androidx.wear.compose.material3.TimeText
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.wear.CookingGlance
import com.mwbm.clearlist.core.wear.WatchState
import com.mwbm.clearlist.testing.screenshot.captureScreen
import com.mwbm.clearlist.wear.ui.WatchApp
import com.mwbm.clearlist.wear.ui.WatchApprovalsScreen
import com.mwbm.clearlist.wear.ui.WatchChoresScreen
import com.mwbm.clearlist.wear.ui.WatchShoppingScreen
import com.mwbm.clearlist.wear.ui.WatchTheme
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode
import java.time.Instant

/**
 * The watch in each of the app's styles (docs/widgets/DESIGN.md §3.3, §9.2; W39) on a large round and a square watch, Home and a
 * list in every style, and Shopping, Approvals and Chores in every style on the round one (Native on the square one too), over
 * `WatchGalleryV2`'s lists: `src/test/screenshots/watch-styles/<screen>-<style>-<round|square>.png`. The wrist is always dark, so
 * there's no light mode. Native with a v1 snapshot is the original goldens' (`WatchScreenshotTest`), unchanged.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WatchStylesScreenshotTest(
    private val shape: String,
    private val look: String,
) {
    private val style = AppStyle.fromRaw(look)!!

    @get:Rule
    val compose = createComposeRule()

    private val clock =
        object : TimeSource {
            @Composable
            override fun currentTime(): String = "19:02"
        }

    private fun qualifiers() {
        RuntimeEnvironment.setQualifiers(
            if (shape == "round") {
                "w227dp-h227dp-small-notlong-round-watch-xhdpi-keyshidden-nonav"
            } else {
                "w180dp-h180dp-small-notlong-notround-watch-xhdpi-keyshidden-nonav"
            },
        )
    }

    private fun app(
        screen: String,
        state: WatchState,
        open: String? = null,
    ) {
        qualifiers()
        compose.setContent {
            WatchApp(state = state, onToggle = {
                _,
                _,
                ->
            }, onDismissError = {}, openList = open, animate = false, timeText = { TimeText(timeSource = clock) })
        }
        compose.waitForIdle()
        compose.captureScreen("src/test/screenshots/watch-styles/$screen-${state.style.raw}-$shape.png")
    }

    private fun direct(
        screen: String,
        state: WatchState,
        content: @Composable () -> Unit,
    ) {
        qualifiers()
        compose.setContent { WatchTheme(state.style) { AppScaffold(timeText = { TimeText(timeSource = clock) }) { content() } } }
        compose.waitForIdle()
        compose.captureScreen("src/test/screenshots/watch-styles/$screen-${state.style.raw}-$shape.png")
    }

    /** Shopping, Approvals and Chores: every style on the round watch, Native on the square one. */
    private fun only() = assumeTrue(shape == "round" || style == AppStyle.NATIVE)

    @Test
    fun home() = app("home", WatchGalleryV2.state(style))

    @Test
    fun detail() = app("detail", WatchGalleryV2.state(style), WatchGalleryV2.GROCERIES)

    /** The phone's cooking step above the lists, paused so nothing ticks. */
    @Test
    fun cooking() {
        only()
        val step =
            CookingGlance(
                stepId = "s",
                text = "Simmer the lentils and carrots until soft.",
                number = 2,
                total = 5,
                status = CookingGlance.Status.PAUSED,
                remaining = 540,
                endsAt = null,
                expiresAt = Instant.parse("2100-01-01T00:00:00Z"),
                canTap = true,
            )
        app("cooking", WatchGalleryV2.state(style).copy(cooking = step))
    }

    @Test
    fun shopping() {
        only()
        val state = WatchGalleryV2.state(style)
        direct("shopping", state) { WatchShoppingScreen(state, WatchGalleryV2.GROCERIES, { _, _ -> }, animate = false) }
    }

    @Test
    fun approvals() {
        only()
        val state = WatchGalleryV2.state(style)
        direct("approvals", state) { WatchApprovalsScreen(state) { _, _ -> } }
    }

    @Test
    fun chores() {
        only()
        val state = WatchGalleryV2.state(style)
        direct("chores", state) { WatchChoresScreen(state) { _, _ -> } }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}")
        fun looks(): List<Array<Any>> = listOf("round", "square").flatMap { shape -> AppStyle.entries.map { arrayOf<Any>(shape, it.raw) } }
    }
}

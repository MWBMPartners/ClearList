package com.mwbm.clearlist.feature.share

import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The share sheet light and dark (src/test/screenshots/share/<state>-<mode>.png) beside iOS's ClearlistShare in
 * docs/ios-reference/share/sharetarget-<state>-<mode>.png (tools/capture_ios_extensions.sh), with the same shares
 * over the style gallery's lists. `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class ShareScreenshotTest(
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(
        name: String,
        state: ShareState,
    ) {
        compose.setContentForCapture { ShareFrame(dark) { ShareSheet(state, ShareActions()) {} } }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/share/$name-${if (dark) "dark" else "light"}.png")
    }

    /** iOS `sharetarget-items-*`: four items from shared text, Groceries chosen. */
    @Test
    fun items() = capture("items", ShareSamples.state(ShareSamples.items))

    /** iOS `sharetarget-recipe-*`: a page's title as the item, its host as the recipe. */
    @Test
    fun recipe() = capture("recipe", ShareSamples.state(ShareSamples.recipe))

    /** iOS `sharetarget-travel-*`: a flight booking's Travel Booking form. */
    @Test
    fun travel() = capture("travel", ShareSamples.state(ShareSamples.travel))

    /** iOS `sharetarget-nolists-*`: no lists on the phone. */
    @Test
    fun noLists() = capture("nolists", ShareSamples.state(ShareSamples.items, lists = emptyList()))

    /** iOS `sharetarget-unticked-*`: Eggs ticked off. */
    @Test
    fun unticked() {
        val state = ShareSamples.state(ShareSamples.items)
        capture("unticked", state.copy(form = state.form?.toggle(1)))
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun modes(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
    }
}

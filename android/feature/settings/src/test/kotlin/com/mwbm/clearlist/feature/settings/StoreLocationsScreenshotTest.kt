package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.featureslogic.LocationAccess
import com.mwbm.clearlist.core.featureslogic.LocationProblem
import com.mwbm.clearlist.testing.screenshot.captureRoot
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneId

/**
 * Settings ▸ Store Locations in each style, light and dark, beside docs/ios-reference/stores/ (tools/ios_gallery_stores.patch,
 * tools/capture_ios_components.sh): the three stores with location allowed all the time (stores), not yet asked
 * (stores-required), only while in use (stores-alerts-off), none saved (stores-empty), "Add Store" up (stores-add), and
 * "Location Unavailable" after a refusal (stores-denied). Written to src/test/screenshots/stores/; `check` compares them
 * pixel for pixel. The prompts are drawn in place over a dim, as a dialog window centres them.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class StoreLocationsScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val mode get() = if (dark) "dark" else "light"

    private fun capture(
        name: String,
        content: @Composable () -> Unit,
    ) {
        compose.showSettings(style, dark, content)
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.captureRoot("src/test/screenshots/stores/$name-${style.raw}-$mode.png")
    }

    @Composable
    private fun page(state: StoreLocationsState = StoreLocationsSamples.state()) =
        StoreLocationsFrame(style, dark) { onBack -> StoreLocationsPage(state, StoreLocationsActions(), onBack, zone = LONDON) }

    @Test
    fun stores() = capture("stores") { page() }

    @Test
    fun required() = capture("stores-required") { page(StoreLocationsSamples.state(LocationAccess.NOT_DETERMINED)) }

    @Test
    fun alertsOff() = capture("stores-alerts-off") { page(StoreLocationsSamples.state(LocationAccess.WHEN_IN_USE)) }

    @Test
    fun empty() = capture("stores-empty") { page(StoreLocationsSamples.state(stores = emptyList())) }

    @Test
    fun add() =
        capture("stores-add") {
            Box {
                page()
                WithPrompts(CenteredPrompts) { AddStorePrompt("", {}, {}, {}) }
            }
        }

    @Test
    fun denied() =
        capture("stores-denied") {
            Box {
                page(StoreLocationsSamples.state(LocationAccess.DENIED))
                WithPrompts(CenteredPrompts) { LocationProblemPrompt(LocationProblem.DENIED, StoreLocationsActions()) }
            }
        }

    /** Android only (no iOS reference): the background-location disclosure over the page, as Turn On Arrival Alerts raises it. */
    @Test
    fun backgroundDisclosure() =
        capture("stores-background") {
            Box {
                page(StoreLocationsSamples.state(LocationAccess.WHEN_IN_USE))
                WithPrompts(CenteredPrompts) { BackgroundLocationDisclosure(StoreLocationsActions()) }
            }
        }

    companion object {
        private val LONDON: ZoneId = ZoneId.of("Europe/London")

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

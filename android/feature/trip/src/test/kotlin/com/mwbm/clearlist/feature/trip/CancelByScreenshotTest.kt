package com.mwbm.clearlist.feature.trip

import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.featureslogic.CancelBy
import com.mwbm.clearlist.core.featureslogic.StoredCancelBy
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneId

/** The cancel-by editor (ClearList V2 G1) in each style, light and dark (src/test/screenshots/cancel-by/<style>-<mode>.png). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS)
class CancelByScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun editor() {
        val stored = StoredCancelBy(checkNotNull(CancelBy.parse("2027-03-01 18:00 Europe/Lisbon")), zoneAssumed = true)
        compose.mainClock.autoAdvance = false
        compose.setContentForCapture {
            TripFrame(style, dark) {
                CancelByEditor(stored, "2027-03-04", ZoneId.of("Europe/London"), TripGallery.NOW, onDismiss = {}, save = {})
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/cancel-by/${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

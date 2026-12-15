package com.mwbm.clearlist.feature.trip

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.feature.listdetail.ListBills
import com.mwbm.clearlist.testing.screenshot.captureScreen
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The trip's More menu with its bill entries (seams review S1; iOS trip-menu-bills-(1)): Scan Bill and Bills (1) in a section of
 * their own after the first section (which ends with Shift Later Plans since the UI clean-up), Native light, as
 * src/test/screenshots/trip-menu-bills/native-light.png. Since F6 the trip's own menu also offers Add Stay… (its stops have nights),
 * above Add Stop.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS)
class TripBillsScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun menuWithBills() {
        val harness = TripHarness()
        val bills = TripBillsState(mapOf(harness.root.id to ListBills(count = 1, offersScan = true)))
        compose.mainClock.autoAdvance = false
        compose.setContentForCapture {
            TripFrame { TripScreen(harness.state, harness.actions, onBack = {}, billsUi = TripBillsUi(bills), initialMenuOpen = true) }
        }
        compose.mainClock.advanceTimeBy(500)
        compose.captureScreen("src/test/screenshots/trip-menu-bills/native-light.png")
    }
}

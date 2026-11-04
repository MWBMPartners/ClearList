package com.mwbm.clearlist.screens

import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.di.ClockModule
import com.mwbm.clearlist.testing.screenshot.captureScreen
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Clock

/**
 * The main screens in ar-XB (M14b), the pseudo-locale debug builds make from the English strings: right to left,
 * every word reversed and bracketed, so a string left in code, a layout that doesn't mirror or an icon that does when
 * it shouldn't shows (6 images in src/test/screenshots/rtl). iOS mirrors its layout the same way in a right-to-left
 * language; it has none yet, and neither has Android, so these keep the layout ready for one.
 */
@HiltAndroidTest
@UninstallModules(ClockModule::class)
@Config(application = HiltTestApplication::class, qualifiers = "ar-rXB-w360dp-h780dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class RightToLeftScreensTest : MainScreensTest() {
    /** The month its images were recorded in, whatever today's (a list's seasonal chips follow it). */
    @BindValue
    @JvmField
    val recordedClock: Clock = MainScreensTest.recordedMonth()

    private fun capture(screen: Screen) {
        open(screen)
        assertEquals(View.LAYOUT_DIRECTION_RTL, layoutDirection())
        compose.captureScreen("src/test/screenshots/rtl/${screen.file}.png")
    }

    @Test
    fun home() = capture(Screen.HOME)

    @Test
    fun list() = capture(Screen.LIST)

    @Test
    fun `item details`() = capture(Screen.ITEM_DETAILS)

    @Test
    fun settings() = capture(Screen.SETTINGS)

    @Test
    fun shopping() = capture(Screen.SHOPPING)

    @Test
    fun analytics() = capture(Screen.ANALYTICS)
}

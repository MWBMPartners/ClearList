package com.mwbm.clearlist.screens

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.di.ClockModule
import com.mwbm.clearlist.testing.screenshot.TextFit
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
 * The main screens at the largest font and display size together, as checked on the API 37 emulator (iteration 115):
 * a Pixel 9's largest display size is 540 dpi for its 1080 × 2424 pixels, 320 × 718 dp, and its largest font 2.0.
 * Recorded in src/test/screenshots/largest and checked as [FontScaleScreensTest] checks font scale 2.0 alone ([TextFit]):
 * the emulator showed Settings ▸ AI & Automation's switch label splitting "Automation", Item Details' price splitting
 * "0.00", and its rows' labels running into their values.
 */
@HiltAndroidTest
@UninstallModules(ClockModule::class)
@Config(application = HiltTestApplication::class, qualifiers = "w320dp-h718dp-xhdpi", fontScale = 2.0f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class LargestDisplayScreensTest : MainScreensTest() {
    /** The month its images were recorded in, whatever today's (a list's seasonal chips follow it). */
    @BindValue
    @JvmField
    val recordedClock: Clock = MainScreensTest.recordedMonth()

    @Test
    fun `v2 home in Ledger`() = check(Screen.V2_HOME, AppStyle.LEDGER)

    @Test
    fun `v2 home in Tint`() = check(Screen.V2_HOME, AppStyle.TINT)

    @Test
    fun `v2 home in Soft`() = check(Screen.V2_HOME, AppStyle.SOFT)

    @Test
    fun `v2 home in Compact`() = check(Screen.V2_HOME, AppStyle.COMPACT)

    private fun check(
        screen: Screen,
        style: AppStyle = AppStyle.NATIVE,
    ) {
        open(screen, style)
        assertEquals(2.0f, context.resources.configuration.fontScale)
        val problems = TextFit.problems(compose, compose.density)
        val suffix = if (style == AppStyle.NATIVE) "" else "-${style.raw}"
        compose.captureScreen("src/test/screenshots/largest/${screen.file}$suffix.png")
        assertEquals("$screen:\n" + problems.joinToString("\n"), 0, problems.size)
    }

    @Test
    fun home() = check(Screen.HOME)

    @Test
    fun list() = check(Screen.LIST)

    @Test
    fun `item details`() = check(Screen.ITEM_DETAILS)

    @Test
    fun settings() = check(Screen.SETTINGS)

    @Test
    fun shopping() = check(Screen.SHOPPING)

    @Test
    fun analytics() = check(Screen.ANALYTICS)

    @Test
    fun `v2 home`() = check(Screen.V2_HOME)

    @Test
    fun `v2 home section`() = check(Screen.V2_SECTION)

    @Test
    fun `v2 customise home`() = check(Screen.V2_CUSTOMISE)

    @Test
    fun `v2 groups`() = check(Screen.V2_GROUPS)

    @Test
    fun `v2 insights`() = check(Screen.V2_INSIGHTS)
}

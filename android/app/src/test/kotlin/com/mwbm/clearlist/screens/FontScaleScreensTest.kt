package com.mwbm.clearlist.screens

import androidx.test.ext.junit.runners.AndroidJUnit4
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
 * The main screens at font scale 2.0, Android's largest (M14a): recorded in src/test/screenshots/fontscale for review,
 * and checked that no text is cut off, splits a word or runs into the next ([TextFit]). All the app's sizes are in sp,
 * iOS's fixed-size text included (inventory §3.6), so everything doubles: a line may wrap, or end in "…" where iOS also
 * limits it to a line, but never lose letters to a clip. Text shrinks to fit only where iOS lets it
 * (`minimumScaleFactor(0.8)` on Analytics' nutrition figures), and then by a fifth of its scaled size at most.
 * [LargestDisplayScreensTest] adds the largest display size.
 */
@HiltAndroidTest
@UninstallModules(ClockModule::class)
@Config(application = HiltTestApplication::class, qualifiers = "w360dp-h780dp-hdpi", fontScale = 2.0f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class FontScaleScreensTest : MainScreensTest() {
    /** The month its images were recorded in, whatever today's (a list's seasonal chips follow it). */
    @BindValue
    @JvmField
    val recordedClock: Clock = MainScreensTest.recordedMonth()

    private fun check(screen: Screen) {
        open(screen)
        assertEquals(2.0f, context.resources.configuration.fontScale)
        val problems = TextFit.problems(compose, compose.density)
        compose.captureScreen("src/test/screenshots/fontscale/${screen.file}.png")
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

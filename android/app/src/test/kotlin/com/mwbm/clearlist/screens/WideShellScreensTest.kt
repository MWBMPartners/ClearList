package com.mwbm.clearlist.screens

import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.di.ClockModule
import com.mwbm.clearlist.testing.screenshot.TextFit
import com.mwbm.clearlist.testing.screenshot.captureScreen
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Clock

/**
 * ClearList V2's tabs on a wide window (a tablet or an unfolded phone, 900 dp): a rail down the leading edge in every
 * style, no tab bar at the foot, the screen beside it held to 720 dp, and Back where it was. V1 keeps its own bar at
 * any width. Images are recorded in src/test/screenshots/wide.
 */
@HiltAndroidTest
@UninstallModules(ClockModule::class)
@Config(application = HiltTestApplication::class, qualifiers = "w900dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(ParameterizedRobolectricTestRunner::class)
class WideShellScreensTest(
    private val style: AppStyle,
) : MainScreensTest() {
    /** The month its images were recorded in, whatever today's (a list's seasonal chips follow it). */
    @BindValue
    @JvmField
    val recordedClock: Clock = recordedMonth()

    private fun rails() = compose.onAllNodesWithTag("tab-rail").fetchSemanticsNodes().size

    private fun check(
        screen: Screen,
        content: String?,
    ) {
        open(screen, style)
        assertEquals(1, rails())
        val rail = compose.onNodeWithTag("tab-rail").getBoundsInRoot()
        assertEquals(0.dp, rail.left)
        if (content != null) {
            val bounds = compose.onNodeWithTag(content).getBoundsInRoot()
            assertTrue("$content at $bounds beside $rail", bounds.left >= rail.right && bounds.right - bounds.left <= 720.dp)
        }
        assertEquals(emptyList<String>(), TextFit.problems(compose, compose.density))
        compose.captureScreen("src/test/screenshots/wide/${screen.file}-${style.raw}.png")
    }

    @Test
    fun home() = check(Screen.V2_HOME, "dashboard")

    @Test
    fun lists() = check(Screen.V2_LISTS, null)

    @Test
    fun groups() = check(Screen.V2_GROUPS, "groups-home")

    @Test
    fun `the rail is everyone's, with V2 off too`() {
        open(Screen.HOME, style)
        assertEquals(1, rails())
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun styles(): List<Array<Any>> = AppStyle.entries.map { arrayOf(it) }
    }
}

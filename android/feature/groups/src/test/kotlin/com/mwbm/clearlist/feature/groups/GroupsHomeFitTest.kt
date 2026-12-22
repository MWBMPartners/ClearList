package com.mwbm.clearlist.feature.groups

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.testing.screenshot.TextFit
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

/**
 * V2's Groups tab at font scale 2.0 on the narrowest screen (320 dp), left to right and right to left, in every style:
 * nothing cut off, splitting a word or running into its neighbour, with a group and a project and with none. Images are recorded in
 * src/test/screenshots/groups/fit-*.png.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w320dp-h874dp-hdpi", fontScale = 2.0f)
class GroupsHomeFitTest(
    private val style: ClearlistStyle,
    private val direction: LayoutDirection,
) {
    @get:Rule
    val compose = createComposeRule()

    private val suffix = "${style.raw}-${if (direction == LayoutDirection.Rtl) "rtl" else "ltr"}"

    private fun check(
        name: String,
        state: GroupsHomeState,
    ) {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = false) {
                CompositionLocalProvider(LocalLayoutDirection provides direction) { GroupsHomeFrame(state, {}, {}, {}, onNewProject = {}) }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals(2.0f, compose.density.fontScale)
        assertEquals(emptyList<String>(), TextFit.problems(compose, compose.density))
        compose.captureRoot("src/test/screenshots/groups/$name-$suffix.png")
    }

    @Test
    fun groups() {
        check(
            "fit-groups-home",
            GroupsHomeState(
                groups =
                    listOf(
                        GroupsHomeRow(UUID(0, 1), "Family holiday", "🏖️", 3, 12, listOf("Packing", "Tickets", "Food"), people = 3),
                        GroupsHomeRow(UUID(0, 2), "Neighbourhood allotment volunteers", "🥕", 1, 1, listOf("Seeds"), people = 24),
                    ),
                projects = listOf(GroupsHomeProject(UUID(0, 3), "Neighbourhood celebration", "🎉", "Dinner party", 2, 11)),
                loaded = true,
            ),
        )
        compose.onNodeWithTag("groups-row-Family holiday").assertExists()
    }

    @Test
    fun empty() = check("fit-groups-home-empty", GroupsHomeState(loaded = true))

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> LayoutDirection.entries.map { arrayOf(style, it) } }
    }
}

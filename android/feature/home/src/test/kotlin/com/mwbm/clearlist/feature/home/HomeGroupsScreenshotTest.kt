package com.mwbm.clearlist.feature.home

import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone
import java.util.UUID

/**
 * Home with a group (docs/groups/DESIGN.md §5.3 1) in each style, light and dark (src/test/screenshots/home-groups/<state>-<style>-<mode>.png):
 * the "Holiday" group card expanded over the gallery's lists, which two of them sit in, and collapsed. The plain lists below it
 * are the ordinary rows, unchanged. `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = HOME_QUALIFIERS)
class HomeGroupsScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val zone = TimeZone.getDefault()

    @Before
    fun london() = TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))

    @After
    fun restore() = TimeZone.setDefault(zone)

    private val group =
        ClearList(
            id = UUID.fromString("00000000-0000-4000-8000-000000000a01"),
            name = "Holiday",
            emoji = "🏖️",
            accentColorHex = "#FF9500",
            layout = GroupLayout.GROUP,
            createdAt = HomeSamples.seededAt,
            updatedAt = HomeSamples.seededAt,
        )

    private fun state(collapsed: Boolean): HomeState {
        val seed = HomeSamples.seed()
        // The first two lists that aren't pinned go into the group.
        val inside =
            seed.lists
                .filter { !it.isPinned && !it.isArchived }
                .take(2)
                .map { it.id }
                .toSet()
        val lists = seed.lists.map { if (it.id in inside) it.copy(groupId = group.id) else it } + group
        return HomeSamples.state(seed = seed.copy(lists = lists)).copy(collapsedGroups = if (collapsed) setOf(group.id) else emptySet())
    }

    private fun shoot(
        name: String,
        state: HomeState,
    ) {
        compose.setContentForCapture { ClearlistTheme(style = style, darkMode = dark) { HomeFrame(state) } }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/home-groups/$name-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    @Test
    fun expanded() = shoot("group-expanded", state(collapsed = false))

    @Test
    fun collapsed() = shoot("group-collapsed", state(collapsed = true))

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

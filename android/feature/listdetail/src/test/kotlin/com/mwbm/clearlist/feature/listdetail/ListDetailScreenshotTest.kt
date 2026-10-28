package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A list's screen in each style, light and dark, with the iOS style gallery's data, for review beside the iOS
 * captures in docs/ios-reference/components (`list-…`, `grocery-…`): src/test/screenshots/<screen>/<style>-<mode>.png.
 * `check` compares them pixel for pixel. More aisles has no iOS capture (the gallery doesn't seed it).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class ListDetailScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(
        screen: String,
        state: ListDetailState,
    ) = compose.captureListScreen(screen, style, dark, state)

    /** iOS `list-<style>-<mode>.png`: "Things to do with the LOML". */
    @Test
    fun list() = capture("list", Gallery.state(Gallery.loml, Gallery.lomlItems))

    /** iOS `grocery-<style>-<mode>.png`: Groceries with Milk to get and three collected. */
    @Test
    fun grocery() = capture("grocery", Gallery.state(Gallery.groceries, Gallery.groceryItems))

    /** A bigger shop: five aisles in the default store order, amounts, two collected. */
    @Test
    fun groceryAisles() = capture("grocery-aisles", Gallery.state(Gallery.groceries, Gallery.bigShopItems))

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

/**
 * The screen's other states in each style, light: the Collected group open, a budget, a view-only shared copy, the
 * sort menu, edit mode and an empty list. The iOS gallery doesn't seed these, so there is no iOS capture of them.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class ListDetailStatesScreenshotTest(
    private val style: ClearlistStyle,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(
        screen: String,
        state: ListDetailState,
        sortMenu: Boolean = false,
    ) = compose.captureListScreen(screen, style, dark = false, state, sortMenu)

    /** The Collected group open, most recently collected first, with Clear. */
    @Test
    fun collected() = capture("collected", Gallery.state(Gallery.groceries, Gallery.groceryItems, expanded = true))

    /** The budget banner: £33.40 of £40, past 80%. */
    @Test
    fun budget() = capture("budget", Gallery.state(Gallery.groceries.copy(budget = 40.0), Gallery.pricedItems))

    /** A view-only shared copy: the people in the header, who added each item, who's shopping, the viewer footer. */
    @Test
    fun viewer() =
        capture(
            "viewer",
            Gallery.state(Gallery.viewerCopy, Gallery.viewerItems, members = Gallery.viewerMembers, shoppers = listOf("Aleesha")),
        )

    /** More ▸ Sort By, open. */
    @Test
    fun sortMenu() = capture("sort-menu", Gallery.state(Gallery.loml, Gallery.lomlItems), sortMenu = true)

    /** Edit mode: each aisle's rows with their grips. */
    @Test
    fun reorder() = capture("reorder", Gallery.state(Gallery.groceries, Gallery.bigShopItems, reordering = true))

    /** An empty list. */
    @Test
    fun empty() = capture("empty", Gallery.state(Gallery.loml, emptyList()))

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.map { arrayOf<Any>(it) }
    }
}

/**
 * Draws the screen for [state] in [style] under a phone's status bar, at the gallery's fixed time, and captures it to
 * src/test/screenshots/[screen]/<style>-<mode>.png. With the sort menu open, the menu is a popup window of its own,
 * so the capture takes the whole screen.
 */
@OptIn(ExperimentalRoborazziApi::class)
private fun ComposeContentTestRule.captureListScreen(
    screen: String,
    style: ClearlistStyle,
    dark: Boolean,
    state: ListDetailState,
    sortMenu: Boolean = false,
) {
    setContentForCapture {
        ClearlistTheme(style = style, darkMode = dark) {
            CompositionLocalProvider(LocalNow provides { Gallery.NOW }) {
                PhoneFrame(checkNotNull(state.content).list) {
                    ListDetailScreen(state, ListDetailActions(), initialMenuOpen = sortMenu, initialSortMenuOpen = sortMenu)
                }
            }
        }
    }
    val path = "src/test/screenshots/$screen/${style.raw}-${if (dark) "dark" else "light"}.png"
    if (sortMenu) captureScreenRoboImage(path) else onRoot().captureRoboImage(path)
}

/** The iPhone 17 Pro the iOS references were captured on, 402 × 874 pt, less the home indicator, at 1.5×. */
const val SCREENSHOT_QUALIFIERS: String = "w402dp-h840dp-hdpi"

package com.mwbm.clearlist.feature.newlist

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The New List sheet in each style, light and dark, as the iOS style gallery opens it (a grocery default, no templates
 * or receipts): src/test/screenshots/newlist/newlist-<style>-<mode>.png beside
 * docs/ios-reference/components/newlist-<style>-<mode>.png (taken at the large detent, which the keyboard raises it
 * to; here no keyboard covers its lower half). `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class NewListScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun opened() {
        compose.showNewList(style, dark) { NewListFrame(NewListSamples.opened) }
        compose.onRoot().captureRoboImage("src/test/screenshots/newlist/newlist-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

/**
 * The sheet's other states in each style (light): its 0.68 detent before a keyboard raises it, a kind picked far
 * along the picker (scrolled into the middle), the name suggesting a kind with the suggested budget showing, and a
 * template chosen with a budget set (src/test/screenshots/newlist/<state>-<style>-light.png).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class NewListStatesScreenshotTest(
    private val style: ClearlistStyle,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(name: String) = compose.onRoot().captureRoboImage("src/test/screenshots/newlist/$name-${style.raw}-light.png")

    private fun kind(id: String): ListKind = ListKind.all.first { it.id == id }

    @Test
    fun fraction() {
        compose.showNewList(style, dark = false) { NewListFrame(NewListSamples.opened, detent = NewListDetents.first()) }
        capture("fraction")
    }

    @Test
    fun kindPicked() {
        val form = NewListSamples.grocery.picking(kind("camping"))
        compose.showNewList(style, dark = false) { NewListFrame(NewListState(form), focusesName = false) }
        capture("kind")
    }

    @Test
    fun suggestion() {
        val form = NewListSamples.grocery.typing("Sam's wedding")
        compose.showNewList(style, dark = false) { NewListFrame(NewListState(form, suggestedBudget = 75.0)) }
        capture("suggestion")
    }

    @Test
    fun budgetSet() {
        val weekly = NewListSamples.templates.last()
        val form =
            NewListSamples.grocery
                .choosing(weekly.list)
                .typing("Weekly shop")
                .withBudgetText("80.00")
        compose.showNewList(style, dark = false) {
            NewListFrame(
                NewListState(form, NewListSamples.templates, suggestedBudget = 75.0),
                detent = SheetDetent.Large,
                focusesName = false,
            )
        }
        capture("budget")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.map { arrayOf(it) }
    }
}

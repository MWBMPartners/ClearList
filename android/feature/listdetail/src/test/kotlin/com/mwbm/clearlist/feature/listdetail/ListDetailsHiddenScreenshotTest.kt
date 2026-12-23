package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.mwbm.clearlist.core.data.WhenWhere
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.captureScreen
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A list narrowed by a detail, with "Some items are hidden", and the menu's Details page over it, in each style, light and
 * dark, and at the largest text: src/test/screenshots/details-<hidden|menu>/<style>-<variant>.png. Made-up data.
 */
abstract class ListDetailsHiddenShots(
    private val style: ClearlistStyle,
    private val variant: String,
) : ViewModelTestBase() {
    @get:Rule
    val compose = createComposeRule()

    private fun book(
        n: Int,
        name: String,
        year: Int,
    ) = ListItem(
        id = id(n),
        name = name,
        sortOrder = n,
        createdAt = t0,
        factsJson = """{"v":1,"fields":[{"id":"f1","label":"Year","kind":"number","number":"$year","basis":"you"}]}""",
    )

    private fun tap(text: String) = compose.onNodeWithText(text).performClick()

    private fun menu() {
        // Pressed by its action, not by a touch: a touch leaves a ripple that fades in real time, so no two runs draw it alike.
        compose.onNodeWithContentDescription("More options").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("list-details").performClick()
    }

    @Test
    fun hidden() =
        runTest {
            val items = listOf(book(20, "A newer book with a rather long title", 2001), book(21, "An older one", 1999))
            val screen = screen { it.insertList(groceries, items) }
            val smart = ListSmartEntry(screen.vm.extras, WhenWhere(prefs, { "test" }, NoPhotoPlaces), {}) {}
            compose.setContentForCapture {
                ClearlistTheme(style = style, darkMode = variant == "dark") {
                    CompositionLocalProvider(LocalNow provides { now }, LocalListSmart provides smart) {
                        ListDetailScreen(Gallery.state(groceries, items), ListDetailActions())
                    }
                }
            }
            menu()
            tap("Filter")
            tap("Year")
            tap("1999")
            compose.waitForIdle()
            compose.captureRoot("src/test/screenshots/details-hidden/${style.raw}-$variant.png")
            menu()
            compose.waitForIdle()
            compose.captureScreen("src/test/screenshots/details-menu/${style.raw}-$variant.png")
        }

    companion object {
        fun styled(vararg variants: String): List<Array<Any>> =
            ClearlistStyle.entries.flatMap { style -> variants.map { arrayOf<Any>(style, it) } }
    }
}

@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-$SCREENSHOT_QUALIFIERS")
class ListDetailsHiddenScreenshotTest(
    style: ClearlistStyle,
    variant: String,
) : ListDetailsHiddenShots(style, variant) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun cases(): List<Array<Any>> = ListDetailsHiddenShots.styled("light", "dark")
    }
}

@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-$SCREENSHOT_QUALIFIERS", fontScale = 2.0f)
class ListDetailsHiddenLargeScreenshotTest(
    style: ClearlistStyle,
    variant: String,
) : ListDetailsHiddenShots(style, variant) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun cases(): List<Array<Any>> = ListDetailsHiddenShots.styled("large")
    }
}

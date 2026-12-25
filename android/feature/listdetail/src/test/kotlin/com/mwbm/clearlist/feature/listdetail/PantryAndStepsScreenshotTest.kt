package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.AtHome
import com.mwbm.clearlist.core.featureslogic.Pantry
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.featureslogic.RecipeForm
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.captureScreen
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The pantry ("What's at Home"), its form and the recipe editor's step order in each style, light and dark, and at the
 * largest text: src/test/screenshots/v2-<screen>/<style>-<variant>.png. Made-up data.
 */
abstract class PantryAndStepsShots(
    private val style: ClearlistStyle,
    private val variant: String,
) {
    @get:Rule
    val compose = createComposeRule()

    private val today = "2026-12-22"

    private val entries =
        listOf(
            Pantry.Entry("1", "Rice", "500 g", "2026-12-20"),
            Pantry.Entry("2", "Chopped tomatoes", "3 tins", today),
            Pantry.Entry("3", "Extra virgin olive oil", "", "2026-10-02"),
        )

    private fun show(content: @Composable () -> Unit) =
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = variant == "dark") {
                Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) { content() }
            }
        }

    private fun path(screen: String) = "src/test/screenshots/v2-$screen/${style.raw}-$variant.png"

    private val page =
        AtHome.Page(
            listOf(
                AtHome.Thing("milk", "", AtHome.Thing.Level.ENOUGH, 2, 7, "2026-12-20"),
                AtHome.Thing("porridge oats", "", AtHome.Thing.Level.ENOUGH, 9, 30, "2026-12-13"),
                AtHome.Thing("eggs", "", AtHome.Thing.Level.LOW, 8, 10, "2026-12-14"),
                AtHome.Thing("butter", "", AtHome.Thing.Level.LOW, 20, 21, "2026-12-02"),
            ),
            entries,
            isReady = true,
        )

    @Composable
    private fun Pantry() = PantryContent(PantryUi(page, listed = setOf("butter")), today, {}, {}, {}, {}, {}, { _, _ -> }, {})

    @Test
    fun pantry() {
        show { Pantry() }
        compose.captureRoot(path("pantry"))
    }

    @Test
    fun form() {
        show {
            Pantry()
            PantryEntrySheet(entries.first(), false, today, {}, {})
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureScreen(path("pantry-form"))
    }

    /** The editor's sheet, tall enough to show every section, with the last step opened. */
    fun shootSteps() {
        val boil = RecipeForm.Step("Boil a big pan of salted water")
        val form =
            RecipeForm(
                title = "Pasta",
                ingredients =
                    listOf("200 g spaghetti", "400 g chopped tomatoes", "2 cloves of garlic").map { RecipeForm.Line(it) },
                steps =
                    listOf(
                        boil,
                        RecipeForm.Step("Chop the onions and garlic", after = emptyList()),
                        RecipeForm.Step("Cook the pasta for 10 minutes"),
                    ),
            )
        show {
            MealSheetPage("Edit Recipe", "recipe-form-cancel", {}, "recipe-form", SheetConfirm("Save", "recipe-form-save") {}) {
                RecipeEditorFields(EditorState(null, RecipeDocument(), form)) {}
            }
        }
        // Not a touch: its ripple would fade differently in each picture.
        compose.onNodeWithTag("recipe-form-step-timer-3").performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot(path("recipe-editor-steps"))
    }

    companion object {
        fun styled(vararg variants: String): List<Array<Any>> =
            ClearlistStyle.entries.flatMap { style -> variants.map { arrayOf<Any>(style, it) } }
    }
}

@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class PantryAndStepsScreenshotTest(
    style: ClearlistStyle,
    variant: String,
) : PantryAndStepsShots(style, variant) {
    @Test
    @Config(qualifiers = "+h2000dp")
    fun steps() = shootSteps()

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun cases(): List<Array<Any>> = PantryAndStepsShots.styled("light", "dark")
    }
}

@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi", fontScale = 2.0f)
class PantryAndStepsLargeScreenshotTest(
    style: ClearlistStyle,
    variant: String,
) : PantryAndStepsShots(style, variant) {
    @Test
    @Config(qualifiers = "+h3400dp", fontScale = 2.0f)
    fun steps() = shootSteps()

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun cases(): List<Array<Any>> = PantryAndStepsShots.styled("large")
    }
}

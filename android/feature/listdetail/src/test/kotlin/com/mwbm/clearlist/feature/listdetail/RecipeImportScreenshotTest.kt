package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.featureslogic.RecipeImport
import com.mwbm.clearlist.core.featureslogic.RecipeImportForm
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
 * Import Recipe over Groceries in each style, light and dark, for review beside the iOS captures in
 * docs/ios-reference/components (tools/ios_gallery_recipe.patch; `recipe-…` from the stock gallery):
 * src/test/screenshots/<screen>/<style>-<mode>.png. `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class RecipeImportScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val path get() = "${style.raw}-${if (dark) "dark" else "light"}.png"

    /** Groceries with the sheet over it showing [form]. */
    private fun captureSheet(
        screen: String,
        form: RecipeImportForm,
    ) {
        val list = Gallery.state(Gallery.groceries, Gallery.groceryItems)
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }, LocalSheetWindow provides PopupSheetWindow) {
                    PhoneFrame(Gallery.groceries) {
                        ListDetailScreen(
                            list,
                            ListDetailActions(onShare = {
                            }, onStartShopping = {}),
                            panel = Gallery.panel(Gallery.groceries, Gallery.groceryItems),
                        )
                        RecipeImportSheet(RecipeImportState(list = Gallery.groceries, form = form), RecipeImportActions()) {}
                    }
                }
            }
        }
        compose.captureScreen("src/test/screenshots/$screen/$path")
    }

    /** iOS `recipe-<style>-<mode>.png`: the sheet as More ▸ Import Recipe opens it, nothing typed. */
    @Test
    fun recipe() = captureSheet("recipe", RecipeImportForm())

    /** iOS `recipe-error-<style>-<mode>.png`: "example.com/pasta" typed and its page without a recipe. */
    @Test
    fun recipeError() =
        captureSheet("recipe-error", RecipeImportForm(urlText = "example.com/pasta").loading().failed(RecipeImport.NO_RECIPE_FOUND))

    /** iOS `recipe-preview-<style>-<mode>.png`: Pesto pasta read, every ingredient chosen. */
    @Test
    fun recipePreview() = captureSheet("recipe-preview", RecipeImportForm(urlText = "x").found(Gallery.pesto))

    /** iOS `recipe-some-<style>-<mode>.png`: four of the six chosen ("Select All"). */
    @Test
    fun recipeSome() = captureSheet("recipe-some", RecipeImportForm(urlText = "x").found(Gallery.pesto).copy(included = setOf(0, 2, 3, 4)))

    /** iOS `recipe-rows-<style>-<mode>.png`: Groceries after adding three of them, each row "from" Pesto pasta. */
    @Test
    fun recipeRows() {
        val state = Gallery.state(Gallery.groceries, Gallery.recipeGroceryItems)
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }, LocalSheetWindow provides PopupSheetWindow) {
                    PhoneFrame(Gallery.groceries) {
                        ListDetailScreen(
                            state,
                            ListDetailActions(onShare = {}, onStartShopping = {}),
                            panel = Gallery.panel(Gallery.groceries, Gallery.recipeGroceryItems),
                        )
                    }
                }
            }
        }
        compose.captureRoot("src/test/screenshots/recipe-rows/$path")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

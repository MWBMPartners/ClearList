package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.Kitchen
import com.mwbm.clearlist.core.featureslogic.MealShopping
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

/**
 * G3's kitchen parts in all five styles, light and dark: the estimate and "Use up what you bought" under a recipe or
 * week plan, and the hints on the shopping sheet's lines. Made-up data. src/test/screenshots/v2-<screen>/.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class KitchenScreenshotTest(
    private val style: ClearlistStyle,
    private val variant: String,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(
        screen: String,
        content: @Composable () -> Unit,
    ) {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = variant == "dark") {
                Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) { content() }
            }
        }
        compose.captureRoot("src/test/screenshots/v2-$screen/${style.raw}-$variant.png")
    }

    @Test
    fun sections() =
        capture("kitchen-sections") {
            val ui =
                KitchenUi(
                    estimate = Kitchen.Estimate(minor = 640, currency = "GBP", priced = 3, of = 5, oldestDays = 21),
                    reuse =
                        listOf(
                            Kitchen.Reuse(UUID(0, 1).toString(), "Carrot soup", false, listOf("carrots", "lentils"), 3),
                            Kitchen.Reuse(UUID(0, 2).toString(), "Lemon pasta", true, listOf("lemons"), 1),
                        ),
                )
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                kitchenSections(ui) {}
            }
        }

    @Test
    fun shopping() =
        capture("kitchen-shopping") {
            val list = ClearList(name = "Groceries")
            val document =
                RecipeDocument(
                    title = "Lentil soup",
                    servings = 4,
                    ingredients =
                        listOf("300 g red lentils", "2 carrots", "olive oil")
                            .mapIndexed { index, line -> RecipeDocument.Ingredient.reading(line, "i$index") },
                )
            val entries =
                MealShopping
                    .propose(
                        listOf(MealShopping.Meal("m", "2026-12-22", MealShopping.Slot.DINNER, document, 4)),
                        emptyList(),
                        emptyList(),
                        com.mwbm.clearlist.core.featureslogic.RecipeMath.Convention.UK,
                    )!!
                    .entries
            val ui = ShoppingUi(loaded = true, lists = listOf(list), target = list, rows = entries.map { ShoppingRow(it, true) })
            val atHome =
                mapOf(
                    Kitchen.key(entries[0].name) to Kitchen.Hint(Kitchen.Hint.Kind.RECENT, 3),
                    Kitchen.key(entries[1].name) to Kitchen.Hint(Kitchen.Hint.Kind.STAPLE, 40),
                )
            RecipeSheetContent("Shopping List", "shopping-cancel", {}, "shopping-sheet", bottom = { ShoppingButton(ui) {} }) {
                ShoppingContent(ui, "Shopping", {}, {}, atHome)
            }
        }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf("light", "dark").map { arrayOf(style, it) } }
    }
}

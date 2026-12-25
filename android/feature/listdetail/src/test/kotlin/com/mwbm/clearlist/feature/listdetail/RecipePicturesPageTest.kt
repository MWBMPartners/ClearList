package com.mwbm.clearlist.feature.listdetail

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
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

/** A drawn page of handwriting-like lines: made up, no photograph. */
private fun drawnPage(lines: Int): RecipePicture {
    val bitmap = createBitmap(120, 160)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.rgb(250, 247, 238))
    val ink = Paint().apply { color = Color.rgb(90, 90, 100) }
    repeat(lines) { canvas.drawRect(14f, 18f + it * 16f, 100f - it % 3 * 14f, 23f + it * 16f, ink) }
    return RecipePicture(ByteArray(0), bitmap, UUID(0, lines.toLong()))
}

/** The pictures' page as its sheet shows it. */
@Composable
private fun PicturesPage(
    state: ImportState,
    actions: RecipePageActions = RecipePageActions(),
) {
    MealSheetPage(
        "From Photos or a File",
        "recipe-import-cancel",
        {},
        "recipe-import",
        foot = { RecipeImportButton(RecipeWay.PHOTO, state.pictures.isNotEmpty()) {} },
    ) {
        RecipeImportFields(RecipeWay.PHOTO, state, "", {}, "", {}, actions)
    }
}

/** What the pictures' page says and does (API_CONTRACT §21). */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w402dp-h874dp")
class RecipePicturesPageTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private var state by mutableStateOf(ImportState(ai = true, pictures = listOf(drawnPage(5), drawnPage(7))))

    private fun show() =
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                PicturesPage(
                    state,
                    RecipePageActions(
                        takePhoto = { calls += "camera" },
                        choosePhotos = { calls += "photos" },
                        chooseFile = { calls += "file" },
                        move = { from, to -> calls += "move $from $to" },
                        remove = { calls += "remove ${it.leastSignificantBits}" },
                    ),
                )
            }
        }

    private fun click(tag: String) = compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)

    @Test
    fun `each page can be moved and removed, and names itself`() {
        show()
        compose.onNodeWithText("AI reads them together as one recipe", substring = true).assertIsDisplayed()
        compose
            .onNodeWithContentDescription("Remove page 2")
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
        val grip = compose.onNodeWithContentDescription("Reorder Page 2").assertHeightIsAtLeast(48.dp).fetchSemanticsNode()
        val move = grip.config[SemanticsActions.CustomActions].single()
        assertEquals("Move Up", move.label)
        compose.runOnIdle { move.action() }
        click("recipe-import-camera")
        click("recipe-import-photo")
        click("recipe-import-file")
        assertEquals(listOf("remove 7", "move 1 0", "camera", "photos", "file"), calls)
    }

    @Test
    fun `at six pages nothing more can be added, and dropped ones are said`() {
        state = state.copy(pictures = (1..6).map(::drawnPage), dropped = true)
        show()
        compose.onNodeWithText("That's the most pages one recipe can have.").assertExists()
        compose.onNodeWithText("Only the first 6 pages were kept.").assertExists()
        compose.onNodeWithTag("recipe-import-photo").assertDoesNotExist()
        compose.onNodeWithTag("recipe-import-camera").assertDoesNotExist()
        compose.onNodeWithTag("recipe-import-file").assertDoesNotExist()
    }

    @Test
    fun `without the AI it says nothing is sent, and while reading it says so`() {
        state = state.copy(ai = false, working = true)
        show()
        compose.onNodeWithText("on this device; nothing is sent", substring = true).assertExists()
        compose.onNodeWithText("Reading the pages…").assertExists()
    }
}

/** The pictures' page with two pages: src/test/screenshots/v2-recipe-pages/<style>-<variant>.png. */
abstract class RecipePicturesShots(
    private val style: ClearlistStyle,
    private val variant: String,
) {
    @get:Rule
    val compose = createComposeRule()

    fun shoot() {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = variant == "dark") {
                Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
                    PicturesPage(ImportState(ai = true, pictures = listOf(drawnPage(5), drawnPage(7))))
                }
            }
        }
        compose.captureRoot("src/test/screenshots/v2-recipe-pages/${style.raw}-$variant.png")
    }
}

@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class RecipePicturesScreenshotTest(
    style: ClearlistStyle,
    variant: String,
) : RecipePicturesShots(style, variant) {
    @Test
    fun pages() = shoot()

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun cases(): List<Array<Any>> =
            ClearlistStyle.entries.map { arrayOf<Any>(it, "light") } + listOf(arrayOf<Any>(ClearlistStyle.NATIVE, "dark"))
    }
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi", fontScale = 2.0f)
class RecipePicturesLargeScreenshotTest : RecipePicturesShots(ClearlistStyle.NATIVE, "large") {
    @Test
    @Config(qualifiers = "+h1400dp", fontScale = 2.0f)
    fun pages() = shoot()
}

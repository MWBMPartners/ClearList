package com.mwbm.clearlist.screens

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.di.ClockModule
import com.mwbm.clearlist.testing.screenshot.captureScreen
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Clock

/**
 * The main screens at font scale 2.0, Android's largest (M14a): recorded in src/test/screenshots/fontscale for review,
 * and checked that no text is cut off. All the app's sizes are in sp, iOS's fixed-size text included (inventory §3.6),
 * so everything doubles: a line may wrap, or end in "…" where iOS also limits it to a line, but never lose letters to a
 * clip. Text shrinks to fit only where iOS lets it (`minimumScaleFactor(0.8)` on Analytics' nutrition figures),
 * and then by a fifth of its scaled size at most.
 */
@HiltAndroidTest
@UninstallModules(ClockModule::class)
@Config(application = HiltTestApplication::class, qualifiers = "w360dp-h780dp-hdpi", fontScale = 2.0f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class FontScaleScreensTest : MainScreensTest() {
    /** The month its images were recorded in, whatever today's (a list's seasonal chips follow it). */
    @BindValue
    @JvmField
    val recordedClock: Clock = MainScreensTest.recordedMonth()

    private fun check(screen: Screen) {
        open(screen)
        assertEquals(2.0f, context.resources.configuration.fontScale)
        val clipped =
            compose
                .onAllNodes(isRoot(), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .flatMap { it.descendants() }
                .mapNotNull { node -> node.layout()?.let { layout -> clippedText(node, layout) } }
        compose.captureScreen("src/test/screenshots/fontscale/${screen.file}.png")
        assertEquals("$screen:\n" + clipped.joinToString("\n"), 0, clipped.size)
    }

    @Test
    fun home() = check(Screen.HOME)

    @Test
    fun list() = check(Screen.LIST)

    @Test
    fun `item details`() = check(Screen.ITEM_DETAILS)

    @Test
    fun settings() = check(Screen.SETTINGS)

    @Test
    fun shopping() = check(Screen.SHOPPING)

    @Test
    fun analytics() = check(Screen.ANALYTICS)

    private fun SemanticsNode.descendants(): List<SemanticsNode> = children.flatMap { listOf(it) + it.descendants() }

    private fun SemanticsNode.layout(): TextLayoutResult? {
        val action = config.getOrNull(SemanticsActions.GetTextLayoutResult) ?: return null
        val results = mutableListOf<TextLayoutResult>()
        action.action?.invoke(results)
        return results.firstOrNull()
    }

    /** Text cut off: a line wider than its box, more than half a line below it, or words lost past its last line with no "…". */
    private fun clippedText(
        node: SemanticsNode,
        layout: TextLayoutResult,
    ): String? {
        val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text } ?: layout.layoutInput.text.text
        if (layout.layoutInput.overflow == TextOverflow.Ellipsis || layout.layoutInput.overflow == TextOverflow.Visible) return null
        val height = layout.size.height.toFloat()
        // A line wider than the box (letters past its sides), or more than half below its bottom.
        val width = layout.size.width.toFloat()
        val acrossCut = (0 until layout.lineCount).any { line -> layout.getLineRight(line) - layout.getLineLeft(line) > width + 0.5f }
        val linesCut =
            (0 until layout.lineCount).count { line ->
                val bottom = layout.getLineBottom(line)
                bottom - height > (bottom - layout.getLineTop(line)) / 2
            }
        // Words past its last line, maxLines reached with no "…" to say so.
        val wordsCut = layout.multiParagraph.didExceedMaxLines
        return if (acrossCut || linesCut > 0 || wordsCut) {
            val paragraph = layout.multiParagraph
            "\"$text\" is cut off (${layout.size}, ${paragraph.width}×${paragraph.height}, lines ${layout.lineCount}, " +
                "across $acrossCut, lines cut $linesCut, words cut $wordsCut)"
        } else {
            null
        }
    }
}

package com.mwbm.clearlist.core.designsystem.component

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.icon.ClearlistIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The components right to left (M14b): swipes mirror, the row following the finger, and the icons that point the way a
 * line reads turn round with it while the rest stay as drawn.
 */
@RunWith(AndroidJUnit4::class)
class RightToLeftComponentsTest {
    @get:Rule
    val compose = createComposeRule()

    private fun showRightToLeft(content: @Composable () -> Unit) =
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) { content() }
            }
        }

    private fun left(tag: String) =
        compose
            .onNodeWithTag(tag, useUnmergedTree = true)
            .fetchSemanticsNode()
            .positionInRoot.x

    @Test
    fun `a shopping row collects on a swipe towards its end, the left, and not the other way`() {
        var confirmed = 0
        showRightToLeft {
            SwipeToConfirmRow(false, onSwipeConfirm = { confirmed++ }, modifier = Modifier.testTag("row")) {
                Box(Modifier.fillMaxWidth().height(56.dp))
            }
        }
        compose.onNodeWithTag("row").performTouchInput { swipeRight(startX = left + 10f, endX = left + 10f + 150.dp.toPx()) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(0, confirmed)
        compose.onNodeWithTag("row").performTouchInput { swipeLeft(startX = right - 10f, endX = right - 10f - 150.dp.toPx()) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(1, confirmed)
    }

    @Test
    fun `a shopping row swiped towards its end moves that way`() {
        showRightToLeft {
            Box(Modifier.width(360.dp)) {
                SwipeToConfirmRowLayout(false, {}, Modifier.testTag("row"), true, 100.dp) {
                    Box(Modifier.fillMaxWidth().height(56.dp).testTag("content"))
                }
            }
        }
        with(compose.density) { assertEquals(left("row") - 100.dp.toPx(), left("content"), 1f) }
    }

    @Test
    fun `swipe actions open from the start edge, the right, and the end edge, the left`() {
        val ran = mutableListOf<String>()
        showRightToLeft {
            SwipeActionsRow(
                Modifier.testTag("row").size(360.dp, 56.dp),
                leading = listOf(SwipeAction("Pin", "pin.fill", Color.Red) { ran += "Pin" }),
                trailing =
                    listOf(
                        SwipeAction("Delete", "trash", Color.Red) { ran += "Delete" },
                        SwipeAction("Archive", "archivebox", Color.Gray) { ran += "Archive" },
                    ),
            ) { Box(Modifier.size(360.dp, 56.dp)) }
        }
        // Partly across from the left: the trailing buttons open at the end edge, the outermost (Delete) at the left.
        compose.onNodeWithTag("row").performTouchInput { swipeRight(startX = left + 10f, endX = left + 10f + 120.dp.toPx()) }
        compose.mainClock.advanceTimeBy(1_000)
        assertTrue(ran.isEmpty())
        compose.onNodeWithTag("row").performTouchInput { click(centerLeft.copy(x = left + 10f)) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(listOf("Delete"), ran)
        // Most of the way across from the right: the leading side's first action runs.
        compose.onNodeWithTag("row").performTouchInput { swipeLeft(startX = right - 10f, endX = right - 10f - 300.dp.toPx()) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(listOf("Delete", "Pin"), ran)
    }

    @Test
    fun `a row opened on its leading side has moved left, its button at the right`() {
        showRightToLeft {
            SwipeActionsRowLayout(
                Modifier.testTag("row").size(360.dp, 56.dp),
                leading = listOf(SwipeAction("Pin", "pin.fill", Color.Red) {}),
                trailing = emptyList(),
                allowsFullSwipeLeading = true,
                allowsFullSwipeTrailing = true,
                initialOffset = 74.dp,
                onClick = null,
                onClickLabel = null,
                onLongClick = null,
                onLongClickLabel = null,
                interactionSource = null,
            ) { Box(Modifier.size(360.dp, 56.dp).testTag("content")) }
        }
        with(compose.density) { assertEquals(left("row") - 74.dp.toPx(), left("content"), 1f) }
    }

    /**
     * The symbols that point the way a line reads, or stand for lines of text, mirror right to left, as Material's own
     * mirror (its auto-mirrored icons): a disclosure chevron, undo, bulleted lists and checklists, open-in and sign-out
     * arrows, a running figure, a question mark, books and a branch. iOS draws `chevron.right` and `arrow.uturn.left`,
     * which SF Symbols keeps as drawn; its semantic names (`chevron.forward`) would turn too. Everything else, carts,
     * clocks, charts and up-and-down arrows among them, stays as drawn.
     */
    @Test
    fun `the symbols that point along a line mirror right to left, and only those`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val mirrored = ClearlistIcons.symbols.filter { context.getDrawable(ClearlistIcons.forSymbol(it)!!)!!.isAutoMirrored }.toSet()
        assertEquals(
            setOf(
                "chevron.backward",
                "chevron.forward",
                "chevron.right",
                "chevron.left",
                "chevron.right.circle",
                "arrow.right.circle",
                "arrow.right.square",
                "text.badge.checkmark",
                "arrow.right.to.line",
                "arrow.uturn.backward",
                "arrow.uturn.backward.circle",
                "arrow.uturn.backward.circle.fill",
                "arrow.uturn.left",
                "list.bullet",
                "list.bullet.rectangle",
                "list.bullet.clipboard",
                "checklist",
                "arrow.up.right.square",
                "rectangle.portrait.and.arrow.right",
                "figure.run",
                "questionmark.circle.fill",
                "text.magnifyingglass",
                "book",
                "books.vertical",
                "arrow.triangle.branch",
            ),
            mirrored,
        )
    }
}

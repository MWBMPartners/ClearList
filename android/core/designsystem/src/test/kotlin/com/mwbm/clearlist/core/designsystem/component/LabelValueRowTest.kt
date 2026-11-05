package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * A label and its value keep SwiftUI's 8 points apart on one line, and the value goes under the label when the label's
 * longest word and the value can't share it: at the largest font and display size Item Details read
 * "CreatedNov 4, 2026 a…" and Settings split "Automation" beside its switch (M14a device check). Native graphics, so
 * text measures as it draws.
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class LabelValueRowTest {
    @get:Rule
    val compose = createComposeRule()

    private val style = TextStyle(fontSize = 17.sp)

    private fun show(width: Int) =
        compose.setContent {
            Box(Modifier.width(width.dp)) {
                LabelValueRow(
                    Modifier.width(width.dp).testTag("row"),
                    label = { BasicText("Created", Modifier.testTag("label"), style = style) },
                ) {
                    BasicText("4 Nov 2026 at 23:16", Modifier.testTag("value"), style = style)
                }
            }
        }

    private fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    @Test
    fun `side by side, the value is at the trailing edge, 8 dp from the label at least`() {
        show(320)
        val (label, value) = bounds("label") to bounds("value")
        assertEquals(label.center.y, value.center.y, 0.5f)
        assertTrue("${value.left - label.right} px apart", value.left - label.right >= with(compose.density) { 8.dp.toPx() })
        assertEquals(bounds("row").right, value.right, 0.5f)
    }

    @Test
    fun `too narrow for both, the value goes under the label, at the trailing edge`() {
        show(150)
        val (label, value) = bounds("label") to bounds("value")
        assertTrue("$value under $label", value.top >= label.bottom)
        assertEquals(bounds("row").right, value.right, 0.5f)
    }
}

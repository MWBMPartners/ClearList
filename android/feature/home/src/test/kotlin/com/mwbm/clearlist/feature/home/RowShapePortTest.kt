package com.mwbm.clearlist.feature.home

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * iOS `StyleTests.rowsInAGroupKnowTheirPlace` (`RowPosition(index:count:)`): which corners of its group's card a row rounds.
 * Android's [rowShape] gives the corners straight from the row's index and the group's count.
 */
class RowShapePortTest {
    private val size = Size(100f, 100f)
    private val density = Density(1f)

    /** The row's corner radii in pixels at 1 dp = 1 px: top start, top end, bottom end, bottom start. */
    private fun corners(
        index: Int,
        count: Int,
    ): List<Float> {
        val shape = rowShape(index, count, 10.dp) as CornerBasedShape
        return listOf(shape.topStart, shape.topEnd, shape.bottomEnd, shape.bottomStart).map { it.toPx(size, density) }
    }

    @Test
    fun `rows in a group know their place`() {
        assertEquals("only: every corner", listOf(10f, 10f, 10f, 10f), corners(0, 1))
        assertEquals("first: the top corners", listOf(10f, 10f, 0f, 0f), corners(0, 3))
        assertEquals("middle: none", listOf(0f, 0f, 0f, 0f), corners(1, 3))
        assertEquals("last: the bottom corners", listOf(0f, 0f, 10f, 10f), corners(2, 3))
    }
}

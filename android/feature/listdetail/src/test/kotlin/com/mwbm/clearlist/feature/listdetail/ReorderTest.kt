package com.mwbm.clearlist.feature.listdetail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where a dragged row lands, iOS `onMove`'s destination, and how fast the list scrolls under it near an edge (M12r). */
class ReorderTest {
    @Test
    fun `a row lands at or past the middle of a neighbour, and onMove's destination counts before the move`() {
        val heights = listOf(50, 50, 50, 50)
        assertEquals(0, reorderTarget(heights, 0, 49f))
        assertEquals(1, reorderTarget(heights, 0, 50f))
        assertEquals(2, reorderTarget(heights, 3, -51f))
        // Held at the last or first place, as far as the row goes (M12r), it takes it.
        assertEquals(3, reorderTarget(heights, 0, 150f))
        assertEquals(0, reorderTarget(heights, 3, -150f))
        assertEquals(3, reorderTarget(heights, 1, 500f))
        assertEquals(4, moveDestination(0, 3))
        assertEquals(0, moveDestination(3, 0))
    }

    @Test
    fun `the list scrolls only within the edge band, faster nearer the edge, flat out at it and past it`() {
        val edge = 48f
        assertEquals(0f, edgeNearness(100f, edge))
        assertEquals(0f, edgeNearness(48f, edge))
        val far = edgeNearness(36f, edge)
        val near = edgeNearness(12f, edge)
        assertTrue(far > 0f)
        assertTrue(near > far)
        assertEquals(1f, edgeNearness(0f, edge))
        assertEquals(1f, edgeNearness(-30f, edge))
    }
}

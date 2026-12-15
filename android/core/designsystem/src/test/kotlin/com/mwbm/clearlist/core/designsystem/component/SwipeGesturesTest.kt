package com.mwbm.clearlist.core.designsystem.component

import com.mwbm.clearlist.core.designsystem.iosSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Shopping Mode's swipe-to-confirm (ViewsComponentsSwipeableRow.swift) and where swipe actions rest. */
class SwipeGesturesTest {
    @Test
    fun `a row swipes only the way that changes it`() {
        assertEquals(60f, SwipeToConfirm.offset(isChecked = false, translation = 60f), 0f)
        assertEquals(0f, SwipeToConfirm.offset(isChecked = false, translation = -60f), 0f)
        assertEquals(-60f, SwipeToConfirm.offset(isChecked = true, translation = -60f), 0f)
        assertEquals(0f, SwipeToConfirm.offset(isChecked = true, translation = 60f), 0f)
    }

    @Test
    fun `80 dp collects or puts back, anything less springs back`() {
        assertEquals(SwipeToConfirm.Outcome.COLLECT, SwipeToConfirm.outcome(false, 80f))
        assertEquals(SwipeToConfirm.Outcome.CANCEL, SwipeToConfirm.outcome(false, 79.9f))
        assertEquals(SwipeToConfirm.Outcome.UNCOLLECT, SwipeToConfirm.outcome(true, -80f))
        assertEquals(SwipeToConfirm.Outcome.CANCEL, SwipeToConfirm.outcome(true, -79.9f))
        // A collected row dragged right (or an uncollected one left) never confirms.
        assertEquals(SwipeToConfirm.Outcome.CANCEL, SwipeToConfirm.outcome(true, 200f))
        assertEquals(SwipeToConfirm.Outcome.CANCEL, SwipeToConfirm.outcome(false, -200f))
        assertFalse(SwipeToConfirm.showsLabel(false, 50f))
        assertTrue(SwipeToConfirm.showsLabel(false, 80f))
        assertTrue(SwipeToConfirm.showsLabel(true, -80f))
    }

    /** The numbers in the Swift row, so a change on iOS fails here until Android follows. */
    @Test
    fun `swipe to confirm matches the iOS source`() {
        val swift = iosSource("Clearlist/ViewsComponentsSwipeableRow.swift").readText()
        assertTrue(swift.contains("private let checkThreshold: CGFloat = ${SwipeToConfirm.THRESHOLD.toInt()}"))
        assertTrue(swift.contains("private let uncheckThreshold: CGFloat = -${SwipeToConfirm.THRESHOLD.toInt()}"))
        assertTrue(swift.contains("DragGesture(minimumDistance: ${SwipeToConfirm.MIN_DISTANCE.toInt()}"))
        assertTrue(swift.contains("dragOffset = slideDirection * ${SwipeToConfirm.SLIDE_OUT.toInt()}"))
        assertTrue(swift.contains(".now() + ${SwipeToConfirm.CONFIRM_MILLIS / 1000.0}"))
        assertTrue(swift.contains(".now() + ${SwipeToConfirm.RESET_MILLIS / 1000.0}"))
        // Springs: back (0.3, 0.7) and away (0.35, 0.8); the haptic is medium; the labels.
        assertTrue(swift.contains(".spring(response: 0.3, dampingFraction: 0.7)"))
        assertTrue(swift.contains(".spring(response: 0.35, dampingFraction: 0.8)"))
        assertTrue(swift.contains("HapticFeedback.impact(.medium)"))
        for (text in listOf(
            "\"Uncollect\" : \"Collect\"",
            "Text(\"Collect\")",
            "Text(\"Uncollect\")",
        )) {
            assertTrue(text, swift.contains(text))
        }
        assertTrue(swift.contains("\"checkmark.circle.fill\"") && swift.contains("\"arrow.uturn.backward.circle.fill\""))
    }

    private val geometry =
        SwipeActionsGeometry(rowWidth = 400f, leadingWidth = 100f, trailingWidth = 200f, fullSwipeMargin = 60f)

    @Test
    fun `swipe actions open past half their width and close otherwise`() {
        assertEquals(-200f, geometry.restingOffset(-101f, 0f), 0f)
        assertEquals(0f, geometry.restingOffset(-99f, 0f), 0f)
        assertEquals(100f, geometry.restingOffset(60f, 0f), 0f)
        assertEquals(0f, geometry.restingOffset(40f, 0f), 0f)
        // A flick opens what a slow drag wouldn't, and closes what it would.
        assertEquals(-200f, geometry.restingOffset(-50f, -1000f), 0f)
        assertEquals(0f, geometry.restingOffset(-150f, 1000f), 0f)
    }

    @Test
    fun `a full swipe needs most of the row and well past the buttons`() {
        // max(400 × 0.55, buttons + 60): 220 for the leading side's 100, 260 for the trailing side's 200.
        assertFalse(geometry.isFullSwipe(219f))
        assertTrue(geometry.isFullSwipe(220f))
        assertFalse(geometry.isFullSwipe(-259f))
        assertTrue(geometry.isFullSwipe(-260f))
        assertFalse(geometry.isFullSwipe(0f))
        assertFalse(SwipeActionsGeometry(400f, 100f, 200f, 60f, allowsFullSwipeTrailing = false).isFullSwipe(-390f))
        // Armed, the first button takes the whole gap; before that they share it.
        assertEquals(listOf(300f, 0f), geometry.buttonWidths(-300f, 2))
        assertEquals(listOf(75f, 75f), geometry.buttonWidths(-150f, 2))
        // A wider button (a longer label) takes its share of the gap; armed, the first still takes it all.
        assertEquals(listOf(50f, 100f), geometry.buttonWidths(-150f, listOf(74f, 148f)))
        assertEquals(listOf(300f, 0f), geometry.buttonWidths(-300f, listOf(74f, 148f)))
    }

    @Test
    fun `a row drags only towards sides with actions`() {
        assertEquals(0f, SwipeActionsGeometry(400f, 0f, 200f, 60f).clamp(50f), 0f)
        assertEquals(0f, SwipeActionsGeometry(400f, 100f, 0f, 60f).clamp(-50f), 0f)
        assertEquals(-400f, geometry.clamp(-900f), 0f)
        assertEquals(400f, geometry.clamp(900f), 0f)
    }
}

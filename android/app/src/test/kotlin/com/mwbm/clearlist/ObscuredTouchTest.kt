package com.mwbm.clearlist

import android.view.MotionEvent
import com.mwbm.clearlist.shell.obscuredTouch
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The verb button consumes a touch while its window is covered, and never confirms on its own. */
class ObscuredTouchTest {
    @Test
    fun `a covered window is not a confirm`() {
        assertTrue(obscuredTouch(MotionEvent.FLAG_WINDOW_IS_OBSCURED))
        assertTrue(obscuredTouch(MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED))
        assertTrue(obscuredTouch(MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED))
        assertFalse(obscuredTouch(0))
    }
}

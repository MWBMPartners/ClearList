package com.mwbm.clearlist.feature.share

import android.view.MotionEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Save button consumes a touch while its window is covered, and never confirms on its own. */
class ObscuredShareTouchTest {
    @Test
    fun `a covered window is not a save`() {
        assertTrue(obscuredShareTouch(MotionEvent.FLAG_WINDOW_IS_OBSCURED))
        assertTrue(obscuredShareTouch(MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED))
        assertTrue(obscuredShareTouch(MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED))
        assertFalse(obscuredShareTouch(0))
    }
}

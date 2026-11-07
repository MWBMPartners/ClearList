package com.mwbm.clearlist.core.designsystem.haptics

import android.os.Build
import android.view.HapticFeedbackConstants
import org.junit.Assert.assertEquals
import org.junit.Test

/** iOS haptics as Android feedback constants (inventory §3.13). */
class ClearlistHapticTest {
    @Test
    fun `each ios haptic plays its android feedback`() {
        val r = Build.VERSION_CODES.R
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, ClearlistHaptic.LIGHT.feedbackConstant(r))
        assertEquals(HapticFeedbackConstants.CONTEXT_CLICK, ClearlistHaptic.MEDIUM.feedbackConstant(r))
        assertEquals(HapticFeedbackConstants.CONFIRM, ClearlistHaptic.SUCCESS.feedbackConstant(r))
        assertEquals(HapticFeedbackConstants.REJECT, ClearlistHaptic.WARNING.feedbackConstant(r))
        assertEquals(HapticFeedbackConstants.REJECT, ClearlistHaptic.ERROR.feedbackConstant(r))
    }

    @Test
    fun `before android 11 success and failure use the nearest older feedback`() {
        val q = Build.VERSION_CODES.Q
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, ClearlistHaptic.LIGHT.feedbackConstant(q))
        assertEquals(HapticFeedbackConstants.CONTEXT_CLICK, ClearlistHaptic.MEDIUM.feedbackConstant(q))
        assertEquals(HapticFeedbackConstants.VIRTUAL_KEY, ClearlistHaptic.SUCCESS.feedbackConstant(q))
        assertEquals(HapticFeedbackConstants.LONG_PRESS, ClearlistHaptic.WARNING.feedbackConstant(q))
        assertEquals(HapticFeedbackConstants.LONG_PRESS, ClearlistHaptic.ERROR.feedbackConstant(Build.VERSION_CODES.O))
    }
}

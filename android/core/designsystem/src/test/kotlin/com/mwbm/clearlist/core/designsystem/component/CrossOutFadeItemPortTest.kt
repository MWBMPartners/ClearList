package com.mwbm.clearlist.core.designsystem.component

import com.mwbm.clearlist.core.model.ListItem
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

/** iOS `CrossOutTests.theRowReadsTheFadeFromTheItem` (`RowFade.opacity(for:highContrast:)`): the fade a row draws follows its item. */
class CrossOutFadeItemPortTest {
    private fun fade(
        item: ListItem,
        highContrast: Boolean,
    ) = CrossOutFade.alpha(item.isCrossedOut, highContrast)

    @Test
    fun `the row reads the fade from the item`() {
        val item = ListItem(name = "Milk")
        assertEquals(1f, fade(item, highContrast = false), 0f)
        val crossed = item.withCrossedOut(true, null, Instant.parse("2026-10-28T10:00:00Z"))
        assertEquals(0.45f, fade(crossed, highContrast = false), 0f)
        assertEquals(0.7f, fade(crossed, highContrast = true), 0f)
        // Restored, it reads as an ordinary row again; a collected item can't be crossed out, so it never fades.
        assertEquals(1f, fade(crossed.withCrossedOut(false, null, Instant.EPOCH), highContrast = true), 0f)
        assertEquals(1f, fade(item.copy(isChecked = true).withCrossedOut(true, null, Instant.EPOCH), highContrast = false), 0f)
    }
}

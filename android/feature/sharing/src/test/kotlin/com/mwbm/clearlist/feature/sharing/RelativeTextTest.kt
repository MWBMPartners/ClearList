package com.mwbm.clearlist.feature.sharing

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.component.abbreviatedRelativeText
import com.mwbm.clearlist.core.featureslogic.RelativeAge
import com.mwbm.clearlist.core.featureslogic.RelativeNamed
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.DayOfWeek
import java.util.Locale

/**
 * The words the sheet puts on an invite's expiry and on activity, as iOS prints them in English (en_GB, read from
 * Foundation on macOS 26): `.relative(presentation: .named)` and `RelativeDateTimeFormatter` with abbreviated units.
 */
@RunWith(AndroidJUnit4::class)
class RelativeTextTest {
    private val gb = Locale.UK

    private fun named(
        unit: RelativeAge.Field,
        value: Long,
    ) = namedRelativeText(RelativeNamed(unit, value), gb)

    private fun expectNamedAsIos() {
        assertEquals("next week", named(RelativeAge.Field.WEEK, 1))
        assertEquals("in 2 weeks", named(RelativeAge.Field.WEEK, 2))
        assertEquals("last week", named(RelativeAge.Field.WEEK, -1))
        assertEquals("in 6 days", named(RelativeAge.Field.DAY, 6))
        assertEquals("tomorrow", named(RelativeAge.Field.DAY, 1))
        assertEquals("yesterday", named(RelativeAge.Field.DAY, -1))
        assertEquals("2 days ago", named(RelativeAge.Field.DAY, -2))
        assertEquals("next month", named(RelativeAge.Field.MONTH, 1))
        assertEquals("in 23 hours", named(RelativeAge.Field.HOUR, 23))
        assertEquals("in 1 hour", named(RelativeAge.Field.HOUR, 1))
        assertEquals("2 hours ago", named(RelativeAge.Field.HOUR, -2))
        assertEquals("in 59 minutes", named(RelativeAge.Field.MINUTE, 59))
        assertEquals("in 1 second", named(RelativeAge.Field.SECOND, 1))
        assertEquals("now", named(RelativeAge.Field.SECOND, 0))
    }

    @Test
    fun `an expiry reads as Foundation's named relative date`() = expectNamedAsIos()

    @Test
    @Config(sdk = [27])
    fun `before API 28 the same words come from ICU's named forms and numbers`() = expectNamedAsIos()

    @Test
    fun `activity ages read as iOS's abbreviated ones`() {
        assertEquals("2 min ago", abbreviatedRelativeText(RelativeAge(RelativeAge.Field.MINUTE, -2), gb))
        assertEquals("1 hr ago", abbreviatedRelativeText(RelativeAge(RelativeAge.Field.HOUR, -1), gb))
        assertEquals("1 day ago", abbreviatedRelativeText(RelativeAge(RelativeAge.Field.DAY, -1), gb))
    }

    @Test
    fun `weeks start on the locale's first day, as Foundation's calendar does`() {
        assertEquals(DayOfWeek.MONDAY, firstDayOfWeek(Locale.UK))
        assertEquals(DayOfWeek.SUNDAY, firstDayOfWeek(Locale.US))
    }
}

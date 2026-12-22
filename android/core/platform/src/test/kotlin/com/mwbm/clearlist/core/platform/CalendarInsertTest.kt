package com.mwbm.clearlist.core.platform

import android.app.Application
import android.content.Intent
import android.provider.CalendarContract
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.CalendarDraft
import com.mwbm.clearlist.core.featureslogic.CalendarDraftInput
import com.mwbm.clearlist.core.featureslogic.ShapeCalendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** A calendar draft opens the calendar app's new-event screen (iOS `EKEventEditViewController`). */
@RunWith(AndroidJUnit4::class)
class CalendarInsertTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    private fun draft(
        startTime: String?,
        place: String? = null,
    ): CalendarDraft {
        val entry = ShapeCalendar("Gig", "2027-01-12", startTime, null, null, null, null, place, startTime == null, false)
        return checkNotNull(CalendarDraft.make(CalendarDraftInput(entry, "Europe/London")))
    }

    @Test
    fun `a timed event carries its times in milliseconds, zone and place`() {
        assertTrue(app.openCalendarEditor(draft("19:30", "O2 Arena")))
        val started = checkNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Intent.ACTION_INSERT, started.action)
        assertEquals(CalendarContract.Events.CONTENT_URI, started.data)
        assertEquals("Gig", started.getStringExtra(CalendarContract.Events.TITLE))
        assertEquals(1_799_782_200_000L, started.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, 0))
        assertEquals(1_799_785_800_000L, started.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, 0))
        assertEquals("Europe/London", started.getStringExtra(CalendarContract.Events.EVENT_TIMEZONE))
        assertEquals("O2 Arena", started.getStringExtra(CalendarContract.Events.EVENT_LOCATION))
        assertFalse(started.hasExtra(CalendarContract.Events.DESCRIPTION))
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun `an all-day event ends at the next day's UTC midnight and names no zone`() {
        val intent = calendarInsertIntent(draft(null))
        assertTrue(intent.getBooleanExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, false))
        assertEquals(1_799_712_000_000L, intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, 0))
        assertEquals(1_799_798_400_000L, intent.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, 0))
        assertFalse(intent.hasExtra(CalendarContract.Events.EVENT_TIMEZONE))
        assertFalse(intent.hasExtra(CalendarContract.Events.EVENT_LOCATION))
    }
}

package com.mwbm.clearlist.core.platform

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.CalendarEvent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The calendar read through `CalendarContract` (iOS `EKEventStore`), against a calendar provider of the test's (Robolectric
 * has none): READ_CALENDAR is the access, only calendars the person can add to are read, each occurrence in the window is
 * asked for, and all-day events come back with EventKit's times. Checked against the emulator's own provider too (STATUS M12j).
 */
@RunWith(AndroidJUnit4::class)
class AndroidCalendarEventsTest {
    /** Calendars and occurrences as Android's provider answers, recording what was asked. */
    class Provider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            asked += Query(uri, projection?.toList().orEmpty(), selection, selectionArgs?.toList().orEmpty(), sortOrder)
            return if (uri.pathSegments.firstOrNull() == "calendars") {
                MatrixCursor(arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL)).apply {
                    addRow(arrayOf<Any>(1L, CalendarContract.Calendars.CAL_ACCESS_OWNER))
                    addRow(arrayOf<Any>(2L, CalendarContract.Calendars.CAL_ACCESS_READ))
                    addRow(arrayOf<Any>(3L, CalendarContract.Calendars.CAL_ACCESS_EDITOR))
                }
            } else {
                MatrixCursor(projection).apply { instances.forEach(::addRow) }
            }
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        data class Query(
            val uri: Uri,
            val projection: List<String>,
            val selection: String?,
            val args: List<String>,
            val sortOrder: String?,
        )

        companion object {
            val asked = mutableListOf<Query>()
            val instances = mutableListOf<Array<Any?>>()
        }
    }

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val london = ZoneId.of("Europe/London")
    private val calendar = AndroidCalendarEvents(context) { london }
    private val from = Instant.parse("2026-10-30T12:00:00Z")
    private val to = Instant.parse("2026-12-29T12:00:00Z")

    @Before
    fun provider() {
        Provider.asked.clear()
        Provider.instances.clear()
        Robolectric.setupContentProvider(Provider::class.java, CalendarContract.AUTHORITY)
    }

    @Test
    fun `without READ_CALENDAR there's no access and nothing is read`() {
        shadowOf(context).denyPermissions(Manifest.permission.READ_CALENDAR)
        assertFalse(calendar.hasAccess())
        assertEquals(emptyList<CalendarEvent>(), runBlocking { calendar.events(from, to) })
        assertTrue(Provider.asked.isEmpty())
    }

    @Test
    fun `the window's occurrences in the person's own calendars come back with EventKit's times`() {
        shadowOf(context).grantPermissions(Manifest.permission.READ_CALENDAR)
        // EVENT_ID, TITLE, EVENT_LOCATION, DESCRIPTION, BEGIN, END, ALL_DAY.
        Provider.instances +=
            arrayOf<Any?>(
                7L,
                "Lisbon",
                null,
                "Booking ABC123",
                Instant.parse("2026-11-12T00:00:00Z").toEpochMilli(),
                Instant.parse("2026-11-17T00:00:00Z").toEpochMilli(),
                1,
            )
        Provider.instances +=
            arrayOf<Any?>(
                8L,
                "Flight to Rome",
                "LHR",
                null,
                Instant.parse("2026-12-01T06:40:00Z").toEpochMilli(),
                Instant.parse("2026-12-01T09:15:00Z").toEpochMilli(),
                0,
            )

        assertTrue(calendar.hasAccess())
        val events = runBlocking { calendar.events(from, to) }

        val (calendars, instances) = Provider.asked
        assertEquals(CalendarContract.Calendars.CONTENT_URI, calendars.uri)
        // Each occurrence overlapping the window, in the calendars the person can add to (not the read-only one).
        assertEquals(
            listOf("instances", "when", from.toEpochMilli().toString(), to.toEpochMilli().toString()),
            instances.uri.pathSegments,
        )
        assertEquals("calendar_id IN (?,?)", instances.selection)
        assertEquals(listOf("1", "3"), instances.args)
        assertEquals(CalendarContract.Instances.BEGIN, instances.sortOrder)

        assertEquals(
            listOf(
                CalendarEvent(
                    id = "7",
                    title = "Lisbon",
                    location = null,
                    notes = "Booking ABC123",
                    start = LocalDateTime.parse("2026-11-12T00:00:00").atZone(london).toInstant(),
                    end = LocalDateTime.parse("2026-11-16T23:59:59").atZone(london).toInstant(),
                    isAllDay = true,
                ),
                CalendarEvent(
                    id = "8",
                    title = "Flight to Rome",
                    location = "LHR",
                    notes = null,
                    start = Instant.parse("2026-12-01T06:40:00Z"),
                    end = Instant.parse("2026-12-01T09:15:00Z"),
                    isAllDay = false,
                ),
            ),
            events,
        )
    }
}

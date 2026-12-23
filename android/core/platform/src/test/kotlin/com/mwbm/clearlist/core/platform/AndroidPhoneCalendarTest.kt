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
import com.mwbm.clearlist.core.data.PhoneEvent
import com.mwbm.clearlist.core.data.PhoneEventLookup
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/**
 * [AndroidPhoneCalendar] against a calendar provider of the test's: the access each call needs, what is asked of the
 * provider, how a row reads (repeating, guests, deleted), and a refusal from the provider answering "no access".
 */
@RunWith(AndroidJUnit4::class)
class AndroidPhoneCalendarTest {
    class Provider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            if (refuses) throw SecurityException("access went")
            asked += Asked(uri, selection, selectionArgs?.toList().orEmpty(), sortOrder)
            val rows =
                when (uri.pathSegments.first()) {
                    "attendees" -> attendees
                    "instances" -> instances
                    else -> events
                }
            return MatrixCursor(projection).apply { rows.forEach(::addRow) }
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri = error("ClearList never adds an event itself")

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = error("ClearList never changes an event")

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            if (refuses) throw SecurityException("access went")
            deleted += uri
            return 1
        }

        data class Asked(
            val uri: Uri,
            val selection: String?,
            val args: List<String>,
            val sortOrder: String?,
        )

        companion object {
            val asked = mutableListOf<Asked>()
            val deleted = mutableListOf<Uri>()
            val events = mutableListOf<Array<Any?>>()
            val instances = mutableListOf<Array<Any?>>()
            val attendees = mutableListOf<Array<Any?>>()
            var refuses = false
        }
    }

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val calendar = AndroidPhoneCalendar(context)

    @Before
    fun provider() {
        listOf(Provider.asked, Provider.deleted, Provider.events, Provider.instances, Provider.attendees).forEach { it.clear() }
        Provider.refuses = false
        Robolectric.setupContentProvider(Provider::class.java, CalendarContract.AUTHORITY)
        shadowOf(context).grantPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
    }

    /** _ID, TITLE, DTSTART, DTEND, ALL_DAY, RRULE, RDATE, ORIGINAL_ID, DELETED, OWNER_ACCOUNT. */
    private fun row(
        rule: String? = null,
        deleted: Int = 0,
        end: Long? = 7_200_000,
    ) = arrayOf<Any?>(5L, "Eye test", 3_600_000L, end, 0, rule, null, null, deleted, "me@example.com")

    private fun lookUp() = runBlocking { calendar.event(5) }

    private val found = PhoneEvent(5, "Eye test", 3600, 7200, allDay = false)

    @Test
    fun `without access nothing is asked of the calendar`() {
        shadowOf(context).denyPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        runBlocking {
            assertNull(calendar.overlapping(0, 10))
            assertNull(calendar.latestEventId())
            assertNull(calendar.addedSince(0, "Eye test", 0))
            assertEquals(PhoneEventLookup.NoAccess, calendar.event(5))
            assertNull(calendar.remove(5))
        }
        assertTrue(Provider.asked.isEmpty() && Provider.deleted.isEmpty())
    }

    @Test
    fun `read access alone reads and doesn't remove`() {
        shadowOf(context).denyPermissions(Manifest.permission.WRITE_CALENDAR)
        assertTrue(calendar.canRead())
        assertNull(runBlocking { calendar.remove(5) })
        assertTrue(Provider.deleted.isEmpty())
    }

    @Test
    fun `a refusal from the provider is no access, never a crash`() {
        Provider.refuses = true
        runBlocking {
            assertNull(calendar.overlapping(0, 10))
            assertNull(calendar.latestEventId())
            assertEquals(PhoneEventLookup.NoAccess, calendar.event(5))
            assertNull(calendar.remove(5))
        }
    }

    @Test
    fun `occurrences carry availability, the reply and cancellation`() {
        // EVENT_ID, TITLE, BEGIN, END, ALL_DAY, AVAILABILITY, SELF_ATTENDEE_STATUS, STATUS.
        Provider.instances += arrayOf<Any?>(1L, "Focus", 1000L, 2000L, 0, CalendarContract.Events.AVAILABILITY_FREE, 2, 2)
        Provider.instances += arrayOf<Any?>(2L, null, 1000L, 2000L, 0, null, null, null)
        val events = runBlocking { calendar.overlapping(1, 2) }!!
        assertEquals(PhoneEvent(1, "Focus", 1, 2, false, busy = false, declined = true, cancelled = true), events[0])
        assertEquals(PhoneEvent(2, "", 1, 2, false), events[1])
        assertEquals(
            listOf("instances", "when", "1000", "2000"),
            Provider.asked
                .single()
                .uri.pathSegments,
        )
    }

    @Test
    fun `only events made since with the name or the start are read`() {
        runBlocking { calendar.addedSince(4, "Eye test", 3600) }
        runBlocking { calendar.addedSince(4, "", 3600) }
        val (named, unnamed) = Provider.asked
        assertEquals("_id > ? AND deleted = 0 AND (title = ? OR dtstart = ?)", named.selection)
        assertEquals(listOf("4", "Eye test", "3600000"), named.args)
        assertEquals("_id > ? AND deleted = 0 AND (dtstart = ?)", unnamed.selection)
    }

    @Test
    fun `one event is found, gone or deleted`() {
        assertEquals(PhoneEventLookup.Gone, lookUp())
        Provider.events += row(deleted = 1)
        assertEquals(PhoneEventLookup.Gone, lookUp())
        Provider.events[0] = row()
        assertEquals(PhoneEventLookup.Found(found), lookUp())
    }

    @Test
    fun `a repeating event and one with others invited say so`() {
        Provider.events += row(rule = "FREQ=WEEKLY", end = null)
        assertEquals(PhoneEventLookup.Found(found.copy(end = 3600, repeats = true)), lookUp())
        Provider.events[0] = row()
        // ATTENDEE_EMAIL, ATTENDEE_RELATIONSHIP: the person alone isn't a guest.
        Provider.attendees += arrayOf<Any?>("ME@example.com", CalendarContract.Attendees.RELATIONSHIP_ORGANIZER)
        assertEquals(PhoneEventLookup.Found(found), lookUp())
        Provider.attendees += arrayOf<Any?>("sam@example.com", CalendarContract.Attendees.RELATIONSHIP_ATTENDEE)
        assertEquals(PhoneEventLookup.Found(found.copy(hasGuests = true)), lookUp())
    }

    @Test
    fun `removing takes the one event`() {
        assertEquals(true, runBlocking { calendar.remove(5) })
        assertEquals(listOf("events", "5"), Provider.deleted.single().pathSegments)
    }
}

package com.mwbm.clearlist.core.platform

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.mwbm.clearlist.core.data.CalendarEvent
import com.mwbm.clearlist.core.data.CalendarEvents
import com.mwbm.clearlist.core.featureslogic.CalendarScan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

/**
 * The device's calendar through `CalendarContract` (iOS `EKEventStore`): READ_CALENDAR is the app's access (iOS's full
 * access), and the scan reads each occurrence (`Instances`) overlapping the window in the person's own calendars, off
 * the main thread (iOS runs its query detached for the same reason), with EventKit's times ([CalendarScan.eventTimes]).
 */
public class AndroidCalendarEvents(
    private val context: Context,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) : CalendarEvents {
    override fun hasAccess(): Boolean = hasAccess(context)

    override suspend fun events(
        from: Instant,
        to: Instant,
    ): List<CalendarEvent> =
        withContext(Dispatchers.IO) {
            if (!hasAccess()) return@withContext emptyList()
            try {
                val calendars = scannedCalendars()
                if (calendars.isEmpty()) return@withContext emptyList()
                instances(from, to, calendars)
            } catch (_: SecurityException) {
                // Access went between the check and the query.
                emptyList()
            }
        }

    /** The ids of the calendars the person can add events to ([CalendarScan.isScanned]). */
    private fun scannedCalendars(): List<Long> {
        val projection = arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL)
        val ids = mutableListOf<Long>()
        context.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                if (CalendarScan.isScanned(cursor.getInt(1))) ids += cursor.getLong(0)
            }
        }
        return ids
    }

    private fun instances(
        from: Instant,
        to: Instant,
        calendars: List<Long>,
    ): List<CalendarEvent> {
        val uri =
            CalendarContract.Instances.CONTENT_URI
                .buildUpon()
                .also {
                    ContentUris.appendId(it, from.toEpochMilli())
                    ContentUris.appendId(it, to.toEpochMilli())
                }.build()
        val selection = "${CalendarContract.Instances.CALENDAR_ID} IN (${calendars.joinToString(",") { "?" }})"
        val zone = zone()
        val events = mutableListOf<CalendarEvent>()
        context.contentResolver
            .query(uri, PROJECTION, selection, calendars.map(Long::toString).toTypedArray(), CalendarContract.Instances.BEGIN)
            ?.use { cursor ->
                while (cursor.moveToNext()) {
                    val allDay = cursor.getInt(6) != 0
                    val (start, end) = CalendarScan.eventTimes(cursor.getLong(4), cursor.getLong(5), allDay, zone)
                    events +=
                        CalendarEvent(
                            id = if (cursor.isNull(0)) null else cursor.getLong(0).toString(),
                            title = cursor.getString(1),
                            location = cursor.getString(2),
                            notes = cursor.getString(3),
                            start = start,
                            end = end,
                            isAllDay = allDay,
                        )
                }
            }
        return events
    }

    public companion object {
        private val PROJECTION =
            arrayOf(
                CalendarContract.Instances.EVENT_ID,
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.EVENT_LOCATION,
                CalendarContract.Instances.DESCRIPTION,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY,
            )

        /** Whether the app may read the calendar. */
        public fun hasAccess(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
    }
}

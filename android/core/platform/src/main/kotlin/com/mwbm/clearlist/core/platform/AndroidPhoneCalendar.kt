package com.mwbm.clearlist.core.platform

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import androidx.core.content.ContextCompat
import com.mwbm.clearlist.core.data.PhoneCalendar
import com.mwbm.clearlist.core.data.PhoneEvent
import com.mwbm.clearlist.core.data.PhoneEventLookup
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** [PhoneCalendar] over `CalendarContract`. */
public class AndroidPhoneCalendar(
    private val context: Context,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : PhoneCalendar {
    override fun canRead(): Boolean = granted(Manifest.permission.READ_CALENDAR)

    override fun canWrite(): Boolean = canRead() && granted(Manifest.permission.WRITE_CALENDAR)

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** Off the main thread; null without access, or when access goes between the check and the query. */
    private suspend fun <T> reading(work: () -> T?): T? =
        withContext(io) {
            if (!canRead()) return@withContext null
            try {
                work()
            } catch (_: SecurityException) {
                null
            }
        }

    private fun <T> query(
        uri: Uri,
        projection: Array<String>,
        selection: String? = null,
        arguments: Array<String>? = null,
        order: String? = null,
        read: (Cursor) -> T,
    ): T? = context.contentResolver.query(uri, projection, selection, arguments, order)?.use(read)

    override suspend fun overlapping(
        from: Long,
        to: Long,
    ): List<PhoneEvent>? =
        reading {
            val uri =
                Instances.CONTENT_URI
                    .buildUpon()
                    .also {
                        ContentUris.appendId(it, from * MILLIS)
                        ContentUris.appendId(it, to * MILLIS)
                    }.build()
            val projection =
                arrayOf(
                    Instances.EVENT_ID,
                    Instances.TITLE,
                    Instances.BEGIN,
                    Instances.END,
                    Instances.ALL_DAY,
                    Instances.AVAILABILITY,
                    Instances.SELF_ATTENDEE_STATUS,
                    Instances.STATUS,
                )
            query(uri, projection, "${Instances.VISIBLE} = 1") { cursor ->
                cursor.map {
                    PhoneEvent(
                        id = it.getLong(0),
                        title = it.getString(1).orEmpty(),
                        start = it.getLong(2) / MILLIS,
                        end = it.getLong(3) / MILLIS,
                        allDay = it.getInt(4) != 0,
                        busy = it.isNull(5) || it.getInt(5) != Events.AVAILABILITY_FREE,
                        declined = !it.isNull(6) && it.getInt(6) == Attendees.ATTENDEE_STATUS_DECLINED,
                        cancelled = !it.isNull(7) && it.getInt(7) == Events.STATUS_CANCELED,
                    )
                }
            }
        }

    override suspend fun latestEventId(): Long? =
        reading {
            query(Events.CONTENT_URI, arrayOf(Events._ID), order = "${Events._ID} DESC") {
                if (it.moveToFirst()) it.getLong(0) else 0L
            }
        }

    override suspend fun addedSince(
        after: Long,
        title: String,
        start: Long,
    ): List<PhoneEvent>? =
        reading {
            // Only events that could be this one are read.
            val named = if (title.isEmpty()) "" else "${Events.TITLE} = ? OR "
            val selection = "${Events._ID} > ? AND ${Events.DELETED} = 0 AND ($named${Events.DTSTART} = ?)"
            val arguments = listOfNotNull(after.toString(), title.takeIf { it.isNotEmpty() }, (start * MILLIS).toString())
            query(Events.CONTENT_URI, EVENT, selection, arguments.toTypedArray()) { cursor -> cursor.map { event(it) } }
        }

    override suspend fun event(id: Long): PhoneEventLookup =
        reading {
            query(ContentUris.withAppendedId(Events.CONTENT_URI, id), EVENT) { cursor ->
                if (!cursor.moveToFirst() || cursor.getInt(DELETED) != 0) {
                    PhoneEventLookup.Gone
                } else {
                    val found = event(cursor)
                    PhoneEventLookup.Found(found.copy(hasGuests = hasGuests(id, cursor.getString(OWNER))))
                }
            }
        } ?: PhoneEventLookup.NoAccess

    /** Anyone invited who isn't the calendar's own owner. */
    private fun hasGuests(
        event: Long,
        owner: String?,
    ): Boolean =
        query(
            Attendees.CONTENT_URI,
            arrayOf(Attendees.ATTENDEE_EMAIL, Attendees.ATTENDEE_RELATIONSHIP),
            "${Attendees.EVENT_ID} = ?",
            arrayOf(event.toString()),
        ) { cursor ->
            cursor
                .map {
                    if (owner.isNullOrBlank()) {
                        it.getInt(1) != Attendees.RELATIONSHIP_ORGANIZER
                    } else {
                        !owner.equals(it.getString(0), ignoreCase = true)
                    }
                }.any { it }
            // Not being able to tell counts as invited: the event is then left alone.
        } ?: true

    override suspend fun remove(id: Long): Boolean? =
        withContext(io) {
            if (!canWrite()) return@withContext null
            try {
                context.contentResolver.delete(ContentUris.withAppendedId(Events.CONTENT_URI, id), null, null) > 0
            } catch (_: SecurityException) {
                null
            }
        }

    private fun event(cursor: Cursor): PhoneEvent {
        val start = cursor.getLong(2)
        return PhoneEvent(
            id = cursor.getLong(0),
            title = cursor.getString(1).orEmpty(),
            start = start / MILLIS,
            // A repeating event keeps a duration and no end.
            end = (if (cursor.isNull(3)) start else cursor.getLong(3)) / MILLIS,
            allDay = cursor.getInt(4) != 0,
            repeats = !cursor.getString(5).isNullOrEmpty() || !cursor.getString(6).isNullOrEmpty() || !cursor.isNull(7),
        )
    }

    private fun <T> Cursor.map(row: (Cursor) -> T): List<T> {
        val all = ArrayList<T>()
        while (moveToNext()) all += row(this)
        return all
    }

    private companion object {
        const val MILLIS = 1000L
        val EVENT =
            arrayOf(
                Events._ID,
                Events.TITLE,
                Events.DTSTART,
                Events.DTEND,
                Events.ALL_DAY,
                Events.RRULE,
                Events.RDATE,
                Events.ORIGINAL_ID,
                Events.DELETED,
                Events.OWNER_ACCOUNT,
            )
        const val DELETED = 8
        const val OWNER = 9
    }
}

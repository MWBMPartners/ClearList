package com.mwbm.clearlist.core.platform

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import com.mwbm.clearlist.core.featureslogic.CalendarDraft

/**
 * The calendar app's own new-event screen, filled in from a [CalendarDraft] (V2 brief §5; iOS `CalendarEventEditor`).
 * The person sees every field and saves or leaves there, so it needs no calendar permission and asks for none.
 *
 * The calendar app reports nothing back: the app cannot know whether the event was saved, and cannot undo it. A screen
 * may say the calendar was opened, never that the event was added. The end zone is passed, but a calendar app may show
 * one zone only; the instants are right either way.
 */
public fun calendarInsertIntent(draft: CalendarDraft): Intent {
    val intent =
        Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, draft.title)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, draft.androidBegin * MILLIS)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, draft.androidEnd * MILLIS)
            .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, draft.allDay)
    if (!draft.allDay) {
        intent.putExtra(CalendarContract.Events.EVENT_TIMEZONE, draft.startZone)
        intent.putExtra(CalendarContract.Events.EVENT_END_TIMEZONE, draft.endZone)
    }
    draft.location?.let { intent.putExtra(CalendarContract.Events.EVENT_LOCATION, it) }
    draft.notes?.let { intent.putExtra(CalendarContract.Events.DESCRIPTION, it) }
    return intent
}

/** Opens [calendarInsertIntent]. False when there is no calendar app to open. */
public fun Context.openCalendarEditor(draft: CalendarDraft): Boolean {
    val intent = calendarInsertIntent(draft)
    if (this !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

private const val MILLIS = 1000L

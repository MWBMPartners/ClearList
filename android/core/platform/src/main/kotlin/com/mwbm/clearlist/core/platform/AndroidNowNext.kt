package com.mwbm.clearlist.core.platform

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.mwbm.clearlist.core.data.LeaveAlarm
import com.mwbm.clearlist.core.data.LeaveAlarms
import com.mwbm.clearlist.core.data.NowNextPost
import com.mwbm.clearlist.core.data.NowNextSurface
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.featureslogic.LeaveNotices
import com.mwbm.clearlist.core.featureslogic.NowNextText
import com.mwbm.clearlist.core.featureslogic.TripText
import java.time.Instant

/**
 * Now and next on Android's notification manager and AlarmManager (holiday plan M9a §2.4, §2.6; iOS's Live Activity and its local
 * "Leave in 10 min" notification, ServicesNowNext.swift):
 * - [post] the ongoing "Next: Tower of London 11:00" notification (docs/widgets/DESIGN.md §6.2) over a chronometer counting down to leave-by
 *   (or the start), in the trip's colour as the app's style draws it: ongoing, silent, updated in place (tag "now-next", id 6), promoted like
 *   the shopping Live Update, its tap opening the plan's day and, for a plan with a place, a "Directions" action;
 * - [arm] and [disarm] the alarms that bring the app back to change it ("open", "leave", "start"), and [arm] and [cancel] the leave
 *   reminders' alarms, exact when the app may set one, else a window of ten minutes (the due-reminder policy: a leave reminder's window is
 *   centred on its minute, so its minutes are worked out when it goes off);
 * - [postLeave], at delivery: "Leave in 8 min for ..." or "Time to leave for ...", with the plan's day as its tap, nothing once the plan has
 *   started or when the app may not post.
 * Both kinds of alarm go to [receiver] (the app's own `NowNextReceiver`).
 */
public class AndroidNowNext(
    private val context: Context,
    private val receiver: Class<out BroadcastReceiver>,
    /** The app's style (`AppStyle.raw`): the trip's colour is the style's shade of it (docs/widgets/DESIGN.md §6.2). */
    private val styleRaw: () -> String = { ClearlistStyle.NATIVE.raw },
) : NowNextSurface,
    LeaveAlarms {
    public companion object {
        /** The ongoing notification's alarms ("open", "leave", "start"): look again. */
        public const val ACTION: String = "com.mwbm.clearlist.NOW_NEXT"

        /** A leave reminder's alarm going off. */
        public const val LEAVE_ACTION: String = "com.mwbm.clearlist.LEAVE"

        /** The ongoing notification's tag. */
        public const val TAG: String = "now-next"

        private const val EXTRA_ID = "id"
        private const val EXTRA_FIRE_AT = "fireAt"
        private const val EXTRA_LEAVE_BY = "leaveBy"
        private const val EXTRA_START = "start"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_BODY = "body"
        private const val EXTRA_ROOT = "rootId"
        private const val EXTRA_STOP = "stopId"
        private const val EXTRA_DAY = "day"
        private const val UPDATE: Int = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        private const val NO_CREATE: Int = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE
        private const val MINUTE_MILLIS: Long = 60_000L

        /** The reminder a [LEAVE_ACTION] intent carries, or null for an intent that isn't one. */
        public fun leaveAlarm(intent: Intent): LeaveAlarm? {
            if (intent.action != LEAVE_ACTION) return null
            val id = intent.getStringExtra(EXTRA_ID)?.takeIf { it.startsWith(LeaveNotices.PREFIX) } ?: return null
            val fireAt = intent.getLongExtra(EXTRA_FIRE_AT, -1).takeIf { it >= 0 } ?: return null
            val leaveBy = intent.getLongExtra(EXTRA_LEAVE_BY, -1).takeIf { it >= 0 } ?: return null
            val start = intent.getLongExtra(EXTRA_START, -1).takeIf { it >= 0 } ?: return null
            return LeaveAlarm(
                id = id,
                fireAt = Instant.ofEpochSecond(fireAt),
                leaveBy = Instant.ofEpochSecond(leaveBy),
                start = Instant.ofEpochSecond(start),
                name = intent.getStringExtra(EXTRA_NAME) ?: return null,
                body = intent.getStringExtra(EXTRA_BODY) ?: return null,
                rootId = intent.getStringExtra(EXTRA_ROOT) ?: return null,
                stopId = intent.getStringExtra(EXTRA_STOP) ?: return null,
                day = intent.getStringExtra(EXTRA_DAY) ?: return null,
            )
        }

        /**
         * Posts [alarm]'s reminder as it goes off at [now] (M9a §2.6): "Leave in N min for ..." with the minutes left, "Time to leave for
         * ..." from leave-by on, the plan's own words as the body, its day as the tap, default sound and heads-up (iOS's
         * `.active` notification); tag = its id, notification id 7, replacing an earlier one for the same plan. Nothing when the plan
         * has started or the app may not post. True when it was posted.
         */
        public fun postLeave(
            context: Context,
            alarm: LeaveAlarm,
            now: Instant = Instant.now(),
        ): Boolean {
            val delivery = alarm.delivery(now) ?: return false
            ClearlistNotifications.createChannels(context)
            if (!ClearlistNotifications.canPost(context)) return false
            val built =
                NotificationCompat
                    .Builder(context, ClearlistNotifications.TRIP_LEAVE)
                    .setSmallIcon(R.drawable.ic_stat_clearlist)
                    .setContentTitle(delivery.title)
                    .setContentText(delivery.body)
                    .setCategory(NotificationCompat.CATEGORY_REMINDER)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setDefaults(NotificationCompat.DEFAULT_ALL)
                    .setAutoCancel(true)
                    // iOS groups a trip's reminders in one thread (`clearlist.leave.<trip>`).
                    .setGroup("${LeaveNotices.PREFIX}${alarm.rootId}")
                    .setContentIntent(ClearlistNotifications.openTripDayPending(context, alarm.rootId, alarm.stopId, alarm.day))
                    .build()
            return try {
                NotificationManagerCompat.from(context).notify(alarm.id, ClearlistNotifications.TRIP_LEAVE_NOTIFICATION, built)
                true
            } catch (_: SecurityException) {
                // The permission went between the check and the post.
                false
            }
        }
    }

    private val alarms: AlarmManager = checkNotNull(context.getSystemService(AlarmManager::class.java))

    // The ongoing notification

    override fun post(post: NowNextPost) {
        ClearlistNotifications.createChannels(context)
        if (!ClearlistNotifications.canPost(context)) return
        val remaining = post.start.toEpochMilli() - System.currentTimeMillis()
        if (remaining <= 0) return
        val minutes = TripText.duration(minutesUntil(post.countdownTo))
        val notification =
            NotificationCompat
                .Builder(context, ClearlistNotifications.TRIP_NOW_NEXT)
                .setSmallIcon(R.drawable.ic_stat_clearlist)
                .setContentTitle(post.title)
                .setContentText(post.text)
                .setColor(NoticeColors.accent(context, post.accentColorHex, styleRaw(), 0))
                .setWhen(post.countdownTo.toEpochMilli())
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_EVENT)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                // Promoted like the shopping Live Update: a chip with the countdown ("12 min").
                .setRequestPromotedOngoing(true)
                .setShortCriticalText(minutes)
                .setTimeoutAfter(remaining)
                .setContentIntent(ClearlistNotifications.openTripDayPending(context, post.rootId, post.stopId, post.day))
                // "Directions" opens `clearlist://directions?trip=&plan=` (W21) for a plan with a place that has coordinates.
                .apply {
                    post.directionsLink?.let {
                        addAction(0, NowNextText.DIRECTIONS, ClearlistNotifications.openLinkPending(context, it, post.planId))
                    }
                }.build()
        try {
            NotificationManagerCompat.from(context).notify(TAG, ClearlistNotifications.TRIP_NOW_NEXT_NOTIFICATION, notification)
        } catch (_: SecurityException) {
            // The permission went between the check and the post.
        }
    }

    private fun minutesUntil(at: Instant): Int =
        maxOf(1L, (at.toEpochMilli() - System.currentTimeMillis() + MINUTE_MILLIS - 1) / MINUTE_MILLIS).toInt()

    override fun cancel() {
        NotificationManagerCompat.from(context).cancel(TAG, ClearlistNotifications.TRIP_NOW_NEXT_NOTIFICATION)
    }

    private fun nowNextIntent(name: String): Intent =
        Intent(context, receiver).setAction(ACTION).setData(Uri.fromParts("clearlist-now-next", name, null))

    override fun arm(
        name: String,
        at: Instant,
    ) {
        schedule(at.toEpochMilli(), PendingIntent.getBroadcast(context, 0, nowNextIntent(name), UPDATE), centred = false)
    }

    override fun disarm(name: String) {
        val operation = PendingIntent.getBroadcast(context, 0, nowNextIntent(name), NO_CREATE) ?: return
        alarms.cancel(operation)
        operation.cancel()
    }

    // The leave reminders

    private fun leaveIntent(id: String): Intent =
        Intent(context, receiver).setAction(LEAVE_ACTION).setData(Uri.fromParts("clearlist-leave", id, null))

    override fun arm(alarm: LeaveAlarm) {
        val intent =
            leaveIntent(alarm.id)
                .putExtra(EXTRA_ID, alarm.id)
                .putExtra(EXTRA_FIRE_AT, alarm.fireAt.epochSecond)
                .putExtra(EXTRA_LEAVE_BY, alarm.leaveBy.epochSecond)
                .putExtra(EXTRA_START, alarm.start.epochSecond)
                .putExtra(EXTRA_NAME, alarm.name)
                .putExtra(EXTRA_BODY, alarm.body)
                .putExtra(EXTRA_ROOT, alarm.rootId)
                .putExtra(EXTRA_STOP, alarm.stopId)
                .putExtra(EXTRA_DAY, alarm.day)
        schedule(alarm.fireAt.toEpochMilli(), PendingIntent.getBroadcast(context, 0, intent, UPDATE), centred = true)
    }

    override fun cancel(id: String) {
        val operation = PendingIntent.getBroadcast(context, 0, leaveIntent(id), NO_CREATE) ?: return
        alarms.cancel(operation)
        operation.cancel()
    }

    /**
     * The due-reminder policy ([AlarmManagerDueReminderAlarms.arm]): exact when allowed, else a ten-minute window, which for a leave
     * reminder is [centred] on its minute (never later than 5 minutes after it, and its words are worked out when it goes off). An alarm
     * the system refuses (AlarmManager holds 500 an app, [com.mwbm.clearlist.core.data.NowNextNotices.ALARM_LIMIT]) is dropped: the next
     * refresh tries again.
     */
    private fun schedule(
        at: Long,
        operation: PendingIntent,
        centred: Boolean,
    ) {
        val window = AlarmManagerDueReminderAlarms.WINDOW
        val windowStart = if (centred) maxOf(System.currentTimeMillis(), at - window / 2) else at
        // A centred window keeps its end 5 minutes after the minute even when armed again inside it (a refresh then), so it never
        // goes off later than that (NowNextNotices leaves it alone until then: LeaveNotices.INEXACT_LATE).
        val length = if (centred) maxOf(1L, at + window / 2 - windowStart) else window
        try {
            if (AlarmManagerDueReminderAlarms.canBeExact(context)) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation)
            } else {
                alarms.setWindow(AlarmManager.RTC_WAKEUP, windowStart, length, operation)
            }
        } catch (_: SecurityException) {
            // Exact alarms were refused between the check and the call.
            alarms.setWindow(AlarmManager.RTC_WAKEUP, windowStart, length, operation)
        } catch (_: IllegalStateException) {
            // The app's alarm limit.
        }
    }
}

package com.mwbm.clearlist.core.platform

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.mwbm.clearlist.core.featureslogic.CookControl
import com.mwbm.clearlist.core.featureslogic.CookingTimes
import com.mwbm.clearlist.core.wear.CookingGlance
import java.time.Instant

/**
 * The step in hand and its timer as an ongoing notification (ClearList V2 G9; iOS's cooking Live Activity): Pause or
 * Resume, Done and Next Step. A Lock Screen that hides private content shows the step's number and the timer only.
 */
public class CookingNowNotice(
    private val context: Context,
    /** Where the buttons go: the app's cooking receiver. */
    private val receiver: Class<out BroadcastReceiver>,
) {
    /** Shows [glance] as it stands at [now]; null takes the notification away. */
    public fun show(
        glance: CookingGlance?,
        now: Instant,
    ) {
        val manager = NotificationManagerCompat.from(context)
        val left = glance?.let { it.expiresAt.toEpochMilli() - now.toEpochMilli() } ?: 0
        if (glance == null || left <= 0 || !ClearlistNotifications.canPost(context)) {
            manager.cancel(TAG, ID)
            return
        }
        createChannel()
        val notification =
            builder(glance, now)
                .setContentText(glance.text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(glance.text))
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                // What a Lock Screen that hides private content shows: no step text.
                .setPublicVersion(builder(glance, now).build())
                .setTimeoutAfter(left)
                .apply { actions(glance) }
                .build()
        try {
            manager.notify(TAG, ID, notification)
        } catch (_: SecurityException) {
            // The permission went between the check and the post.
        }
    }

    private fun builder(
        glance: CookingGlance,
        now: Instant,
    ): NotificationCompat.Builder {
        val position = context.getString(R.string.cooking_now_position, glance.number, glance.total)
        val remaining = glance.remaining
        val status = statusText(glance, now)
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_clearlist)
                .setContentTitle(position)
                .setSubText(
                    if (glance.status == CookingGlance.Status.PAUSED && remaining != null) {
                        "$status · ${CookingTimes.clock(remaining)}"
                    } else {
                        status
                    },
                ).setCategory(Notification.CATEGORY_PROGRESS)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setShowWhen(false)
        val ends = glance.endsAt
        if (glance.status == CookingGlance.Status.RUNNING && ends != null && ends > now) {
            builder
                .setWhen(ends.toEpochMilli())
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
        }
        ClearlistNotifications.cookingTap(context)?.let(builder::setContentIntent)
        return builder
    }

    private fun NotificationCompat.Builder.actions(glance: CookingGlance) {
        fun control(
            title: Int,
            action: CookControl.Action,
        ) {
            addAction(0, context.getString(title), AlarmManagerCookingAlerts.control(context, receiver, action, glance.stepId))
        }
        if (glance.canTap && glance.status != CookingGlance.Status.WAITING) {
            if (glance.status == CookingGlance.Status.RUNNING) control(R.string.cooking_now_pause, CookControl.Action.PAUSE)
            if (glance.status == CookingGlance.Status.PAUSED) control(R.string.cooking_now_resume, CookControl.Action.RESUME)
            control(R.string.cooking_now_done, CookControl.Action.DONE)
        }
        // Opens cooking, which shows what comes next; it marks nothing.
        ClearlistNotifications.cookingTap(context)?.let { addAction(0, context.getString(R.string.cooking_now_next_step), it) }
    }

    private fun statusText(
        glance: CookingGlance,
        now: Instant,
    ): String =
        context.getString(
            if (glance.isTimeUp(now)) {
                R.string.cooking_now_time_up
            } else {
                when (glance.status) {
                    CookingGlance.Status.WAITING -> R.string.cooking_now_waiting
                    CookingGlance.Status.READY -> R.string.cooking_now_ready
                    CookingGlance.Status.RUNNING -> R.string.cooking_now_running
                    CookingGlance.Status.PAUSED -> R.string.cooking_now_paused
                }
            },
        )

    private fun createChannel() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(CHANNEL, context.getString(R.string.channel_cooking_now), NotificationManager.IMPORTANCE_LOW)
        channel.description = context.getString(R.string.channel_cooking_now_description)
        channel.setShowBadge(false)
        manager.createNotificationChannel(channel)
    }

    public companion object {
        public const val CHANNEL: String = "cooking_now"
        public const val TAG: String = "cooking-now"
        public const val ID: Int = 10
    }
}

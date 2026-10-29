package com.mwbm.clearlist.core.platform

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.mwbm.clearlist.core.featureslogic.ListNotifications
import java.util.UUID

/**
 * The app's notifications (iOS `NotificationService` and `ListAlerts`' pushes, inventory §5.31): a channel for each
 * kind iOS posts, so each can be turned off on its own in Android's settings, and posting a notice that opens its
 * list when tapped (iOS writes `clearlist.openListID` from the request's `userInfo["listID"]`; here the app's own
 * `clearlist://list?id=` link, as a widget tap opens a list).
 */
public object ClearlistNotifications {
    /** A list's recurring reset and completion reminders (schedules, M12). */
    public const val REMINDERS: String = "reminders"

    /** "⏰ {emoji} {item}" when an item falls due. */
    public const val DUE_ITEMS: String = "due_items"

    /** Pushes about a shared list ("James collected 5 items", "Sam gave you …"); `list-notify` names it (PLAN §3). */
    public const val SHARED_LISTS: String = "shared_lists"

    /** One notification id per kind; each notice's own id is its tag. */
    private const val DUE_NOTIFICATION: Int = 1

    /**
     * Creates the channels (again is harmless). iOS presents its notices as a banner with a sound, so they're high
     * importance: Android's heads-up.
     */
    public fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(REMINDERS, context.getString(R.string.channel_reminders), NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(DUE_ITEMS, context.getString(R.string.channel_due_items), NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(SHARED_LISTS, context.getString(R.string.channel_shared_lists), NotificationManager.IMPORTANCE_HIGH),
            ),
        )
    }

    /** Whether the app may post now (Android 13+ asks; the person can also turn the app's notifications off). */
    public fun canPost(context: Context): Boolean {
        val granted =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return granted && NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    /** Posts a due item's [notice], named [id] (iOS's request identifier), unless the app may not post. */
    public fun postDue(
        context: Context,
        id: String,
        notice: ListNotifications.Notice,
    ) {
        createChannels(context)
        if (!canPost(context)) return
        val notification =
            NotificationCompat
                .Builder(context, DUE_ITEMS)
                .setSmallIcon(R.drawable.ic_stat_clearlist)
                .setContentTitle(notice.title)
                .setContentText(notice.body)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setAutoCancel(true)
                .setContentIntent(openList(context, notice.listId))
                .build()
        try {
            NotificationManagerCompat.from(context).notify(id, DUE_NOTIFICATION, notification)
        } catch (_: SecurityException) {
            // The permission went between the check and the post.
        }
    }

    /** The link a notice opens: its list, in the app's own Activity, brought forward if it's running. */
    public fun openListIntent(
        context: Context,
        listId: UUID,
    ): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://list?id=${listId.toString().uppercase()}"))
            .setPackage(context.packageName)
            .apply {
                context.packageManager
                    .getLaunchIntentForPackage(context.packageName)
                    ?.component
                    ?.let(::setComponent)
            }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    private fun openList(
        context: Context,
        listId: UUID,
    ): PendingIntent =
        PendingIntent.getActivity(
            context,
            0,
            openListIntent(context, listId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
}

package com.mwbm.clearlist.core.platform

import com.mwbm.clearlist.core.featureslogic.SnoozeChoice
import com.mwbm.clearlist.core.featureslogic.ReminderAct
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.mwbm.clearlist.core.data.SharedListPush
import com.mwbm.clearlist.core.data.cooking.CookingLauncher
import com.mwbm.clearlist.core.data.inbox.InboxNotifyRoute
import com.mwbm.clearlist.core.featureslogic.ListNotifications
import com.mwbm.clearlist.core.featureslogic.StoreArrivalNotification
import com.mwbm.clearlist.core.featureslogic.TripDayLink
import java.util.UUID

/**
 * The app's notifications (iOS `NotificationService` and `ListAlerts`' pushes, inventory §5.31): a channel for each
 * kind iOS posts, so each can be turned off on its own in Android's settings, and posting a notice that opens its
 * list when tapped (iOS writes `clearlist.openListID` from the request's `userInfo["listID"]`; here the app's own
 * `clearlist://list?id=` link, as a widget tap opens a list). iOS's notices have no actions (no categories) and are
 * presented alike while the app is open (`willPresent`: banner, list, sound); only the shopping notification, iOS's
 * Live Activity, has rows to tick.
 */
public object ClearlistNotifications {
    /** A list's recurring reset and completion reminders (schedules, M12). */
    public const val REMINDERS: String = "reminders"

    /** "⏰ {emoji} {item}" when an item falls due. */
    public const val DUE_ITEMS: String = "due_items"

    /** Pushes about a shared list ("James collected 5 items", "Sam gave you …"); `list-notify` names it (PLAN §3). */
    public const val SHARED_LISTS: String = "shared_lists"

    /** A shopping trip's or a receipt scan's ongoing notification (iOS's Live Activity, [AndroidShoppingNotices]). */
    public const val SHOPPING: String = "shopping"

    /** The final hour before a list's event: "Starts soon · {name}" counting down (iOS's Live Activity, [AndroidEventCountdown]). */
    public const val EVENT_COUNTDOWN: String = "event_countdown"

    /**
     * A trip's next plan in the hour before you must leave: "Next · Tower of London · 11:00" counting down (Android's stand-in for the
     * Live Activity, M9a §2.4; [AndroidNowNext]).
     */
    public const val TRIP_NOW_NEXT: String = "trip_now_next"

    /** "Leave in 10 min for Tower of London" (M9a §2.6; iOS's local notification, [AndroidNowNext]). */
    public const val TRIP_LEAVE: String = "trip_leave"

    /** "You're at {store}" on entering a saved store's geofence (iOS `LocationService`, M12i). */
    public const val STORE_ARRIVAL: String = "store_arrival"

    /** The Smart Inbox's digest and urgent alerts: a count only (CONTRACT 16.6). */
    public const val SMART_INBOX: String = "smart_inbox"

    /** A cooking timer is up (ClearList V2). Made when the first timer is set, so V1 shows no such kind. */
    public const val COOKING_TIMERS: String = "cooking_timers"
    private const val COOKING_NOTIFICATION: Int = 9

    /** One notification id per kind; each notice's own id is its tag (the shopping notices have none). */
    private const val DUE_NOTIFICATION: Int = 1
    private const val SHARED_LIST_NOTIFICATION: Int = 2
    private const val LIST_REMINDER_NOTIFICATION: Int = 3
    private const val STORE_ARRIVAL_NOTIFICATION: Int = 4
    private const val SMART_INBOX_NOTIFICATION: Int = 8

    /** The ongoing Now and next notification is id 6 (M3's event countdown is 5), tag "now-next"; a leave reminder is 7, tag its plan's id. */
    internal const val TRIP_NOW_NEXT_NOTIFICATION: Int = 6
    internal const val TRIP_LEAVE_NOTIFICATION: Int = 7

    /** What each channel is for, under its name in Android's settings. */
    private val DESCRIPTIONS: Map<String, Int> =
        mapOf(
            REMINDERS to R.string.channel_reminders_description,
            DUE_ITEMS to R.string.channel_due_items_description,
            SHARED_LISTS to R.string.channel_shared_lists_description,
            STORE_ARRIVAL to R.string.channel_store_arrival_description,
            SHOPPING to R.string.channel_shopping_description,
            EVENT_COUNTDOWN to R.string.channel_event_countdown_description,
            TRIP_NOW_NEXT to R.string.channel_trip_now_next_description,
            TRIP_LEAVE to R.string.channel_trip_leave_description,
            SMART_INBOX to R.string.channel_smart_inbox_description,
        )

    /**
     * Creates the channels, each saying what it's for (again keeps what the person chose and updates the words). iOS
     * presents its notices as a banner with the default sound, so they're high importance: Android's heads-up. A Live
     * Activity makes no sound, never drops down as a banner and isn't counted on the app's icon: the shopping channel
     * is default importance (a Live Update can't be promoted from a minimum one) with no sound, vibration or badge.
     */
    public fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(REMINDERS, context.getString(R.string.channel_reminders), NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(DUE_ITEMS, context.getString(R.string.channel_due_items), NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(SHARED_LISTS, context.getString(R.string.channel_shared_lists), NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(STORE_ARRIVAL, context.getString(R.string.channel_store_arrival), NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(SHOPPING, context.getString(R.string.channel_shopping), NotificationManager.IMPORTANCE_DEFAULT).apply {
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                },
                // Like the shopping one: a Live Activity makes no sound and isn't counted on the icon.
                NotificationChannel(
                    EVENT_COUNTDOWN,
                    context.getString(R.string.channel_event_countdown),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                },
                // Now and next's ongoing notification is quiet like the event countdown; a leave reminder drops down like a due item.
                NotificationChannel(
                    TRIP_NOW_NEXT,
                    context.getString(R.string.channel_trip_now_next),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                },
                NotificationChannel(TRIP_LEAVE, context.getString(R.string.channel_trip_leave), NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(SMART_INBOX, context.getString(R.string.channel_smart_inbox), NotificationManager.IMPORTANCE_HIGH),
            ).onEach { channel -> channel.description = context.getString(DESCRIPTIONS.getValue(channel.id)) },
        )
    }

    /** The cooking timers' channel, which alerts as a due item's does. */
    public fun createCookingChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val name = context.getString(R.string.channel_cooking_timers)
        val channel = NotificationChannel(COOKING_TIMERS, name, NotificationManager.IMPORTANCE_HIGH)
        channel.description = context.getString(R.string.channel_cooking_timers_description)
        manager.createNotificationChannel(channel)
    }

    /**
     * "Cooking timer" / "A timer is up. Check the food." (iOS `CookingEngine.arm`), named [id]: it names no recipe and no
     * step. Its tap opens cooking; nothing when the app may not post.
     */
    public fun postCookingTimer(
        context: Context,
        id: String,
        /** "Done" for its step, without opening the app. */
        done: PendingIntent? = null,
    ) {
        createCookingChannel(context)
        if (!canPost(context)) return
        val tap = cookingTap(context)
        val notification =
            NotificationCompat
                .Builder(context, COOKING_TIMERS)
                .setSmallIcon(R.drawable.ic_stat_clearlist)
                .setContentTitle(context.getString(R.string.cooking_alert_title))
                .setContentText(context.getString(R.string.cooking_alert_body))
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setAutoCancel(true)
                .apply {
                    tap?.let(::setContentIntent)
                    done?.let { addAction(0, context.getString(R.string.cooking_now_done), it) }
                    tap?.let { addAction(0, context.getString(R.string.cooking_now_next_step), it) }
                }.build()
        try {
            NotificationManagerCompat.from(context).notify(id, COOKING_NOTIFICATION, notification)
        } catch (_: SecurityException) {
            // The permission went between the check and the post.
        }
    }

    /** Takes a timer's alert away once its step is marked done. */
    public fun cancelCookingTimer(
        context: Context,
        id: String,
    ) {
        NotificationManagerCompat.from(context).cancel(id, COOKING_NOTIFICATION)
    }

    /** Opens the app on what is cooking. */
    internal fun cookingTap(context: Context): PendingIntent? =
        AppEntry.launchIntent(context)?.let {
            PendingIntent.getActivity(
                context,
                COOKING_NOTIFICATION,
                it.putExtra(CookingLauncher.OPEN_KEY, true),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

    /**
     * Where notifications stand for Settings ▸ Shared List Alerts (iOS `UNAuthorizationStatus`): allowed; not asked yet
     * (Android 13+, which asks once: "Turn On Notifications"); or refused or turned off ("Turn On Notifications in
     * Settings"). [hasAsked] is whether the app has asked ([com.mwbm.clearlist.core.data.NotificationPrompt]). With a
     * [channel], that kind turned off in Android's settings is turned off too: iOS has one switch for all of them.
     */
    public fun access(
        context: Context,
        hasAsked: Boolean,
        channel: String? = null,
    ): NotificationAccess =
        when {
            canPost(context) && channel != null && isTurnedOff(context, channel) -> NotificationAccess.REFUSED
            canPost(context) -> NotificationAccess.ALLOWED
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !hasAsked &&
                NotificationManagerCompat.from(context).areNotificationsEnabled() -> NotificationAccess.NOT_ASKED
            else -> NotificationAccess.REFUSED
        }

    /**
     * Android's page where the person can turn notifications on again: the app's, or with a [channel] turned off while
     * the app's notifications are on, that channel's.
     */
    public fun settingsIntent(
        context: Context,
        channel: String? = null,
    ): Intent {
        val page =
            if (channel != null && canPost(context) && isTurnedOff(context, channel)) {
                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_CHANNEL_ID, channel)
            } else {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            }
        return page.putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** [channel] turned off in Android's settings. */
    private fun isTurnedOff(
        context: Context,
        channel: String,
    ): Boolean = NotificationManagerCompat.from(context).getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE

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
        /** ClearList V2: a date reminder's Snooze and Dismiss. */
        act: ReminderAct? = null,
    ): Unit = postListNotice(context, DUE_ITEMS, id, DUE_NOTIFICATION, notice, act?.let { answers(context, id, it) }.orEmpty())

    /** Takes away the due notice named [id], once it has been answered. */
    public fun cancelDue(
        context: Context,
        id: String,
    ): Unit = NotificationManagerCompat.from(context).cancel(id, DUE_NOTIFICATION)

    /** The broadcast a date reminder's button sends, to the app's own receiver. */
    public const val ANSWER_ACTION: String = "com.mwbm.clearlist.REMINDER_ANSWER"
    public const val ANSWER_ID: String = "id"
    public const val ANSWER_ACT: String = "act"

    /** A [SnoozeChoice] name; absent to dismiss. */
    public const val ANSWER_CHOICE: String = "choice"

    private fun answers(
        context: Context,
        id: String,
        act: ReminderAct,
    ): List<NotificationCompat.Action> =
        (act.offered + null).map { choice ->
            val intent =
                Intent(ANSWER_ACTION)
                    .setPackage(context.packageName)
                    .setData(Uri.fromParts("clearlist-answer", id, choice?.name ?: "dismiss"))
                    .putExtra(ANSWER_ID, id)
                    .putExtra(ANSWER_ACT, act.encoded())
                    .putExtra(ANSWER_CHOICE, choice?.name)
            val title =
                when (choice) {
                    null -> R.string.reminder_action_dismiss
                    SnoozeChoice.HOUR -> R.string.reminder_action_hour
                    else -> R.string.reminder_action_tomorrow
                }
            NotificationCompat.Action(
                0,
                context.getString(title),
                PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
        }

    /**
     * Posts a list's reset or completion reminder [notice] ("🧳 Packing" / "Your list has reset — …"), named [id] (iOS's
     * request identifier, `clearlist.reset.…` or `clearlist.reminder.…`), on Reminders, opening the list when tapped;
     * nothing when the app may not post.
     */
    public fun postReminder(
        context: Context,
        id: String,
        notice: ListNotifications.Notice,
    ): Unit = postListNotice(context, REMINDERS, id, LIST_REMINDER_NOTIFICATION, notice)

    /** A list's [notice] on [channel], as [tag] with [notificationId], opening the list when tapped. */
    private fun postListNotice(
        context: Context,
        channel: String,
        tag: String,
        notificationId: Int,
        notice: ListNotifications.Notice,
        actions: List<NotificationCompat.Action> = emptyList(),
    ) {
        createChannels(context)
        if (!canPost(context)) return
        val notification =
            NotificationCompat
                .Builder(context, channel)
                .setSmallIcon(R.drawable.ic_stat_clearlist)
                .setContentTitle(notice.title)
                .setContentText(notice.body)
                // A long list's name wraps, as iOS's banner does.
                .setStyle(NotificationCompat.BigTextStyle().bigText(notice.body))
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setAutoCancel(true)
                .setContentIntent(openList(context, notice.listId))
                .apply { actions.forEach(::addAction) }
                .build()
        try {
            NotificationManagerCompat.from(context).notify(tag, notificationId, notification)
        } catch (_: SecurityException) {
            // The permission went between the check and the post.
        }
    }

    /**
     * "You're at {store}" / "Start shopping for {list}?" (iOS `sendStoreArrivalNotification`) on Store arrival, replacing
     * an earlier one for the same store (iOS's request identifier `storeArrival-{name}`), its tap opening the linked list
     * (or the app, for a store linked to none); nothing when the app may not post.
     */
    public fun postStoreArrival(
        context: Context,
        notification: StoreArrivalNotification,
    ) {
        createChannels(context)
        if (!canPost(context)) return
        val tap = notification.listId?.let { openList(context, it) } ?: openApp(context)
        val built =
            NotificationCompat
                .Builder(context, STORE_ARRIVAL)
                .setSmallIcon(R.drawable.ic_stat_clearlist)
                .setContentTitle(notification.title)
                .setContentText(notification.body)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setAutoCancel(true)
                .apply { tap?.let(::setContentIntent) }
                .build()
        try {
            NotificationManagerCompat.from(context).notify(notification.id, STORE_ARRIVAL_NOTIFICATION, built)
        } catch (_: SecurityException) {
            // The permission went between the check and the post.
        }
    }

    /**
     * A shared-list alert that arrived while the app was open, posted as FCM would have shown it in the background
     * (iOS presents these as a banner with a sound while the app is open too, `willPresent`): on the `shared_lists`
     * channel, its tap opening the list it's about (or the app, for one that names none). Named [tag] (the message's
     * id), so each alert shows, as iOS shows each push. Nothing is posted when the app may not post.
     */
    public fun postSharedList(
        context: Context,
        push: SharedListPush,
        tag: String,
    ) {
        createChannels(context)
        if (!canPost(context)) return
        // A bill's alert opens its bill on the list (holiday plan M7 §4.3).
        val tap = push.listId?.let { openList(context, it, push.billId, push.settlementId) } ?: openApp(context)
        val notification =
            NotificationCompat
                .Builder(context, SHARED_LISTS)
                .setSmallIcon(R.drawable.ic_stat_clearlist)
                .setContentTitle(push.title)
                .setContentText(push.body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(push.body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setAutoCancel(true)
                .apply { tap?.let(::setContentIntent) }
                .build()
        try {
            NotificationManagerCompat.from(context).notify(tag, SHARED_LIST_NOTIFICATION, notification)
        } catch (_: SecurityException) {
            // The permission went between the check and the post.
        }
    }

    /**
     * A Smart Inbox digest or urgent alert that arrived while the app was open (iOS presents it as a banner too): "Smart Inbox" and
     * "N items need a look", words of this app's own from the push's count, and nothing else the message carries. Its tap opens the
     * inbox sheet ([InboxNotifyRoute]).
     */
    public fun postSmartInbox(
        context: Context,
        route: InboxNotifyRoute,
        count: Int?,
        tag: String,
        /** A sealed alert that wouldn't open: the generic "ClearList" / "New activity", whose tap still opens the inbox. */
        generic: Boolean = false,
    ) {
        createChannels(context)
        if (!canPost(context)) return
        val title = context.getString(if (generic) R.string.push_generic_title else R.string.inbox_notify_title)
        val body =
            if (generic) {
                context.getString(R.string.push_generic_body)
            } else if (count != null) {
                context.resources.getQuantityString(R.plurals.inbox_notify_body, count, count)
            } else {
                context.getString(R.string.inbox_notify_body_generic)
            }
        val notification =
            NotificationCompat
                .Builder(context, SMART_INBOX)
                .setSmallIcon(R.drawable.ic_stat_clearlist)
                .setContentTitle(title)
                .setContentText(body)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setAutoCancel(true)
                .setContentIntent(inboxTap(context, route))
                .build()
        try {
            NotificationManagerCompat.from(context).notify(tag, SMART_INBOX_NOTIFICATION, notification)
        } catch (_: SecurityException) {
            // The permission went between the check and the post.
        }
    }

    /** The launcher intent with the push's own data, as FCM's background tap carries it: the activity reads [InboxNotifyRoute.of]. */
    internal fun inboxTap(
        context: Context,
        route: InboxNotifyRoute,
    ): PendingIntent {
        val launch =
            AppEntry.launchIntent(context)
                ?: Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName)
        launch.putExtra(InboxNotifyRoute.KIND_KEY, route.kind)
        route.importId?.let { launch.putExtra(InboxNotifyRoute.IMPORT_ID_KEY, it) }
        return PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /**
     * The link a notice opens: its list (and a bill alert's bill, [SharedListPush.link]), in the app's own Activity, brought
     * forward if it's running.
     */
    public fun openListIntent(
        context: Context,
        listId: UUID,
        billId: UUID? = null,
        settlementId: UUID? = null,
    ): Intent = openLinkIntent(context, SharedListPush.link(listId, billId, settlementId))

    /**
     * The tap on a Now and next notification (M9a §2.8): the trip's list with the day it names,
     * `clearlist://list?id=<root>&stop=<stop>&day=<day>` ([TripDayLink.url]), which opens that day.
     */
    internal fun openTripDayPending(
        context: Context,
        rootId: String,
        stopId: String,
        day: String,
    ): PendingIntent =
        PendingIntent.getActivity(
            context,
            0,
            openLinkIntent(context, TripDayLink.url(rootId, stopId, day)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    /** A tap that opens [link] (a `clearlist://` link) in the app; [requestCode] tells one notice's links from another's. */
    internal fun openLinkPending(
        context: Context,
        link: String,
        requestCode: String,
    ): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode.hashCode(),
            openLinkIntent(context, link),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun openLinkIntent(
        context: Context,
        link: String,
    ): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse(link))
            .setPackage(context.packageName)
            .apply { AppEntry.launchIntent(context)?.component?.let(::setComponent) }
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    /** The app as its launcher icon opens it, for a notice about no list in particular (and the shopping notification). */
    internal fun openApp(context: Context): PendingIntent? =
        AppEntry.launchIntent(context)?.let {
            PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

    /** The tap on a notice about [listId]. */
    internal fun openListPending(
        context: Context,
        listId: UUID,
    ): PendingIntent = openList(context, listId)

    private fun openList(
        context: Context,
        listId: UUID,
        billId: UUID? = null,
        settlementId: UUID? = null,
    ): PendingIntent =
        PendingIntent.getActivity(
            context,
            0,
            openListIntent(context, listId, billId, settlementId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
}

/** Where the app's notifications stand (iOS `authorized`, `notDetermined`, `denied`). */
public enum class NotificationAccess {
    ALLOWED,
    NOT_ASKED,
    REFUSED,
}

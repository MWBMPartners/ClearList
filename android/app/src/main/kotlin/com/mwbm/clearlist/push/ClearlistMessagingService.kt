package com.mwbm.clearlist.push

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PushRegistration
import com.mwbm.clearlist.core.data.SealedPushAlert
import com.mwbm.clearlist.core.data.SharedListPush
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.ShoppingActivityService
import com.mwbm.clearlist.core.data.inbox.InboxNotifyDisplay
import com.mwbm.clearlist.core.data.inbox.InboxNotifyRoute
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.platform.ClearlistNotifications
import com.mwbm.clearlist.core.sync.PushKeyRing
import com.mwbm.clearlist.di.ApplicationScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/**
 * FCM's messages and tokens (iOS's app delegate and `UNUserNotificationCenterDelegate`, ClearlistApp.swift).
 * A shared-list alert that arrives while the app is in the background is shown by FCM itself, on the `shared_lists`
 * channel the server names, and its tap opens the app with the message's data ([SharedListPush.openLink]); one that
 * arrives while the app is open comes here and is posted the same way, as iOS shows it while the app is open too. A
 * new token replaces the old one on the server ([PushRegistration.tokenChanged]). FCM calls these off the main
 * thread; the alerts batcher is the main thread's, so the token goes there.
 */
@AndroidEntryPoint
class ClearlistMessagingService : FirebaseMessagingService() {
    @Inject lateinit var registration: PushRegistration

    /** The device's end-to-end push keys (docs/gdpr/PUSH_E2E.md): they open a sealed alert here, as iOS's extension does. */
    @Inject lateinit var pushKeys: PushKeyRing

    /** The ongoing shopping notice a `live` push updates (docs/widgets/DESIGN.md W30), and the engine that pulls the lists it names. */
    @Inject lateinit var shoppingActivities: ShoppingActivityService

    @Inject lateinit var engine: SharedListSyncEngine

    @Inject lateinit var store: ListStore

    @Inject lateinit var auth: AuthClient

    @Inject
    @ApplicationScope
    lateinit var scope: CoroutineScope

    /** A new registration token (deprecated in firebase-messaging 26 with `getToken`: [FirebasePushMessaging.token]). */
    @Deprecated("FCM 26 moves to onRegistered with register(); the app still uses getToken's tokens.")
    override fun onNewToken(token: String) {
        scope.launch { registration.tokenChanged(token) }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        // A sealed alert (a data message with a version `v`, no notification block): open it with this device's key. One that
        // won't open shows "ClearList" / "New activity" on its category's channel. Without `v`, today's path.
        if (SealedPushAlert.isSealed(message.data)) {
            postSealed(message)
            return
        }
        // A Smart Inbox digest or urgent alert (CONTRACT 16.6): shown from its count alone, never its text.
        InboxNotifyRoute.of(message.data)?.let { route ->
            ClearlistNotifications.postSmartInbox(
                this,
                route,
                InboxNotifyDisplay.count(message.notification?.body ?: message.data["body"]),
                message.messageId ?: UUID.randomUUID().toString(),
            )
            return
        }
        val push = SharedListPush.of(message.data, message.notification?.title, message.notification?.body) ?: return
        ClearlistNotifications.postSharedList(this, push, message.messageId ?: UUID.randomUUID().toString())
    }

    private fun postSealed(message: RemoteMessage) {
        val tag = message.messageId ?: message.data["id"] ?: UUID.randomUUID().toString()
        when (val alert = SealedPushAlert.resolve(message.data) { pushKeys.key(it) }) {
            is SealedPushAlert.Inbox -> ClearlistNotifications.postSmartInbox(this, alert.route, alert.count, tag, alert.generic)
            is SealedPushAlert.List -> ClearlistNotifications.postSharedList(this, alert.push, tag)
            is SealedPushAlert.Live -> applyLive(alert)
            // A `live` envelope that won't open is dropped: never a generic alert (PUSH_E2E.md section 5).
            SealedPushAlert.Dropped -> Unit
        }
    }

    /**
     * Another member's counts for the ongoing shopping notice: the notice shows them at once and the lists are pulled, after which its rows (and its "Next" item) follow them. It never
     * posts a notification. The main thread is the notice's and the engine's, so this hops there.
     */
    private fun applyLive(live: SealedPushAlert.Live) {
        scope.launch {
            shoppingActivities.remoteCounts(live.checked, live.total, live.listIds)
            // The counts came with the push; the names are the device's, so once a list is pulled the notice's rows follow it.
            for (listId in live.listIds) {
                launch {
                    engine.reconcile(listId)
                    val account = auth.accountScope
                    val items = store.items(ListKey(listId, account))
                    shoppingActivities.listPulled(listId, items.associate { it.id.toString() to it.isChecked })
                }
            }
        }
    }
}

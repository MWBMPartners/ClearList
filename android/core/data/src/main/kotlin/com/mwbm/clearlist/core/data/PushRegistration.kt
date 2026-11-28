package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.sync.ListAlerts
import java.util.UUID

/**
 * This device's push service: Firebase Cloud Messaging when the build was given a `google-services.json` (owner
 * decision D3, android/docs/PUSH_SETUP.md), else nothing. iOS's counterpart is APNs (`registerForRemoteNotifications`).
 */
public interface PushMessaging {
    /** The build has push set up: Firebase is configured and can hand over a token. */
    public val isAvailable: Boolean

    /** This device's registration token, or null when push isn't set up or can't give one now (offline, no Play services). */
    public suspend fun token(): String?
}

/** A build without push (no `google-services.json`): no token, ever, and the app runs with shared-list alerts off. */
public object NoPushMessaging : PushMessaging {
    override val isAvailable: Boolean get() = false

    override suspend fun token(): String? = null
}

/**
 * Shared-list alerts reaching this device (iOS `ListAlerts.enable(prompting:)` and the app delegate's `didRegister`,
 * ServicesListAlerts.swift:155-175, ClearlistApp.swift:29-35). A token goes to [ListAlerts], which keeps it and
 * registers it with the server for the signed-in account (`clearlist_register_push_device(p_token, 'production',
 * 'fcm')`), only while the app may post notifications: iOS registers for remote notifications only once they're
 * allowed, so the server never sends alerts this device can't show. Sign Out unregisters it (`ListAlerts.forgetDevice`).
 */
public class PushRegistration(
    private val messaging: PushMessaging,
    private val alerts: ListAlerts,
    /** Whether the app may post notifications now (Android 13+'s permission, and the app's notifications on). */
    private val canPost: () -> Boolean,
) {
    /** Push is set up in this build. */
    public val isAvailable: Boolean get() = messaging.isAvailable

    /**
     * Registers this device for the account's alerts if it may show them (iOS `enable(prompting: false)`): at every
     * launch, once notifications are allowed, and after the app asks. Does nothing without push or permission.
     */
    public suspend fun enable() {
        if (!messaging.isAvailable || !canPost()) return
        val token = messaging.token() ?: return
        alerts.didRegister(token)
    }

    /** Firebase issued a new token (`onNewToken`): it replaces the old one on the server, if alerts can show. */
    public fun tokenChanged(token: String) {
        if (canPost()) alerts.didRegister(token)
    }
}

/**
 * A shared-list alert as FCM brings it (API_CONTRACT §3.12, `fcm.ts`): the notification's title ("🛒 Groceries") and
 * body ("Jo collected 3 items"), and `data.listID`, the list it's about, which a tap opens. A bill's alert (holiday plan
 * M7 §4.3, `data: {listID, billID}`) also names its bill, which the list's screen opens once its bills are loaded (iOS
 * stores `clearlist.openBillID`, ClearlistApp.swift:45-53). iOS shows them while the app is open too (`willPresent`:
 * banner, list, sound), so a message arriving in the foreground is posted here.
 */
public data class SharedListPush(
    val title: String,
    val body: String,
    /** The list a tap opens; null when the message names none (or not a list id), and the tap just opens the app. */
    val listId: UUID?,
    /** The bill a tap opens on that list (a `bill` alert); null for every other kind. */
    val billId: UUID? = null,
    /** The payment a tap opens on that list (a `settlement` alert, M8 §9.10); null for every other kind. */
    val settlementId: UUID? = null,
) {
    public companion object {
        /** FCM's data key for the list (the APNs payload's `listID`). */
        public const val LIST_ID_KEY: String = "listID"

        /** FCM's data key for a bill alert's bill (the APNs payload's `billID`; M7 §4.1). */
        public const val BILL_ID_KEY: String = "billID"

        /** FCM's data key for a settlement alert's payment (the APNs payload's `settlementID`; M8 §3.5.6). */
        public const val SETTLEMENT_ID_KEY: String = "settlementID"

        /** The open link's query name for the payment: `clearlist://list?id=<LIST>&settlement=<id>`. */
        public const val SETTLEMENT_LINK_PARAMETER: String = "settlement"

        /** The open link's query name for the bill: `clearlist://list?id=<LIST>&bill=<bill>` ([openLink]). */
        public const val BILL_LINK_PARAMETER: String = "bill"

        /** The alert in a message, or null for one with nothing to show (no title and no body). */
        public fun of(
            data: Map<String, String>,
            title: String?,
            body: String?,
        ): SharedListPush? {
            if (title.isNullOrBlank() && body.isNullOrBlank()) return null
            val listId = listId(data)
            return SharedListPush(title.orEmpty(), body.orEmpty(), listId, listId?.let { billId(data) }, listId?.let { settlementId(data) })
        }

        /** The list a message (or a tapped notification's extras) names, any case. */
        public fun listId(data: Map<String, String?>): UUID? = data[LIST_ID_KEY]?.let(Ids::parse)

        /** The bill a bill alert names, any case (iOS reads `userInfo["billID"]` as a UUID, ClearlistApp.swift `AlertRoute`). */
        public fun billId(data: Map<String, String?>): UUID? = data[BILL_ID_KEY]?.let(Ids::parse)

        /** The payment a settlement alert names, any case (iOS reads `userInfo["settlementID"]` as a UUID, ClearlistApp.swift AlertRoute). */
        public fun settlementId(data: Map<String, String?>): UUID? = data[SETTLEMENT_ID_KEY]?.let(Ids::parse)

        /**
         * The link that opens the list a notification FCM showed while the app was in the background was about (its
         * data arrive as the launch intent's extras, iOS `didReceive response`): `clearlist://list?id=`, as a due
         * reminder's tap and a widget open one, with `&bill=<lowercase id>` for a bill alert; null for any other launch.
         */
        public fun openLink(extras: Map<String, String?>): String? {
            if (extras[FCM_MESSAGE_ID_KEY] == null) return null
            val id = listId(extras) ?: return null
            return link(id, billId(extras), settlementId(extras))
        }

        /** `clearlist://list?id=<LIST>`, plus `&bill=<bill>` when a bill alert names one: what a tap on [listId]'s alert opens. */
        public fun link(
            listId: UUID,
            billId: UUID?,
            settlementId: UUID? = null,
        ): String {
            val list = "clearlist://list?id=${listId.toString().uppercase()}"
            val withBill = if (billId == null) list else "$list&$BILL_LINK_PARAMETER=${Ids.wire(billId)}"
            return if (settlementId == null) withBill else "$withBill&$SETTLEMENT_LINK_PARAMETER=${Ids.wire(settlementId)}"
        }

        /** FCM marks the launch intent of a notification it showed with the message's id. */
        public const val FCM_MESSAGE_ID_KEY: String = "google.message_id"
    }
}

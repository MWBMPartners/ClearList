package com.mwbm.clearlist.push

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.mwbm.clearlist.core.data.PushMessaging
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * FCM, in a build given a `google-services.json` (D3): Firebase starts itself from the settings the Google services
 * plugin wrote, and hands over this device's registration token. Without Firebase started (a build without the file,
 * or one whose settings it couldn't read) there's no token and nothing touches Firebase.
 */
class FirebasePushMessaging(
    private val context: Context,
) : PushMessaging {
    override val isAvailable: Boolean get() = FirebaseApp.getApps(context).isNotEmpty()

    /**
     * FCM's registration token, which the server's FCM HTTP v1 sends address (`fcm.ts`). firebase-messaging 26 marks
     * `getToken` deprecated for a `register()` / `onRegistered` pair that is off until the app opts in with a manifest
     * flag (`firebase_messaging_installation_id_enabled`); this keeps the token every FCM release has issued until
     * that API is documented (STATUS M9g's note).
     */
    @Suppress("DEPRECATION")
    override suspend fun token(): String? {
        if (!isAvailable) return null
        return suspendCancellableCoroutine { continuation ->
            try {
                FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                    // Offline, no Play services, or a project Firebase refuses: no token this time.
                    continuation.resume(if (task.isSuccessful) task.result?.takeIf { it.isNotEmpty() } else null)
                }
            } catch (_: IllegalStateException) {
                continuation.resume(null)
            }
        }
    }
}

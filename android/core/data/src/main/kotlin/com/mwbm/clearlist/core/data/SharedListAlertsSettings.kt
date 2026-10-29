package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.sync.ListAlertPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/**
 * What Settings ▸ Shared List Alerts does (iOS `ListAlertsSection`, ViewsComponentsListAlertsSection.swift): the
 * account's two choices, "Items given to me" and "Items others collect", read and saved on the server, and this
 * device registering for alerts once notifications are turned on. A save runs on [scope], the app's (iOS saves in a
 * `Task`, which closing Settings doesn't cancel), so it finishes even if Settings goes.
 */
public class SharedListAlertsSettings(
    private val prefs: ListAlertPrefsStore,
    private val push: PushRegistration,
    private val scope: CoroutineScope,
) {
    /** The account's choices; throws when they can't be read ("Alert settings aren't available right now."). */
    public suspend fun load(): ListAlertPrefs = prefs.load()

    /** Saves [wanted]; completes with what the server now has, or null when it couldn't be saved. */
    public fun save(wanted: ListAlertPrefs): Deferred<ListAlertPrefs?> =
        scope.async {
            try {
                prefs.save(wanted)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }

    /** Notifications are allowed now (asked from Settings, or turned on in Android's settings): this device registers. */
    public fun notificationsAllowed() {
        scope.launch { push.enable() }
    }
}

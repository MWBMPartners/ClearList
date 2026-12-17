package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.inbox.InboxAccountLifecycle
import com.mwbm.clearlist.core.network.AccountState
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ErrorText
import com.mwbm.clearlist.core.sync.ListAlerts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.StateFlow

/**
 * What Settings ▸ Account does (iOS `SettingsView`'s account section, ViewsSettingsView.swift:180-198, :275-382):
 * the display name other members see beside edits, and signing out. Saving and signing out run on [scope], the app's
 * (iOS starts them in a `Task`, which closing Settings doesn't cancel), so they finish even if Settings goes; the
 * screen awaits the outcome only while it shows. Confine [scope] to the auth client's and the engine's dispatcher.
 */
public class SettingsAccount(
    private val auth: AuthClient,
    private val engine: SharedListSyncEngine,
    private val alerts: ListAlerts,
    private val scope: CoroutineScope,
    /** The Smart Inbox's part of signing out: this device's capture key is revoked while the session is valid, and the outbox goes. */
    private val inbox: InboxAccountLifecycle? = null,
) {
    /** Who is signed in, as it changes. Signing in or out rebuilds the app, Settings with it (ClearlistApp.swift:250). */
    public val account: StateFlow<AccountState> get() = auth.account

    /** A deletion the server hasn't confirmed: Sign Out is off until it's retried (ViewsSettingsView.swift:333-334). */
    public val hasPendingAccountDeletion: Boolean get() = auth.hasPendingAccountDeletion

    /**
     * [hasPendingAccountDeletion] as it changes: Sign Out turns off and Resume Account Deletion shows the moment a
     * deletion starts, and both go back if the server refuses its proof (iOS's `@Published` state).
     */
    public val pendingAccountDeletion: StateFlow<Boolean> get() = auth.pendingAccountDeletion

    /** The profile's name once read (or saved here); null until then, or when it has none. */
    public val savedDisplayName: String? get() = engine.myDisplayNameIfLoaded

    /** Reads the profile's name if it isn't known yet (iOS `loadMyDisplayName`): null when it has none or can't be read. */
    public suspend fun loadDisplayName(): String? = engine.loadMyDisplayName()

    /**
     * Saves [name], trimmed (iOS `saveDisplayName`), to the profile and every membership. Completes with null once
     * saved, or with why it wasn't, in iOS's words (the rule a name breaks, the server's reason, no connection).
     */
    public fun saveDisplayName(name: String): Deferred<String?> =
        scope.async {
            try {
                engine.setDisplayName(name.trim())
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SharedListError.describe(e)
            }
        }

    /**
     * Sign Out (ViewsSettingsView.swift:186-194): this phone stops getting the account's shared-list alerts (what's
     * waiting is reported first, as iOS's `forgetDevice`), then the Smart Inbox's capture key is revoked, then the account signs out on this device. Completes with
     * null once signed out, or with why it couldn't (a deletion still pending).
     */
    public fun signOut(): Deferred<String?> =
        scope.async {
            try {
                alerts.forgetDevice()
                // Smart Inbox: revoke this device's capture key while the session is still valid (iOS `InboxStore.willSignOut`).
                inbox?.willSignOut(auth.accountScope)
                auth.signOut()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Signing out is the phone's own work, so its failure doesn't blame the connection (iOS: ErrorText.tryAgain).
                ErrorText.message(e, ErrorText.TRY_AGAIN)
            }
        }
}

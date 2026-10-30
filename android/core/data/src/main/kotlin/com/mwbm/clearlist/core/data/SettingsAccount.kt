package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.AccountState
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.IdTokenProvider
import com.mwbm.clearlist.core.sync.ListAlerts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.StateFlow

/**
 * What Settings ▸ Account does (iOS `SettingsView`'s account section, ViewsSettingsView.swift:171-189, :262-369):
 * the display name other members see beside edits, and signing out. Saving and signing out run on [scope], the app's
 * (iOS starts them in a `Task`, which closing Settings doesn't cancel), so they finish even if Settings goes; the
 * screen awaits the outcome only while it shows. Confine [scope] to the auth client's and the engine's dispatcher.
 */
public class SettingsAccount(
    private val auth: AuthClient,
    private val engine: SharedListSyncEngine,
    private val alerts: ListAlerts,
    private val scope: CoroutineScope,
) {
    /** Who is signed in, as it changes. Signing in or out rebuilds the app, Settings with it (ClearlistApp.swift:200). */
    public val account: StateFlow<AccountState> get() = auth.account

    /** A deletion the server hasn't confirmed: Sign Out is off until it's retried (ViewsSettingsView.swift:320-321). */
    public val hasPendingAccountDeletion: Boolean get() = auth.hasPendingAccountDeletion

    /**
     * [hasPendingAccountDeletion] as it changes: Sign Out turns off and Resume Account Deletion shows the moment a
     * deletion starts, and both go back if the server refuses its proof (iOS's `@Published` state).
     */
    public val pendingAccountDeletion: StateFlow<Boolean> get() = auth.pendingAccountDeletion

    /** The account confirms its deletion with Google (else Apple): "Delete your Clearlist account permanently?" names it. */
    public val confirmsDeletionWithGoogle: Boolean get() = IdTokenProvider.GOOGLE.raw in auth.accountProviders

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
     * Sign Out (ViewsSettingsView.swift:177-185): this phone stops getting the account's shared-list alerts (what's
     * waiting is reported first, as iOS's `forgetDevice`), then the account signs out on this device. Completes with
     * null once signed out, or with why it couldn't (a deletion still pending).
     */
    public fun signOut(): Deferred<String?> =
        scope.async {
            try {
                alerts.forgetDevice()
                auth.signOut()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SharedListError.describe(e)
            }
        }
}

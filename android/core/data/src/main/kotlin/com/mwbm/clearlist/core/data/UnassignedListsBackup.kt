package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ErrorText
import com.mwbm.clearlist.core.network.SupabaseError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * Settings ▸ Account ▸ Back Up Unassigned Personal Lists, once confirmed (iOS ViewsSettingsView.swift:199-209,
 * `AccountDataMigration.adoptUnassignedPersonalLists`, ServicesAccountLifecycle.swift:104-111): every personal list no
 * account backs up yet (made signed out, so "unassigned") becomes the signed-in account's, then the personal backup
 * runs (iOS `SupabaseSyncService.syncAll` in a `Task`), sending them. Lists another account backs up are left alone,
 * as the confirmation says. It runs on [scope], the app's, so it finishes if Settings closes.
 */
public class UnassignedListsBackup(
    private val auth: AuthClient,
    private val lists: ListStore,
    /** The personal backup for the account now ([StartupSteps.startPersonalBackup]). */
    private val backUp: () -> Unit,
    private val scope: CoroutineScope,
) {
    /** Completes with null once the lists are the account's and the backup has started, or with why not, in iOS's words. */
    public fun run(): Deferred<String?> =
        scope.async {
            try {
                val account = auth.accountScope
                // iOS: `guard scope != "guest" else { throw SupabaseError.notAuthenticated }`.
                if (!auth.isAuthenticated || account == ClearList.GUEST_SCOPE) throw SupabaseError.NotAuthenticated()
                lists.adoptUnassignedPersonalLists(account)
                backUp()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A failure on the phone (iOS `ErrorText.message(for:otherwise: ErrorText.tryAgain)`): the app's own
                // errors in their words, anything else "Try again."
                ErrorText.message(e, ErrorText.TRY_AGAIN)
            }
        }
}

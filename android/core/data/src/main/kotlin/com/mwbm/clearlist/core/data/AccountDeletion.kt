package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.AccountLease
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.Nonce
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow

/** How a deletion request ended. */
public sealed interface DeletionOutcome {
    /** The server confirmed it and this device has signed out: the sheet closes (iOS `dismiss()`). */
    public data object Deleted : DeletionOutcome

    /** Not deleted, in iOS's words (shown in red under the button). */
    public data class Failed(
        val message: String,
    ) : DeletionOutcome

    /** The account changed while it ran (iOS's lease check throwing `CancellationError`): nothing is said. */
    public data object Stopped : DeletionOutcome
}

/** A Google ID token request for one deletion: Credential Manager is asked for [request]; [rawNonce] goes to the server. */
public data class GoogleDeletionRequest(
    val request: GoogleRequest,
    val rawNonce: String,
)

/** What Continue with Google does first. */
public sealed interface GoogleDeletionStart {
    /** Ask Credential Manager for [request]. */
    public data class Ask(
        val request: GoogleDeletionRequest,
    ) : GoogleDeletionStart

    /** It can't be asked: this build has no Google client (D4). */
    public data class Failed(
        val message: String,
    ) : GoogleDeletionStart

    /** The account changed since the sheet opened. */
    public data object Stopped : GoogleDeletionStart
}

/**
 * Delete Account (iOS `DeleteAccountView`, ViewsDeleteAccountView.swift, over `SupabaseManager.deleteAccount` and
 * `retryAccountDeletion`), with Google's fresh ID token in place of Apple's authorisation, as Android accounts sign in
 * with Google only (API_CONTRACT §3.11's Google body): a fresh nonce for each attempt, then the request, in
 * [AuthClient]'s retry protocol (J3f: the proof and bearer stored before the first send, retries resending them
 * unchanged, local data removed only once the server confirms). Requests run on [scope], the app's, so they finish
 * if the sheet goes, as iOS's `Task` does; the sheet awaits the outcome only while it shows. Every step first checks
 * the account the sheet opened for ([AccountLease]), as iOS validates its `lease`. Confine it to [auth]'s dispatcher.
 */
public class AccountDeletion(
    private val auth: AuthClient,
    private val providers: SignInProviders,
    private val scope: CoroutineScope,
    private val makeNonce: () -> String = Nonce::raw,
) {
    /** A deletion the server hasn't confirmed yet: Retry Account Deletion in the button's place. */
    public val pending: StateFlow<Boolean> get() = auth.pendingAccountDeletion

    /** The account the sheet opens for. */
    public val lease: AccountLease get() = auth.accountLease

    /**
     * Continue with Google: a fresh nonce and the Credential Manager request carrying its SHA-256 (iOS
     * `AppleAuthorizationNonce.make` and `hash`, after validating the sheet's lease), or why it can't be asked.
     */
    public suspend fun googleRequest(lease: AccountLease): GoogleDeletionStart {
        try {
            auth.validate(lease)
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            return GoogleDeletionStart.Stopped
        }
        if (!providers.hasGoogle) return GoogleDeletionStart.Failed(SignInFlow.GOOGLE_UNAVAILABLE)
        val nonce = makeNonce()
        return GoogleDeletionStart.Ask(GoogleDeletionRequest(GoogleRequest(providers.googleWebClientId, Nonce.sha256(nonce)), nonce))
    }

    /**
     * Deletes the account with Google's fresh [idToken] for [request]'s nonce. Failing, iOS's "Deletion could not be
     * completed…" with the reason (ViewsDeleteAccountView.swift:93-95), personal data named as Android keeps it.
     */
    public fun deleteWithGoogle(
        lease: AccountLease,
        request: GoogleDeletionRequest,
        idToken: String,
    ): Deferred<DeletionOutcome> =
        run(failurePrefix = NOT_COMPLETED) {
            auth.validate(lease)
            auth.deleteAccount(idToken, request.rawNonce)
        }

    /** Retry Account Deletion: the stored request again, unchanged; a failure in the server's or the network's words. */
    public fun retry(lease: AccountLease): Deferred<DeletionOutcome> =
        run(failurePrefix = null) {
            auth.validate(lease)
            auth.retryAccountDeletion()
        }

    private fun run(
        failurePrefix: String?,
        delete: suspend () -> Unit,
    ): Deferred<DeletionOutcome> =
        scope.async {
            try {
                delete()
                DeletionOutcome.Deleted
            } catch (_: CancellationException) {
                // The account changed (a lease check, or the proof replaced); the app's scope going still cancels.
                currentCoroutineContext().ensureActive()
                DeletionOutcome.Stopped
            } catch (e: Exception) {
                val reason = SharedListError.describe(e)
                DeletionOutcome.Failed(failurePrefix?.let { "$it $reason" } ?: reason)
            }
        }

    public companion object {
        /**
         * iOS's "Deletion could not be completed. Your personal device and iCloud data is preserved." Android wording:
         * no iCloud (as Settings' other account texts).
         */
        public const val NOT_COMPLETED: String = "Deletion could not be completed. Your personal device data is preserved."
    }
}

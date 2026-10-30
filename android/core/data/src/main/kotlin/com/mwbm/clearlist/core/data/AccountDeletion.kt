package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.AccountLease
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.IdTokenProvider
import com.mwbm.clearlist.core.network.Nonce
import com.mwbm.clearlist.core.network.ShareLinks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow

/**
 * How an account that signs in with Apple is deleted from Android: **the owner's and the backend's decision**
 * (STATUS M12e). iOS asks Apple's SDK for a fresh authorisation code and identity token and sends both
 * (ViewsDeleteAccountView.swift:43-51, :74-97); `delete-account` revokes Apple's grant with the code. Android signs in
 * with Apple through Supabase's web flow, which exchanges Apple's code itself and hands the app none (M8b), so Android
 * has nothing to send. The ways forward, each a variant here and a branch in the sheet:
 * - Apple's own web authorisation for the Services ID in a Custom Tab (`response_type=code id_token`, no scopes,
 *   `response_mode=fragment`) returning to an https page registered on the Services ID that hands the code and token
 *   to the app. ClearList PR #3's `delete-account` already accepts that proof and revokes it as the Services ID; it
 *   needs that return page (website or App Link) and the Services ID's return URL (owner steps).
 * - Deletion on the website only: the sheet sends the person there; the website needs a signed-in deletion page.
 *
 * Until one is chosen, [NotYet] is bound: the sheet keeps iOS's words and says this can't be done on Android yet,
 * pointing to Clearlist on an iPhone and the support page.
 */
public sealed interface AppleAccountDeletion {
    /** Today's stopgap: no proof can be had, so nothing is sent; [supportUrl] is where the sheet sends the person. */
    public data class NotYet(
        val supportUrl: String = SUPPORT_URL,
    ) : AppleAccountDeletion

    public companion object {
        /** The website's support page, which says how to ask for an account to be deleted (web/src/pages/Legal.tsx). */
        public const val SUPPORT_URL: String = "${ShareLinks.ORIGIN}/support"
    }
}

/** How the signed-in account confirms its deletion. */
public sealed interface DeletionMethod {
    /** A fresh Google ID token from Credential Manager (API_CONTRACT §3.11's Google body). */
    public data object Google : DeletionMethod

    /** An Apple account, deleted as [how] says. */
    public data class Apple(
        val how: AppleAccountDeletion,
    ) : DeletionMethod
}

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
 * `retryAccountDeletion`): which proof the account gives, a fresh nonce for each attempt, then the request, in
 * [AuthClient]'s retry protocol (J3f: the proof and bearer stored before the first send, retries resending them
 * unchanged, local data removed only once the server confirms). Requests run on [scope], the app's, so they finish
 * if the sheet goes, as iOS's `Task` does; the sheet awaits the outcome only while it shows. Every step first checks
 * the account the sheet opened for ([AccountLease]), as iOS validates its `lease`. Confine it to [auth]'s dispatcher.
 */
public class AccountDeletion(
    private val auth: AuthClient,
    private val providers: SignInProviders,
    private val apple: AppleAccountDeletion,
    private val scope: CoroutineScope,
    private val makeNonce: () -> String = Nonce::raw,
) {
    /** A deletion the server hasn't confirmed yet: Retry Account Deletion in the button's place. */
    public val pending: StateFlow<Boolean> get() = auth.pendingAccountDeletion

    /** The account the sheet opens for. */
    public val lease: AccountLease get() = auth.accountLease

    /**
     * Google when the account is linked to a Google identity (its only one, or beside Apple: either proves it), else
     * Apple's [AppleAccountDeletion]. Android signs in with no other provider.
     */
    public val method: DeletionMethod
        get() = if (IdTokenProvider.GOOGLE.raw in auth.accountProviders) DeletionMethod.Google else DeletionMethod.Apple(apple)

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
            auth.deleteAccount(IdTokenProvider.GOOGLE, idToken, request.rawNonce)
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

package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.network.AccountState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * What the Smart Inbox does as accounts come and go (iOS `InboxStore.start`, `foreground`, `willSignOut` and `forget`,
 * ServicesInboxStore.swift; the screens and the state poll are A-03):
 * - signed in (at launch, or after signing in): registers this device's capture key when none is stored, and when the uploader
 *   flagged a 401 ([keyRejected]), then drains;
 * - signing out ([willSignOut], while the session is still valid): revokes the key, then [forget]s;
 * - an account that left for any reason (a refresh the server refused, a switch, a deletion): [forget] drops its outbox (shared
 *   documents waiting to send) and its capture key. Local only, safe to call twice. What the inbox filed stays: it is the person's own.
 */
public class InboxAccountLifecycle(
    private val account: StateFlow<AccountState>,
    private val keys: InboxCaptureKeyManager,
    private val outbox: InboxOutbox,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** The store of the account's rows (A-03): it drops its cache, pending acknowledgements and ledger as an account leaves. */
    private val state: () -> InboxStateForgetter? = { null },
    /** Removes the previewed originals' temporary files (P1-L4): a preview must not outlive the account it showed. */
    private val removeOriginals: suspend () -> Unit = {},
    /** Stops the account's uploads in flight and queued (P1-L3, `InboxUploader.cancelAll`): none may land after the account left. */
    private val cancelUploads: (String) -> Unit = {},
) {
    /** The signed-in account's scope, or null (guest). */
    private val current: String? get() =
        account.value
            .takeIf { it.isAuthenticated }
            ?.lease
            ?.scope

    /** Call once at launch. */
    public fun follow() {
        scope.launch {
            var previous: String? = null
            account
                .map { state -> state.takeIf { it.isAuthenticated }?.lease?.scope }
                .distinctUntilChanged()
                .collect { signedIn ->
                    val left = previous
                    previous = signedIn
                    if (left != null && left != signedIn) forget(left)
                    if (signedIn != null) keys.ensureRegistered(signedIn)
                }
        }
    }

    /** The uploader was refused with the key of [rejected]: register a new one at once if that is who is signed in. */
    public fun keyRejected(rejected: String) {
        scope.launch { if (rejected == current && rejected != ClearList.GUEST_SCOPE) keys.ensureRegistered(rejected) }
    }

    /** Before sign-out, while the session is still valid. */
    public suspend fun willSignOut(account: String) {
        if (account == ClearList.GUEST_SCOPE) return
        keys.revoke(account)
        forget(account)
    }

    /** Sign-out (normal or forced), account deletion or an account switch: nothing of [account] stays in the outbox or the key store. */
    public suspend fun forget(account: String) {
        if (account == ClearList.GUEST_SCOPE) return
        // A send already in flight must not land after this (P1-L3): stop this account's uploads first.
        cancelUploads(account)
        // Local and best effort (iOS `try?`): a deletion or sign-out never waits on a file that can't be removed.
        withContext(io) { runCatching { outbox.removeAccountData(account) }.onFailure { if (it !is IOException) throw it } }
        keys.forget(account)
        state()?.forget(account)
        withContext(io) { runCatching { removeOriginals() } }
    }
}

package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.network.JoinCode
import com.mwbm.clearlist.core.network.JoinCodes
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseRpc
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** What a request for a watch's join code came to (API_CONTRACT §3.43). */
public sealed interface WatchCodeResult {
    /** A code, `ABCDE-FGHJK`, good until [expiresAt] (15 minutes on, or the invite's expiry if sooner); null if the date can't be read. */
    public data class Made(
        val code: String,
        val expiresAt: Instant?,
    ) : WatchCodeResult

    /** The server's switch for standalone watches is off (`0A000 join_codes_off`, or no such function): hide the feature, say nothing. */
    public data object Off : WatchCodeResult

    /** The invite is revoked, expired or used up (`23514 invite_unusable`): a fresh link makes a fresh code. */
    public data object InviteUnusable : WatchCodeResult

    /** Not the invite's creator or an admin of its list, or no such invite (`42501`). */
    public data class Forbidden(
        val error: Exception,
    ) : WatchCodeResult

    /** No session (`42501 NOT_AUTHENTICATED`, or a 401). */
    public data class SignedOut(
        val error: Exception,
    ) : WatchCodeResult

    /** Any other failure. */
    public data class Failed(
        val error: Exception,
    ) : WatchCodeResult
}

/**
 * "Code for a Watch" in the share sheet (docs/widgets/DESIGN.md §8.6, W37; API_CONTRACT §3.43): a one-time code a standalone
 * watch types in to join through an invite. It is behind the app's own switch ([isOn], the phone's `WATCH_STANDALONE`), which
 * stays off until the owner decides on child accounts (DESIGN §13), and the server's, which can refuse with `join_codes_off`.
 */
public interface WatchCodes {
    /** The app's switch: while off, the share sheet never shows the button. */
    public val isOn: Boolean

    /** Makes a code for [inviteId]. It is shown once and never stored or logged. */
    public suspend fun create(inviteId: UUID): WatchCodeResult
}

/** [WatchCodes] over `clearlist_create_join_code`. */
public class RpcWatchCodes(
    private val rpc: SupabaseRpc,
    override val isOn: Boolean,
) : WatchCodes {
    override suspend fun create(inviteId: UUID): WatchCodeResult = joinCodeResult { rpc.createJoinCode(inviteId) }
}

/**
 * Reads what [call] (the RPC) came to, as iOS `JoinCodeReply.parse` does. Errors are matched on the error's `code` and message, not the
 * HTTP status (API_CONTRACT §3.43): `0A000` is "off", whatever status carries it. A code that isn't two groups of five symbols of
 * Crockford's alphabet is a failure, as is a reply without a code and expiry.
 */
internal suspend fun joinCodeResult(call: suspend () -> JoinCode): WatchCodeResult =
    try {
        val made = call()
        if (isWellFormedJoinCode(made.code)) {
            WatchCodeResult.Made(made.code, SupabaseTimestamp.parse(made.expiresAt))
        } else {
            WatchCodeResult.Failed(IllegalStateException("The server's code isn't well formed"))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: SupabaseError.Http) {
        when {
            JoinCodes.isOff(e) || e.serverMessage == JOIN_CODES_OFF -> WatchCodeResult.Off
            e.code == INVITE_UNUSABLE || e.serverMessage == INVITE_UNUSABLE_MESSAGE -> WatchCodeResult.InviteUnusable
            e.code == NOT_ALLOWED && (e.serverMessage == NOT_AUTHENTICATED || e.status == 401) -> WatchCodeResult.SignedOut(e)
            e.code == NOT_ALLOWED -> WatchCodeResult.Forbidden(e)
            e.status == 401 -> WatchCodeResult.SignedOut(e)
            else -> WatchCodeResult.Failed(e)
        }
    } catch (e: Exception) {
        WatchCodeResult.Failed(e)
    }

private const val JOIN_CODE_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

/** `ABCDE-FGHJK`: ten symbols of Crockford's alphabet in two groups of five. */
internal fun isWellFormedJoinCode(code: String): Boolean {
    val parts = code.split('-')
    return parts.size == 2 && parts.all { it.length == 5 && it.all { c -> c in JOIN_CODE_ALPHABET } }
}

private const val JOIN_CODES_OFF = "join_codes_off"

/** SQLSTATE 23514, `invite_unusable`. */
private const val INVITE_UNUSABLE = "23514"
private const val INVITE_UNUSABLE_MESSAGE = "invite_unusable"

/** SQLSTATE 42501: not the invite's creator or an admin of its list, or (with `NOT_AUTHENTICATED`) no session. */
private const val NOT_ALLOWED = "42501"
private const val NOT_AUTHENTICATED = "NOT_AUTHENTICATED"

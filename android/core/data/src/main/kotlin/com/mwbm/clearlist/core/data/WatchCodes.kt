package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.SupabaseTimestamp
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
    override suspend fun create(inviteId: UUID): WatchCodeResult =
        try {
            val made = rpc.createJoinCode(inviteId)
            WatchCodeResult.Made(made.code, SupabaseTimestamp.parse(made.expiresAt))
        } catch (e: CancellationException) {
            throw e
        } catch (e: SupabaseError.Http) {
            when {
                JoinCodes.isOff(e) -> WatchCodeResult.Off
                e.code == INVITE_UNUSABLE -> WatchCodeResult.InviteUnusable
                else -> WatchCodeResult.Failed(e)
            }
        } catch (e: Exception) {
            WatchCodeResult.Failed(e)
        }

    private companion object {
        /** SQLSTATE 23514, `invite_unusable`. */
        const val INVITE_UNUSABLE = "23514"
    }
}

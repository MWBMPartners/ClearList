package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.InviteTokenStore
import com.mwbm.clearlist.core.network.OutgoingShare
import com.mwbm.clearlist.core.network.ShareInvite
import com.mwbm.clearlist.core.network.ShareLinks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Sending an invite link from the share sheet (iOS `ShareInvite.joinURLString` and `OutgoingShare.present`,
 * ServicesSupabaseManager.swift:333-338, UtilitiesOutgoingShare.swift:37-49). The link exists only on the device that
 * made the invite: the server keeps a hash of its token, which [tokens] holds here. While it's being shared its token
 * is never taken as a join, until shortly after the share sheet closes; that release runs on [scope], the app's, so it
 * happens even if the sheet that started it has gone.
 */
public class InviteSharing(
    private val tokens: InviteTokenStore,
    private val outgoing: OutgoingShare,
    private val scope: CoroutineScope,
) {
    /** `https://clearl1st.mwbm.io/join?token=…` for an invite this device made, else null. */
    public fun link(
        invite: ShareInvite,
        groupLists: Int? = null,
    ): String? = tokens.token(invite.id)?.let { ShareLinks.listInvite(it, groupLists) }

    /** The invite stopped working (ownership moved on, the server revoked it): its token isn't kept. */
    public fun forget(invite: ShareInvite) {
        tokens.remove(invite.id)
    }

    /** The text for the share sheet ([message], then [link] on its own line), its token held back from joining. */
    public fun prepare(
        link: String,
        message: String,
    ): OutgoingShare.Prepared = outgoing.prepare(link, message)

    /** The share sheet closed: the token is released after [OutgoingShare.RELEASE_DELAY]. */
    public fun finished(prepared: OutgoingShare.Prepared) {
        scope.launch { outgoing.finished(prepared) }
    }
}

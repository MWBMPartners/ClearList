package com.mwbm.clearlist.core.network

/** The share sheet's invite list: a just-created invite that a refresh also returned is never listed twice (iOS `ShareInviteList`). */
public object ShareInviteList {
    public fun inserting(
        invite: ShareInvite,
        invites: List<ShareInvite>,
    ): List<ShareInvite> = if (invites.any { it.id == invite.id }) invites else listOf(invite) + invites

    public fun unique(invites: List<ShareInvite>): List<ShareInvite> = invites.distinctBy { it.id }
}

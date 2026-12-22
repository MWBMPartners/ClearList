package com.mwbm.clearlist.core.network

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** One member of a shared list, the owner included (a `list_shares` row; API_CONTRACT §5.12). */
@Serializable
public data class ListShareMember(
    val id: String,
    @SerialName("list_id") val listId: String,
    @SerialName("user_id") val userId: String,
    /** `owner`, `editor` or `viewer`. */
    val role: String,
    @SerialName("display_name") val displayName: String? = null,
    /** This member muted the list's alerts; servers before `20261018120000` don't say. */
    @SerialName("alerts_muted") val alertsMuted: Boolean? = null,
)

/** A single-use share invite (a `share_invites` row). The server keeps only a hash of its token. */
@Serializable
public data class ShareInvite(
    val id: String,
    @SerialName("list_id") val listId: String,
    val role: String,
    @SerialName("expires_at") val expiresAt: String,
)

/** What became of an invite link, for the Groups tab (iOS `ShareInviteState`). */
@Serializable
public data class ShareInviteState(
    val id: String,
    @SerialName("list_id") val listId: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("expires_at") val expiresAt: String,
    @SerialName("used_by") val usedBy: String? = null,
    @SerialName("revoked_at") val revokedAt: String? = null,
    @SerialName("use_count") val useCount: Int? = null,
    @SerialName("max_uses") val maxUses: Int? = null,
)

/** A `list_activity` row. */
@Serializable
public data class ListActivityRow(
    val id: String,
    @SerialName("user_id") val userId: String,
    @SerialName("user_name") val userName: String,
    /** Raw action; unknown ones are dropped by the feed (`ActivityAction.fromRaw`). */
    val action: String,
    @SerialName("item_name") val itemName: String? = null,
    @SerialName("item_emoji") val itemEmoji: String? = null,
    @SerialName("created_at") val createdAt: String,
    /** Who an "assigned" item went to. */
    @SerialName("target_name") val targetName: String? = null,
    /** How many items a `cleared`, `restored`, `tick_confirmed` or `tick_rejected` row covers (docs/groups/DESIGN.md §4). */
    @SerialName("item_count") val itemCount: Int? = null,
)

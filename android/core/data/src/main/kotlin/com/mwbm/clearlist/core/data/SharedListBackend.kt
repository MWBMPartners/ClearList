package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.InviteRole
import com.mwbm.clearlist.core.model.RsvpStatus
import com.mwbm.clearlist.core.network.AcceptInviteResult
import com.mwbm.clearlist.core.network.ListActivityRow
import com.mwbm.clearlist.core.network.LeaveReply
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.MembersState
import com.mwbm.clearlist.core.network.MembershipClient
import com.mwbm.clearlist.core.network.ShareInvite
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.network.TreeRows
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import com.mwbm.clearlist.core.sync.RemoteListShape
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.util.UUID

/** The server calls the engine makes (API_CONTRACT §5), so the engine can be tested against a fake. */
public interface SharedListBackend {
    public suspend fun upsertListItemRows(rows: List<JsonObject>)

    /** False when no live row matched. */
    public suspend fun patchListItemRow(
        itemId: UUID,
        fields: JsonObject,
    ): Boolean

    /** The stored shape when the patch had structure columns (M5 §4.6), else null. */
    public suspend fun patchListMetadataRow(
        listId: UUID,
        fields: JsonObject,
    ): RemoteListShape?

    /** A trip's tree below its root: every live row and the tombstones of [knownIds], one page (M5 §4.9). */
    public suspend fun fetchTree(
        rootId: UUID,
        knownIds: List<UUID>,
    ): TreeRows

    /** The rows of [ids], live or tombstoned, wherever they live (an upload's check). */
    public suspend fun fetchListRows(ids: List<UUID>): List<RemoteList>

    /** A tree's uploads, parents first, returning the stored rows (a tombstone shows `deleted_at`). */
    public suspend fun upsertTreeListRows(rows: List<JsonObject>): List<RemoteList>

    /** Soft-deletes one list row only (a stop; the server deletes what's below it and its plans). */
    public suspend fun softDeleteListOnly(
        listId: String,
        deletedAt: String,
    )

    /** One feed for a whole trip: every list of the tree, newest first. */
    public suspend fun fetchActivity(listIds: List<UUID>): List<ListActivityRow>

    /** False when no row changed. */
    public suspend fun softDeleteListItem(itemId: UUID): Boolean

    /** Null when no row is readable. */
    public suspend fun fetchRemoteItemIsLive(itemId: UUID): Boolean?

    public suspend fun fetchListMembers(listId: UUID): List<ListShareMember>

    /** The signed-in account's memberships. */
    public suspend fun fetchMyShares(): List<ListShareMember>

    /** Null when this account can't read the list (revoked). */
    public suspend fun fetchRemoteList(listId: UUID): RemoteList?

    /** Every page since [since] (or everything), tombstones included. */
    public suspend fun fetchRemoteListItems(
        listId: UUID,
        since: Instant?,
    ): List<RemoteListItem>

    /** Best effort; never throws. */
    public suspend fun logActivity(
        listId: UUID,
        action: ActivityAction,
        displayName: String?,
        itemName: String?,
        itemEmoji: String?,
        targetName: String? = null,
    )

    public suspend fun fetchMyDisplayName(): String?

    /** Validates and saves the name (`set_display_name`); returns it trimmed. */
    public suspend fun setDisplayName(name: String): String

    public suspend fun fetchActivity(listId: UUID): List<ListActivityRow>

    public suspend fun upsertListRows(rows: List<JsonObject>)

    public suspend fun bootstrapOwnerMembership(
        listId: UUID,
        displayName: String?,
    )

    public suspend fun createShareInvite(
        listId: UUID,
        role: InviteRole,
    ): ShareInvite

    public suspend fun fetchShareInvites(listId: UUID): List<ShareInvite>

    public suspend fun revokeShareInvite(inviteId: String)

    public suspend fun acceptInvite(token: String): AcceptInviteResult

    /** Logs `left` first, then deletes our membership. */
    public suspend fun leaveSharedList(
        listId: UUID,
        displayName: String?,
    )

    /** Invites first, then every membership; throws without touching memberships if the invites can't go. */
    public suspend fun unshareList(listId: UUID)

    public suspend fun softDeleteList(listId: UUID)

    public suspend fun removeMember(
        listId: UUID,
        userId: String,
    )

    public suspend fun updateMemberRole(
        listId: UUID,
        userId: String,
        role: String,
    )

    // Membership authority, leaving, transfer and succession (§3.31-§3.35). A server without them answers the probe false and these are never called.

    /** Whether the server has the membership RPCs: null when the answer says nothing (asked again later). */
    public suspend fun probeMembership(): Boolean? = false

    /** The root's members state (`clearlist_list_members`). Throws a `MembershipError` for a refusal. */
    public suspend fun fetchMembersState(listId: UUID): MembersState = throw UnsupportedOperationException("membership RPCs")

    public suspend fun setMemberRoleRpc(
        listId: UUID,
        userId: String,
        role: String,
    ): MembersState = throw UnsupportedOperationException("membership RPCs")

    public suspend fun removeMemberRpc(
        listId: UUID,
        userId: String,
    ): MembersState = throw UnsupportedOperationException("membership RPCs")

    /** The caller leaves; the server writes the `left` row and, for an owner, hands the list to the successor. */
    public suspend fun leaveListRpc(listId: UUID): LeaveReply = throw UnsupportedOperationException("membership RPCs")

    public suspend fun transferOwnershipRpc(
        listId: UUID,
        newOwner: String,
    ): MembersState = throw UnsupportedOperationException("membership RPCs")

    /** Mutes or unmutes the list's alerts for the caller (`clearlist_set_list_muted`); throws when it couldn't be asked. */
    public suspend fun setListMuted(
        listId: UUID,
        muted: Boolean,
    )

    /** Replies to the list's event by lowercase user id (`list_rsvps`): `going`, `maybe` or `not_going`. */
    public suspend fun fetchRsvps(listId: UUID): Map<String, String>

    /** The caller's reply to the list's event; null takes it back (`clearlist_set_rsvp`). Throws when it couldn't be saved. */
    public suspend fun setRsvp(
        listId: UUID,
        status: RsvpStatus?,
    )
}

/** [SharedListBackend] over the real PostgREST client. */
public class SupabaseSharedListBackend(
    private val rest: SupabaseRest,
    private val rpc: SupabaseRpc,
    private val membership: MembershipClient = MembershipClient(rest),
) : SharedListBackend {
    override suspend fun upsertListItemRows(rows: List<JsonObject>): Unit = rest.upsertListItemRows(rows)

    override suspend fun patchListItemRow(
        itemId: UUID,
        fields: JsonObject,
    ): Boolean = rest.patchListItemRow(itemId, fields)

    override suspend fun patchListMetadataRow(
        listId: UUID,
        fields: JsonObject,
    ): RemoteListShape? = rest.patchListMetadataRow(listId, fields)

    override suspend fun fetchTree(
        rootId: UUID,
        knownIds: List<UUID>,
    ): TreeRows = rest.fetchTree(rootId, knownIds)

    override suspend fun fetchListRows(ids: List<UUID>): List<RemoteList> = rest.fetchListRows(ids)

    override suspend fun upsertTreeListRows(rows: List<JsonObject>): List<RemoteList> = rest.upsertTreeListRows(rows)

    override suspend fun softDeleteListOnly(
        listId: String,
        deletedAt: String,
    ): Unit = rest.softDeleteListOnly(listId, deletedAt)

    override suspend fun fetchActivity(listIds: List<UUID>): List<ListActivityRow> = rest.fetchActivity(listIds)

    override suspend fun softDeleteListItem(itemId: UUID): Boolean = rest.softDeleteListItem(itemId)

    override suspend fun fetchRemoteItemIsLive(itemId: UUID): Boolean? = rest.fetchRemoteItemIsLive(itemId)

    override suspend fun fetchListMembers(listId: UUID): List<ListShareMember> = rest.fetchListMembers(listId)

    override suspend fun fetchMyShares(): List<ListShareMember> = rest.fetchMyShares()

    override suspend fun fetchRemoteList(listId: UUID): RemoteList? = rest.fetchRemoteList(listId)

    override suspend fun fetchRemoteListItems(
        listId: UUID,
        since: Instant?,
    ): List<RemoteListItem> = rest.fetchRemoteListItems(listId, since)

    override suspend fun logActivity(
        listId: UUID,
        action: ActivityAction,
        displayName: String?,
        itemName: String?,
        itemEmoji: String?,
        targetName: String?,
    ): Unit = rest.logActivity(listId, action, displayName, itemName, itemEmoji, targetName)

    override suspend fun fetchMyDisplayName(): String? = rest.fetchMyDisplayName()

    override suspend fun setDisplayName(name: String): String = rest.setDisplayName(name)

    override suspend fun fetchActivity(listId: UUID): List<ListActivityRow> = rest.fetchActivity(listId)

    override suspend fun upsertListRows(rows: List<JsonObject>): Unit = rest.upsertListRows(rows)

    override suspend fun bootstrapOwnerMembership(
        listId: UUID,
        displayName: String?,
    ): Unit = rest.bootstrapOwnerMembership(listId, displayName)

    override suspend fun createShareInvite(
        listId: UUID,
        role: InviteRole,
    ): ShareInvite = rest.createShareInvite(listId, role)

    override suspend fun fetchShareInvites(listId: UUID): List<ShareInvite> = rest.fetchShareInvites(listId)

    override suspend fun revokeShareInvite(inviteId: String): Unit = rest.revokeShareInvite(inviteId)

    override suspend fun acceptInvite(token: String): AcceptInviteResult = rpc.acceptInvite(token)

    override suspend fun leaveSharedList(
        listId: UUID,
        displayName: String?,
    ): Unit = rest.leaveSharedList(listId, displayName)

    override suspend fun unshareList(listId: UUID): Unit = rest.unshareList(listId)

    override suspend fun softDeleteList(listId: UUID): Unit = rest.softDeleteList(listId)

    override suspend fun removeMember(
        listId: UUID,
        userId: String,
    ): Unit = rest.removeMember(listId, userId)

    override suspend fun updateMemberRole(
        listId: UUID,
        userId: String,
        role: String,
    ): Unit = rest.updateMemberRole(listId, userId, role)

    override suspend fun probeMembership(): Boolean? = membership.probe()

    override suspend fun fetchMembersState(listId: UUID): MembersState = membership.members(listId)

    override suspend fun setMemberRoleRpc(
        listId: UUID,
        userId: String,
        role: String,
    ): MembersState = membership.setRole(listId, userId, role)

    override suspend fun removeMemberRpc(
        listId: UUID,
        userId: String,
    ): MembersState = membership.remove(listId, userId)

    override suspend fun leaveListRpc(listId: UUID): LeaveReply = membership.leave(listId)

    override suspend fun transferOwnershipRpc(
        listId: UUID,
        newOwner: String,
    ): MembersState = membership.transfer(listId, newOwner)

    override suspend fun setListMuted(
        listId: UUID,
        muted: Boolean,
    ) {
        // iOS ignores whether a membership row matched (ServicesSupabaseManager.swift:1225-1228).
        rpc.setListMuted(listId, muted)
    }

    override suspend fun fetchRsvps(listId: UUID): Map<String, String> = rest.fetchRsvps(listId)

    override suspend fun setRsvp(
        listId: UUID,
        status: RsvpStatus?,
    ): Unit = rpc.setRsvp(listId, status)
}

package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.InviteRole
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.model.RsvpStatus
import com.mwbm.clearlist.core.network.AcceptInviteResult
import com.mwbm.clearlist.core.network.GroupMoveReply
import com.mwbm.clearlist.core.network.GroupsClient
import com.mwbm.clearlist.core.network.HistoryPage
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.ItemRemoval
import com.mwbm.clearlist.core.network.LeaveReply
import com.mwbm.clearlist.core.network.ListActivityRow
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.MembersState
import com.mwbm.clearlist.core.network.MembershipClient
import com.mwbm.clearlist.core.network.RestoreReply
import com.mwbm.clearlist.core.network.ReviewAction
import com.mwbm.clearlist.core.network.ReviewReply
import com.mwbm.clearlist.core.network.RulesReply
import com.mwbm.clearlist.core.network.ShareInvite
import com.mwbm.clearlist.core.network.ShareInviteState
import com.mwbm.clearlist.core.network.StoredTick
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.network.TreeRows
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import com.mwbm.clearlist.core.sync.RemoteListShape
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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

    /**
     * A removal as new apps ask it (`select=id,deleted_at`, docs/groups/DESIGN.md §5.7): [ItemRemoval.REFUSED] when the server
     * accepted the request but kept the item live. The default is the old call, which can't tell a refusal apart.
     */
    public suspend fun removeListItem(itemId: UUID): ItemRemoval =
        if (softDeleteListItem(itemId)) ItemRemoval.REMOVED else ItemRemoval.NO_ROW

    /**
     * A tick PATCH as new apps ask it (§5.3): the stored state back, or null when no live row matched. The default is the old
     * call, which has no stored state to read.
     */
    public suspend fun patchListItemRowStored(
        itemId: UUID,
        fields: JsonObject,
    ): StoredTick? =
        if (patchListItemRow(itemId, fields)) {
            StoredTick(
                itemId.toString(),
                isChecked =
                    fields["is_checked"]?.toString() == "true",
            )
        } else {
            null
        }

    /** A group's lists and the tombstones of [knownIds] (§5.23). */
    public suspend fun fetchGroupLists(
        groupId: UUID,
        knownIds: List<UUID>,
    ): TreeRows = TreeRows(emptyList(), true)

    // List groups, List Rules, pending ticks and history (docs/groups/DESIGN.md §3.36-§3.42). A server without them answers
    // PGRST202 (`GroupError.Reason.UNAVAILABLE`); an offline call throws.

    public suspend fun groupAddList(
        group: UUID,
        list: UUID,
    ): GroupMoveReply = throw UnsupportedOperationException("group RPCs")

    public suspend fun groupRemoveList(list: UUID): GroupMoveReply = throw UnsupportedOperationException("group RPCs")

    public suspend fun setListRules(
        list: UUID,
        rules: ListRules,
    ): RulesReply = throw UnsupportedOperationException("group RPCs")

    public suspend fun followGroupRules(list: UUID): RulesReply = throw UnsupportedOperationException("group RPCs")

    public suspend fun reviewTicks(
        list: UUID,
        items: List<UUID>,
        action: ReviewAction,
    ): ReviewReply = throw UnsupportedOperationException("group RPCs")

    public suspend fun itemHistory(
        list: UUID,
        before: String?,
        limit: Int,
    ): HistoryPage = throw UnsupportedOperationException("group RPCs")

    public suspend fun restoreItems(
        list: UUID,
        items: List<UUID>,
    ): RestoreReply = throw UnsupportedOperationException("group RPCs")

    public suspend fun emptyItemHistory(list: UUID): Int = throw UnsupportedOperationException("group RPCs")

    /** Null when no row is readable. */
    public suspend fun fetchRemoteItemIsLive(itemId: UUID): Boolean?

    public suspend fun fetchListMembers(listId: UUID): List<ListShareMember>

    /** The signed-in account's memberships. */
    public suspend fun fetchMyShares(): List<ListShareMember>

    /** Null when this account can't read the list (revoked). */
    public suspend fun fetchRemoteList(listId: UUID): RemoteList?

    /** Finds out whether the server has the details and purpose columns, when nothing read has said. */
    public suspend fun probeUniversalColumns() {}

    /**
     * `clearlist_backup_prune` for one of this account's own private lists: its rows outside [keep] are deleted. The server
     * leaves a list anybody else can read alone. Throws when it isn't done.
     */
    public suspend fun pruneBackupRows(
        listId: UUID,
        keep: List<String>,
    )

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
        itemCount: Int? = null,
    )

    public suspend fun fetchMyDisplayName(): String?

    /** Validates and saves the name (`set_display_name`); returns it trimmed. */
    public suspend fun setDisplayName(name: String): String

    public suspend fun fetchActivity(listId: UUID): List<ListActivityRow>

    public suspend fun upsertListRows(rows: List<JsonObject>)

    /** One of the three project link RPCs ([com.mwbm.clearlist.core.network.ProjectWire]), whatever its status. */
    public suspend fun projectCall(
        path: String,
        body: JsonObject,
    ): HttpResponse = throw UnsupportedOperationException("project RPCs")

    /** Deletes the author's own recipe row ([com.mwbm.clearlist.core.network.RecipeWire.deletePath]), whatever its status. */
    public suspend fun deleteRecipe(path: String): HttpResponse = throw UnsupportedOperationException("recipes")

    public suspend fun bootstrapOwnerMembership(
        listId: UUID,
        displayName: String?,
    )

    public suspend fun createShareInvite(
        listId: UUID,
        role: InviteRole,
    ): ShareInvite

    public suspend fun fetchShareInvites(listId: UUID): List<ShareInvite>

    /** For the Groups tab's Invitations: links run out after [since] or still to. */
    public suspend fun fetchShareInviteStates(
        listIds: List<UUID>,
        since: Instant,
    ): List<ShareInviteState> = emptyList()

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
    private val groups: GroupsClient = GroupsClient(rest),
) : SharedListBackend {
    override suspend fun removeListItem(itemId: UUID): ItemRemoval = rest.removeListItem(itemId)

    override suspend fun patchListItemRowStored(
        itemId: UUID,
        fields: JsonObject,
    ): StoredTick? = rest.patchListItemRowStored(itemId, fields)

    override suspend fun fetchGroupLists(
        groupId: UUID,
        knownIds: List<UUID>,
    ): TreeRows = rest.fetchGroupLists(groupId, knownIds)

    override suspend fun groupAddList(
        group: UUID,
        list: UUID,
    ): GroupMoveReply = groups.addList(group, list)

    override suspend fun groupRemoveList(list: UUID): GroupMoveReply = groups.removeList(list)

    override suspend fun setListRules(
        list: UUID,
        rules: ListRules,
    ): RulesReply = groups.setRules(list, rules)

    override suspend fun followGroupRules(list: UUID): RulesReply = groups.followGroup(list)

    override suspend fun reviewTicks(
        list: UUID,
        items: List<UUID>,
        action: ReviewAction,
    ): ReviewReply = groups.review(list, items, action)

    override suspend fun itemHistory(
        list: UUID,
        before: String?,
        limit: Int,
    ): HistoryPage = groups.history(list, before, limit)

    override suspend fun restoreItems(
        list: UUID,
        items: List<UUID>,
    ): RestoreReply = groups.restore(list, items)

    override suspend fun emptyItemHistory(list: UUID): Int = groups.emptyHistory(list)

    override suspend fun upsertListItemRows(rows: List<JsonObject>): Unit = rest.upsertListItemRows(rows)

    override suspend fun pruneBackupRows(
        listId: UUID,
        keep: List<String>,
    ) {
        val entry =
            JsonObject(mapOf("list_id" to JsonPrimitive(Ids.wire(listId)), "item_ids" to JsonArray(keep.map(::JsonPrimitive))))
        val reply = rest.backupPrune(listOf(entry), emptyList())
        check(reply.status in 200..299) { "Couldn't tidy the list before sharing it (${reply.status})." }
    }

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

    override suspend fun probeUniversalColumns(): Unit = rest.probeUniversalColumns()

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
        itemCount: Int?,
    ): Unit = rest.logActivity(listId, action, displayName, itemName, itemEmoji, targetName, itemCount)

    override suspend fun fetchMyDisplayName(): String? = rest.fetchMyDisplayName()

    override suspend fun setDisplayName(name: String): String = rest.setDisplayName(name)

    override suspend fun fetchActivity(listId: UUID): List<ListActivityRow> = rest.fetchActivity(listId)

    override suspend fun upsertListRows(rows: List<JsonObject>): Unit = rest.upsertListRows(rows)

    override suspend fun projectCall(
        path: String,
        body: JsonObject,
    ): HttpResponse = rest.projectCall(path, body)

    override suspend fun deleteRecipe(path: String): HttpResponse = rest.billRequest(path, "DELETE")

    override suspend fun bootstrapOwnerMembership(
        listId: UUID,
        displayName: String?,
    ): Unit = rest.bootstrapOwnerMembership(listId, displayName)

    override suspend fun createShareInvite(
        listId: UUID,
        role: InviteRole,
    ): ShareInvite = rest.createShareInvite(listId, role)

    override suspend fun fetchShareInvites(listId: UUID): List<ShareInvite> = rest.fetchShareInvites(listId)

    override suspend fun fetchShareInviteStates(
        listIds: List<UUID>,
        since: Instant,
    ): List<ShareInviteState> = rest.fetchShareInviteStates(listIds, since)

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

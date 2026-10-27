package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.InviteRole
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.network.AcceptInviteResult
import com.mwbm.clearlist.core.network.ListActivityRow
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.ShareInvite
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.time.Instant
import java.util.UUID

/** An in-memory [SharedListStore]: one copy per list id, scoped like Room's (scope, id) keys. */
internal class InMemoryStore : SharedListStore {
    val lists = LinkedHashMap<UUID, ClearList>()
    val items = LinkedHashMap<UUID, Pair<UUID, ListItem>>()

    fun put(
        list: ClearList,
        vararg listItems: ListItem,
    ) {
        lists[list.id] = list
        listItems.forEach { items[it.id] = list.id to it }
    }

    fun item(id: UUID): ListItem? = items[id]?.second

    override suspend fun list(
        listId: UUID,
        scope: String,
    ): ClearList? = lists[listId]?.takeIf { it.isVisible(scope) }

    override suspend fun allLists(): List<ClearList> = lists.values.toList()

    override suspend fun sharedLists(scope: String): List<ClearList> = lists.values.filter { it.isSharedRemotely && it.isVisible(scope) }

    override suspend fun items(listId: UUID): List<ListItem> = items.values.filter { it.first == listId }.map { it.second }

    override suspend fun item(
        itemId: UUID,
        scope: String,
    ): StoredItem? {
        val (listId, item) = items[itemId] ?: return null
        val list = lists[listId] ?: return null
        return if (list.isSharedRemotely && list.isVisible(scope)) StoredItem(item, listId) else null
    }

    override suspend fun saveItem(
        listId: UUID,
        item: ListItem,
    ) {
        items[item.id] = listId to item
    }

    override suspend fun saveList(list: ClearList) {
        lists[list.id] = list
    }

    override suspend fun deleteItem(itemId: UUID) {
        items.remove(itemId)
    }

    override suspend fun deleteList(listId: UUID) {
        lists.remove(listId)
        items.values.removeAll { it.first == listId }
    }

    override suspend fun replaceList(
        oldListId: UUID,
        list: ClearList,
        items: List<ListItem>,
    ) {
        deleteList(oldListId)
        put(list, *items.toTypedArray())
    }

    override suspend fun setAddedBy(
        itemId: UUID,
        name: String,
    ) {
        items[itemId]?.let { (listId, item) -> items[itemId] = listId to item.copy(addedBy = name) }
    }
}

internal data class Logged(
    val action: ActivityAction,
    val itemName: String?,
    val targetName: String? = null,
)

/** A scripted server: records every call in order; can go offline or hold a call until released. */
internal class FakeBackend : SharedListBackend {
    val calls = mutableListOf<String>()
    val upserted = mutableListOf<JsonObject>()
    val patches = mutableListOf<Pair<UUID, JsonObject>>()
    val metadataPatches = mutableListOf<Pair<UUID, JsonObject>>()
    val activity = mutableListOf<Logged>()
    var offline = false
    var patchMatches = true
    var deleteMatches = true
    var itemIsLive: Boolean? = null
    var displayName: String? = "Sam"
    var members: List<ListShareMember> = emptyList()
    var myShares: List<ListShareMember> = emptyList()

    /** Server list rows by id; a missing id reads as no access. */
    val remoteLists = HashMap<UUID, RemoteList>()

    /** Server item rows by list, in (updated_at, id) order. */
    val remoteItems = HashMap<UUID, List<RemoteListItem>>()
    val pulls = mutableListOf<Pair<UUID, Instant?>>()
    var pullFails = false

    /** Holds the next upsert until completed. */
    var upsertGate: CompletableDeferred<Unit>? = null

    private fun reachable() {
        if (offline) throw IOException("offline")
    }

    override suspend fun upsertListItemRows(rows: List<JsonObject>) {
        if (failAt == "upsert") {
            reachable()
            throw IOException("upsert failed")
        }
        upsertGate?.let {
            upsertGate = null
            calls += "upsert-started"
            it.await()
        }
        reachable()
        calls += "upsert"
        upserted += rows
    }

    override suspend fun patchListItemRow(
        itemId: UUID,
        fields: JsonObject,
    ): Boolean {
        reachable()
        calls += "patch"
        patches += itemId to fields
        return patchMatches
    }

    override suspend fun patchListMetadataRow(
        listId: UUID,
        fields: JsonObject,
    ) {
        reachable()
        calls += "metadata"
        metadataPatches += listId to fields
    }

    override suspend fun softDeleteListItem(itemId: UUID): Boolean {
        reachable()
        calls += "delete"
        return deleteMatches
    }

    override suspend fun fetchRemoteItemIsLive(itemId: UUID): Boolean? {
        reachable()
        calls += "isLive"
        return itemIsLive
    }

    override suspend fun fetchListMembers(listId: UUID): List<ListShareMember> {
        reachable()
        calls += "members"
        return members
    }

    override suspend fun fetchMyShares(): List<ListShareMember> {
        reachable()
        calls += "myShares"
        return myShares
    }

    override suspend fun fetchRemoteList(listId: UUID): RemoteList? {
        reachable()
        calls += "list"
        return remoteLists[listId]
    }

    override suspend fun fetchRemoteListItems(
        listId: UUID,
        since: Instant?,
    ): List<RemoteListItem> {
        reachable()
        calls += "items"
        pulls += listId to since
        if (pullFails) throw IOException("dropped mid-pull")
        return remoteItems[listId].orEmpty()
    }

    override suspend fun logActivity(
        listId: UUID,
        action: ActivityAction,
        displayName: String?,
        itemName: String?,
        itemEmoji: String?,
        targetName: String?,
    ) {
        if (offline) return
        activity += Logged(action, itemName, targetName)
    }

    var activityRows: List<ListActivityRow> = emptyList()

    override suspend fun fetchActivity(listId: UUID): List<ListActivityRow> {
        reachable()
        calls += "activity"
        return activityRows
    }

    val listRows = mutableListOf<JsonObject>()
    val owners = mutableListOf<Pair<UUID, String?>>()
    var failAt: String? = null
    var acceptResult = AcceptInviteResult(error = "This invite link is not valid")
    var invite = ShareInvite("inv-1", "", "editor", "2026-11-03T12:00:00+00:00")

    private fun step(name: String) {
        reachable()
        if (failAt == name) throw IOException("$name failed")
        calls += name
    }

    override suspend fun upsertListRows(rows: List<JsonObject>) {
        step("listRow")
        listRows += rows
    }

    override suspend fun bootstrapOwnerMembership(
        listId: UUID,
        displayName: String?,
    ) {
        step("owner")
        owners += listId to displayName
    }

    override suspend fun createShareInvite(
        listId: UUID,
        role: InviteRole,
    ): ShareInvite {
        step("invite")
        return invite.copy(listId = listId.toString(), role = role.raw)
    }

    override suspend fun fetchShareInvites(listId: UUID): List<ShareInvite> {
        step("invites")
        return listOf(invite)
    }

    override suspend fun revokeShareInvite(inviteId: String) {
        step("revoke")
    }

    override suspend fun acceptInvite(token: String): AcceptInviteResult {
        step("accept")
        return acceptResult
    }

    override suspend fun leaveSharedList(
        listId: UUID,
        displayName: String?,
    ) {
        step("leave")
        activity += Logged(ActivityAction.LEFT, displayName)
    }

    override suspend fun unshareList(listId: UUID) {
        step("unshare")
    }

    override suspend fun softDeleteList(listId: UUID) {
        step("softDeleteList")
    }

    override suspend fun removeMember(
        listId: UUID,
        userId: String,
    ) {
        step("removeMember")
    }

    override suspend fun updateMemberRole(
        listId: UUID,
        userId: String,
        role: String,
    ) {
        step("role:$role")
    }

    override suspend fun fetchMyDisplayName(): String? {
        reachable()
        return displayName
    }

    fun requests() = calls.filter { it != "upsert-started" }
}

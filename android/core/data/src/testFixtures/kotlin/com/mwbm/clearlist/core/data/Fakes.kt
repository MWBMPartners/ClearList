package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.InviteRole
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.RsvpStatus
import com.mwbm.clearlist.core.network.AcceptInviteResult
import com.mwbm.clearlist.core.network.DisplayNames
import com.mwbm.clearlist.core.network.ListActivityRow
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.ShareInvite
import com.mwbm.clearlist.core.sync.ListAlertPrefs
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.time.Instant
import java.util.UUID

/**
 * An in-memory [SharedListStore]: one copy per list id. Calls for a scope
 * reach a list only when it's visible to that scope, as Room's
 * `(scope, id)` keys do.
 */
public class InMemoryStore : SharedListStore {
    public val lists: LinkedHashMap<UUID, ClearList> = LinkedHashMap()
    public val items: LinkedHashMap<UUID, Pair<UUID, ListItem>> = LinkedHashMap()

    public fun put(
        list: ClearList,
        vararg listItems: ListItem,
    ) {
        lists[list.id] = list
        listItems.forEach { items[it.id] = list.id to it }
    }

    public fun item(id: UUID): ListItem? = items[id]?.second

    private fun visible(
        listId: UUID,
        scope: String,
    ): Boolean = lists[listId]?.isVisible(scope) == true

    override suspend fun list(
        listId: UUID,
        scope: String,
    ): ClearList? = lists[listId]?.takeIf { it.isVisible(scope) }

    override suspend fun allLists(): List<ClearList> = lists.values.toList()

    override suspend fun sharedLists(scope: String): List<ClearList> = lists.values.filter { it.isSharedRemotely && it.isVisible(scope) }

    override suspend fun items(
        listId: UUID,
        scope: String,
    ): List<ListItem> = if (visible(listId, scope)) items.values.filter { it.first == listId }.map { it.second } else emptyList()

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
        scope: String,
    ) {
        if (visible(listId, scope)) items[item.id] = listId to item
    }

    override suspend fun saveList(list: ClearList) {
        lists[list.id] = list
    }

    override suspend fun updateList(
        listId: UUID,
        scope: String,
        change: (ClearList) -> ClearList,
    ): ClearList? {
        val current = list(listId, scope) ?: return null
        return change(current).also { lists[listId] = it }
    }

    override suspend fun updateItem(
        listId: UUID,
        itemId: UUID,
        scope: String,
        change: (ListItem) -> ListItem,
    ): ListItem? {
        val (owner, current) = items[itemId]?.takeIf { it.first == listId && visible(listId, scope) } ?: return null
        return change(current).also { items[itemId] = owner to it }
    }

    override suspend fun deleteItem(
        itemId: UUID,
        scope: String,
    ) {
        val listId = items[itemId]?.first ?: return
        if (visible(listId, scope)) items.remove(itemId)
    }

    override suspend fun deleteList(
        listId: UUID,
        scope: String,
    ) {
        if (!visible(listId, scope)) return
        lists.remove(listId)
        items.values.removeAll { it.first == listId }
    }

    override suspend fun rekeyList(
        listId: UUID,
        scope: String,
        detached: ClearList,
    ) {
        if (!visible(listId, scope)) return
        val moved = items(listId, scope).map { it.copy(id = UUID.randomUUID()) }
        deleteList(listId, scope)
        put(detached, *moved.toTypedArray())
    }

    override suspend fun setAddedBy(
        itemId: UUID,
        name: String,
        scope: String,
    ) {
        val (listId, item) = items[itemId] ?: return
        if (visible(listId, scope)) items[itemId] = listId to item.copy(addedBy = name)
    }
}

public data class Logged(
    val action: ActivityAction,
    val itemName: String?,
    val targetName: String? = null,
)

/** A scripted server: records every call in order; can go offline or hold a call until released. */
public class FakeBackend : SharedListBackend {
    public val calls: MutableList<String> = mutableListOf()
    public val upserted: MutableList<JsonObject> = mutableListOf()
    public val patches: MutableList<Pair<UUID, JsonObject>> = mutableListOf()
    public val metadataPatches: MutableList<Pair<UUID, JsonObject>> = mutableListOf()
    public val activity: MutableList<Logged> = mutableListOf()
    public var offline: Boolean = false
    public var patchMatches: Boolean = true
    public var deleteMatches: Boolean = true
    public var itemIsLive: Boolean? = null
    public var displayName: String? = "Sam"
    public var members: List<ListShareMember> = emptyList()
    public var myShares: List<ListShareMember> = emptyList()

    /** Server list rows by id; a missing id reads as no access. */
    public val remoteLists: HashMap<UUID, RemoteList> = HashMap()

    /** Server item rows by list, in (updated_at, id) order. */
    public val remoteItems: HashMap<UUID, List<RemoteListItem>> = HashMap()
    public val pulls: MutableList<Pair<UUID, Instant?>> = mutableListOf()
    public var pullFails: Boolean = false

    /** Holds the next upsert until completed. */
    public var upsertGate: CompletableDeferred<Unit>? = null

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
        if (failMembers) throw IOException("members failed")
        calls += "members"
        return members
    }

    /** The member list can't be read (the server answers with an error). */
    public var failMembers: Boolean = false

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

    public var activityRows: List<ListActivityRow> = emptyList()

    override suspend fun fetchActivity(listId: UUID): List<ListActivityRow> {
        reachable()
        calls += "activity"
        return activityRows
    }

    public val listRows: MutableList<JsonObject> = mutableListOf()
    public val owners: MutableList<Pair<UUID, String?>> = mutableListOf()
    public var failAt: String? = null
    public var acceptResult: AcceptInviteResult = AcceptInviteResult(error = "This invite link is not valid")
    public var invite: ShareInvite = ShareInvite("inv-1", "", "editor", "2026-11-03T12:00:00+00:00")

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

    override suspend fun setListMuted(
        listId: UUID,
        muted: Boolean,
    ) {
        step("mute:$muted")
    }

    /** Replies to each list's event by user id, as `list_rsvps` holds them. */
    public val rsvps: HashMap<UUID, Map<String, String>> = HashMap()

    override suspend fun fetchRsvps(listId: UUID): Map<String, String> {
        step("rsvps")
        return rsvps[listId].orEmpty()
    }

    /** Holds the next reply until completed. */
    public var rsvpGate: CompletableDeferred<Unit>? = null

    override suspend fun setRsvp(
        listId: UUID,
        status: RsvpStatus?,
    ) {
        rsvpGate?.let {
            rsvpGate = null
            it.await()
        }
        step("rsvp:${status?.raw}")
    }

    override suspend fun fetchMyDisplayName(): String? {
        fetchNameGate?.let {
            fetchNameGate = null
            it.await()
        }
        reachable()
        nameFetches++
        if (failAt == "fetchName") throw IOException("fetchName failed")
        return displayName
    }

    /** Profile name reads (kept out of [calls], which tests compare whole). */
    public var nameFetches: Int = 0

    /** Holds the next profile name read until completed. */
    public var fetchNameGate: CompletableDeferred<Unit>? = null

    /** Names saved with `set_display_name`, as validated. */
    public val savedNames: MutableList<String> = mutableListOf()

    /** Holds the next name save until completed. */
    public var setNameGate: CompletableDeferred<Unit>? = null

    override suspend fun setDisplayName(name: String): String {
        val trimmed = DisplayNames.validated(name)
        setNameGate?.let {
            setNameGate = null
            it.await()
        }
        step("setName")
        savedNames += trimmed
        displayName = trimmed
        return trimmed
    }

    public fun requests(): List<String> = calls.filter { it != "upsert-started" }
}

/** The account's Shared List Alerts choices on the server, as a test scripts them. */
public class FakeListAlertPrefsStore(
    public var prefs: ListAlertPrefs = ListAlertPrefs.DEFAULT,
) : ListAlertPrefsStore {
    public var failLoad: Boolean = false
    public var failSave: Boolean = false
    public val saved: MutableList<ListAlertPrefs> = mutableListOf()

    /** Holds the next save until completed. */
    public var saveGate: CompletableDeferred<Unit>? = null

    override suspend fun load(): ListAlertPrefs {
        if (failLoad) throw IOException("offline")
        return prefs
    }

    override suspend fun save(prefs: ListAlertPrefs): ListAlertPrefs {
        saveGate?.let {
            saveGate = null
            it.await()
        }
        if (failSave) throw IOException("offline")
        saved += prefs
        this.prefs = prefs
        return prefs
    }
}

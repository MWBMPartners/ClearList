package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.InviteRole
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.RsvpStatus
import com.mwbm.clearlist.core.network.AcceptInviteResult
import com.mwbm.clearlist.core.network.DisplayNames
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.LeaveReply
import com.mwbm.clearlist.core.network.ListActivityRow
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.MembersState
import com.mwbm.clearlist.core.network.MembershipError
import com.mwbm.clearlist.core.network.ShareInvite
import com.mwbm.clearlist.core.network.ShareInviteState
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.TreeRows
import com.mwbm.clearlist.core.sync.ListAlertPrefs
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import com.mwbm.clearlist.core.sync.RemoteListShape
import com.mwbm.clearlist.core.sync.SyncJson
import com.mwbm.clearlist.core.sync.SyncedListMetadata
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration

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

    override suspend fun listsInTree(
        rootId: UUID,
        scope: String,
    ): List<ClearList> = lists.values.filter { (it.id == rootId || it.rootListId == rootId) && it.isVisible(scope) }

    override suspend fun saveLists(lists: List<ClearList>) {
        lists.forEach { saveList(it) }
    }

    override suspend fun saveTree(
        lists: List<ClearList>,
        items: Map<UUID, List<ListItem>>,
        scope: String,
    ) {
        saveLists(lists)
        items.forEach { (listId, changed) -> changed.forEach { saveItem(listId, it, scope) } }
    }

    override suspend fun deleteSubtree(
        listIds: List<UUID>,
        scope: String,
    ) {
        listIds.forEach { deleteList(it, scope) }
    }

    override suspend fun rekeyTree(
        scope: String,
        lists: List<Pair<UUID, ClearList>>,
        itemIds: Map<UUID, UUID>,
    ) {
        val moved =
            lists.filter { visible(it.first, scope) }.map { (old, list) ->
                list to items(old, scope).map { it.copy(id = itemIds[it.id] ?: UUID.randomUUID()) }
            }
        lists.forEach { (old, _) -> deleteList(old, scope) }
        moved.forEach { (list, listItems) -> put(list, *listItems.toTypedArray()) }
    }
}

public data class Logged(
    val action: ActivityAction,
    val itemName: String?,
    val targetName: String? = null,
    val itemCount: Int? = null,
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

    /** What asking the server for the details columns finds. */
    public var onProbe: () -> Unit = {}

    override suspend fun probeUniversalColumns() {
        reachable()
        calls += "probe"
        onProbe()
    }

    /** Thrown by the next metadata PATCH (a tree refusal, say), then cleared. */
    public var metadataFailure: Exception? = null

    /** The shape the server answers a structure PATCH with; by default, what was sent. */
    public var storedShape: ((UUID, JsonObject) -> RemoteListShape)? = null

    override suspend fun patchListMetadataRow(
        listId: UUID,
        fields: JsonObject,
    ): RemoteListShape? {
        reachable()
        metadataFailure?.let {
            metadataFailure = null
            throw it
        }
        calls += "metadata"
        metadataPatches += listId to fields
        if (fields.keys.none { it in SyncedListMetadata.STRUCTURE_COLUMN_NAMES }) return null
        storedShape?.let { return it(listId, fields) }

        fun text(key: String) = (fields[key] as? JsonPrimitive)?.contentOrNull
        return RemoteListShape(
            listId.toString(),
            text("layout"),
            text("parent_list_id"),
            text("root_list_id"),
            text("sort_order_in_parent")?.toInt(),
            text("group_id"),
        )
    }

    // Trips (M5)

    /** Every `fetchTree` asked for: the root and the known ids. */
    public val treeFetches: MutableList<Pair<UUID, List<UUID>>> = mutableListOf()

    /**
     * Holds the next tree fetch until completed, after it has read its rows: its answer is a snapshot older than what
     * happens while it's held. [treeHeld] says one is waiting.
     */
    public var treeGate: CompletableDeferred<Unit>? = null
    public var treeHeld: Boolean = false

    override suspend fun fetchTree(
        rootId: UUID,
        knownIds: List<UUID>,
    ): TreeRows {
        reachable()
        calls += "tree"
        treeFetches += rootId to knownIds
        val root = rootId.toString()
        val rows =
            remoteLists.values
                .filter {
                    it.rootListId?.lowercase() == root &&
                        (it.deletedAt == null || knownIds.any { id -> id.toString() == it.id.lowercase() })
                }.sortedBy { it.id.lowercase() }
                .take(TripTreeSync.TREE_PAGE_LIMIT)
        treeGate?.let {
            treeGate = null
            treeHeld = true
            it.await()
            treeHeld = false
        }
        return TreeRows(rows, SupabaseRest.isCompletePull(rows.size))
    }

    /** Every group pull asked for: the group and the known ids. */
    public val groupFetches: MutableList<Pair<UUID, List<UUID>>> = mutableListOf()

    override suspend fun fetchGroupLists(
        groupId: UUID,
        knownIds: List<UUID>,
    ): TreeRows {
        reachable()
        calls += "group"
        groupFetches += groupId to knownIds
        val group = groupId.toString()
        val rows =
            remoteLists.values
                .filter {
                    it.groupId?.lowercase() == group &&
                        (it.deletedAt == null || knownIds.any { id -> id.toString() == it.id.lowercase() })
                }.sortedBy { it.id.lowercase() }
        return TreeRows(rows, SupabaseRest.isCompletePull(rows.size))
    }

    override suspend fun fetchListRows(ids: List<UUID>): List<RemoteList> {
        reachable()
        calls += "listRows"
        return ids.mapNotNull { remoteLists[it] }
    }

    /** Ids the tree guard refuses (HTTP 400, 23514 `clearlist_tree:`) in any upload that holds them. */
    public val treeRefusals: MutableSet<UUID> = mutableSetOf()

    /** Every tree upload batch, as sent. */
    public val treeUploads: MutableList<List<JsonObject>> = mutableListOf()

    override suspend fun upsertTreeListRows(rows: List<JsonObject>): List<RemoteList> {
        reachable()
        calls += "treeUpload"
        val ids = rows.mapNotNull { (it["id"] as? JsonPrimitive)?.contentOrNull?.let(UUID::fromString) }
        if (ids.any { it in treeRefusals }) {
            throw SupabaseError.http(400, """{"code":"23514","message":"clearlist_tree: refused","hint":"too_deep"}""")
        }
        treeUploads += rows
        return rows.mapNotNull { row ->
            val id = (row["id"] as? JsonPrimitive)?.contentOrNull?.let(UUID::fromString) ?: return@mapNotNull null
            // merge-duplicates keeps a tombstone's `deleted_at`.
            remoteLists[id]?.takeIf { it.deletedAt != null } ?: SyncJson
                .decodeFromJsonElement(
                    RemoteList.serializer(),
                    JsonObject(row + mapOf("updated_at" to JsonPrimitive("2026-11-12T10:00:00+00:00"))),
                ).also { remoteLists[id] = it }
        }
    }

    /** Stop deletes sent, by list id, with their instants. */
    public val listDeletes: MutableList<Pair<String, String>> = mutableListOf()

    /** The status the next stop delete answers with (a 2xx when null). */
    public var listDeleteStatus: Int? = null

    override suspend fun softDeleteListOnly(
        listId: String,
        deletedAt: String,
    ) {
        reachable()
        calls += "softDeleteListOnly"
        listDeleteStatus?.let { throw SupabaseError.Http(it, "refused") }
        listDeletes += listId to deletedAt
    }

    override suspend fun fetchActivity(listIds: List<UUID>): List<ListActivityRow> {
        reachable()
        calls += "treeActivity"
        return activityRows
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

    /** How long a list row's read takes (virtual time): a slow network under a channel's reconcile. */
    public var listReadDelay: Duration = Duration.ZERO

    /** Hold the next read of a list's row, or of its items, after it has read them, as [treeGate] does. */
    public var listGate: CompletableDeferred<Unit>? = null
    public var itemsGate: CompletableDeferred<Unit>? = null

    override suspend fun fetchRemoteList(listId: UUID): RemoteList? {
        reachable()
        calls += "list"
        if (listReadDelay > Duration.ZERO) delay(listReadDelay)
        val row = remoteLists[listId]
        listGate?.let {
            listGate = null
            it.await()
        }
        return row
    }

    /** Every prune asked for, and the ids it kept; it deletes from [remoteItems] as `clearlist_backup_prune` does. */
    public val prunes: MutableList<Pair<UUID, List<String>>> = mutableListOf()

    override suspend fun pruneBackupRows(
        listId: UUID,
        keep: List<String>,
    ) {
        step("prune")
        prunes += listId to keep
        remoteItems[listId] = remoteItems[listId].orEmpty().filter { it.id.lowercase() in keep }
    }

    override suspend fun fetchRemoteListItems(
        listId: UUID,
        since: Instant?,
    ): List<RemoteListItem> {
        reachable()
        calls += "items"
        pulls += listId to since
        if (pullFails) throw IOException("dropped mid-pull")
        val rows = remoteItems[listId].orEmpty()
        itemsGate?.let {
            itemsGate = null
            it.await()
        }
        return rows
    }

    override suspend fun logActivity(
        listId: UUID,
        action: ActivityAction,
        displayName: String?,
        itemName: String?,
        itemEmoji: String?,
        targetName: String?,
        itemCount: Int?,
    ) {
        if (offline) return
        activity += Logged(action, itemName, targetName, itemCount)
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

    /** [upsertListRows] also stores its rows in [remoteLists], over what's there (merge-duplicates), as PostgREST does. */
    public var listRowsLand: Boolean = false

    /** Every project link RPC, path and body; [projectReply] answers it. */
    public val projectCalls: MutableList<Pair<String, JsonObject>> = mutableListOf()
    public var projectReply: (String) -> HttpResponse = { HttpResponse(200, """{"canEdit":true,"links":[]}""") }

    override suspend fun projectCall(
        path: String,
        body: JsonObject,
    ): HttpResponse {
        reachable()
        calls += "project"
        projectCalls += path to body
        return projectReply(path)
    }

    /** Every recipe deleted on the server, by path. */
    public val deletedRecipes: MutableList<String> = mutableListOf()

    override suspend fun deleteRecipe(path: String): HttpResponse {
        reachable()
        calls += "recipeDelete"
        deletedRecipes += path
        return HttpResponse(204, "")
    }

    override suspend fun upsertListRows(rows: List<JsonObject>) {
        step("listRow")
        listRows += rows
        if (!listRowsLand) return
        for (row in rows) {
            val id = (row["id"] as? JsonPrimitive)?.contentOrNull?.let(UUID::fromString) ?: continue
            val stored = remoteLists[id]?.let { SyncJson.encodeToJsonElement(RemoteList.serializer(), it) as JsonObject }.orEmpty()
            val merged = stored + row + mapOf("updated_at" to JsonPrimitive("2026-11-12T10:00:00+00:00"))
            remoteLists[id] = SyncJson.decodeFromJsonElement(RemoteList.serializer(), JsonObject(merged))
        }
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

    /** What the Groups tab's read of the links answers, and the lists each read asked for. */
    public var inviteStates: List<ShareInviteState> = emptyList()
    public val inviteStateReads: MutableList<List<UUID>> = mutableListOf()

    override suspend fun fetchShareInviteStates(
        listIds: List<UUID>,
        since: Instant,
    ): List<ShareInviteState> {
        step("invite-states")
        inviteStateReads += listIds
        return inviteStates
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

    // Membership authority (§3.31-§3.35), scripted: [membershipPresent] is the probe's answer; every RPC answers [membersState] (set it
    // before the call) or throws [membershipRefusal]; each is recorded in [calls] as the contract names it.

    /** The probe's answer: true (present), false (`PGRST202`, the default) or null (inconclusive). */
    public var membershipPresent: Boolean? = false
    public var membersState: MembersState? = null
    public var membershipRefusal: MembershipError? = null
    public var leaveReply: LeaveReply? = null

    private fun membershipCall(name: String): MembersState {
        reachable()
        calls += name
        membershipRefusal?.let { throw it }
        return membersState ?: throw IllegalStateException("the test scripted no members state for $name")
    }

    /** How often the probe was asked (kept out of [calls], which existing sequences read). */
    public var membershipProbes: Int = 0

    override suspend fun probeMembership(): Boolean? {
        reachable()
        membershipProbes++
        return membershipPresent
    }

    override suspend fun fetchMembersState(listId: UUID): MembersState = membershipCall("membersState")

    override suspend fun setMemberRoleRpc(
        listId: UUID,
        userId: String,
        role: String,
    ): MembersState = membershipCall("setRole:$userId:$role")

    override suspend fun removeMemberRpc(
        listId: UUID,
        userId: String,
    ): MembersState = membershipCall("remove:$userId")

    override suspend fun leaveListRpc(listId: UUID): LeaveReply {
        reachable()
        calls += "leaveRpc"
        membershipRefusal?.let { throw it }
        return leaveReply ?: LeaveReply(listId, left = true, newOwnerId = null)
    }

    override suspend fun transferOwnershipRpc(
        listId: UUID,
        newOwner: String,
    ): MembersState = membershipCall("transfer:$newOwner")

    /** Every mute asked for: the list it named and whether it mutes. */
    public val mutes: MutableList<Pair<UUID, Boolean>> = mutableListOf()

    override suspend fun setListMuted(
        listId: UUID,
        muted: Boolean,
    ) {
        step("mute:$muted")
        mutes += listId to muted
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

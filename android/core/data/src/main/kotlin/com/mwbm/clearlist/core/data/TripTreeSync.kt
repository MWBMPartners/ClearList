package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.TripTreeEdits
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.RealtimePostgresBinding
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.isTreeRefusal
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.SyncedListMetadata
import com.mwbm.clearlist.core.sync.fitServerBounds
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * What one tree pull means for this device's copy of the tree (iOS `TreePlan`, ServicesTripTreeSync.swift:20-48).
 *
 * - [create]: live remote stops missing here, parents before children;
 * - [update]: live on both sides (local id → the row): merge metadata and structure;
 * - [remove]: local stops to delete (children before parents; no tombstones sent): tombstoned on the server, or (members
 *   only) gone from the tree, and everything below them;
 * - [upload]: owner only: local live stops the server lacks and was never seen to hold, parents first; each is checked
 *   against its row before it's sent ([TripTreeSync.uploadChecks]);
 * - [detach]: owner only: local stops the server held but no longer has in this tree (another owner device moved it out,
 *   or it was hard-deleted), detached as personal top-level lists, children first, never deleted.
 */
public data class TreePlan(
    val create: List<RemoteList> = emptyList(),
    val update: List<Pair<UUID, RemoteList>> = emptyList(),
    val remove: List<UUID> = emptyList(),
    val upload: List<UUID> = emptyList(),
    val detach: List<UUID> = emptyList(),
) {
    val isEmpty: Boolean get() = create.isEmpty() && update.isEmpty() && remove.isEmpty() && upload.isEmpty() && detach.isEmpty()
    val createIds: List<String> get() = create.map { it.id.lowercase() }
    val updateIds: List<UUID> get() = update.map { it.first }
}

/** Where a channel event goes ([SharedListSyncEngine.handleRemoteChange], §4.5): by row, not by channel (ServicesTripTreeSync.swift:50-62). */
public sealed interface TreeRoute {
    /** A `list_items` row of this tree's list. */
    public data class Item(
        val listId: UUID,
    ) : TreeRoute

    /** The channel's own list (the root). */
    public data object Root : TreeRoute

    /** A list below the root (`root_list_id` = the root): through [TripTreeSync.plan] with the single row. */
    public data object TreeList : TreeRoute

    /** A list of this group (`group_id` = the channel's group; [GroupChannel]): the group is pulled. */
    public data object GroupList : TreeRoute

    public data object Activity : TreeRoute

    public data object Shares : TreeRoute

    /** Another tree's row, or one this app can't read (a hard DELETE carries only the key). */
    public data object Drop : TreeRoute
}

/** What to do with a queued stop delete after a send (§4.6; ServicesTripTreeSync.swift:64-72). */
public enum class ListDeleteOutcome {
    /** Any 2xx: done (a row already gone matches nothing and still answers 204). */
    DONE,

    /** 401, 408, 409, 429, 5xx, offline: send again later. */
    KEEP,

    /** Any other 4xx: the stop is no longer ours to delete. */
    DROP,
}

/**
 * A stop delete waiting to be sent: `PATCH grocery_lists?id=eq.<stop>` `{"deleted_at": deletedAt}`
 * ([SupabaseRest.softDeleteListOnly]). The instant is the delete's, so a retry sends the same one (ServicesTripTreeSync.swift:74-79).
 */
@Serializable
public data class QueuedListDelete(
    val listID: String,
    val deletedAt: String,
)

/**
 * The persisted stop deletes (`clearlist.coopQueue.<scope>.listDeletes`; ServicesTripTreeSync.swift:81-106). Older stores
 * have no such key, and a value without `listDeletes` decodes as empty.
 */
@Serializable
public class ListDeleteQueue(
    @SerialName("listDeletes") private val queued: MutableList<QueuedListDelete> = mutableListOf(),
) {
    public val listDeletes: List<QueuedListDelete> get() = queued.toList()

    /** One delete per list: the first instant is kept. */
    public fun enqueue(delete: QueuedListDelete) {
        if (!contains(delete.listID)) queued += delete
    }

    public fun remove(listId: String) {
        queued.removeAll { it.listID.lowercase() == listId.lowercase() }
    }

    public operator fun contains(listId: String): Boolean = queued.any { it.listID.lowercase() == listId.lowercase() }

    override fun equals(other: Any?): Boolean = other is ListDeleteQueue && other.queued == queued

    override fun hashCode(): Int = queued.hashCode()
}

/** What an upload does with one list once it has read the list's row ([TripTreeSync.uploadCheck]; ServicesTripTreeSync.swift:108-124). */
public enum class TreeUploadCheck {
    /** Send it: its sole-writer row, then its items. */
    UPLOAD,

    /** Its id is a tombstone outside this tree, which an upsert can't revive: new ids ([TripTreeSync.readoptedId]), then send. */
    REIDENTIFY,

    /** The server already has it under this root (another device uploaded it after this pull's snapshot): take the server's copy. */
    ADOPT,

    /** Tombstoned under this root: deletion wins; it's deleted here, nothing is sent. */
    REMOVE,

    /** Its row lives outside this tree and this device didn't put it here: nothing is sent; the device that moved it settles it. */
    WAIT,
}

/** What sharing a trip does with a live row under its root that isn't in the local tree ([TripTreeSync.shareCleanup]; :126-136). */
public sealed interface ShareCleanup {
    /** A personal list on this device (moved out of the trip since its backup): its sole-writer row, with its own shape. */
    public data class Reshape(
        val id: UUID,
    ) : ShareCleanup

    /** A shared copy on this device in another of the owner's trips (moved there, upload pending): its upload there, now. */
    public data class Upload(
        val id: UUID,
        val root: UUID,
    ) : ShareCleanup

    /** No list of this account on this device has it (deleted while the trip was personal): tombstoned. */
    public data class Tombstone(
        val id: String,
    ) : ShareCleanup
}

/** How a tree pull's `update` is applied to a local copy ([TripTreeSync.updateAction]; ServicesTripTreeSync.swift:138-144). */
public enum class TreeUpdateAction {
    /** A tracked copy with the root's role: merged against its baseline (`applyRemoteList`). */
    MERGE,

    /** A copy the engine doesn't track yet, or whose role differs from the root's (a rejoin): taken anew. */
    ADOPT,
}

/** The outcome of uploading list rows ([TripTreeSync.uploadRows]; ServicesTripTreeSync.swift:146-156). */
public data class TreeUploadResult(
    /** The server holds them now. */
    val accepted: List<UUID> = emptyList(),
    /** Refused by the tree guard (HTTP 400, `23514 clearlist_tree:`): detached, never retried. */
    val refused: List<UUID> = emptyList(),
    /** The reply showed `deleted_at`: the upsert met a tombstone ([TripTreeSync.uploadCheck] reads it as remove). */
    val tombstoned: List<UUID> = emptyList(),
    /** Offline or a server error: the rest waits for the next pull. */
    val stopped: Boolean = false,
)

/**
 * The tree pulls owed to channels that joined again with new bindings (the engine's rebind; ServicesTripTreeSync.swift:158-172):
 * a re-join isn't a reconnect ([com.mwbm.clearlist.core.network.RealtimeClient] reports no missed changes), but events on
 * any list during the switch, and a new stop's plans until the switch, are only in a pull. Each is run once the join is
 * acknowledged.
 */
public class TreeCatchUps {
    private val pending = HashSet<UUID>()

    /** [rootId]'s channel joined again with new bindings. */
    public fun rebound(rootId: UUID) {
        pending += rootId
    }

    /** [rootId]'s channel's join was acknowledged: whether a tree pull is owed (once). */
    public fun joined(rootId: UUID): Boolean = pending.remove(rootId)

    public fun forget(rootId: UUID) {
        pending -= rootId
    }
}

/**
 * The decisions of the sync engine's tree layer (holiday plan M5, docs/plans/designs/M5-trips.md §4; iOS `TripTreeSync`,
 * ServicesTripTreeSync.swift), as functions of their inputs so they're tested without a server or a configured engine:
 * what a tree pull means for this device's copy ([plan]), how the pull is fetched, the realtime bindings of a tree's one
 * channel and when to rebind and catch up, where each channel event goes, a unit's lists and role targets, sharing a
 * trip's clean-up, re-adopting stops that arrive under a shared root after a share, the checks an upload makes before and
 * after it lands, and the queue of stop deletes. [SharedListSyncEngine] applies them.
 *
 * Android has no iCloud: its stops come from a tree pull (members) or are made here (the owner). The decisions are the
 * same, so both platforms reach the same answers for the same rows.
 */
public object TripTreeSync {
    // Pull

    /**
     * What a pull of [rootId]'s tree (`fetchTree`: its live rows, and tombstones of the lists this device has) means for
     * [local], this device's synced copies of the tree's lists (the root may be among them; it's skipped). [hasBaseline]
     * says whether the server was seen to hold a list (`ListMetadataJournal.hasServerBaseline`: a seeded assumption doesn't
     * count). [complete] is false for a single realtime row, which says nothing about the lists it doesn't name, and for a
     * pull that filled its page ([isCompletePull]). [changedDuringPull] holds the lists this device confirmed, adopted, added
     * or removed after the pull's fetch began: the snapshot is older than what the device knows of them. [asked] is the
     * lists the fetch asked about ([treePath]'s known ids: this device's lists of the tree when it began; null, every list):
     * a member decides by absence only for those, as one that arrived since (on iOS, iCloud bringing a copy the member's
     * other iPhone adopted) was adopted from a server row this snapshot may predate (review 2, S2). A member's copies only
     * ever come from the server, so one the device had when the fetch began was on the server then
     * (ServicesTripTreeSync.swift:177-297).
     *
     * | Local | Remote | Outcome |
     * |---|---|---|
     * | — | live | create |
     * | live | live | update (without a baseline the server's copy wins: `ListMetadataJournal.receive`) |
     * | live | tombstoned | remove (even when changed during the pull: a tombstone is final) |
     * | live, has a baseline | absent | member: remove; owner: detach |
     * | live, no baseline | absent | owner: upload; member: remove |
     * | changed during the pull | live or absent | nothing |
     * | — | tombstoned | nothing |
     * | live, its parent tombstoned in the pull | — | remove |
     * | live, its parent neither here nor in the pull | — | member: remove; owner: nothing (the parent hasn't arrived) |
     * | member, not asked about (arrived after the fetch began) | absent | nothing |
     * | below a removed list | — | remove |
     */
    public fun plan(
        rootId: UUID,
        remote: List<RemoteList>,
        local: List<ClearList>,
        hasBaseline: (UUID) -> Boolean,
        isOwner: Boolean,
        complete: Boolean = true,
        changedDuringPull: Set<UUID> = emptySet(),
        asked: Set<UUID>? = null,
    ): TreePlan {
        val root = Ids.wire(rootId)
        val rows = HashMap<UUID, RemoteList>()
        val order = mutableListOf<UUID>()
        for (row in remote) {
            val id = Ids.parse(row.id.lowercase()) ?: continue
            if (id == rootId || row.rootListId?.lowercase() != root) continue
            if (id !in rows) order += id
            rows[id] = row
        }
        val live = local.filter { it.id != rootId }
        val localById = TripTree.index(live)

        fun parent(id: UUID): UUID? {
            val row = rows[id]
            if (row != null && row.deletedAt == null) return row.parentListId?.let { Ids.parse(it.lowercase()) }
            return localById[id]?.parentListId
        }

        fun depth(id: UUID): Int {
            var depth = 1
            var current = id
            while (depth < TripLayout.MAX_DEPTH + 1) {
                val up = parent(current)?.takeIf { it != rootId } ?: break
                depth++
                current = up
            }
            return depth
        }

        val create = mutableListOf<RemoteList>()
        val update = mutableListOf<Pair<UUID, RemoteList>>()
        val upload = mutableListOf<UUID>()
        val gone = LinkedHashSet<UUID>()
        for (id in order) {
            val row = rows[id] ?: continue
            when {
                row.deletedAt != null -> if (id in localById) gone += id
                id in changedDuringPull -> continue
                id in localById -> update += id to row
                else -> create += row
            }
        }
        val detach = LinkedHashSet<UUID>()
        if (complete) {
            val waiting = HashSet<UUID>()

            // A member's list the fetch didn't ask about arrived after it began: the snapshot can't speak for it.
            fun unasked(id: UUID) = !isOwner && asked != null && id !in asked
            // A list whose parent is neither the root, nor here, nor live in the pull: only the parent's tombstone removes it on
            // the owner's devices (the parent may not have arrived yet). A member's copy can't stay.
            for (list in live) {
                if (list.id in gone || list.id in changedDuringPull) continue
                val up = list.parentListId ?: continue
                if (up == rootId || up in localById) continue
                val parentRow = rows[up]
                when {
                    parentRow != null -> if (parentRow.deletedAt != null) gone += list.id
                    isOwner || unasked(list.id) -> waiting += list.id
                    else -> gone += list.id
                }
            }
            for (list in live) {
                if (list.id in rows || list.id in gone || list.id in waiting || list.id in changedDuringPull) continue
                if (unasked(list.id)) continue
                when {
                    !isOwner -> gone += list.id
                    hasBaseline(list.id) -> detach += list.id
                    else -> upload += list.id
                }
            }
        }
        // Everything below a removed list goes with it (deletion wins, §4.8).
        var changed = true
        while (changed) {
            changed = false
            for (list in live) {
                if (list.id in gone) continue
                val up = list.parentListId ?: continue
                if (up in gone) {
                    gone += list.id
                    changed = true
                }
            }
        }
        detach -= gone
        update.removeAll { it.first in gone || it.first in detach }
        upload.removeAll { it in gone }
        val position = HashMap<UUID, Int>()
        order.forEachIndexed { index, id -> position.putIfAbsent(id, index) }
        val createKey =
            compareBy<RemoteList>({ depth(Ids.parse(it.id.lowercase()) ?: rootId) }, {
                position[Ids.parse(it.id.lowercase())]
                    ?: 0
            })
        val byDepthThenId = compareBy<UUID>({ depth(it) }, { it.toString().uppercase() })
        return TreePlan(
            create = create.sortedWith(createKey),
            update = update,
            remove = gone.sortedWith(byDepthThenId.reversed()),
            upload = upload.sortedWith(byDepthThenId),
            detach = detach.sortedWith(byDepthThenId.reversed()),
        )
    }

    /** A tree pull's page ([SupabaseRest.TREE_PAGE_LIMIT]): a full page means rows may be missing (ServicesTripTreeSync.swift:299-301). */
    public const val TREE_PAGE_LIMIT: Int = SupabaseRest.TREE_PAGE_LIMIT

    /** `fetchTree`'s request ([SupabaseRest.treePath]; ServicesTripTreeSync.swift:303-311). */
    public fun treePath(
        rootId: UUID,
        knownIds: List<UUID>,
    ): String = SupabaseRest.treePath(rootId, knownIds)

    /** Whether a pull's rows are the whole answer: a full page may have cut some off (ServicesTripTreeSync.swift:313-315). */
    public fun isCompletePull(rowCount: Int): Boolean = SupabaseRest.isCompletePull(rowCount)

    /**
     * The lists whose items to pull right after a plan is applied: a realtime row's new stops (their plans' events were
     * filtered out until the channel rebinds). A tree pull pulls every list's items itself (ServicesTripTreeSync.swift:317-321).
     */
    public fun itemPulls(
        plan: TreePlan,
        complete: Boolean,
    ): List<UUID> = if (complete) emptyList() else plan.create.mapNotNull { Ids.parse(it.id.lowercase()) }

    /** How a pull's update reaches a local copy (ServicesTripTreeSync.swift:323-326). */
    public fun updateAction(
        list: ClearList,
        root: ClearList,
        isTracked: Boolean,
    ): TreeUpdateAction = if (list.shareRole != root.shareRole || !isTracked) TreeUpdateAction.ADOPT else TreeUpdateAction.MERGE

    /**
     * A stop of the tree this device doesn't sync yet (§4.4 create), or a copy taken anew: the server's metadata and shape,
     * filed, with the root's sharing. [existing] (a revoked copy) is reused. The engine then takes the server's copy as its
     * baseline and pulls its items in full (ServicesTripTreeSync.swift:328-347). Null for a row without a usable id.
     */
    public fun adoptRemote(
        remote: RemoteList,
        existing: ClearList?,
        root: ClearList,
    ): ClearList? {
        val id = Ids.parse(remote.id.lowercase()) ?: return null
        val list =
            existing ?: ClearList(
                id = id,
                name = remote.name,
                listType = ListType.fromRaw(remote.listType),
                emoji = remote.emoji,
                accentColorHex = remote.accentColorHex,
            )
        val adopted = SyncedListMetadata.from(remote).applyTo(TripTreeEdits.inheritSharing(list, root)).fitServerBounds()
        return refile(adopted, wasStop = true)
    }

    // Re-adopting stops that arrive under a shared root after the share (owner)

    /**
     * Personal lists of this account ([scope], or not yet assigned) under [rootId]: made on another of the owner's devices
     * while the trip was personal there, and brought here after this device shared it. Never uploaded and never pulled,
     * they'd be invisible to members. Parents first (ServicesTripTreeSync.swift:351-364).
     */
    public fun readoptCandidates(
        rootId: UUID,
        lists: List<ClearList>,
        scope: String,
    ): List<ClearList> {
        val seen = HashSet<UUID>()
        val found =
            lists.filter {
                !it.isSharedRemotely &&
                    !it.isTemplate &&
                    it.rootListId == rootId &&
                    it.parentListId != null &&
                    (it.backupAccountScope == scope || it.backupAccountScope == ClearList.UNASSIGNED_SCOPE) &&
                    seen.add(it.id)
            }

        fun depth(list: ClearList) = if (list.parentListId == rootId) 2 else 3
        return found.sortedWith(compareBy<ClearList>({ depth(it) }, { it.id.toString().uppercase() }))
    }

    /** [readopt]'s result: each candidate's old id with its new copy, and old → new for re-identified lists and items. */
    public data class Readopted(
        val lists: List<Pair<UUID, ClearList>>,
        val ids: Map<UUID, UUID>,
    )

    /**
     * The candidates join the shared tree: the root's sharing, filed. Those whose rows are [tombstoned] (the share's clean-up
     * tombstoned what that device didn't have) take new ids, the same on every device ([readoptedId]), for them and their
     * items ([itemIds]); children follow their parent's new id (ServicesTripTreeSync.swift:366-378).
     */
    public fun readopt(
        candidates: List<ClearList>,
        tombstoned: Set<UUID>,
        root: ClearList,
        itemIds: (UUID) -> List<UUID> = { emptyList() },
    ): Readopted {
        val dead = candidates.filter { it.id in tombstoned }
        val renamed = TripTreeEdits.reidentify(dead, itemIds, ::readoptedId)
        val byOld = dead.map { it.id }.zip(renamed.lists).toMap()
        val lists =
            candidates.map { candidate ->
                val list = byOld[candidate.id] ?: candidate
                val parent = list.parentListId?.let { renamed.ids[it] ?: it }
                candidate.id to TripTreeEdits.inheritSharing(list.copy(parentListId = parent), root).filedUnderTrip()
            }
        return Readopted(lists, renamed.ids)
    }

    /**
     * The id a list or item takes when its own is a tombstone it must live on past: a name-based UUID (version 5 layout) from
     * SHA-256 of `"clearlist.readopt." + id` (lowercase), so every device (iOS too) derives the same one and two devices
     * re-adopting it never make two (ServicesTripTreeSync.swift:380-389).
     */
    public fun readoptedId(id: UUID): UUID {
        val digest = MessageDigest.getInstance("SHA-256").digest("clearlist.readopt.${Ids.wire(id)}".toByteArray(Charsets.UTF_8))
        val b = digest.copyOf(16)
        b[6] = ((b[6].toInt() and 0x0F) or 0x50).toByte()
        b[8] = ((b[8].toInt() and 0x3F) or 0x80).toByte()
        var most = 0L
        var least = 0L
        for (index in 0 until 8) most = (most shl 8) or (b[index].toLong() and 0xFF)
        for (index in 8 until 16) least = (least shl 8) or (b[index].toLong() and 0xFF)
        return UUID(most, least)
    }

    // Uploads (owner)

    /**
     * What an upload does with a list, given its row now ([row], null when the server has none) and whether this device put
     * it in the tree ([intended]: an add or a move here, or a re-adoption; persisted until it lands). The same check reads an
     * upsert's reply: a row that comes back with `deleted_at` met a tombstone (ServicesTripTreeSync.swift:393-411).
     *
     * | Row | Intended here | Otherwise |
     * |---|---|---|
     * | none | upload | upload |
     * | tombstoned under this root | remove | remove |
     * | tombstoned elsewhere | reidentify | wait |
     * | live under this root | upload | adopt |
     * | live elsewhere (another trip, the top level) | upload (it's moved) | wait |
     */
    public fun uploadCheck(
        row: RemoteList?,
        rootId: UUID,
        intended: Boolean,
    ): TreeUploadCheck {
        row ?: return TreeUploadCheck.UPLOAD
        val here = row.rootListId?.lowercase() == Ids.wire(rootId)
        if (row.deletedAt != null) {
            return when {
                here -> TreeUploadCheck.REMOVE
                intended -> TreeUploadCheck.REIDENTIFY
                else -> TreeUploadCheck.WAIT
            }
        }
        if (here) return if (intended) TreeUploadCheck.UPLOAD else TreeUploadCheck.ADOPT
        return if (intended) TreeUploadCheck.UPLOAD else TreeUploadCheck.WAIT
    }

    /**
     * [uploadCheck] for a batch, in [lists]' order: a list whose parent (in the batch) waits, waits too, and one whose parent
     * is removed is removed with it (ServicesTripTreeSync.swift:413-429).
     */
    public fun uploadChecks(
        lists: List<ClearList>,
        rows: List<RemoteList>,
        rootId: UUID,
        intended: (UUID) -> Boolean,
    ): List<Pair<UUID, TreeUploadCheck>> {
        val byId = HashMap<UUID, RemoteList>()
        for (row in rows) Ids.parse(row.id.lowercase())?.let { byId.putIfAbsent(it, row) }
        val decided = HashMap<UUID, TreeUploadCheck>()
        for (list in lists.sortedBy { TripTree.depth(it, lists) }) {
            var check = uploadCheck(byId[list.id], rootId, intended(list.id))
            when (list.parentListId?.let(decided::get)) {
                TreeUploadCheck.REMOVE -> check = TreeUploadCheck.REMOVE
                TreeUploadCheck.WAIT -> if (check != TreeUploadCheck.REMOVE) check = TreeUploadCheck.WAIT
                else -> Unit
            }
            decided[list.id] = check
        }
        return lists.mapNotNull { list -> decided[list.id]?.let { list.id to it } }
    }

    /**
     * Upserts list rows ([upsert] returns the stored rows), as one bulk statement; a tree refusal of the bulk is retried row
     * by row, in order (parents first), each refused row reported once. A row that comes back tombstoned isn't accepted.
     * Any other error stops the run; a cancellation is rethrown (ServicesTripTreeSync.swift:431-460).
     */
    public suspend fun uploadRows(
        uploads: List<Pair<UUID, JsonObject>>,
        upsert: suspend (List<JsonObject>) -> List<RemoteList>,
    ): TreeUploadResult {
        val accepted = mutableListOf<UUID>()
        val refused = mutableListOf<UUID>()
        val tombstoned = mutableListOf<UUID>()
        var stopped = false

        fun take(
            replies: List<RemoteList>,
            batch: List<Pair<UUID, JsonObject>>,
        ) {
            val dead = replies.filter { it.deletedAt != null }.mapNotNullTo(HashSet()) { Ids.parse(it.id.lowercase()) }
            for ((id, _) in batch) if (id in dead) tombstoned += id else accepted += id
        }
        try {
            take(upsert(uploads.map { it.second }), uploads)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!e.isTreeRefusal) {
                stopped = true
            } else {
                for (upload in uploads) {
                    try {
                        take(upsert(listOf(upload.second)), listOf(upload))
                    } catch (inner: CancellationException) {
                        throw inner
                    } catch (inner: Exception) {
                        if (inner.isTreeRefusal) {
                            refused += upload.first
                        } else {
                            stopped = true
                            break
                        }
                    }
                }
            }
        }
        return TreeUploadResult(accepted, refused, tombstoned, stopped)
    }

    // Sharing a trip

    /**
     * What sharing a trip does with the live rows under its root ([rows]) that aren't in the local tree ([treeIds],
     * lowercase): the personal backup never deletes, so a stop deleted while the trip was personal can still be a live row
     * there; members must not get it, nor this device re-create it. [local] resolves this account's lists on the device: one
     * that's here, whatever its sharing, keeps its own shape and is never tombstoned (ServicesTripTreeSync.swift:464-477).
     */
    public fun shareCleanup(
        rows: List<RemoteList>,
        treeIds: Set<String>,
        local: (UUID) -> ClearList?,
    ): List<ShareCleanup> =
        rows.mapNotNull { row ->
            if (row.deletedAt != null || row.id.lowercase() in treeIds) return@mapNotNull null
            val list = Ids.parse(row.id.lowercase())?.let(local) ?: return@mapNotNull ShareCleanup.Tombstone(row.id.lowercase())
            if (!list.isSharedRemotely) return@mapNotNull ShareCleanup.Reshape(list.id)
            val other = list.rootListId
            if (list.shareRole != ShareRole.OWNER || other == null) null else ShareCleanup.Upload(list.id, other)
        }

    // Realtime

    /**
     * The `postgres_changes` of a tree's one channel (topic `realtime:coop:<root>`, §4.5; ServicesTripTreeSync.swift:481-501).
     * A plain list (not a tree, only its root) gets the single-list bindings, byte for byte; a tree ([isTree]: a trip, even
     * without stops, so its first stop's row arrives live; or a list with stops) gets items and activity of every live list
     * (lowercase, sorted, in one `in.(…)`), the root's row, the rows below it, and the root's memberships.
     */
    public fun bindings(
        rootId: UUID,
        listIds: List<UUID>,
        isTree: Boolean = false,
    ): List<RealtimePostgresBinding> {
        val root = Ids.wire(rootId)
        val ids = (listIds.map(Ids::wire) + root).toSortedSet().toList()
        if (!isTree && ids == listOf(root)) {
            return listOf(
                RealtimePostgresBinding("*", "list_items", "list_id=eq.$root"),
                RealtimePostgresBinding("*", "grocery_lists", "id=eq.$root"),
                RealtimePostgresBinding("INSERT", "list_activity", "list_id=eq.$root"),
                RealtimePostgresBinding("*", "list_shares", "list_id=eq.$root"),
            )
        }
        val all = "in.(${ids.joinToString(",")})"
        return listOf(
            RealtimePostgresBinding("*", "list_items", "list_id=$all"),
            RealtimePostgresBinding("*", "grocery_lists", "id=eq.$root"),
            RealtimePostgresBinding("*", "grocery_lists", "root_list_id=eq.$root"),
            RealtimePostgresBinding("INSERT", "list_activity", "list_id=$all"),
            RealtimePostgresBinding("*", "list_shares", "list_id=eq.$root"),
        )
    }

    /**
     * Whether a joined channel must join again: its bindings changed (a stop added or removed, a plain list turned into a
     * trip or back). The engine then owes it a catch-up pull ([TreeCatchUps]; ServicesTripTreeSync.swift:503-507).
     */
    public fun needsRebind(
        bound: List<RealtimePostgresBinding>?,
        wanted: List<RealtimePostgresBinding>,
    ): Boolean = bound != wanted

    /** Where an event on [rootId]'s channel goes. [treeRootOf] answers a synced list's root (null for none; :497-511). */
    public fun route(
        table: String,
        record: JsonObject,
        rootId: UUID,
        treeRootOf: (UUID) -> UUID?,
    ): TreeRoute {
        fun id(key: String): UUID? = (record[key] as? JsonPrimitive)?.contentOrNull?.let { Ids.parse(it.lowercase()) }
        return when (table) {
            "list_items" -> {
                val listId = id("list_id") ?: return TreeRoute.Drop
                if (listId == rootId || treeRootOf(listId) == rootId) TreeRoute.Item(listId) else TreeRoute.Drop
            }
            "grocery_lists" ->
                when {
                    id("id") == rootId -> TreeRoute.Root
                    id("root_list_id") == rootId -> TreeRoute.TreeList
                    else -> TreeRoute.Drop
                }
            "list_activity" -> TreeRoute.Activity
            "list_shares" -> TreeRoute.Shares
            else -> TreeRoute.Drop
        }
    }

    // Lifecycle

    /**
     * A lifecycle unit's lists (Stop Sharing, delete, leave, revocation, a role change, the channel's bindings), from
     * [synced], this account's shared copies on the device: the root first (when it's here), then its stops by depth, then
     * any list of this root whose parent isn't here, so a pull can still remove or keep it (ServicesTripTreeSync.swift:527-537).
     */
    public fun unit(
        rootId: UUID,
        synced: List<ClearList>,
    ): List<ClearList> {
        val lists = synced.filter { it.id == rootId || it.rootListId == rootId }
        val tree = TripTree.tree(rootId, lists)
        val placed = tree.mapTo(HashSet()) { it.id }
        val rest = HashSet<UUID>()
        return tree + lists.filter { it.id !in placed && rest.add(it.id) }
    }

    /**
     * The lists a role on [root] reaches (memberships exist only on the root, M5 §4.7): every list of its unit but revoked
     * stops (a rejoin adopts those anew; ServicesTripTreeSync.swift:539-543).
     */
    public fun roleTargets(
        root: ClearList,
        unit: List<ClearList>,
    ): List<ClearList> = unit.filter { it.shareRole != ShareRole.REVOKED || it.id == root.id }

    /**
     * Lost access to a tree (§4.7): every list becomes a revoked, read-only copy; the root is archived and the stops stay
     * filed under it, so the Archive shows the trip (ServicesTripTreeSync.swift:545-552).
     */
    public fun revoke(tree: List<ClearList>): List<ClearList> =
        tree.map { list ->
            val revoked = list.copy(shareRole = ShareRole.REVOKED)
            if (revoked.isStop) revoked.filedUnderTrip() else revoked.copy(isArchived = true)
        }

    /**
     * How a role change moves a copy's write access: a demotion to viewer drops unsent edits, a promotion from viewer seeds
     * baselines ([SharedListSyncEngine]'s `setShareRole`; ServicesTripTreeSync.swift:554-556).
     */
    public enum class RoleChange { NONE, DEMOTED, PROMOTED }

    /**
     * [list] with [role], and how its write access moved (none for a personal copy); the engine then resets a demoted copy's
     * sync state or seeds a promoted one's (ServicesTripTreeSync.swift:558-565).
     */
    public fun setRole(
        role: ShareRole,
        list: ClearList,
    ): Pair<ClearList, RoleChange> {
        val change = if (list.isSharedRemotely) roleChange(list.shareRole, role) else RoleChange.NONE
        return list.copy(shareRole = role) to change
    }

    /** ServicesTripTreeSync.swift:567-573. */
    public fun roleChange(
        old: ShareRole?,
        new: ShareRole,
    ): RoleChange {
        val couldEdit = old != null && old != ShareRole.VIEWER && old != ShareRole.REVOKED
        val canEdit = new != ShareRole.VIEWER && new != ShareRole.REVOKED
        if (couldEdit && !canEdit) return RoleChange.DEMOTED
        if (!couldEdit && canEdit) return RoleChange.PROMOTED
        return RoleChange.NONE
    }

    /**
     * Stop Sharing's local detach for lists leaving a shared tree (a refused upload, a stop moved out, one another owner
     * device moved away): each becomes a personal top-level list, no longer filed, with new ids for it and its items
     * ([itemIds]), so the copies can't collide with the server's rows. Nothing is deleted (ServicesTripTreeSync.swift:575-593).
     */
    public fun detach(
        lists: List<ClearList>,
        itemIds: (UUID) -> List<UUID> = { emptyList() },
        now: Instant = Instant.now(),
    ): TripTreeEdits.Reidentified {
        val personal =
            lists.map {
                it
                    .copy(
                        parentListId = null,
                        rootListId = null,
                        sortOrderInParent = null,
                        isSharedRemotely = false,
                        sharedAccountScope = null,
                        shareRole = null,
                        shareOwnerId = null,
                        updatedAt = now,
                    ).unfiledFromTrip()
            }
        return TripTreeEdits.reidentify(personal, itemIds)
    }

    /**
     * After a structure change applied to [list] (a pull, a snap-back): a list that gained a parent is filed under its
     * trip; one that left its trip ([wasStop]) is an everyday list again (ServicesTripTreeSync.swift:595-599).
     */
    public fun refile(
        list: ClearList,
        wasStop: Boolean,
    ): ClearList =
        when {
            list.isStop -> list.filedUnderTrip()
            wasStop -> list.unfiledFromTrip()
            else -> list
        }

    // Outbound

    /** A stop delete's outcome after [error] (null: the PATCH answered 2xx; ServicesTripTreeSync.swift:603-609). */
    public fun listDeleteOutcome(error: Throwable?): ListDeleteOutcome {
        error ?: return ListDeleteOutcome.DONE
        val status = (error as? SupabaseError.Http)?.status ?: return ListDeleteOutcome.KEEP
        if (status in listOf(401, 408, 409, 429) || status >= 500 || status < 400) return ListDeleteOutcome.KEEP
        return ListDeleteOutcome.DROP
    }

    /**
     * Deleting [list], a stop, with its subtree (§4.6; the engine's `treeListsWillBeDeleted`): the lists to forget (deepest
     * first) and the one tombstone for the top, always queued: a PATCH of a row the server never had matches nothing and
     * answers 204, and a device's journal says nothing about whether another of the owner's devices uploaded it. The server
     * deletes everything below (ServicesTripTreeSync.swift:611-618).
     */
    public fun stopDelete(
        list: ClearList,
        unit: List<ClearList>,
        at: Instant,
    ): Pair<List<UUID>, QueuedListDelete> =
        TripTreeEdits.subtree(list, unit).map { it.id } to QueuedListDelete(Ids.wire(list.id), SupabaseTimestamp.format(at))
}

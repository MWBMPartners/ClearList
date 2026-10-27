package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.network.ListActivityRow
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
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

    public suspend fun patchListMetadataRow(
        listId: UUID,
        fields: JsonObject,
    )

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

    public suspend fun fetchActivity(listId: UUID): List<ListActivityRow>
}

/** [SharedListBackend] over the real PostgREST client. */
public class SupabaseSharedListBackend(
    private val rest: SupabaseRest,
) : SharedListBackend {
    override suspend fun upsertListItemRows(rows: List<JsonObject>): Unit = rest.upsertListItemRows(rows)

    override suspend fun patchListItemRow(
        itemId: UUID,
        fields: JsonObject,
    ): Boolean = rest.patchListItemRow(itemId, fields)

    override suspend fun patchListMetadataRow(
        listId: UUID,
        fields: JsonObject,
    ): Unit = rest.patchListMetadataRow(listId, fields)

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

    override suspend fun fetchActivity(listId: UUID): List<ListActivityRow> = rest.fetchActivity(listId)
}
